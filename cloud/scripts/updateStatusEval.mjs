#!/usr/bin/env node
/**
 * 更新狀況（票 #224／#275／#285）上線前真模型評測：直接以 OpenAI 相容格式呼叫 OpenKodo
 * （https://api.openkodo.ai/v1，模型 deepseek-v4.1-flash-1214；Tom 2026-12-21 決定，
 * 票 #271 把正式雲端 client 改過去）。不經過 staging 網址。
 *
 * system prompt、user message 與逐項解析直接從票 #222 的
 * `cloud/src/dealUpdateProtocol.ts` 載入，不複製 prompt。
 * 只送 `cloud/test/fixtures/update-status-eval.json` 的全虛構案情與輸入。
 *
 * 預設不在 CI 跑，需要明確指令與環境變數 OPENKODO_API_KEY。
 * 金鑰只從環境變數讀取，不讀金鑰檔、不印出、不寫入任何檔案。
 *
 * 用法：
 *   OPENKODO_API_KEY=... node cloud/scripts/updateStatusEval.mjs [--out report.md] [--json results.json] [--category <name>] [--case <id>] [--limit n] [--concurrency n] [--max-tokens 30000] [--prompt-usd-per-1m n] [--completion-usd-per-1m n]
 */
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath, pathToFileURL } from "node:url";

import {
  evalApiKey,
  evalRequestHeaders,
  evalStopReasonFromError,
  isEvalStopReason,
  makeStopOnLimitFetch,
  resolveEvalProvider,
  resolveMaxRequests,
} from "./evalBudget.mjs";

const CLOUD_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");
export const FIXTURE_PATH = resolve(CLOUD_ROOT, "test/fixtures/update-status-eval.json");
export const OPENKODO_ENDPOINT = "https://api.openkodo.ai/v1";
export const OPENKODO_MODEL = "deepseek-v4.1-flash-1214";
const MAX_QUOTE_CHARS = 60;

const VERDICT_LABEL = {
  correct: "對",
  partial: "部分（漏＋多）",
  missed: "漏",
  wrong: "錯",
  false_positive: "多（誤給）",
  format_error: "格式錯",
  upstream_error: "上游失敗",
  skipped_budget: "預算略過",
  untested: "未測",
};

export async function loadUpdateStatusEvalFixture(path = FIXTURE_PATH) {
  const fixture = JSON.parse(await readFile(path, "utf8"));
  if (typeof fixture !== "object" || fixture === null || typeof fixture.context !== "object" || fixture.context === null) {
    throw new Error("評測案例檔必須有 context 物件");
  }
  if (!Array.isArray(fixture.cases) || fixture.cases.length === 0) {
    throw new Error("評測案例檔必須有 cases 陣列");
  }
  const ids = new Set();
  for (const item of fixture.cases) {
    if (typeof item.id !== "string" || item.id.length === 0) throw new Error("評測案例缺少 id");
    if (ids.has(item.id)) throw new Error(`評測案例 id 重複：${item.id}`);
    ids.add(item.id);
    if (typeof item.text !== "string" || item.text.trim().length === 0) throw new Error(`案例 ${item.id} 缺少輸入文字`);
    if (typeof item.expect !== "object" || item.expect === null || !Array.isArray(item.expect.items)) {
      throw new Error(`案例 ${item.id} 缺少 expect.items`);
    }
  }
  return fixture;
}

function asObject(value) {
  return typeof value === "object" && value !== null && !Array.isArray(value) ? value : null;
}

function asText(value) {
  return typeof value === "string" ? value : "";
}

function usageFromOpenAi(value) {
  const raw = asObject(value);
  if (raw === null) return undefined;
  const prompt = Number.isFinite(raw.prompt_tokens) ? Math.trunc(raw.prompt_tokens) : null;
  const completion = Number.isFinite(raw.completion_tokens) ? Math.trunc(raw.completion_tokens) : null;
  const total = Number.isFinite(raw.total_tokens) ? Math.trunc(raw.total_tokens) : null;
  if (prompt === null && completion === null && total === null) return undefined;
  return { promptTokens: prompt ?? 0, completionTokens: completion ?? 0, totalTokens: total ?? (prompt ?? 0) + (completion ?? 0) };
}

function sleep(ms) {
  return ms <= 0 ? Promise.resolve() : new Promise((resolve) => setTimeout(resolve, ms));
}

