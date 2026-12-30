#!/usr/bin/env node
/**
 * 票 #539：客戶在意的事（短標題、同件合併、更新與不同件分開）真模型評測（全虛構題庫）。
 * - 正式 prompt 路徑：draftSystemPrompt()、buildDraftUserMessage()、materializeDraftPlanWithDiagnostics()。
 * - 金鑰只從環境變數 COMMANDCODE_API_KEY / OPENKODO_API_KEY 讀；不印、不寫檔。
 * - 單一請求不重試；遇 402/429 或請求上限立刻停，剩餘題標「未測」。
 */
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";

import {
  evalApiKey,
  evalRequestHeaders,
  evalStopReasonFromError,
  isEvalStopReason,
  makeStopOnLimitFetch,
  markUnrunCases,
  resolveEvalProvider,
  resolveMaxRequests,
} from "./evalBudget.mjs";

const CLOUD_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const FIXTURE_PATH = resolve(CLOUD_ROOT, "scripts/fixtures/care-item-eval.json");
const IDLE_TIMEOUT_MS = 30_000;
const TOTAL_TIMEOUT_MS = 180_000;

const server = await createServer({
  root: CLOUD_ROOT,
  configFile: false,
  server: { middlewareMode: true, ws: false, watch: null },
  appType: "custom",
  logLevel: "error",
});

const {
  buildDraftUserMessage,
  compileDraftLines,
  draftSystemPrompt,
  materializeDraftPlanWithDiagnostics,
} = await server.ssrLoadModule("/src/draftProtocol.ts");
const { extractWrappedJsonObject } = await server.ssrLoadModule("/src/providers/jsonExtract.ts");
const { llmSpecOf } = await server.ssrLoadModule("/src/providers/zdr.ts");

function parseOutArg(argv) {
  for (let i = 0; i < argv.length; i += 1) {
    if (argv[i] === "--out" && argv[i + 1]) return argv[i + 1];
    if (argv[i].startsWith("--out=")) return argv[i].slice("--out=".length);
  }
  return null;
}

async function callOnce(spec, provider, apiKey, system, user, fetchImpl) {
  const controller = new AbortController();
  let idleTimer;
  const totalTimer = setTimeout(() => controller.abort(), TOTAL_TIMEOUT_MS);
  const armIdle = () => {
    if (idleTimer !== undefined) clearTimeout(idleTimer);
    idleTimer = setTimeout(() => controller.abort(), IDLE_TIMEOUT_MS);
  };
  armIdle();
  try {
    const body = {
      model: spec.model,
      messages: [
        { role: "system", content: system },
        { role: "user", content: user },
      ],
      ...(provider === "openkodo" ? { response_format: { type: "json_object" } } : {}),
      temperature: 0,
      reasoning_effort: "high",
      stream: true,
      ...(provider === "openkodo" ? { stream_options: { include_usage: true } } : {}),
    };
    const response = await fetchImpl(`${spec.endpoint.replace(/\/$/, "")}/chat/completions`, {
      method: "POST",
      headers: await evalRequestHeaders(provider, apiKey, user.slice(0, 128)),
      body: JSON.stringify(body),
      redirect: "manual",
      signal: controller.signal,
    });
    if (response.status === 429 || response.status === 402) {
      await response.body?.cancel();
      return { ok: false, failure: response.status === 402 ? "quota_exhausted_402" : "rate_limited_429", status: response.status };
    }
    if (!response.ok || response.body === null) {
      await response.body?.cancel();
      return { ok: false, failure: `http_${response.status}`, status: response.status };
    }
    const reader = response.body.getReader();
    const decoder = new TextDecoder();
    let buffer = "";
    let content = "";
    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      armIdle();
      buffer += decoder.decode(value, { stream: true }).replace(/\r\n/g, "\n");
      let idx = buffer.indexOf("\n\n");
      while (idx >= 0) {
        const event = buffer.slice(0, idx);
        buffer = buffer.slice(idx + 2);
        const payload = event
          .split("\n")
          .filter((l) => l.startsWith("data:"))
          .map((l) => l.slice(5).replace(/^ /, ""))
          .join("\n")
          .trim();
        if (payload && payload !== "[DONE]") {
          const chunk = JSON.parse(payload);
          const first = chunk?.choices?.[0];
          const text = first?.delta?.content ?? first?.message?.content;
          if (typeof text === "string") content += text;
        }
        idx = buffer.indexOf("\n\n");
      }
    }
    const tail = buffer + decoder.decode();
    if (tail.trim().length > 0) {
      const payload = tail
        .split("\n")
        .filter((l) => l.startsWith("data:"))
        .map((l) => l.slice(5).replace(/^ /, ""))
        .join("\n")
        .trim();
      if (payload && payload !== "[DONE]") {
        const chunk = JSON.parse(payload);
        const first = chunk?.choices?.[0];
        const text = first?.delta?.content ?? first?.message?.content;
        if (typeof text === "string") content += text;
      }
    }
    const safeParse = (raw) => {
      try {
        return JSON.parse(raw);
      } catch {
        return undefined;
      }
    };
    const parsed = extractWrappedJsonObject(content, safeParse);
    if (parsed === undefined || parsed === null) return { ok: false, failure: "parse_error", status: 200 };
    return { ok: true, json: parsed, status: 200 };
  } catch (error) {
    const stop = evalStopReasonFromError(error);
    if (stop !== null) return { ok: false, failure: stop, status: 0 };
    const name = error instanceof Error ? error.name : "unknown_error";
    return { ok: false, failure: `error:${name}`, status: 0 };
  } finally {
    if (idleTimer !== undefined) clearTimeout(idleTimer);
    clearTimeout(totalTimer);
  }
}

