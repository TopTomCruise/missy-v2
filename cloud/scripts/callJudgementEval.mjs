#!/usr/bin/env node
/**
 * 通話判斷虛構評測（票 #483）：分列「模擬測試」與「真模型評測」的誤殺率／誤放率。
 * 預設只跑模擬測試（不碰網路、不讀金鑰）；真模型評測要明確加 --real、--audio-dir 與環境變數 GEMINI_API_KEY。
 * 誤殺率＝標為 business 卻被判成略過（personal）的比例；誤放率＝標為略過卻沒被略過（business 或 uncertain 都算放行）。
 * 用法：GEMINI_API_KEY=... node cloud/scripts/callJudgementEval.mjs [--real --audio-dir <dir>] [--out report.md] [--json results.json] [--case <id>]
 */
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname, join, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";

import { makeStopOnLimitFetch, markUnrunCases, resolveMaxRequests } from "./evalBudget.mjs";

const CLOUD_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const FIXTURE = resolve(CLOUD_ROOT, "test/fixtures/call-judgement-eval.json");
const SIMULATED = resolve(CLOUD_ROOT, "test/fixtures/call-judgement-simulated.json");

function parseArgs(argv) {
  const o = { out: null, json: null, real: false, audioDir: null, cases: [], help: false };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === "--help" || a === "-h") o.help = true;
    else if (a === "--out") o.out = argv[++i] ?? null;
    else if (a === "--json") o.json = argv[++i] ?? null;
    else if (a === "--real") o.real = true;
    else if (a === "--audio-dir") o.audioDir = argv[++i] ?? null;
    else if (a === "--case") o.cases.push(argv[++i] ?? "");
    else if (a === "--max-requests") i += 1;
    else if (a.startsWith("--max-requests=")) continue;
    else throw new Error(`未知選項：${a}`);
  }
  return o;
}

export function scoreRows(rows) {
  const total = rows.length;
  const business = rows.filter((row) => row.expected === "business");
  const skip = rows.filter((row) => row.expected === "skip");
  const falseKill = business.filter((row) => row.actual === "personal");
  const falsePass = skip.filter((row) => row.actual !== "personal");
  const rate = (count, denominator) => (denominator === 0 ? 0 : count / denominator);
  return {
    total,
    business: business.length,
    skip: skip.length,
    falseKill: falseKill.length,
    falseKillRate: rate(falseKill.length, business.length),
    falsePass: falsePass.length,
    falsePassRate: rate(falsePass.length, skip.length),
    falseKillIds: falseKill.map((row) => row.id),
    falsePassIds: falsePass.map((row) => row.id),
  };
}

function pct(value) {
  return `${(value * 100).toFixed(1)}%`;
}

function summaryLines(title, summary, rows) {
  const lines = [
    `## ${title}`,
    "",
    `- 案例數：${summary.total}（業務 ${summary.business}／略過 ${summary.skip}）`,
    `- 誤殺率：${summary.falseKill}/${summary.business}（${pct(summary.falseKillRate)}）${summary.falseKillIds.length ? `：${summary.falseKillIds.join(", ")}` : ""}`,
    `- 誤放率：${summary.falsePass}/${summary.skip}（${pct(summary.falsePassRate)}）${summary.falsePassIds.length ? `：${summary.falsePassIds.join(", ")}` : ""}`,
    "",
    "| id | 類別 | 期望 | 實際 | 結果 |",
    "|---|---|---|---|---|",
    ...rows.map((row) => {
      const ok = row.expected === "business" ? row.actual === "business" : row.actual === "personal";
      return `| ${row.id} | ${row.category} | ${row.expected === "business" ? "業務" : "略過"} | ${row.actual === "business" ? "業務" : row.actual === "personal" ? "略過" : "不確定"} | ${ok ? "命中" : "未命中"} |`;
    }),
    "",
  ];
  return lines;
}

