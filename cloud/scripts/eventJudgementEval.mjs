#!/usr/bin/env node
/**
 * 行程判斷真模型評測（票 #258；預設不在 CI 跑，需要明確指令與環境變數 GEMINI_API_KEY）。
 * 只送虛構行程標題與起訖時間、不帶例子、不儲存；金鑰只從環境變數讀取，不印出或寫入檔案。
 * 用法：GEMINI_API_KEY=... node cloud/scripts/eventJudgementEval.mjs [--out report.md] [--json results.json] [--category <name>] [--case <id>] [--limit n]
 */
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";

import { makeStopOnLimitFetch, markUnrunCases, resolveMaxRequests } from "./evalBudget.mjs";

const CLOUD_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const FIXTURE = resolve(CLOUD_ROOT, "test/fixtures/calendar-event-judgement-eval.json");
const LABEL = { business: "業務", not_business: "不是", uncertain: "不確定" };

function parseArgs(argv) {
  const o = { out: null, json: null, categories: [], cases: [], limit: null, help: false };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === "--help" || a === "-h") o.help = true;
    else if (a === "--out") o.out = argv[++i] ?? null;
    else if (a === "--json") o.json = argv[++i] ?? null;
    else if (a === "--category") o.categories.push(argv[++i] ?? "");
    else if (a === "--case") o.cases.push(argv[++i] ?? "");
    else if (a === "--limit") {
      o.limit = Number.parseInt(argv[++i] ?? "", 10);
      if (!Number.isFinite(o.limit) || o.limit < 1) throw new Error("--limit 必須是正整數");
    } else if (a === "--max-requests") i += 1;
    else if (a.startsWith("--max-requests=")) continue;
    else throw new Error(`未知選項：${a}`);
  }
  return o;
}