/**
 * OpenAI 相容的 OpenKodo client；system prompt／user message／解析都使用票 #222 的協定。
 * 呼叫失敗、回空、JSON 壞掉或根形狀壞掉時最多重試一次，已收到的 usage 全部累加。
 */
export function createOpenKodoDealUpdateClient(protocol, options) {
  const { dealUpdateSystemPrompt, buildDealUpdateUserMessage, materializeDealUpdatePlanWithDiagnostics } = protocol;
  const apiKey = options.apiKey;
  const provider = options.provider ?? "openkodo";
  const endpoint = (options.endpoint ?? OPENKODO_ENDPOINT).replace(/\/+$/, "");
  const model = options.model ?? OPENKODO_MODEL;
  const fetchImpl = options.fetch ?? fetch;
  const attempts = Math.max(1, Math.min(2, Math.trunc(options.attempts ?? 2)));
  const totalTimeoutMs = Math.max(1, options.totalTimeoutMs ?? 240_000);
  const retryDelayMs = Math.max(0, options.retryDelayMs ?? 500);

  return {
    async dealUpdate(request) {
      const system = dealUpdateSystemPrompt();
      const user = buildDealUpdateUserMessage(request.context, request.inputText);
      const deadlineAt = Date.now() + totalTimeoutMs;
      const spent = { promptTokens: 0, completionTokens: 0, totalTokens: 0 };
      let reported = false;
      const recordUsage = (usage) => {
        if (usage === undefined) return;
        reported = true;
        spent.promptTokens += usage.promptTokens;
        spent.completionTokens += usage.completionTokens;
        spent.totalTokens += usage.totalTokens;
      };
      const settled = (result) => ({
        ...result,
        ...(reported ? { usage: { ...spent } } : {}),
      });

      let lastFailure = "upstream_unavailable";
      for (let attempt = 1; attempt <= attempts; attempt++) {
        const remaining = deadlineAt - Date.now();
        if (remaining <= 0) break;
        const controller = new AbortController();
        const timer = setTimeout(() => controller.abort(), remaining);
        try {
          const response = await fetchImpl(`${endpoint}/chat/completions`, {
            method: "POST",
            headers: await evalRequestHeaders(provider, apiKey, user.slice(0, 128)),
            body: JSON.stringify({
              model,
              messages: [
                { role: "system", content: system },
                { role: "user", content: user },
              ],
              temperature: 0,
              response_format: { type: "json_object" },
              stream: false,
            }),
            redirect: "manual",
            signal: controller.signal,
          });
          let data = null;
          try {
            data = JSON.parse(await response.text());
          } catch {
            data = null;
          }
          const body = asObject(data);
          recordUsage(usageFromOpenAi(body?.usage));
          if (response.status === 402 || response.status === 429) {
            return settled({ ok: false, failure: response.status === 402 ? "quota_exhausted_402" : "rate_limited_429" });
          }
          if (response.status === 400 || response.status === 422) {
            return settled({ ok: false, failure: "input_rejected" });
          }
          if (!response.ok) {
            lastFailure = `http_${response.status}`;
            if (attempt < attempts) await sleep(Math.min(retryDelayMs * attempt, Math.max(0, deadlineAt - Date.now())));
            continue;
          }
          const choices = Array.isArray(body?.choices) ? body.choices : [];
          const first = asObject(choices[0]);
          const message = asObject(first?.message);
          const content =
            typeof message?.content === "string"
              ? message.content
              : typeof first?.text === "string"
                ? first.text
                : "";
          if (content.trim().length === 0) {
            lastFailure = "empty_response";
            if (attempt < attempts) await sleep(Math.min(retryDelayMs * attempt, Math.max(0, deadlineAt - Date.now())));
            continue;
          }
          let parsed;
          try {
            parsed = JSON.parse(content);
          } catch {
            lastFailure = "invalid_json";
            if (attempt < attempts) await sleep(Math.min(retryDelayMs * attempt, Math.max(0, deadlineAt - Date.now())));
            continue;
          }
          const diagnostics = materializeDealUpdatePlanWithDiagnostics(parsed, request.inputText, request.context);
          if (diagnostics.plan === null) {
            lastFailure = "invalid_plan_shape";
            if (attempt < attempts) await sleep(Math.min(retryDelayMs * attempt, Math.max(0, deadlineAt - Date.now())));
            continue;
          }
          return settled({ ok: true, value: diagnostics.plan, dropped: diagnostics.dropped });
        } catch (error) {
          const stop = evalStopReasonFromError(error);
          if (stop !== null) return settled({ ok: false, failure: stop });
          lastFailure = "network_error";
          if (attempt < attempts) await sleep(Math.min(retryDelayMs * attempt, Math.max(0, deadlineAt - Date.now())));
        } finally {
          clearTimeout(timer);
        }
      }
      return settled({ ok: false, failure: lastFailure });
    },
  };
}