function gradeCase(item, hopes) {
  const expect = item.expect;
  const maxTitleLen = hopes.reduce((max, h) => Math.max(max, [...(h.text ?? "")].length), 0);
  const fullQuoteOk = hopes.every((h) => {
    const excerpt = h.sourceRef?.excerpt ?? "";
    const lineText = item.transcript[0]?.text ?? "";
    return excerpt.length === 0 || lineText.includes(excerpt);
  });
  if (expect.mode === "merge") {
    const wrongMerge = hopes.find((h) => h.matchFactId && h.matchFactId !== expect.target_fact_id);
    if (wrongMerge) {
      return { status: "wrong_merge", detail: `合錯到 ${wrongMerge.matchFactId}（應為 ${expect.target_fact_id}）`, maxTitleLen, fullQuoteOk };
    }
    const matched = hopes.find((h) => h.matchFactId === expect.target_fact_id);
    if (!matched) {
      return { status: "missed_merge", detail: `沒合到 ${expect.target_fact_id}（產出 ${hopes.length} 件）`, maxTitleLen, fullQuoteOk };
    }
    if (matched.change !== expect.change) {
      return { status: "wrong_change_kind", detail: `合對 id 但 change=${matched.change}（應為 ${expect.change}）`, maxTitleLen, fullQuoteOk };
    }
    return { status: "ok", detail: `${matched.text} (${[...matched.text].length}字, ${matched.change})`, maxTitleLen, fullQuoteOk };
  }
  const forbidden = new Set(expect.forbidden_fact_ids ?? []);
  const wrongMerge = hopes.find((h) => h.matchFactId && forbidden.has(h.matchFactId));
  if (wrongMerge) {
    return { status: "wrong_merge", detail: `不該合卻合到 ${wrongMerge.matchFactId}`, maxTitleLen, fullQuoteOk };
  }
  return { status: "ok", detail: `各自一張（產出 ${hopes.length} 件）`, maxTitleLen, fullQuoteOk };
}

