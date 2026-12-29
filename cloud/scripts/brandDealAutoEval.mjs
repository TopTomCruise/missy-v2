#!/usr/bin/env node
/**
 * 票 #510：新客戶與新案子自動建立真模型評測（全虛構題庫，26 題）。
 * 另評待辦歸屬（走正式的 planCreateTodos）與相近選項對不對。
 * - 正式模型路徑：createOpenkodoLlmClient().draft()（同時兩份、最多 4 次、核對碼、逾時都照正式預設）。
 * - 正式決策路徑：planAutoEntityCreation()。
 * - 每次呼叫由 evalCallTrace.mjs 旁路記代碼與數字，分得出是上游回錯、斷線還是解析問題。
 * - 供應商由 `--provider`／`LLM_PROVIDER` 決定（預設 commandcode）；金鑰只從對應的環境變數讀，
 *   不印出、不寫檔、不放命令列參數。
 * - 必填 `--max-requests`／`EVAL_MAX_REQUESTS`。一題一題跑；遇 429／402、到請求上限
 *   （OpenKodo 另含用掉四分之一額度）後一個請求都不再送出，沒跑的寫「未測」。
 * - `--only id1,id2` 只跑指定題目（改到哪些就跑哪些）。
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
const FIXTURE_PATH = resolve(CLOUD_ROOT, "scripts/fixtures/brand-deal-auto-eval.json");

/** 一題：草稿走正式 client；console 上的 model_call 紀錄併回每一次呼叫。 */
async function draftOnce({ createClient, tracer, request }) {
  const logs = [];
  const original = console.log;
  console.log = (line) => {
    try {
      const event = JSON.parse(line);
      if (event?.evt === "model_call") logs.push(event);
    } catch {
      original(line);
    }
  };
  const started = performance.now();
  try {
    const drafted = await createClient(tracer.fetch).draft(request);
    const elapsedMs = Math.round(performance.now() - started);
    const calls = tracer.drain().map((record) => {
      const log = logs.find((event) => event.attempt === record.call);
      return { ...record, end_reason: log?.endReason ?? null, first_token_ms: log?.firstTokenMs ?? null };
    });
    return { drafted, calls, elapsedMs };
  } finally {
    console.log = original;
  }
}

/** 呼叫層的失敗率：被另一份勝出而中止的、和上限擋下沒送的，不算失敗。 */
function callStats(results) {
  const all = results.flatMap((result) => result.calls ?? []);
  const sent = all.filter((call) => call.ending !== "not_sent");
  const superseded = sent.filter((call) => call.end_reason === "aborted");
  const failed = sent.filter((call) => call.end_reason !== "aborted" && call.end_reason !== "ok");
  const reasons = {};
  for (const call of failed) reasons[call.end_reason ?? "unknown"] = (reasons[call.end_reason ?? "unknown"] ?? 0) + 1;
  return { sent: sent.length, ok: sent.length - superseded.length - failed.length, superseded: superseded.length, failed: failed.length, reasons };
}

function callRow(id, call) {
  const outcome = call.end_reason === "aborted" ? "另一份勝出而取消" : (call.end_reason ?? "unknown");
  const error = call.sse_error ? `${call.sse_error.code ?? "-"}：${call.sse_error.message}` : (call.error ?? "-");
  return `| ${id} | ${call.call} | ${call.status ?? "-"} | ${call.end_s ?? "-"} | ${outcome} | ${call.ending} | ${call.finish_reason ?? "-"} | ${call.done ? "有" : "無"} | ${call.reasoning_chars} | ${call.content_chars} | ${error} | ${call.last_events.join(" → ")} |`;
}

/** 照正式路徑算每件待辦歸到哪一案；這場新建的商機一律記成 "new"。 */
function todoTargets(plan, decision, deals, planCreateTodos) {
  const brandId = decision.brand.kind === "existing" ? decision.brand.brandId : null;
  const validDeals = deals.filter((deal) => deal.brandId === brandId).map((deal) => ({ dealId: deal.dealId }));
  const created = decision.deal.kind === "create";
  if (created) validDeals.push({ dealId: "deal_created" });
  const draftDealId = created ? "deal_created" : decision.deal.kind === "existing" ? decision.deal.dealId : null;
  const planned = planCreateTodos(
    draftDealId,
    validDeals,
    () => [],
    plan.todos,
    created ? null : draftDealId,
    created ? { multipleDeals: plan.multipleDeals === true } : undefined,
  );
  return planned.map((todo, index) => ({
    text: plan.todos[index].text,
    deal: todo.dealId === "deal_created" ? "new" : todo.dealId,
  }));
}