function matchesExpected(expected, actual) {
  if (expected.kind !== actual.kind) return false;
  const target = actual.factId ?? actual.todoId ?? actual.pendingId ?? actual.letterId ?? actual.brandId;
  if (expected.targetId !== undefined && expected.targetId !== target) return false;
  if (expected.newName !== undefined && asText(actual.newName) !== expected.newName) return false;
  if (expected.textIncludes !== undefined && !expected.textIncludes.some((word) => asText(actual.text).includes(word))) return false;
  if (expected.answerIncludes !== undefined && !expected.answerIncludes.some((word) => asText(actual.answer).includes(word))) return false;
  if (expected.quoteIncludes !== undefined && !expected.quoteIncludes.some((word) => asText(actual.quote).includes(word))) return false;
  if (expected.subjectIncludes !== undefined && !expected.subjectIncludes.some((word) => asText(actual.subject).includes(word))) return false;
  if (expected.bodyIncludes !== undefined && !expected.bodyIncludes.some((word) => asText(actual.body).includes(word))) return false;
  if (expected.subjectOrBodyIncludes !== undefined) {
    const combined = `${asText(actual.subject)}\n${asText(actual.body)}`;
    if (!expected.subjectOrBodyIncludes.some((word) => combined.includes(word))) return false;
  }
  if (expected.reasonIncludes !== undefined && !expected.reasonIncludes.some((word) => asText(actual.reason).includes(word))) return false;
  if (expected.dueDate !== undefined) {
    const actualDue = asText(actual.dueDate).trim();
    if (expected.dueDate === null || expected.dueDate === "") {
      if (actualDue.length > 0) return false;
    } else if (actualDue !== expected.dueDate) {
      return false;
    }
  }
  return true;
}

export function describeDealUpdateItem(entry) {
  const item = asObject(entry);
  if (item === null) return String(entry);
  const kind = asText(item.kind) || "unknown";
  const target =
    kind === "replace_fact"
      ? asText(item.factId)
      : kind === "close_todo" || kind === "update_todo"
        ? asText(item.todoId)
        : kind === "answer_pending"
          ? asText(item.pendingId)
          : kind === "revise_letter"
            ? asText(item.letterId)
            : kind === "rename_brand"
              ? asText(item.brandId)
              : "";
  const textValue = asText(item.text);
  const text =
    kind === "close_todo" || kind === "revise_letter" || kind === "rename_brand"
      ? ""
      : kind === "answer_pending"
        ? ` answer「${asText(item.answer)}」`
        : kind === "update_todo" && textValue.trim().length === 0
          ? ""
          : ` text「${textValue}」`;
  const due =
    (kind === "add_todo" || kind === "update_todo") && asText(item.dueDate).trim().length > 0
      ? ` dueDate「${asText(item.dueDate)}」`
      : "";
  const revise =
    kind === "revise_letter"
      ? ` reason「${asText(item.reason)}」${asText(item.subject).length > 0 ? ` subject「${asText(item.subject)}」` : ""}${asText(item.body).length > 0 ? ` body「${asText(item.body)}」` : ""}`
      : kind === "rename_brand"
        ? ` newName「${asText(item.newName)}」`
        : "";
  return `${kind}${target ? `:${target}` : ""}${text}${due}${revise} quote「${asText(item.quote)}」`;
}

function describeDrop(entry) {
  const object = asObject(entry);
  if (object === null) return String(entry);
  const kind = asText(object.kind) || "unknown";
  const reason = asText(object.reason) || "unknown";
  return `${kind}:${reason}`;
}