try {
  const argv = process.argv.slice(2);
  const provider = resolveEvalProvider(argv);
  const maxRequests = resolveMaxRequests(argv);
  const apiKey = evalApiKey(provider);
  const outPath = parseOutArg(argv);
  const spec = llmSpecOf(provider);
  const fixture = JSON.parse(await readFile(FIXTURE_PATH, "utf8"));
  const brands = fixture.brands.map((b) => ({ brandId: b.brand_id, displayName: b.display_name }));
  const system = draftSystemPrompt("meeting");
  const budget = makeStopOnLimitFetch({ provider, maxRequests });

  const results = [];
  let stoppedReason = null;
  for (const item of fixture.cases) {
    if (budget.atLimit()) {
      stoppedReason = budget.effectiveStopReason();
      break;
    }
    const deal = {
      dealId: item.deal.deal_id,
      brandId: item.deal.brand_id,
      shortName: item.deal.short_name,
      facts: item.deal.facts.map((f) => ({ factId: f.fact_id, text: f.text, state: f.state })),
    };
    const lines = compileDraftLines(
      item.transcript.map((l) => ({
        speakerLabel: l.speaker_label,
        startMs: l.start_ms,
        endMs: l.end_ms,
        text: l.text,
      })),
    );
    const user = buildDraftUserMessage(lines, { startedAt: new Date("2026-12-28T02:00:00.000Z"), timezone: "Asia/Taipei" }, [deal], brands, "meeting");
    const res = await callOnce(spec, provider, apiKey, system, user, budget.fetch);
    if (!res.ok) {
      results.push({ id: item.id, category: item.category, status: "error", detail: res.failure, maxTitleLen: 0, fullQuoteOk: false });
      if (isEvalStopReason(res.failure)) {
        stoppedReason = res.failure;
        break;
      }
      continue;
    }
    const planResult = materializeDraftPlanWithDiagnostics(res.json, lines, "Asia/Taipei");
    const hopes = planResult.plan?.customerHopes ?? [];
    const graded = gradeCase(item, hopes);
    results.push({ id: item.id, category: item.category, ...graded, hopeCount: hopes.length, titles: hopes.map((h) => h.text) });
    process.stdout.write(`[${item.id}] ${graded.status}: ${graded.detail}\n`);
  }

  const finalResults = markUnrunCases(fixture.cases, results);
  const wrongMerges = finalResults.filter((r) => r.status === "wrong_merge");
  const missedMerges = finalResults.filter((r) => r.status === "missed_merge");
  const wrongKinds = finalResults.filter((r) => r.status === "wrong_change_kind");
  const untested = finalResults.filter((r) => r.status === "未測");
  const summary = {
    provider,
    model: spec.model,
    total: fixture.cases.length,
    ok: finalResults.filter((r) => r.status === "ok").length,
    wrongMerges: wrongMerges.length,
    missedMerges: missedMerges.length,
    wrongChangeKinds: wrongKinds.length,
    errors: finalResults.filter((r) => r.status === "error").length,
    untested: untested.length,
    maxTitleLen: finalResults.reduce((m, r) => Math.max(m, r.maxTitleLen ?? 0), 0),
    stoppedReason,
    budget: budget.status(),
  };

  if (outPath) {
    await mkdir(dirname(resolve(outPath)), { recursive: true });
    const linesOut = [
      `# 票 #539 真模型評測結果`,
      ``,
      `- 供應商：${provider} / ${spec.model}`,
      `- 總題數：${summary.total}（ok ${summary.ok}、合錯件 ${summary.wrongMerges}、沒合到 ${summary.missedMerges}、change 種類不同 ${summary.wrongChangeKinds}、錯誤 ${summary.errors}、未測 ${summary.untested}）`,
      `- 最長短標題字數：${summary.maxTitleLen}`,
      `- 請求數：${summary.budget.requestsSent} / ${summary.budget.maxRequests}`,
      ...(stoppedReason ? [`- 中止原因：${stoppedReason}`] : []),
      ``,
      `| 題號 | 類別 | 結果 | 說明 |`,
      `|---|---|---|---|`,
      ...finalResults.map((r) => `| ${r.id} | ${r.category ?? ""} | ${r.status} | ${r.detail ?? r.failed ?? ""} |`),
    ];
    await writeFile(resolve(outPath), linesOut.join("\n") + "\n", "utf8");
  }

  process.stdout.write("\n" + JSON.stringify(summary, null, 2) + "\n");
  if (wrongMerges.length > 0 || stoppedReason !== null) process.exitCode = 1;
} finally {
  await server.close();
}