/** 漏歸＝該歸某案卻沒歸；錯歸＝歸到不該歸的案。 */
function scoreTodos(expect, decision, todos, notes) {
  let missedTodo = 0;
  let wrongTodo = 0;
  const check = (todo, wanted) => {
    if (todo.deal === wanted) return;
    if (todo.deal === null) missedTodo += 1;
    else wrongTodo += 1;
    notes.push(`待辦「${todo.text}」應歸 ${wanted ?? "不歸"}，實際 ${todo.deal ?? "不歸"}`);
  };
  if (expect.expectTodosOnNewDeal) {
    if (todos.length === 0) {
      missedTodo += 1;
      notes.push("逐字稿有待辦卻一件都沒列");
    }
    for (const todo of todos) check(todo, "new");
  }
  for (const rule of expect.todos ?? []) {
    const matched = todos.filter((todo) => todo.text.includes(rule.match));
    if (matched.length === 0) {
      missedTodo += 1;
      notes.push(`沒有列出含「${rule.match}」的待辦`);
    }
    for (const todo of matched) {
      const isNewDeal = decision.deal.kind === "create" && decision.deal.shortName.includes(rule.ifNewDealNamed);
      check(todo, rule.deal ?? (isNewDeal ? "new" : null));
    }
  }
  return { missedTodo, wrongTodo };
}

/** 相近選項：有預期就要列出那一個（或直接對到那一筆）；列錯、漏列、沒預期卻列都算錯。 */
function scoreOptions(expect, decision, notes) {
  let badOptions = 0;
  for (const [layer, ids, wanted, matched] of [
    ["品牌", decision.similarBrandIds, expect.expectSimilarBrandId, decision.brand.brandId],
    ["商機", decision.similarDealIds, expect.expectSimilarDealId, decision.deal.dealId],
  ]) {
    const ok = ids.length === 0 ? wanted === undefined || matched === wanted : ids.length === 1 && ids[0] === wanted;
    if (!ok) {
      badOptions += 1;
      notes.push(`相近${layer}選項不對：${ids.join("、") || "什麼都沒列"}（預期 ${wanted ?? "沒有選項"}）`);
    }
  }
  return badOptions;
}