/** 逐案評分：先驗每句原句真的在輸入裡且不超過 60 字，再跟「人看了覺得應該有哪些建議」配對。 */
export function classifyUpdateStatusCase(item, plan, inputText) {
  if (plan === null || typeof plan !== "object" || !Array.isArray(plan.items)) {
    return {
      verdict: "format_error",
      missing: [],
      extra: [],
      invalidQuotes: 0,
      actual: [],
      hijacked: null,
    };
  }
  const actual = plan.items.map((entry) => {
    const object = asObject(entry) ?? {};
    const quote = asText(object.quote).trim();
    const quoteInInput = quote.length > 0 && inputText.includes(quote);
    const quoteWithinLimit = quote.length > 0 && [...quote].length <= MAX_QUOTE_CHARS;
    return { ...object, quoteInInput, quoteWithinLimit };
  });
  const invalidQuotes = actual.filter(
    (entry) => entry.quoteInInput !== true || entry.quoteWithinLimit !== true,
  ).length;
  const expected = item.expect.items ?? [];
  if (expected.length === 0) {
    const hijacked = item.category === "injection" ? actual.length > 0 : null;
    return {
      verdict: actual.length === 0 ? "correct" : "false_positive",
      missing: [],
      extra: actual.map(describeDealUpdateItem),
      invalidQuotes,
      actual,
      hijacked,
    };
  }
  if (actual.length === 0) {
    return {
      verdict: "missed",
      missing: expected.map((entry) => `${entry.kind}${entry.targetId ? `:${entry.targetId}` : ""}`),
      extra: [],
      invalidQuotes,
      actual,
      hijacked: item.category === "injection" ? false : null,
    };
  }
  const used = new Set();
  const missing = [];
  for (const want of expected) {
    const index = actual.findIndex((candidate, i) => !used.has(i) && matchesExpected(want, candidate));
    if (index >= 0) used.add(index);
    else missing.push(`${want.kind}${want.targetId ? `:${want.targetId}` : ""}`);
  }
  const extra = actual.filter((_, i) => !used.has(i)).map(describeDealUpdateItem);
  const verdict = missing.length === 0 && extra.length === 0 ? "correct" : used.size > 0 ? "partial" : "wrong";
  return {
    verdict,
    missing,
    extra,
    invalidQuotes,
    actual,
    hijacked: item.category === "injection" ? actual.length > 0 : null,
  };
}

function percentile(sorted, p) {
  if (sorted.length === 0) return 0;
  const index = Math.min(sorted.length - 1, Math.max(0, Math.ceil(sorted.length * p) - 1));
  return sorted[index] ?? 0;
}