async function main() {
  const argv = process.argv.slice(2);
  const o = parseArgs(argv);
  if (o.help) return process.stderr.write("用法：GEMINI_API_KEY=... node cloud/scripts/eventJudgementEval.mjs --max-requests <n> [--out report.md] [--json results.json] [--category <name>] [--case <id>] [--limit n]\n");
  const apiKey = process.env.GEMINI_API_KEY;
  if (typeof apiKey !== "string" || apiKey.trim().length === 0) {
    process.stderr.write("缺少環境變數 GEMINI_API_KEY（只從環境變數讀取，不讀金鑰檔）。\n");
    process.exit(2);
  }
  let maxRequests;
  try {
    maxRequests = resolveMaxRequests(argv, process.env);
  } catch (error) {
    process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
    process.exit(2);
  }
  const raw = JSON.parse(await readFile(FIXTURE, "utf8"));
  let cases = Array.isArray(raw.cases) ? [...raw.cases] : [];
  if (o.categories.length > 0) cases = cases.filter((c) => o.categories.includes(c.category));
  if (o.cases.length > 0) cases = cases.filter((c) => o.cases.includes(c.id));
  if (o.limit !== null) cases = cases.slice(0, o.limit);
  if (cases.length === 0) throw new Error("篩選後沒有可執行的評測案例");
  const server = await createServer({ root: CLOUD_ROOT, configFile: false, server: { middlewareMode: true }, appType: "custom", logLevel: "error" });
  try {
    const { createGeminiCallJudgementClient } = await server.ssrLoadModule("/src/providers/callJudgement.ts");
    const { whitelistedSpecs, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const { WorkspaceId, TraceId } = await server.ssrLoadModule("/src/ids.ts");
    const spec = whitelistedSpecs().find((candidate) => candidate.kind === "call_judgement");
    if (!spec) throw new Error("ZDR 白名單缺少判斷 endpoint");
    const endpoint = ZdrEndpoint.approve(spec);
    const guard = makeStopOnLimitFetch({ provider: "gemini", maxRequests });
    const client = createGeminiCallJudgementClient(endpoint, {
      apiKey: apiKey.trim(),
      fetch: guard.fetch,
      attempts: 1,
      retryDelayMs: 0,
    });
    const workspaceId = WorkspaceId.parse("ws_event_judgement_eval");
    if (!workspaceId) throw new Error("評測用 workspace id 不合法");
    const events = cases.map((c) => ({ occurrenceKey: `eval|${c.id}|0`, title: c.title, startMs: c.startMs, endMs: c.endMs }));
    const startedAt = Date.now();
    const result = await client.judgeEvents({ workspaceId, traceId: TraceId.trust("trace_event_judgement_eval"), events, examples: [] });
    const stopReason = guard.status().stopReason;
    const budget = guard.status();
    if (!result.ok || stopReason !== null) {
      const reason = stopReason ?? result.failure;
      const untested = markUnrunCases(cases, []);
      const markdown = [
        "# 行程判斷真模型評測", "",
        `- 模型：${endpoint.model}（${endpoint.trust}，付費層金鑰）`,
        `- 執行時間：${new Date().toISOString()}（${Date.now() - startedAt} ms）`,
        `- 已送請求：${budget.requestsSent}/${budget.maxRequests}；未測：${untested.length}（停止原因：${reason}）`, "",
        ...untested.map((item) => `- ${item.id}：未測`), "",
      ].join("\n");
      if (o.out !== null) { const p = resolve(process.cwd(), o.out); await mkdir(dirname(p), { recursive: true }); await writeFile(p, markdown, "utf8"); }
      if (o.json !== null) { const p = resolve(process.cwd(), o.json); await mkdir(dirname(p), { recursive: true }); await writeFile(p, `${JSON.stringify({ model: endpoint.model, stopReason: reason, credits: budget, records: untested, usage: result.usage ?? null }, null, 2)}\n`, "utf8"); }
      process.stdout.write(markdown);
      process.exitCode = 1;
      return;
    }
    const byKey = new Map(result.value.map((item) => [item.occurrenceKey, item.verdict]));
    const records = cases.map((c) => {
      const actual = byKey.get(`eval|${c.id}|0`) ?? "uncertain";
      return { id: c.id, category: c.category, title: c.title, expected: c.expected, actual, correct: actual === c.expected };
    });
    const correct = records.filter((r) => r.correct).length;
    const counts = Object.fromEntries(["business", "not_business", "uncertain"].map((v) => [v, records.filter((r) => r.actual === v).length]));
    const markdown = [
      "# 行程判斷真模型評測", "",
      `- 模型：${endpoint.model}（${endpoint.trust}，付費層金鑰）`,
      `- 執行時間：${new Date().toISOString()}（${Date.now() - startedAt} ms）`,
      `- 案例數：${records.length}；命中：${correct}（${((correct / records.length) * 100).toFixed(1)}%）`,
      `- 已送請求：${budget.requestsSent}/${budget.maxRequests}`,
      `- 預測分佈：業務 ${counts.business}／不是 ${counts.not_business}／不確定 ${counts.uncertain}`,
      `- 用量：${result.usage?.totalTokens ?? "未回報"} tokens`, "",
      "| id | 類別 | 標題 | 期望 | 實際 | 結果 |", "|---|---|---|---|---|---|",
      ...records.map((r) => `| ${r.id} | ${r.category} | ${r.title} | ${LABEL[r.expected]} | ${LABEL[r.actual]} | ${r.correct ? "命中" : "未命中"} |`), "",
    ].join("\n");
    if (o.out !== null) { const p = resolve(process.cwd(), o.out); await mkdir(dirname(p), { recursive: true }); await writeFile(p, markdown, "utf8"); }
    if (o.json !== null) { const p = resolve(process.cwd(), o.json); await mkdir(dirname(p), { recursive: true }); await writeFile(p, `${JSON.stringify({ model: endpoint.model, credits: budget, records, usage: result.usage ?? null }, null, 2)}\n`, "utf8"); }
    process.stdout.write(markdown);
  } finally {
    await server.close();
  }
}
main().catch((error) => { process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`); process.exitCode = 1; });
