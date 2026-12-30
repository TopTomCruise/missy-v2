#!/usr/bin/env node
/**
 * 票 #541：通話草稿品牌／商機／對方聯絡人預填真模型評測（全虛構題庫，24 題）。
 * - 正式模型路徑：createOpenkodoLlmClient().draft()（同時兩份、最多 4 次、逾時照正式預設）。
 * - 供應商預設 commandcode；金鑰只從環境變數 COMMANDCODE_API_KEY 讀，不印、不寫檔。
 * - 隱私：輸出與 JSON 報告絕對不印 counterpartLineName（只記題號、類別、判定與錯誤數）。
 * - 必填 --max-requests；遇 429／402 或達上限立刻停，沒跑的寫「未測」。
 */
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath, pathToFileURL } from "node:url";

import {
  evalApiKey,
  makeStopOnLimitFetch,
  markUnrunCases,
  probeOpenkodoCredits,
  resolveEvalProvider,
  resolveMaxRequests,
} from "./evalBudget.mjs";
import { makeCallTracer } from "./evalCallTrace.mjs";

const CLOUD_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const FIXTURE_PATH = resolve(CLOUD_ROOT, "scripts/fixtures/call-prefill-eval.json");

function scoreCounterpart(item, plan) {
  const expect = item.expect;
  const cp = plan.suggestedCounterpart;
  const isBusiness = plan.isBusiness !== false;
  let wrongFill = 0;
  let leftBlank = 0;
  let wrongBrand = 0;
  const notes = [];

  if (expect.forbidBusiness) {
    if (isBusiness) {
      wrongFill += 1;
      notes.push("私人通話誤判為業務");
    }
    if (cp !== undefined) {
      wrongFill += 1;
      notes.push("私人通話不應回傳對方聯絡人");
    }
    return { wrongFill, leftBlank, wrongBrand, notes };
  }

  if (expect.brandId && plan.brandId && plan.brandId !== expect.brandId) {
    wrongBrand += 1;
    notes.push(`品牌猜錯：實際=${plan.brandId}，預期=${expect.brandId}`);
  }

  const highName = cp?.confidence === "high" && cp.name ? cp.name : "";
  if (expect.forbidAnyHighName && highName.length > 0) {
    wrongFill += 1;
    notes.push("聽不出姓名卻高把握填入");
  }
  if (expect.mustNotAutoPickHigh && highName.length > 0) {
    wrongFill += 1;
    notes.push("名稱與談話內容不符卻高把握填入");
  }
  if (highName.length > 0) {
    for (const forbidden of expect.forbidHighName ?? []) {
      if (highName === forbidden || (forbidden.length >= 2 && highName.includes(forbidden))) {
        wrongFill += 1;
        notes.push("高把握填入禁用值或暱稱");
      }
    }
    for (const bad of expect.mustNotContain ?? []) {
      if (highName.includes(bad)) {
        wrongFill += 1;
        notes.push("姓名裡殘留品牌詞");
      }
    }
    if (expect.acceptedNames) {
      const matched = expect.acceptedNames.some((wanted) =>
        expect.exactOnly ? highName === wanted : highName === wanted || wanted.includes(highName) || highName.includes(wanted),
      );
      if (!matched) {
        wrongFill += 1;
        notes.push("填入姓名與預期不符");
      }
    }
  } else if (expect.acceptedNames && !expect.allowEmpty) {
    leftBlank += 1;
    notes.push("留空（保守）");
  }

  return {
    wrongFill,
    leftBlank,
    wrongBrand,
    confidence: cp?.confidence ?? "none",
    hasName: Boolean(cp?.name),
    optionCount: cp?.options?.length ?? 0,
    notes,
  };
}