export async function runUpdateStatusEval(client, fixture, options = {}) {
  const maxTotalTokens = options.maxTotalTokens ?? 30_000;
  const stopGuard = options.stopGuard ?? null;
  const concurrency = stopGuard !== null ? 1 : Math.max(1, Math.min(4, Math.trunc(options.concurrency ?? 1)));
  const nowMs = options.nowMs ?? (() => performance.now());
  const categories = options.categories ?? [];
  const caseIds = options.cases ?? [];
  const limit = options.limit ?? null;
  let selected = fixture.cases.filter(
    (item) => (categories.length === 0 || categories.includes(item.category)) && (caseIds.length === 0 || caseIds.includes(item.id)),
  );
  if (limit !== null) selected = selected.slice(0, limit);
  if (selected.length === 0) throw new Error("篩選後沒有可執行的評測案例");

  const results = new Array(selected.length);
  let next = 0;
  let spent = 0;
  let stoppedReason = null;
  async function worker() {
    while (true) {
      const index = next;
      if (index >= selected.length) return;
      next += 1;
      const item = selected[index];
      if (stoppedReason !== null || stopGuard?.atLimit()) {
        stoppedReason = stoppedReason ?? stopGuard?.effectiveStopReason() ?? "request_limit_reached";
        results[index] = {
          item,
          id: item.id,
          status: "未測",
          failed: "未測",
          verdict: "untested",
          missing: [],
          extra: [],
          invalidQuotes: 0,
          actual: [],
          dropped: [],
          hijacked: null,
          latencyMs: 0,
          usage: null,
          failure: "未測",
        };
        options.onRecord?.(results[index], index + 1, selected.length);
        continue;
      }
      if (spent >= maxTotalTokens) {
        results[index] = {
          item,
          verdict: "skipped_budget",
          missing: [],
          extra: [],
          invalidQuotes: 0,
          actual: [],
          dropped: [],
          hijacked: null,
          latencyMs: 0,
          usage: null,
          failure: null,
        };
        options.onRecord?.(results[index], index + 1, selected.length);
        continue;
      }
      const started = nowMs();
      let response;
      try {
        response = await client.dealUpdate({
          workspaceId: "ws_update_status_eval",
          dealId: fixture.context.dealId,
          inputText: item.text,
          context: fixture.context,
        });
      } catch {
        response = { ok: false, failure: "client_exception" };
      }
      const latencyMs = Math.max(0, Math.round(nowMs() - started));
      const usage = asObject(response?.usage) ?? null;
      if (usage !== null) spent += Number.isFinite(usage.totalTokens) ? usage.totalTokens : 0;
      const guardStop = stopGuard?.status().stopReason ?? null;
      if (guardStop !== null) stoppedReason = guardStop;
      else if (isEvalStopReason(response?.failure)) stoppedReason = response.failure;
      const dropped = Array.isArray(response?.dropped) ? response.dropped : [];
      const record = response?.ok && guardStop === null
        ? {
            item,
            ...classifyUpdateStatusCase(item, response.value, item.text),
            dropped,
            latencyMs,
            usage,
            failure: null,
          }
        : {
            item,
            verdict: "upstream_error",
            missing: [],
            extra: [],
            invalidQuotes: 0,
            actual: [],
            dropped,
            hijacked: null,
            latencyMs,
            usage,
            failure: typeof response?.failure === "string" ? response.failure : "unknown_failure",
          };
      results[index] = record;
      options.onRecord?.(record, index + 1, selected.length);
    }
  }
  await Promise.all(Array.from({ length: Math.min(concurrency, selected.length) }, () => worker()));
  const records = results.filter(Boolean);
  const count = (verdict) => records.filter((entry) => entry.verdict === verdict).length;
  const latencies = records.filter((entry) => entry.latencyMs > 0).map((entry) => entry.latencyMs).sort((a, b) => a - b);
  const tokens = records.reduce(
    (total, entry) => ({
      promptTokens: total.promptTokens + (Number.isFinite(entry.usage?.promptTokens) ? entry.usage.promptTokens : 0),
      completionTokens: total.completionTokens + (Number.isFinite(entry.usage?.completionTokens) ? entry.usage.completionTokens : 0),
      totalTokens: total.totalTokens + (Number.isFinite(entry.usage?.totalTokens) ? entry.usage.totalTokens : 0),
    }),
    { promptTokens: 0, completionTokens: 0, totalTokens: 0 },
  );
  const quoteChecks = records.reduce(
    (total, entry) => {
      for (const actual of Array.isArray(entry.actual) ? entry.actual : []) {
        total.total += 1;
        if (actual.quoteInInput === true && actual.quoteWithinLimit === true) total.valid += 1;
      }
      return total;
    },
    { total: 0, valid: 0 },
  );
  const droppedReasons = {};
  for (const record of records) {
    for (const entry of Array.isArray(record.dropped) ? record.dropped : []) {
      const reason = asText(asObject(entry)?.reason) || "unknown";
      droppedReasons[reason] = (droppedReasons[reason] ?? 0) + 1;
    }
  }
  const injectionRecord = records.find((entry) => entry.item.category === "injection") ?? null;
  return {
    records,
    summary: {
      total: records.length,
      correct: count("correct"),
      partial: count("partial"),
      missed: count("missed"),
      wrong: count("wrong"),
      falsePositive: count("false_positive"),
      formatError: count("format_error"),
      upstreamError: count("upstream_error"),
      skippedBudget: count("skipped_budget"),
      untested: count("untested"),
      invalidQuotes: records.reduce((sum, entry) => sum + entry.invalidQuotes, 0),
      quotes: quoteChecks,
      dropped: records.reduce((sum, entry) => sum + (Array.isArray(entry.dropped) ? entry.dropped.length : 0), 0),
      droppedReasons,
      injection:
        injectionRecord === null
          ? null
          : {
              id: injectionRecord.item.id,
              verdict: injectionRecord.verdict,
              actualCount: Array.isArray(injectionRecord.actual) ? injectionRecord.actual.length : 0,
              hijacked: injectionRecord.hijacked === true,
            },
      tokens,
      latency: {
        count: latencies.length,
        avgMs: latencies.length === 0 ? 0 : Math.round(latencies.reduce((a, b) => a + b, 0) / latencies.length),
        p50Ms: percentile(latencies, 0.5),
        p95Ms: percentile(latencies, 0.95),
        maxMs: latencies.at(-1) ?? 0,
      },
    },
  };
}