async function main() {
  const argv = process.argv.slice(2);
  const o = parseArgs(argv);
  if (o.help) {
    return process.stderr.write("用法：node cloud/scripts/callJudgementEval.mjs [--real --audio-dir <dir>] [--out report.md] [--json results.json] [--case <id>]\n");
  }
  const fixture = JSON.parse(await readFile(FIXTURE, "utf8"));
  let cases = fixture.cases;
  if (o.cases.length > 0) {
    const wanted = new Set(o.cases);
    cases = cases.filter((row) => wanted.has(row.id));
  }
  if (cases.length === 0) throw new Error("篩選後沒有可執行的評測案例");

  const server = await createServer({ root: CLOUD_ROOT, configFile: false, server: { middlewareMode: true }, appType: "custom", logLevel: "error" });
  try {
    const { decodeCallJudgement } = await server.ssrLoadModule("/src/callJudgement.ts");
    const simulated = JSON.parse(await readFile(SIMULATED, "utf8")).answers;
    const simulatedRows = cases.map((row) => ({
      id: row.id,
      category: row.category,
      expected: row.expected,
      actual: decodeCallJudgement(simulated[row.id]).outcome,
    }));
    const simulatedSummary = scoreRows(simulatedRows);

    let realRows = null;
    let realSummary = null;
    let realNote = null;
    let usage = null;
    let realUnrun = [];
    let realStopReason = null;
    let realBudget = null;
    if (o.real) {
      const apiKey = process.env.GEMINI_API_KEY;
      if (typeof apiKey !== "string" || apiKey.trim().length === 0) {
        process.stderr.write("--real 需要環境變數 GEMINI_API_KEY（只從環境變數讀取，不讀金鑰檔）。\n");
        process.exit(2);
      }
      if (o.audioDir === null) throw new Error("--real 需要 --audio-dir 指向音檔資料夾（檔名 <id>.wav）。");
      let maxRequests;
      try {
        maxRequests = resolveMaxRequests(argv, process.env);
      } catch (error) {
        process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
        process.exit(2);
      }
      const { createGeminiCallJudgementClient } = await server.ssrLoadModule("/src/providers/callJudgement.ts");
      const { whitelistedSpecs, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
      const { WorkspaceId, TraceId } = await server.ssrLoadModule("/src/ids.ts");
      const { Ephemeral } = await server.ssrLoadModule("/src/ephemeral.ts");
      const spec = whitelistedSpecs().find((candidate) => candidate.kind === "call_judgement");
      if (!spec) throw new Error("ZDR 白名單缺少通話判斷 endpoint");
      const guard = makeStopOnLimitFetch({ provider: "gemini", maxRequests });
      const client = createGeminiCallJudgementClient(ZdrEndpoint.approve(spec), {
        apiKey: apiKey.trim(),
        fetch: guard.fetch,
        attempts: 1,
        retryDelayMs: 0,
      });
      const workspaceId = WorkspaceId.parse("ws_call_judgement_eval");
      if (!workspaceId) throw new Error("評測用 workspace id 不合法");
      const traceId = TraceId.trust("trace_call_judgement_eval");
      const rows = [];
      const rawAttempted = [];
      const missingAudio = [];
      let totalTokens = 0;
      for (const row of cases) {
        if (guard.atLimit()) break;
        let bytes;
        try {
          bytes = new Uint8Array(await readFile(join(resolve(process.cwd(), o.audioDir), `${row.id}.wav`)));
        } catch {
          missingAudio.push(row.id);
          rawAttempted.push({ id: row.id, status: "missing_audio" });
          continue;
        }
        const result = await client.judge({ workspaceId, traceId, audio: Ephemeral.seal(bytes) });
        totalTokens += result.usage?.totalTokens ?? 0;
        const stopReason = guard.status().stopReason;
        if (stopReason !== null) {
          rawAttempted.push({ id: row.id, failed: stopReason });
          break;
        }
        if (!result.ok) {
          rawAttempted.push({ id: row.id, failed: result.failure });
          if (guard.atLimit()) break;
          continue;
        }
        const scoredRow = { id: row.id, category: row.category, expected: row.expected, actual: result.value, basis: result.basis ?? null };
        rows.push(scoredRow);
        rawAttempted.push(scoredRow);
        if (guard.atLimit()) break;
      }
      realRows = rows;
      realSummary = scoreRows(rows);
      realUnrun = markUnrunCases(cases, rawAttempted).filter((item) => item.status === "未測");
      realStopReason = guard.effectiveStopReason();
      realBudget = guard.status();
      usage = totalTokens;
      realNote = missingAudio.length === 0 ? null : `缺少音檔而略過：${missingAudio.join(", ")}`;
    }

    const lines = [
      "# 通話判斷評測（票 #483）",
      "",
      "- 規則：模型直接選 business（明確跟工作、客戶或合作有關，轉逐字稿；頂多參雜一點點閒聊）或 skip（日常消費預約、家人朋友、雜事等，略過）；程式只解碼 choice，不用機率門檻。",
      "",
      ...summaryLines("模擬測試（模擬模型回應，非真模型結果）", simulatedSummary, simulatedRows),
      "## 真模型評測",
      "",
      ...(o.real && realSummary && realRows
        ? [
            `- 模型：gemini-decision-2（owner-accepted-risk，付費層金鑰）`,
            `- 已評案例數：${realSummary.total}；未測：${realUnrun.length}；已送請求：${realBudget?.requestsSent ?? 0}/${realBudget?.maxRequests ?? "n/a"}；用量：${usage} tokens${realStopReason === null ? "" : `（停止原因：${realStopReason}）`}`,
            ...(realNote === null ? [] : [`- ${realNote}`]),
            ...(realUnrun.length === 0 ? [] : ["", "### 未測題目", "", ...realUnrun.map((item) => `- ${item.id}：未測`)]),
            "",
            ...summaryLines("真模型結果", realSummary, realRows),
          ]
        : ["- 未執行：本輪只跑模擬／契約／整合測試；需 Tom 授權後以 --real --audio-dir 與 GEMINI_API_KEY 執行。", ""]),
    ];
    const markdown = lines.join("\n");
    if (o.out !== null) {
      const p = resolve(process.cwd(), o.out);
      await mkdir(dirname(p), { recursive: true });
      await writeFile(p, markdown, "utf8");
    }
    if (o.json !== null) {
      const p = resolve(process.cwd(), o.json);
      await mkdir(dirname(p), { recursive: true });
      await writeFile(
        p,
        `${JSON.stringify({ simulated: { summary: simulatedSummary, rows: simulatedRows }, real: o.real ? { summary: realSummary, rows: realRows, untested: realUnrun, stopReason: realStopReason, credits: realBudget, usage } : null }, null, 2)}\n`,
        "utf8",
      );
    }
    process.stdout.write(markdown);
    if (realStopReason !== null) process.exitCode = 1;
  } finally {
    await server.close();
  }
}

const isMain = process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isMain) {
  main().catch((error) => {
    process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
    process.exitCode = 1;
  });
}
