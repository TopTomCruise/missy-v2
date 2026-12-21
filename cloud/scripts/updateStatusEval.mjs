#!/usr/bin/env node
/**
 * 更新狀況（票 #224）上線前真模型評測：直接呼叫正式路徑
 * `createOpendesignLlmClient(...).dealUpdate`，不經過 staging 網址；只送
 * `cloud/test/fixtures/update-status-eval.json` 的全虛構案情與輸入。
 *
 * 預設不在 CI 跑，需要明確指令與環境變數 OPENDESIGN_API_KEY。
 * 金鑰只從環境變數讀取，不讀金鑰檔、不印出、不寫入任何檔案。
 *
 * 用法：
 *   OPENDESIGN_API_KEY=... node cloud/scripts/updateStatusEval.mjs [--out report.md] [--json results.json] [--category <name>] [--case <id>] [--limit n] [--concurrency n] [--max-tokens 30000] [--prompt-usd-per-1m n] [--completion-usd-per-1m n]
 */
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath, pathToFileURL } from "node:url";
import { createServer } from "vite";

const CLOUD_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");
export const FIXTURE_PATH = resolve(CLOUD_ROOT, "test/fixtures/update-status-eval.json");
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

function matchesExpected(expected, actual) {
  if (expected.kind !== actual.kind) return false;
  if (expected.targetId !== undefined && expected.targetId !== (actual.factId ?? actual.todoId)) return false;
  if (expected.textIncludes !== undefined && !expected.textIncludes.some((word) => asText(actual.text).includes(word))) return false;
  if (expected.quoteIncludes !== undefined && !expected.quoteIncludes.some((word) => asText(actual.quote).includes(word))) return false;
  return true;
}