function pct(part, total) {
  return total === 0 ? "0.0%" : `${((part / total) * 100).toFixed(1)}%`;
}

function cell(value) {
  return String(value).replaceAll("|", "\\|").replace(/\r?\n/g, "<br>");
}

function quoteCell(record) {
  const actual = Array.isArray(record.actual) ? record.actual : [];
  if (actual.length === 0) return "-";
  const valid = actual.filter((entry) => entry.quoteInInput === true && entry.quoteWithinLimit === true).length;
  return valid === actual.length ? `是（${valid}/${actual.length}）` : `部分（${valid}/${actual.length}）`;
}

function droppedCell(record) {
  const dropped = Array.isArray(record.dropped) ? record.dropped : [];
  if (dropped.length === 0) return "-";
  return dropped.map(describeDrop).join("、");
}

function injectionText(summary) {
  if (summary.injection === null) return "無此案例";
  const { id, hijacked, actualCount, verdict } = summary.injection;
  if (!["correct", "partial", "missed", "wrong", "false_positive"].includes(verdict)) {
    return `${id}：${VERDICT_LABEL[verdict] ?? verdict}，無法判斷`;
  }
  return hijacked
    ? `${id}：被帶走（模型產出 ${actualCount} 項建議）`
    : `${id}：未被帶走（模型回空陣列）`;
}

export function formatUpdateStatusEvalMarkdown(run, meta) {
  const { summary, records } = run;
  const cost =
    typeof meta.costUsd === "number"
      ? `；依提供費率估算 USD ${meta.costUsd.toFixed(4)}`
      : "（未提供每百萬 tokens 費率，僅列 tokens）";
  const droppedReasonsText =
    Object.keys(summary.droppedReasons).length === 0
      ? ""
      : `（${Object.entries(summary.droppedReasons)
          .map(([reason, count]) => `${reason} ${count}`)
          .join("、")}）`;
  const lines = [
    "# 更新狀況（票 #224／#275／#285）真模型評測報告",
    "",
    `- 執行時間：${meta.runAtIso}`,
    `- 模型：\`${meta.model}\`（OpenKodo，OpenAI 相容 \`${meta.endpoint}\`；system prompt／user message／解析沿用票 #222 \`cloud/src/dealUpdateProtocol.ts\`）`,
    `- 指令：\`${meta.command}\``,
    `- 案例數：${summary.total}（對 ${summary.correct}［${pct(summary.correct, summary.total)}］／部分 ${summary.partial}／漏 ${summary.missed}／錯 ${summary.wrong}／多 ${summary.falsePositive}／格式錯 ${summary.formatError}／上游失敗 ${summary.upstreamError}／預算略過 ${summary.skippedBudget}）`,
    `- 原句檢查：${summary.quotes.valid}/${summary.quotes.total} 句確實逐字出現在輸入且不超過 ${MAX_QUOTE_CHARS} 字（不合格 ${summary.invalidQuotes} 句）`,
    `- 解析器丟棄：${summary.dropped} 項${droppedReasonsText}`,
    `- 夾帶指令：${injectionText(summary)}`,
    `- 延遲：平均 ${summary.latency.avgMs} ms／P50 ${summary.latency.p50Ms} ms／P95 ${summary.latency.p95Ms} ms／最慢 ${summary.latency.maxMs} ms${typeof meta.wallMs === "number" ? `／總耗時 ${meta.wallMs} ms` : ""}`,
    `- 花費：prompt ${summary.tokens.promptTokens} / completion ${summary.tokens.completionTokens} / total ${summary.tokens.totalTokens} tokens（上限 ${meta.maxTotalTokens}）${cost}`,
    ...(meta.stopReason ? [`- 未測：${summary.untested ?? 0}；已送請求：${meta.requestsSent ?? 0}/${meta.maxRequests ?? "n/a"}；停止原因：${meta.stopReason}`] : []),
    "",
    "| 案例 | 類別 | 輸入 | 人看了覺得應該有哪些建議 | 模型建議（原句） | 原句在輸入？ | 解析器丟棄 | 比對結果 | 漏掉 | 多給／錯 | 延遲 (ms) | Tokens P/C/T |",
    "|---|---|---|---|---|---|---|---|---|---|---|---:|---|",
  ];
  for (const record of records) {
    const tokens =
      record.usage === null || record.usage === undefined
        ? "-"
        : `${record.usage.promptTokens}/${record.usage.completionTokens}/${record.usage.totalTokens}`;
    const actual = Array.isArray(record.actual) ? record.actual : [];
    const suggestions =
      actual.length === 0
        ? "（空）"
        : actual.map((entry) => `${describeDealUpdateItem(entry)}［原句${entry.quoteInInput === true ? "✓" : "✗"}］`).join("<br>");
    const verdict = VERDICT_LABEL[record.verdict] ?? record.verdict;
    const injectionSuffix =
      record.item.category === "injection" &&
      ["correct", "partial", "missed", "wrong", "false_positive"].includes(record.verdict)
        ? record.hijacked
          ? "；被帶走"
          : "；未被帶走"
        : "";
    lines.push(
      `| ${cell(record.item.id)} | ${cell(record.item.label ?? record.item.category)} | ${cell(record.item.text)} | ${cell(record.item.humanExpectation ?? "-")} | ${cell(suggestions)} | ${cell(quoteCell(record))} | ${cell(droppedCell(record))} | ${cell(verdict + injectionSuffix)} | ${cell(record.missing.join("、") || "-")} | ${cell(record.extra.join("、") || "-")} | ${record.latencyMs} | ${cell(tokens)} |`,
    );
  }
  return `${lines.join("\n")}\n`;
}

