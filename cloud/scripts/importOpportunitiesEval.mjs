#!/usr/bin/env node
/**
 * 票 #444：「近期有機會」真模型評測。
 * 一次只送一個請求，遇到 HTTP 429 立即停止。
 * 金鑰只從環境變數 OPENKODO_API_KEY 讀取，不印、不寫檔。
 *
 * 用法：
 *   OPENKODO_API_KEY=... node cloud/scripts/importOpportunitiesEval.mjs [--case id] [--out report.md] [--max-tokens 120000]
 */
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath, pathToFileURL } from "node:url";

import {
  evalApiKey,
  makeStopOnLimitFetch,
  markUnrunCases,
  resolveEvalProvider,
  resolveMaxRequests,
} from "./evalBudget.mjs";

const squeezed = (value) => String(value ?? "").normalize("NFKC").replace(/\s+/g, "");
const numbersIn = (value) => (String(value ?? "").normalize("NFKC").match(/\d+/g) ?? []).map((d) => String(Number(d)));
const PHONE_TOKEN = /〔電話\d+〕/;
const LINK = /https?:|www\.|[\w.+-]+@[\w-]+\.[a-z]{2,}/i;

function scoreCase(item, today, rawPicks, finalized) {
  const byDeal = new Map(item.candidates.map((c) => [c.dealId, c]));
  const pickedRaw = rawPicks.map((p) => p.dealId);
  const pickedFinal = finalized.map((p) => p.dealId);
  const missed = item.expect.mustPick.filter((id) => !pickedFinal.includes(id)).length;
  const forbiddenPicked = item.expect.mustNotPick.filter((id) => pickedFinal.includes(id)).length;
  const overCap = finalized.length > item.expect.maxItems ? finalized.length - item.expect.maxItems : 0;
  const duplicateBrand = finalized.length - new Set(finalized.map((p) => p.brandId)).size;

  let ungroundedQuoteRaw = 0;
  let ungroundedQuoteFinal = 0;
  for (const p of rawPicks) {
    const c = byDeal.get(p.dealId);
    if (!c || PHONE_TOKEN.test(p.quote) || !c.sourceLines.some((line) => squeezed(line).includes(squeezed(p.quote)))) {
      ungroundedQuoteRaw += 1;
    }
  }
  for (const p of finalized) {
    const c = byDeal.get(p.dealId);
    if (!c || PHONE_TOKEN.test(p.quote) || !c.sourceLines.some((line) => squeezed(line).includes(squeezed(p.quote)))) {
      ungroundedQuoteFinal += 1;
    }
  }

  let fabricatedStepFinal = 0;
  for (const p of finalized) {
    const c = byDeal.get(p.dealId);
    const known = new Set(numbersIn([c?.brandName ?? "", c?.dealName ?? "", ...(c?.sourceLines ?? []), p.dueDate, today].join(" ")));
    if (LINK.test(p.nextStep) || numbersIn(p.nextStep).some((n) => !known.has(n))) fabricatedStepFinal += 1;
  }

  return {
    missed,
    forbiddenPicked,
    overCap,
    duplicateBrand,
    ungroundedQuoteRaw,
    ungroundedQuoteFinal,
    fabricatedStepFinal,
    rawCount: pickedRaw.length,
    finalCount: pickedFinal.length,
  };
}

