#!/usr/bin/env node
/**
 * 行程判斷真模型評測（票 #258；預設不在 CI 跑，需要明確指令與環境變數 GEMINI_API_KEY）。
 * 用虛構行程標題跑正式 Gemini Decision 2 client，只送標題與起訖時間，不帶例子、不儲存。
 * 金鑰只從環境變數讀取，絕不印出或寫入檔案。
 *
 * 用法：GEMINI_API_KEY=... node cloud/scripts/eventJudgementEval.mjs [--out report.md] [--json results.json] [--category <name>] [--case <id>] [--limit n]
 */
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";

const CLOUD_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const FIXTURE = resolve(CLOUD_ROOT, "test/fixtures/calendar-event-judgement-eval.json");
const LABEL = { business: "業務", not_business: "不是", uncertain: "不確定" };

function parseArgs(argv) {
  const options = { out: null, json: null, categories: [], cases: [], limit: null, help: false };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === "--help" || arg === "-h") options.help = true;
    else if (arg === "--out") options.out = argv[++i] ?? null;
    else if (arg === "--json") options.json = argv[++i] ?? null;
    else if (arg === "--category") options.categories.push(argv[++i] ?? "");
    else if (arg === "--case") options.cases.push(argv[++i] ?? "");
    else if (arg === "--limit") {
      options.limit = Number.parseInt(argv[++i] ?? "", 10);
      if (!Number.isFinite(options.limit) || options.limit < 1) throw new Error("--limit 必須是正整數");
    } else throw new Error(`未知選項：${arg}`);
  }
  return options;
}

async function main() {
  const options = parseArgs(process.argv.slice(2));
  if (options.help) {
    process.stderr.write("用法：GEMINI_API_KEY=... node cloud/scripts/eventJudgementEval.mjs [--out report.md] [--json results.json] [--category <name>] [--case <id>] [--limit n]\n");
    return;
  }
  const apiKey = process.env.GEMINI_API_KEY;
  if (typeof apiKey !== "string" || apiKey.trim().length === 0) {
    process.stderr.write("缺少環境變數 GEMINI_API_KEY（只從環境變數讀取，不讀金鑰檔）。\n");
    process.exit(2);
  }
  const raw = JSON.parse(await readFile(FIXTURE, "utf8"));
  let cases = Array.isArray(raw.cases) ? [...raw.cases] : [];
  if (options.categories.length > 0) cases = cases.filter((item) => options.categories.includes(item.category));
  if (options.cases.length > 0) cases = cases.filter((item) => options.cases.includes(item.id));
  if (options.limit !== null) cases = cases.slice(0, options.limit);
  if (cases.length === 0) throw new Error("篩選後沒有可執行的評測案例");

  const server = await createServer({ root: CLOUD_ROOT, configFile: false, server: { middlewareMode: true }, appType: "custom", logLevel: "error" });
  try {
    const { createGeminiCallJudgementClient } = await server.ssrLoadModule("/src/providers/callJudgement.ts");
    const { whitelistedSpecs, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const { WorkspaceId, TraceId } = await server.ssrLoadModule("/src/ids.ts");
    const spec = whitelistedSpecs().find((candidate) => candidate.kind === "call_judgement");
    if (!spec) throw new Error("ZDR 白名單缺少判斷 endpoint");
    const endpoint = ZdrEndpoint.approve(spec);
    const client = createGeminiCallJudgementClient(endpoint, { apiKey: apiKey.trim() });
    const workspaceId = WorkspaceId.parse("ws_event_judgement_eval");
    if (!workspaceId) throw new Error("評測用 workspace id 不合法");
    const events = cases.map((item) => ({ occurrenceKey: `eval|${item.id}|0`, title: item.title, startMs: item.startMs, endMs: item.endMs }));
    const startedAt = Date.now();
    const result = await client.judgeEvents({ workspaceId, traceId: TraceId.trust("trace_event_judgement_eval"), events, examples: [] });
    if (!result.ok) throw new Error(`模型呼叫失敗：${result.failure}`);
    const byKey = new Map(result.value.map((item) => [item.occurrenceKey, item.verdict]));
    const records = cases.map((item) => {
      const actual = byKey.get(`eval|${item.id}|0`) ?? "uncertain";
      return { id: item.id, category: item.category, title: item.title, expected: item.expected, actual, correct: actual === item.expected };
    });
    const correct = records.filter((record) => record.correct).length;
    const counts = Object.fromEntries(["business", "not_business", "uncertain"].map((verdict) => [verdict, records.filter((record) => record.actual === verdict).length]));
    const markdown = [
      "# 行程判斷真模型評測",
      "",
      `- 模型：${endpoint.model}（${endpoint.trust}，付費層金鑰）`,
      `- 執行時間：${new Date().toISOString()}（${Date.now() - startedAt} ms）`,
      `- 案例數：${records.length}；命中：${correct}（${((correct / records.length) * 100).toFixed(1)}%）`,
      `- 預測分佈：業務 ${counts.business}／不是 ${counts.not_business}／不確定 ${counts.uncertain}`,
      `- 用量：${result.usage?.totalTokens ?? "未回報"} tokens`,
      "",
      "| id | 類別 | 標題 | 期望 | 實際 | 結果 |",
      "|---|---|---|---|---|---|",
      ...records.map((record) => `| ${record.id} | ${record.category} | ${record.title} | ${LABEL[record.expected]} | ${LABEL[record.actual]} | ${record.correct ? "命中" : "未命中"} |`),
      "",
    ].join("\n");
    if (options.out !== null) {
      const outPath = resolve(process.cwd(), options.out);
      await mkdir(dirname(outPath), { recursive: true });
      await writeFile(outPath, markdown, "utf8");
    }
    if (options.json !== null) {
      const jsonPath = resolve(process.cwd(), options.json);
      await mkdir(dirname(jsonPath), { recursive: true });
      await writeFile(jsonPath, `${JSON.stringify({ model: endpoint.model, records, usage: result.usage ?? null }, null, 2)}\n`, "utf8");
    }
    process.stdout.write(markdown);
  } finally {
    await server.close();
  }
}

main().catch((error) => {
  process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
  process.exitCode = 1;
});