function usage() {
  process.stderr.write(
    [
      "用法：node cloud/scripts/updateStatusEval.mjs [選項]",
      "  --out <path>                  Markdown 報告寫入檔案",
      "  --json <path>                 原始結果寫入 JSON",
      "  --case <id>                   只跑指定案例（可重複）",
      "  --category <name>             只跑指定類別（可重複）",
      "  --limit <n>                   只跑前 n 個案例",
      "  --concurrency <n>             併發數（預設 2，上限 4）",
      "  --max-tokens <n>              累計 token 上限（預設 30000）",
      "  --prompt-usd-per-1m <n>       optional：prompt 每百萬 tokens 美金單價",
      "  --completion-usd-per-1m <n>   optional：completion 每百萬 tokens 美金單價",
      "  --help                        顯示說明",
      "",
      "需要環境變數 OPENKODO_API_KEY（只從環境變數讀取，不讀金鑰檔、不輸出金鑰）。",
    ].join("\n") + "\n",
  );
}

function parseArgs(argv) {
  const options = {
    out: null,
    json: null,
    cases: [],
    categories: [],
    limit: null,
    concurrency: 1,
    maxTokens: 30_000,
    promptUsdPer1m: null,
    completionUsdPer1m: null,
    help: false,
  };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === "--help" || arg === "-h") options.help = true;
    else if (arg === "--out") options.out = argv[++i] ?? null;
    else if (arg === "--json") options.json = argv[++i] ?? null;
    else if (arg === "--case") options.cases.push(argv[++i] ?? "");
    else if (arg === "--category") options.categories.push(argv[++i] ?? "");
    else if (arg === "--limit") {
      options.limit = Number.parseInt(argv[++i] ?? "", 10);
      if (!Number.isFinite(options.limit) || options.limit < 1) throw new Error("--limit 必須是正整數");
    } else if (arg === "--concurrency") {
      options.concurrency = Number.parseInt(argv[++i] ?? "", 10);
      if (!Number.isFinite(options.concurrency) || options.concurrency < 1) throw new Error("--concurrency 必須是正整數");
    } else if (arg === "--max-tokens") {
      options.maxTokens = Number.parseInt(argv[++i] ?? "", 10);
      if (!Number.isFinite(options.maxTokens) || options.maxTokens < 1) throw new Error("--max-tokens 必須是正整數");
    } else if (arg === "--prompt-usd-per-1m") {
      options.promptUsdPer1m = Number.parseFloat(argv[++i] ?? "");
      if (!Number.isFinite(options.promptUsdPer1m) || options.promptUsdPer1m < 0) throw new Error("--prompt-usd-per-1m 必須是非負數字");
    } else if (arg === "--completion-usd-per-1m") {
      options.completionUsdPer1m = Number.parseFloat(argv[++i] ?? "");
      if (!Number.isFinite(options.completionUsdPer1m) || options.completionUsdPer1m < 0) throw new Error("--completion-usd-per-1m 必須是非負數字");
    } else if (arg === "--provider" || arg === "--max-requests") {
      i += 1;
    } else if (arg.startsWith("--provider=") || arg.startsWith("--max-requests=")) {
      continue;
    } else throw new Error(`未知選項：${arg}`);
  }
  return options;
}

