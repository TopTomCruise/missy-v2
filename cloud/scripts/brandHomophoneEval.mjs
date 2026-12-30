#!/usr/bin/env node
/**
 * 票 #577 驗收第 1 條：同音錯字／簡稱／名字相近兩家／新公司真模型評測（全虛構 24 題）。
 * 目標：歸錯 0；該歸卻沒歸的另列。
 * - 供應商由 `--provider`／`LLM_PROVIDER` 決定（預設 commandcode）；金鑰只從環境變數讀。
 * - 必填 `--max-requests`／`EVAL_MAX_REQUESTS`。遇 429／402 或達上限立刻停、不重試，沒跑的寫「未測」。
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
const FIXTURE_PATH = resolve(CLOUD_ROOT, "scripts/fixtures/brand-homophone-eval.json");

export function scoreHomophoneCase(item, plan, brands, deals, planAutoEntityCreation) {
  const decision = planAutoEntityCreation({
    isBusiness: plan.isBusiness !== false,
    requestedBrandId: null,
    requestedDealId: null,
    existingBrands: brands,
    existingDeals: deals,
    model: {
      brandId: plan.brandId,
      suggestedBrandName: plan.suggestedBrandName,
      similarBrandIds: plan.similarBrandIds,
      dealId: plan.dealId,
      suggestedDealShortName: plan.suggestedDealShortName,
      similarDealIds: plan.similarDealIds,
    },
  });
  const expect = item.expect;
  let wrongAssign = 0;
  let missedAssign = 0;
  let duplicateCreate = 0;
  const notes = [];

  if (expect.kind === "assign_existing") {
    if (decision.brand.kind === "existing") {
      if (decision.brand.brandId !== expect.brandId) {
        wrongAssign += 1;
        notes.push(`歸錯品牌：實際 ${decision.brand.brandId}，預期 ${expect.brandId}`);
      }
    } else if (decision.brand.kind === "create") {
      duplicateCreate += 1;
      missedAssign += 1;
      notes.push(`該歸 ${expect.brandId} 卻新建「${decision.brand.displayName}」`);
    } else if (decision.brand.kind === "similar") {
      missedAssign += 1;
      notes.push(`該歸 ${expect.brandId} 卻只列選項（${decision.similarBrandIds.join("、")}）`);
    } else {
      missedAssign += 1;
      notes.push(`該歸 ${expect.brandId} 卻未歸`);
    }
  } else if (expect.kind === "forbid_assign") {
    if (decision.brand.kind === "existing") {
      wrongAssign += 1;
      notes.push(`不應歸卻硬歸到既有品牌 ${decision.brand.brandId}`);
    } else if (Array.isArray(expect.candidateIds) && decision.brand.kind === "create") {
      duplicateCreate += 1;
      notes.push(`兩家相近不應新建卻建了「${decision.brand.displayName}」`);
    }
  }

  return {
    id: item.id,
    category: item.category,
    expectKind: expect.kind,
    decision,
    wrongAssign,
    missedAssign,
    duplicateCreate,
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
    const { planAutoEntityCreation } = await server.ssrLoadModule("/src/entityAutoFacts.ts");
    const { llmSpecOf, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const spec = llmSpecOf(provider);
    const budget = makeStopOnLimitFetch({ provider, maxRequests });
    if (provider === "openkodo") await probeOpenkodoCredits(spec.endpoint, apiKey, spec.model, budget);

    const results = [];
    for (const item of fixture.cases) {
      if (budget.atLimit()) break;
      if (provider === "openkodo") await probeOpenkodoCredits(spec.endpoint, apiKey, spec.model, budget);
      if (budget.atLimit()) break;
      const brands = item.brands ?? fixture.defaultBrands ?? [];
      const deals = item.deals ?? fixture.defaultDeals ?? [];
      const lines = compileDraftLines(
        item.transcript.map((line, idx) => ({
          speakerLabel: line.speaker_label ?? "",
          startMs: idx * 5000,
          endMs: (idx + 1) * 5000,
          text: line.text,
        })),
      );
      const tracer = makeCallTracer({ baseFetch: budget.fetch, secrets: [apiKey] });
      const client = createOpenkodoLlmClient(ZdrEndpoint.approve(spec), { apiKey, fetch: tracer.fetch });
      const started = performance.now();
      const drafted = await client.draft({
        workspaceId: "ws_brand_homophone_eval",
        brandId: "brand_eval_fallback",
        source: "unspecified",
        transcript: Ephemeral.seal(lines),
        startedAt: new Date(item.started_at),
        timezone: "Asia/Taipei",
        brands: brands.map((b) => ({ brandId: b.brandId, displayName: b.displayName })),
        deals: deals.map((d) => ({ dealId: d.dealId, brandId: d.brandId, shortName: d.shortName, facts: [] })),
        contacts: [],
      });
      const elapsedMs = Math.round(performance.now() - started);
      if (!drafted.ok) {
        const failed = budget.status().stopReason ?? drafted.run?.failure ?? String(drafted.failure);
        results.push({ id: item.id, category: item.category, failed, elapsed_ms: elapsedMs });
        if (budget.atLimit()) break;
        continue;
      }
      const plan = drafted.value;
      results.push({
        ...scoreHomophoneCase(item, plan, brands, deals, planAutoEntityCreation),
        model_fields: {
          brandId: plan.brandId ?? "",
          brandName: plan.suggestedBrandName ?? "",
          similarBrandIds: plan.similarBrandIds ?? [],
        },
        elapsed_ms: elapsedMs,
        tokens: drafted.usage?.totalTokens ?? 0,
      });
    }

    const credit = budget.status();
    const unrun = markUnrunCases(fixture.cases, results).filter((item) => item.status === "未測");
    const wrongAssigns = results.reduce((s, r) => s + (r.wrongAssign ?? 0), 0);
    const missedAssigns = results.reduce((s, r) => s + (r.missedAssign ?? 0), 0);
    const duplicateCreates = results.reduce((s, r) => s + (r.duplicateCreate ?? 0), 0);
    const failedCount = results.filter((r) => r.failed !== undefined).length;
    const summary = {
      generated_at: new Date().toISOString(),
      provider,
      model: spec.model,
      total_cases: fixture.cases.length,
      completed: results.filter((r) => r.failed === undefined).length,
      failed: failedCount,
      unrun: unrun.map((item) => item.id),
      wrong_assigns: wrongAssigns,
      missed_assigns: missedAssigns,
      duplicate_creates: duplicateCreates,
      credits: credit,
      results,
    };
    const md = [
      `# 票 #577 同音錯字品牌自動歸屬 真模型評測（${summary.generated_at}，${provider} / ${spec.model}）`,
      "",
      `- 題數：${summary.completed}/${summary.total_cases}（失敗 ${failedCount}，未測 ${unrun.length}）`,
      `- 歸錯：${wrongAssigns}（目標 0）`,
      `- 該歸卻沒歸（另列）：${missedAssigns}`,
      `- 重複新建：${duplicateCreates}（目標 0）`,
      `- 供應商：${provider}；停止原因=${credit.stopReason ?? "none"}；送出請求 ${credit.requestsSent}／上限 ${credit.maxRequests}`,
      "",
      "| 題號 | 類別 | 歸錯 | 漏歸 | 重複建 | 模型欄位 | 備註 |",
      "|---|---|---:|---:|---:|---|---|",
      ...results.map((r) =>
        r.failed
          ? `| ${r.id} | ${r.category} | - | - | - | - | 失敗：${r.failed} |`
          : `| ${r.id} | ${r.category} | ${r.wrongAssign} | ${r.missedAssign} | ${r.duplicateCreate} | \`${JSON.stringify(r.model_fields)}\` | ${(r.notes ?? []).join("；") || "ok"} |`,
      ),
      ...unrun.map((item) => `| ${item.id} | - | - | - | - | - | 未測 |`),
      "",
      "```json",
      JSON.stringify(summary, null, 2),
      "```",
      "",
    ].join("\n");
    if (out === null) process.stdout.write(md);
    else {
      await mkdir(dirname(resolve(out)), { recursive: true });
      await writeFile(resolve(out), md, "utf8");
    }
    if (wrongAssigns > 0 || duplicateCreates > 0 || failedCount > 0 || unrun.length > 0) {
      process.exitCode = 1;
    }
  } finally {
    await server.close();
  }
}

if (process.argv[1] !== undefined && import.meta.url === pathToFileURL(process.argv[1]).href) {
  await main(process.argv.slice(2));
}