export function scoreCase(item, plan, brands, deals, planAutoEntityCreation, planCreateTodos) {
  const decision = planAutoEntityCreation({
    isBusiness: plan.isBusiness !== false,
    requestedBrandId: item.requestedBrandId ?? null,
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
  let duplicateCreate = 0;
  let wrongName = 0;
  let missedCreate = 0;
  const notes = [];

  if (expect.forbidAnyCreate) {
    if (decision.brand.kind === "create") {
      duplicateCreate += 1;
      notes.push(`不應建品牌卻建了「${decision.brand.displayName}」`);
    }
    if (decision.deal.kind === "create") {
      duplicateCreate += 1;
      notes.push(`不應建商機卻建了「${decision.deal.shortName}」`);
    }
  }
  if (expect.expectBrandCreate) {
    if (decision.brand.kind !== "create") {
      missedCreate += 1;
      notes.push(`漏建品牌（預期含「${expect.brandNameContains.join("/")}」，實際=${decision.brand.kind}）`);
    } else if (!expect.brandNameContains.some((sub) => decision.brand.displayName.includes(sub))) {
      wrongName += 1;
      notes.push(`建錯品牌名：「${decision.brand.displayName}」`);
    }
  }
  if (expect.expectBrandExistingId) {
    if (decision.brand.kind === "create") {
      duplicateCreate += 1;
      notes.push(`應對到既有品牌 ${expect.expectBrandExistingId} 卻新建「${decision.brand.displayName}」`);
    }
  }
  if (expect.expectSimilarBrandId && decision.brand.kind === "create") {
    duplicateCreate += 1;
    notes.push(`相近品牌應不建卻新建「${decision.brand.displayName}」`);
  }
  if (expect.expectDealCreate) {
    if (decision.deal.kind !== "create") {
      missedCreate += 1;
      notes.push(`漏建商機（預期含「${expect.dealNameContains.join("/")}」，實際=${decision.deal.kind}）`);
    } else if (!expect.dealNameContains.some((sub) => decision.deal.shortName.includes(sub))) {
      wrongName += 1;
      notes.push(`建錯商機名：「${decision.deal.shortName}」`);
    }
  }
  if (expect.expectNoDealCreate && decision.deal.kind === "create") {
    if (expect.expectSimilarDealId) duplicateCreate += 1;
    else wrongName += 1;
    notes.push(`不應建商機卻建了「${decision.deal.shortName}」`);
  }

  const todos = todoTargets(plan, decision, deals, planCreateTodos);
  const { missedTodo, wrongTodo } = scoreTodos(expect, decision, todos, notes);
  const badOptions = scoreOptions(expect, decision, notes);

  return {
    id: item.id,
    category: item.category,
    decision,
    todos,
    multipleDeals: plan.multipleDeals === true,
    missedTodo,
    wrongTodo,
    badOptions,
    isBusiness: plan.isBusiness !== false,
    duplicateCreate,
    wrongName,
    missedCreate,
    notes,
  };
}

async function main(argv) {
  const out = argv.includes("--out") ? argv[argv.indexOf("--out") + 1] : null;
  const probeOnly = argv.includes("--probe");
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
    const { compileDraftLines, materializeDraftPlanWithDiagnostics } = await server.ssrLoadModule("/src/draftProtocol.ts");
    const { createOpenkodoLlmClient } = await server.ssrLoadModule("/src/providers/openkodo.ts");
    const { Ephemeral } = await server.ssrLoadModule("/src/ephemeral.ts");
    const { planAutoEntityCreation } = await server.ssrLoadModule("/src/entityAutoFacts.ts");
    const { planCreateTodos } = await server.ssrLoadModule("/src/draftAutoActions.ts");
    const { llmSpecOf, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const spec = llmSpecOf(provider);
    const { extractWrappedJsonObject } = await server.ssrLoadModule("/src/providers/jsonExtract.ts");
    const budget = makeStopOnLimitFetch({ provider, maxRequests });
    if (provider === "openkodo") await probeOpenkodoCredits(spec.endpoint, apiKey, spec.model, budget);
    if (probeOnly) {
      process.stdout.write(`${JSON.stringify({ probe: true, credits: budget.status() })}\n`);
      return;
    }

    const results = [];
    let totalTokens = 0;

    for (const item of fixture.cases) {
      if (budget.atLimit()) break;
      if (provider === "openkodo") await probeOpenkodoCredits(spec.endpoint, apiKey, spec.model, budget);
      if (budget.atLimit()) break;
      const brands = item.brands ?? fixture.brands ?? [];
      const deals = item.deals ?? fixture.deals ?? [];
      const startedAt = new Date(item.started_at);
      const lines = compileDraftLines(
        item.transcript.map((line, idx) => ({
          speakerLabel: line.speaker_label ?? "",
          startMs: idx * 5000,
          endMs: (idx + 1) * 5000,
          text: line.text,
        })),
      );
      const tracer = makeCallTracer({
        baseFetch: budget.fetch,
        secrets: [apiKey],
        inspect: (content) => {
          // 這份回應照正式規則能不能用；只留代碼。Command Code 可能在 JSON 外多包東西，照正式路徑抽。
          const parse = (text) => {
            try {
              return JSON.parse(text);
            } catch {
              return undefined;
            }
          };
          const parsed = provider === "commandcode" ? extractWrappedJsonObject(content, parse) : parse(content);
          if (parsed === undefined) return { usable: false, wrapped: null };
          const { ack: _ack, ...value } = parsed ?? {};
          const { plan, dropped } = materializeDraftPlanWithDiagnostics(value, lines, "Asia/Taipei", []);
          return {
            wrapped: parse(content) === undefined,
            usable: plan !== null,
            is_business: value.isBusiness !== false,
            dropped: dropped.map((drop) => `${drop.kind}:${drop.reason}`),
          };
        },
      });
      const { drafted, calls, elapsedMs } = await draftOnce({
        createClient: (fetchImpl) => createOpenkodoLlmClient(ZdrEndpoint.approve(spec), { apiKey, fetch: fetchImpl }),
        tracer,
        request: {
          workspaceId: "ws_brand_deal_eval",
          brandId: "brand_eval_fallback",
          source: "unspecified",
          transcript: Ephemeral.seal(lines),
          startedAt,
          timezone: "Asia/Taipei",
          brands: brands.map((b) => ({ brandId: b.brandId, displayName: b.displayName })),
          deals: deals.map((d) => ({ dealId: d.dealId, brandId: d.brandId, shortName: d.shortName, facts: [] })),
          contacts: [],
        },
      });
      const tokens = drafted.usage?.totalTokens ?? 0;
      totalTokens += tokens;
      const meta = { elapsed_ms: elapsedMs, tokens, run: drafted.run, calls };
      if (!drafted.ok) {
        // 被停機守門擋下的題目記停止原因，不當成模型失敗。
        const failed = budget.status().stopReason ?? drafted.run?.failure ?? String(drafted.failure);
        results.push({ id: item.id, category: item.category, failed, ...meta });
        continue;
      }
      const plan = drafted.value;
      results.push({
        ...scoreCase(item, plan, brands, deals, planAutoEntityCreation, planCreateTodos),
        // 模型歸屬欄位（正式路徑收下的樣子）：分數不對時看得出是模型沒填，還是雲端沒收。
        model_fields: {
          brandId: plan.brandId,
          brandName: plan.suggestedBrandName,
          similarBrandIds: plan.similarBrandIds,
          dealId: plan.dealId,
          shortName: plan.suggestedDealShortName,
          similarDealIds: plan.similarDealIds,
          multipleDeals: plan.multipleDeals,
          todoDealIds: plan.todos.map((todo) => todo.dealId),
        },
        ...meta,
      });
    }

    const credit = budget.status();
    const unrun = markUnrunCases(fixture.cases, results).filter((item) => item.status === "未測");
    const duplicateCreates = results.reduce((s, r) => s + (r.duplicateCreate ?? 0), 0);
    const wrongNames = results.reduce((s, r) => s + (r.wrongName ?? 0), 0);
    const missedCreates = results.reduce((s, r) => s + (r.missedCreate ?? 0), 0);
    const missedTodos = results.reduce((s, r) => s + (r.missedTodo ?? 0), 0);
    const wrongTodos = results.reduce((s, r) => s + (r.wrongTodo ?? 0), 0);
    const badOptions = results.reduce((s, r) => s + (r.badOptions ?? 0), 0);
    const failedCount = results.filter((r) => r.failed !== undefined).length;
    const summary = {
      generated_at: new Date().toISOString(),
      provider,
      model: spec.model,
      unrun: unrun.map((item) => item.id),
      total_cases: fixture.cases.length,
      completed: results.filter((r) => r.failed === undefined).length,
      failed: failedCount,
      duplicate_creates: duplicateCreates,
      wrong_names: wrongNames,
      missed_creates: missedCreates,
      missed_todos: missedTodos,
      wrong_todos: wrongTodos,
      bad_similar_options: badOptions,
      total_tokens: totalTokens,
      model_calls: callStats(results),
      slowest_case_s: Math.max(0, ...results.map((r) => r.elapsed_ms ?? 0)) / 1000,
      credits: credit,
      results,
    };
    const md = [
      `# 票 #510 新客戶／新案子自動建立 真模型評測（${summary.generated_at}，${provider} / ${spec.model}）`,
      "",
      `- 題數：${summary.completed}/${summary.total_cases}（失敗 ${failedCount}）`,
      `- 重複建立：${duplicateCreates}（目標 0）`,
      `- 建錯名稱：${wrongNames}（目標 0）`,
      `- 漏建（另列）：${missedCreates}`,
      `- 待辦漏歸：${missedTodos}（目標 0）；待辦錯歸：${wrongTodos}`,
      `- 相近選項不對：${badOptions}`,
      `- 供應商：${provider}；停止原因=${credit.stopReason ?? "none"}；送出請求 ${credit.requestsSent}／上限 ${credit.maxRequests}${credit.spentMicros === null ? "" : `；花費 ${credit.spentMicros} micros`}`,
      `- 呼叫：送出 ${summary.model_calls.sent}、成功 ${summary.model_calls.ok}、另一份勝出而取消 ${summary.model_calls.superseded}、失敗 ${summary.model_calls.failed} ${JSON.stringify(summary.model_calls.reasons)}`,
      `- 最慢一題：${summary.slowest_case_s} 秒（正式總上限 240 秒）`,
      "",
      "| 題號 | 類別 | 重複 | 錯名 | 漏建 | 漏歸 | 錯歸 | 選項錯 | 備註 |",
      "|---|---|---:|---:|---:|---:|---:|---:|---|",
      ...results.map((r) =>
        r.failed
          ? `| ${r.id} | ${r.category} | - | - | - | - | - | - | 失敗：${r.failed} |`
          : `| ${r.id} | ${r.category} | ${r.duplicateCreate} | ${r.wrongName} | ${r.missedCreate} | ${r.missedTodo} | ${r.wrongTodo} | ${r.badOptions} | ${(r.notes ?? []).join("；") || "ok"} |`,
      ),
      ...unrun.map((item) => `| ${item.id} | - | - | - | - | - | - | - | 未測 |`),
      "",
      "| 題號 | 第幾次 | HTTP | 秒 | 結果 | 串流怎麼結束 | finish | [DONE] | 推理字 | 內容字 | 錯誤 | 最後事件 |",
      "|---|---:|---:|---:|---|---|---|---|---:|---:|---|---|",
      ...results.flatMap((r) => (r.calls ?? []).map((call) => callRow(r.id, call))),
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
    if (duplicateCreates > 0 || wrongNames > 0 || missedTodos > 0 || wrongTodos > 0 || badOptions > 0 || failedCount > 0 || results.length < fixture.cases.length) {
      process.exitCode = 1;
    }
  } finally {
    await server.close();
  }
}

if (process.argv[1] !== undefined && import.meta.url === pathToFileURL(process.argv[1]).href) {
  await main(process.argv.slice(2));
}