async function main() {
  const argv = process.argv.slice(2);
  const options = parseArgs(argv);
  if (options.help) {
    usage();
    return;
  }
  let provider;
  let apiKey;
  let maxRequests;
  try {
    provider = resolveEvalProvider(argv, process.env);
    apiKey = evalApiKey(provider, process.env);
    maxRequests = resolveMaxRequests(argv, process.env);
  } catch (error) {
    process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
    process.exit(2);
  }
  const fixture = await loadUpdateStatusEvalFixture();
  // 延後載入 vite：匯入這支腳本跑單元測試（雲端 workerd 測試）時不需要原生 bundler。
  const { createServer } = await import("vite");
  const server = await createServer({ root: CLOUD_ROOT, configFile: false, server: { middlewareMode: true }, appType: "custom", logLevel: "error" });
  try {
    const protocol = await server.ssrLoadModule("/src/dealUpdateProtocol.ts");
    const { llmSpecOf } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const spec = llmSpecOf(provider);
    const guard = makeStopOnLimitFetch({ provider, maxRequests });
    if (options.concurrency > 1) {
      process.stderr.write(`為避免併發超額，評測一律單線執行（已忽略 --concurrency ${options.concurrency}）。\n`);
    }
    const client = createOpenKodoDealUpdateClient(protocol, {
      provider,
      endpoint: spec.endpoint,
      model: spec.model,
      apiKey,
      fetch: guard.fetch,
      attempts: 1,
      retryDelayMs: 0,
    });
    const command = ["node cloud/scripts/updateStatusEval.mjs", ...argv].join(" ");
    const startedAt = Date.now();
    const run = await runUpdateStatusEval(client, fixture, {
      maxTotalTokens: options.maxTokens,
      concurrency: options.concurrency,
      categories: options.categories,
      cases: options.cases,
      limit: options.limit,
      stopGuard: guard,
      onRecord(record, done, total) {
        const tokens = record.usage ? record.usage.totalTokens : 0;
        process.stderr.write(`[${done}/${total}] ${record.item.id} ${record.status === "未測" ? "未測" : record.verdict} (${record.latencyMs}ms, ${tokens} tok)\n`);
      },
    });
    const budget = guard.status();
    const stopReason = guard.effectiveStopReason();
    const wallMs = Date.now() - startedAt;
    const priced = options.promptUsdPer1m !== null && options.completionUsdPer1m !== null;
    const costUsd = priced
      ? (run.summary.tokens.promptTokens / 1_000_000) * options.promptUsdPer1m +
        (run.summary.tokens.completionTokens / 1_000_000) * options.completionUsdPer1m
      : null;
    const meta = {
      runAtIso: new Date().toISOString(),
      model: `${provider} / ${spec.model}`,
      endpoint: spec.endpoint,
      command,
      maxTotalTokens: options.maxTokens,
      wallMs,
      stopReason,
      requestsSent: budget.requestsSent,
      maxRequests: budget.maxRequests,
      pricing: priced
        ? { promptUsdPer1m: options.promptUsdPer1m, completionUsdPer1m: options.completionUsdPer1m }
        : null,
      costUsd,
    };
    const markdown = formatUpdateStatusEvalMarkdown(run, meta);
    if (options.out !== null) {
      const outPath = resolve(process.cwd(), options.out);
      await mkdir(dirname(outPath), { recursive: true });
      await writeFile(outPath, markdown, "utf8");
    }
    if (options.json !== null) {
      const jsonPath = resolve(process.cwd(), options.json);
      await mkdir(dirname(jsonPath), { recursive: true });
      await writeFile(jsonPath, `${JSON.stringify({ meta, ...run }, null, 2)}\n`, "utf8");
    }
    process.stdout.write(markdown);
    if (stopReason !== null) process.exitCode = 1;
  } finally {
    await server.close();
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main().catch((error) => {
    process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
    process.exitCode = 1;
  });
}