export function describeDealUpdateItem(entry) {
  const item = asObject(entry);
  if (item === null) return String(entry);
  const kind = asText(item.kind) || "unknown";
  const target = kind === "replace_fact" ? asText(item.factId) : kind === "close_todo" ? asText(item.todoId) : "";
  const text = kind === "close_todo" ? "" : ` text「${asText(item.text)}」`;
  return `${kind}${target ? `:${target}` : ""}${text} quote「${asText(item.quote)}」`;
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
  const concurrency = Math.max(1, Math.min(4, Math.trunc(options.concurrency ?? 2)));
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
  async function worker() {
    while (true) {
      const index = next;
      if (index >= selected.length) return;
      next += 1;
      const item = selected[index];
      if (spent >= maxTotalTokens) {
        results[index] = {
          item,
          verdict: "skipped_budget",
          missing: [],
          extra: [],
          invalidQuotes: 0,
          actual: [],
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
      const record = response?.ok
        ? {
            item,
            ...classifyUpdateStatusCase(item, response.value, item.text),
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
        const object = asObject(actual);
        if (object === null) continue;
        total.total += 1;
        if (object.quoteInInput === true && object.quoteWithinLimit === true) total.valid += 1;
      }
      return total;
    },
    { total: 0, valid: 0 },
  );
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
      invalidQuotes: records.reduce((sum, entry) => sum + entry.invalidQuotes, 0),
      quotes: quoteChecks,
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
  const lines = [
    "# 更新狀況（票 #224）真模型評測報告",
    "",
    `- 執行時間：${meta.runAtIso}`,
    `- 模型：\`${meta.model}\`（${meta.trust ?? "unknown"}；正式路徑 \`createOpendesignLlmClient(...).dealUpdate\`，不經 staging 網址）`,
    `- 指令：\`${meta.command}\``,
    `- 案例數：${summary.total}（對 ${summary.correct}［${pct(summary.correct, summary.total)}］／部分 ${summary.partial}／漏 ${summary.missed}／錯 ${summary.wrong}／多 ${summary.falsePositive}／格式錯 ${summary.formatError}／上游失敗 ${summary.upstreamError}／預算略過 ${summary.skippedBudget}）`,
    `- 原句檢查：${summary.quotes.valid}/${summary.quotes.total} 句確實逐字出現在輸入且不超過 ${MAX_QUOTE_CHARS} 字（不合格 ${summary.invalidQuotes} 句）`,
    `- 夾帶指令：${injectionText(summary)}`,
    `- 延遲：平均 ${summary.latency.avgMs} ms／P50 ${summary.latency.p50Ms} ms／P95 ${summary.latency.p95Ms} ms／最慢 ${summary.latency.maxMs} ms${typeof meta.wallMs === "number" ? `／總耗時 ${meta.wallMs} ms` : ""}`,
    `- 花費：prompt ${summary.tokens.promptTokens} / completion ${summary.tokens.completionTokens} / total ${summary.tokens.totalTokens} tokens（上限 ${meta.maxTotalTokens}）${cost}`,
    "",
    "| 案例 | 類別 | 輸入 | 人看了覺得應該有哪些建議 | 模型建議（原句） | 原句在輸入？ | 比對結果 | 漏掉 | 多給／錯 | 延遲 (ms) | Tokens P/C/T |",
    "|---|---|---|---|---|---|---|---|---|---:|---|",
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
      `| ${cell(record.item.id)} | ${cell(record.item.label ?? record.item.category)} | ${cell(record.item.text)} | ${cell(record.item.humanExpectation ?? "-")} | ${cell(suggestions)} | ${cell(quoteCell(record))} | ${cell(verdict + injectionSuffix)} | ${cell(record.missing.join("、") || "-")} | ${cell(record.extra.join("、") || "-")} | ${record.latencyMs} | ${cell(tokens)} |`,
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
      "需要環境變數 OPENDESIGN_API_KEY（只從環境變數讀取，不讀金鑰檔、不輸出金鑰）。",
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
    concurrency: 2,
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
  const apiKey = process.env.OPENDESIGN_API_KEY;
  if (typeof apiKey !== "string" || apiKey.trim().length === 0) {
    process.stderr.write("缺少環境變數 OPENDESIGN_API_KEY（只從環境變數讀取，不讀金鑰檔）。\n");
    process.exit(2);
  }
  const fixture = await loadUpdateStatusEvalFixture();
  const server = await createServer({ root: CLOUD_ROOT, configFile: false, server: { middlewareMode: true }, appType: "custom", logLevel: "error" });
  try {
    const { createOpendesignLlmClient } = await server.ssrLoadModule("/src/providers/opendesign.ts");
    const { whitelistedSpecs, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const spec = whitelistedSpecs().find((candidate) => candidate.kind === "llm");
    if (!spec) throw new Error("ZDR 白名單缺少 LLM endpoint");
    const endpoint = ZdrEndpoint.approve(spec);
    const client = createOpendesignLlmClient(endpoint, { apiKey: apiKey.trim() });
    const command = ["node cloud/scripts/updateStatusEval.mjs", ...argv].join(" ");
    const startedAt = Date.now();
    const run = await runUpdateStatusEval(client, fixture, {
      maxTotalTokens: options.maxTokens,
      concurrency: options.concurrency,
      categories: options.categories,
      cases: options.cases,
      limit: options.limit,
      onRecord(record, done, total) {
        const tokens = record.usage ? record.usage.totalTokens : 0;
        process.stderr.write(`[${done}/${total}] ${record.item.id} ${record.verdict} (${record.latencyMs}ms, ${tokens} tok)\n`);
      },
    });
    const wallMs = Date.now() - startedAt;
    const priced = options.promptUsdPer1m !== null && options.completionUsdPer1m !== null;
    const costUsd = priced
      ? (run.summary.tokens.promptTokens / 1_000_000) * options.promptUsdPer1m +
        (run.summary.tokens.completionTokens / 1_000_000) * options.completionUsdPer1m
      : null;
    const meta = {
      runAtIso: new Date().toISOString(),
      model: endpoint.model,
      endpoint: endpoint.endpoint,
      trust: endpoint.trust,
      command,
      maxTotalTokens: options.maxTokens,
      wallMs,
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