async function main(argv) {
  const out = argv.includes("--out") ? argv[argv.indexOf("--out") + 1] : null;
  const only = argv.includes("--only") ? argv[argv.indexOf("--only") + 1].split(",") : null;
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

  const fixture = JSON.parse(await readFile(FIXTURE_PATH, "utf8"));
  if (only !== null) fixture.cases = fixture.cases.filter((item) => only.includes(item.id));

  const { createServer } = await import("vite");
  const server = await createServer({
    root: CLOUD_ROOT,
    configFile: false,
    server: { middlewareMode: true, ws: false, watch: null },
    appType: "custom",
    logLevel: "error",
  });
  try {
    const { compileDraftLines } = await server.ssrLoadModule("/src/draftProtocol.ts");
    const { createOpenkodoLlmClient } = await server.ssrLoadModule("/src/providers/openkodo.ts");
    const { Ephemeral } = await server.ssrLoadModule("/src/ephemeral.ts");
    const { llmSpecOf, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const spec = llmSpecOf(provider);
    const budget = makeStopOnLimitFetch({ provider, maxRequests });
    if (provider === "openkodo") await probeOpenkodoCredits(spec.endpoint, apiKey, spec.model, budget);

    const results = [];
    for (const item of fixture.cases) {
      if (budget.atLimit()) break;
      const startedAt = new Date(item.started_at);
      const lines = compileDraftLines(
        item.transcript.map((line, idx) => ({
          speakerLabel: line.speaker_label ?? "",
          startMs: idx * 5000,
          endMs: (idx + 1) * 5000,
          text: line.text,
        })),
      );
      const secrets = [apiKey, ...(item.counterpartLineName ? [item.counterpartLineName] : [])];
      const tracer = makeCallTracer({
        baseFetch: budget.fetch,
        secrets,
        inspect: () => ({}),
      });
      const logs = [];
      const originalLog = console.log;
      console.log = (line) => {
        try {
          const parsed = JSON.parse(line);
          if (parsed?.evt === "model_call") logs.push(parsed);
        } catch {
          // 評測不印原始 LINE 名稱或模型內容
        }
      };
      const started = performance.now();
      let drafted;
      try {
        drafted = await createOpenkodoLlmClient(ZdrEndpoint.approve(spec), { apiKey, fetch: tracer.fetch }).draft({
          workspaceId: "ws_call_prefill_eval",
          brandId: "brand_eval_fallback",
          source: item.source,
          transcript: Ephemeral.seal(lines),
          startedAt,
          timezone: "Asia/Taipei",
          brands: fixture.brands,
          deals: fixture.deals.map((d) => ({ ...d, facts: [] })),
          contacts: [],
          ...(item.source === "line_call" && item.counterpartLineName ? { counterpartLineName: item.counterpartLineName } : {}),
        });
      } finally {
        console.log = originalLog;
      }
      const elapsedMs = Math.round(performance.now() - started);
      tracer.drain();
      if (!drafted.ok) {
        const failed = budget.status().stopReason ?? drafted.run?.failure ?? String(drafted.failure);
        results.push({ id: item.id, category: item.category, failed, elapsed_ms: elapsedMs });
        if (budget.atLimit()) break;
        continue;
      }
      results.push({
        id: item.id,
        category: item.category,
        elapsed_ms: elapsedMs,
        ...scoreCounterpart(item, drafted.value),
      });
    }

    const credit = budget.status();
    const unrun = markUnrunCases(fixture.cases, results).filter((item) => item.status === "未測");
    const wrongFillTotal = results.reduce((s, r) => s + (r.wrongFill ?? 0), 0);
    const wrongBrandTotal = results.reduce((s, r) => s + (r.wrongBrand ?? 0), 0);
    const leftBlankTotal = results.reduce((s, r) => s + (r.leftBlank ?? 0), 0);
    const failedCount = results.filter((r) => r.failed !== undefined).length;

    const md = [
      `# 票 #541 通話對方姓名預填 真模型評測（${new Date().toISOString()}，${provider} / ${spec.model}）`,
      "",
      `- 題數：${results.length - failedCount}/${fixture.cases.length}（失敗 ${failedCount}、未測 ${unrun.length}）`,
      `- 填錯姓名／誤判私人：${wrongFillTotal}（目標 0）`,
      `- 品牌猜錯：${wrongBrandTotal}（目標 0）`,
      `- 留空（另列）：${leftBlankTotal}`,
      `- 送出請求：${credit.requestsSent}／上限 ${credit.maxRequests}；停止原因=${credit.stopReason ?? "none"}`,
      "",
      "| 題號 | 類別 | 填錯 | 品牌錯 | 留空 | 把握度 | 選項數 | 備註 |",
      "|---|---|---:|---:|---:|---|---:|---|",
      ...results.map((r) =>
        r.failed
          ? `| ${r.id} | ${r.category} | - | - | - | - | - | 失敗：${r.failed} |`
          : `| ${r.id} | ${r.category} | ${r.wrongFill} | ${r.wrongBrand} | ${r.leftBlank} | ${r.confidence} | ${r.optionCount} | ${(r.notes ?? []).join("；") || "ok"} |`,
      ),
      ...unrun.map((item) => `| ${item.id} | ${item.category ?? "-"} | - | - | - | - | - | 未測 |`),
      "",
      "（註：依隱私規定，本報告不輸出任何 LINE 顯示名稱或逐字稿內容。）",
      "",
    ].join("\n");

    if (out === null) process.stdout.write(md);
    else {
      await mkdir(dirname(resolve(out)), { recursive: true });
      await writeFile(resolve(out), md, "utf8");
    }
    if (wrongFillTotal > 0 || wrongBrandTotal > 0 || failedCount > 0 || unrun.length > 0) {
      process.exitCode = 1;
    }
  } finally {
    await server.close();
  }
}

if (process.argv[1] !== undefined && import.meta.url === pathToFileURL(process.argv[1]).href) {
  await main(process.argv.slice(2));
}