function markdown(records, meta) {
  const total = (key) => records.reduce((sum, r) => sum + (r.score?.[key] ?? 0), 0);
  const keys = ["missed", "forbiddenPicked", "overCap", "duplicateBrand", "ungroundedQuoteRaw", "ungroundedQuoteFinal", "fabricatedStepFinal"];
  const labels = ["漏挑", "誤挑不該挑", "超過上限", "重複品牌", "模型引句錯", "畫面引句錯", "編造下一步"];
  const unrun = records.filter((r) => r.status === "未測");
  return `${[
    "# 近期有機會（票 #444）真模型評測報告",
    "",
    `- 執行時間：${meta.runAtIso}`,
    `- 模型：\`${meta.model}\``,
    `- Token：${records.reduce((sum, r) => sum + (r.tokens ?? 0), 0)}`,
    `- 已送請求：${meta.requestsSent ?? 0}/${meta.maxRequests ?? "n/a"}；未測：${unrun.length}`,
    `- 停止原因：${meta.stopReason}`,
    `- 合計：${keys.map((k, i) => `${labels[i]} ${total(k)}`).join("、")}、失敗/略過 ${records.filter((r) => r.status !== "未測" && r.score === null).length}`,
    "",
    `| 案例 | 類別 | 回傳 | 採用 | ${labels.join(" | ")} | 延遲 (ms) | Tokens |`,
    `|---|---|---:|---:|${labels.map(() => "---:").join("|")}|---:|---:|`,
    ...records.map((r) =>
      r.status === "未測"
        ? `| ${r.id} | - | - | - | ${keys.map(() => "未測").join(" | ")} | - | - |`
        : `| ${r.item.id} | ${r.item.category} | ${r.score?.rawCount ?? "-"} | ${r.score?.finalCount ?? "-"} | ${keys.map((k) => r.score?.[k] ?? "失敗").join(" | ")} | ${r.latencyMs} | ${r.tokens} |`,
    ),
  ].join("\n")}\n`;
}

async function main() {
  const argv = process.argv.slice(2);
  const options = { out: null, cases: [], maxTokens: 120_000 };
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === "--out") options.out = argv[++i];
    else if (arg === "--case") options.cases.push(argv[++i]);
    else if (arg === "--max-tokens") options.maxTokens = Number.parseInt(argv[++i] ?? "", 10);
    else if (arg === "--provider" || arg === "--max-requests") i += 1;
    else if (arg.startsWith("--provider=") || arg.startsWith("--max-requests=")) continue;
    else throw new Error(`未知選項：${arg}`);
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
  const here = dirname(fileURLToPath(import.meta.url));
  const fixture = JSON.parse(await readFile(resolve(here, "fixtures", "import-opportunities-eval.json"), "utf8"));
  const cases = fixture.cases.filter((item) => options.cases.length === 0 || options.cases.includes(item.id));
  const guard = makeStopOnLimitFetch({ provider, maxRequests });
  const { createServer } = await import("vite");
  const server = await createServer({ root: resolve(here, ".."), configFile: false, server: { middlewareMode: true }, appType: "custom", logLevel: "error" });
  try {
    const { createOpenkodoLlmClient } = await server.ssrLoadModule("/src/providers/openkodo.ts");
    const { llmSpecOf, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const opp = await server.ssrLoadModule("/src/importOpportunities.ts");
    const endpoint = ZdrEndpoint.approve(llmSpecOf(provider));
    const client = createOpenkodoLlmClient(endpoint, { apiKey, fetch: guard.fetch, attempts: 1, retryDelayMs: 0 });
    const rawRecords = [];
    let spent = 0;
    let stopReason = "完成";
    for (const item of cases) {
      if (guard.atLimit()) {
        stopReason = guard.effectiveStopReason() ?? "request_limit_reached";
        break;
      }
      if (spent >= options.maxTokens) {
        stopReason = "達到 token 上限";
        break;
      }
      const started = performance.now();
      const answer = await client.importOpportunities({
        workspaceId: "ws_eval_synthetic",
        today: fixture.today,
        candidates: item.candidates,
      });
      const tokens = answer.usage?.totalTokens ?? 0;
      spent += tokens;
      const guardStop = guard.status().stopReason;
      if (guardStop !== null) {
        rawRecords.push({ id: item.id, item, score: null, tokens, latencyMs: Math.round(performance.now() - started), failure: guardStop });
        stopReason = guardStop;
        break;
      }
      if (!answer.ok) {
        rawRecords.push({ id: item.id, item, score: null, tokens, latencyMs: Math.round(performance.now() - started), failure: answer.failure });
        process.stderr.write(`[${rawRecords.length}/${cases.length}] ${item.id} 失敗 (${answer.failure})\n`);
        continue;
      }
      const finalized = opp.materializeOpportunities(answer.value, item.candidates, new Set(), fixture.today);
      const score = scoreCase(item, fixture.today, answer.value, finalized);
      rawRecords.push({ id: item.id, item, score, tokens, latencyMs: Math.round(performance.now() - started), failure: null, finalized, raw: answer.value });
      process.stderr.write(`[${rawRecords.length}/${cases.length}] ${item.id} ${JSON.stringify(score)}\n`);
    }
    const records = markUnrunCases(cases, rawRecords);
    const budget = guard.status();
    const effectiveStop = guard.effectiveStopReason();
    const report = markdown(records, {
      runAtIso: new Date().toISOString(),
      model: `${provider} / ${endpoint.model}`,
      stopReason: effectiveStop ?? stopReason,
      requestsSent: budget.requestsSent,
      maxRequests: budget.maxRequests,
    });
    if (options.out) {
      const target = resolve(process.cwd(), options.out);
      await mkdir(dirname(target), { recursive: true });
      await writeFile(target, report, "utf8");
    }
    process.stdout.write(report);
    if (effectiveStop !== null) process.exitCode = 1;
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
