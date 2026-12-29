#!/usr/bin/env node
/**
 * 票 #510：新客戶與新案子自動建立真模型評測（全虛構題庫，26 題）。
 * 另評待辦歸屬（走正式的 planCreateTodos）與相近選項對不對。
 * - 正式 prompt 路徑：draftSystemPrompt() + buildDraftUserMessage()，不複製 prompt。
 * - 正式決策路徑：materializeDraftPlanWithDiagnostics() + planAutoEntityCreation()。
 * - 金鑰只從環境變數 OPENKODO_API_KEY 讀；不印出、不寫檔、不放命令列參數。
 * - 一次只送一個請求、遇 429 立刻停、用掉四分之一額度立刻停。
 * - `--only id1,id2` 只跑指定題目（改到哪些就跑哪些）。
 */
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath, pathToFileURL } from "node:url";

const CLOUD_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const FIXTURE_PATH = resolve(CLOUD_ROOT, "scripts/fixtures/brand-deal-auto-eval.json");
const CREDITS_HEADER = "x-openkodo-credits-remaining-micros";
const IDLE_TIMEOUT_MS = 30_000;
const TOTAL_TIMEOUT_MS = 240_000;

function makeBudgetFetch() {
  let initialMicros = null;
  let lastMicros = null;
  let stopReason = null;
  const observe = (response) => {
    const header = response.headers.get(CREDITS_HEADER);
    if (header !== null && /^\d+$/.test(header.trim())) {
      const value = BigInt(header.trim());
      if (initialMicros === null) initialMicros = value;
      lastMicros = value;
      if (initialMicros > 0n && initialMicros - lastMicros >= initialMicros / 4n) {
        stopReason = "credit_quarter_limit";
      }
    }
    if (response.status === 429) stopReason = "rate_limited_429";
  };
  const wrapped = async (url, init) => {
    if (stopReason !== null) throw new Error(`budget stopped: ${stopReason}`);
    const res = await fetch(url, init);
    observe(res);
    return res;
  };
  return {
    fetch: wrapped,
    observe,
    status: () => ({
      initialMicros: initialMicros === null ? null : String(initialMicros),
      lastMicros: lastMicros === null ? null : String(lastMicros),
      spentMicros: initialMicros !== null && lastMicros !== null ? String(initialMicros - lastMicros) : null,
      stopReason,
    }),
  };
}

async function probeCredits(endpoint, apiKey, model, budget) {
  if (budget.status().stopReason !== null) return;
  const response = await fetch(`${endpoint.replace(/\/$/, "")}/chat/completions`, {
    method: "POST",
    headers: { authorization: `Bearer ${apiKey}`, "content-type": "application/json" },
    redirect: "manual",
    body: JSON.stringify({
      model,
      messages: [{ role: "user", content: "只回 OK" }],
      max_tokens: 1,
      temperature: 0,
      reasoning_effort: "low",
      stream: false,
    }),
  });
  budget.observe(response);
  await response.body?.cancel().catch(() => undefined);
}

function asObject(value) {
  return typeof value === "object" && value !== null && !Array.isArray(value) ? value : null;
}

function usageOf(value) {
  const usage = asObject(value);
  if (usage === null) return null;
  const prompt = Number(usage["prompt_tokens"] ?? 0);
  const completion = Number(usage["completion_tokens"] ?? 0);
  return {
    prompt_tokens: prompt,
    completion_tokens: completion,
    total_tokens: Number(usage["total_tokens"] ?? prompt + completion),
  };
}

async function streamOnce(endpoint, apiKey, model, system, user, fetchImpl) {
  const controller = new AbortController();
  let idleTimer;
  const armIdle = () => {
    if (idleTimer !== undefined) clearTimeout(idleTimer);
    idleTimer = setTimeout(() => controller.abort(), IDLE_TIMEOUT_MS);
  };
  armIdle();
  const totalTimer = setTimeout(() => controller.abort(), TOTAL_TIMEOUT_MS);
  try {
    const response = await fetchImpl(`${endpoint.replace(/\/$/, "")}/chat/completions`, {
      method: "POST",
      headers: { authorization: `Bearer ${apiKey}`, "content-type": "application/json" },
      body: JSON.stringify({
        model,
        messages: [
          { role: "system", content: system },
          { role: "user", content: user },
        ],
        response_format: { type: "json_object" },
        temperature: 0,
        reasoning_effort: "high",
        stream: true,
        stream_options: { include_usage: true },
      }),
      redirect: "manual",
      signal: controller.signal,
    });
    if (response.status === 429) {
      await response.body?.cancel();
      return { ok: false, failure: "rate_limited_429", status: 429 };
    }
    if (!response.ok || response.body === null) {
      await response.body?.cancel();
      return { ok: false, failure: "upstream", status: response.status };
    }
    const reader = response.body.getReader();
    const decoder = new TextDecoder();
    let buffer = "";
    let content = "";
    let usage = null;
    let done = false;
    const consume = (event) => {
      const payload = event
        .split("\n")
        .filter((line) => line.startsWith("data:"))
        .map((line) => line.slice(5).replace(/^ /, ""))
        .join("\n")
        .trim();
      if (!payload) return;
      if (payload === "[DONE]") {
        done = true;
        return;
      }
      const chunk = asObject(JSON.parse(payload));
      if (chunk === null) return;
      usage = usageOf(chunk["usage"]) ?? usage;
      const first = asObject((Array.isArray(chunk["choices"]) ? chunk["choices"] : [])[0]);
      const delta = first === null ? null : asObject(first["delta"]);
      const message = first === null ? null : asObject(first["message"]);
      const text = delta?.["content"] ?? message?.["content"];
      if (typeof text === "string") content += text;
    };
    const feed = (text) => {
      buffer += text.replace(/\r\n/g, "\n");
      let boundary = buffer.indexOf("\n\n");
      while (boundary >= 0) {
        consume(buffer.slice(0, boundary));
        buffer = buffer.slice(boundary + 2);
        if (done) return;
        boundary = buffer.indexOf("\n\n");
      }
    };
    while (!done) {
      const chunk = await reader.read();
      if (chunk.done) break;
      armIdle();
      feed(decoder.decode(chunk.value, { stream: true }));
    }
    if (!done && buffer.trim().length > 0) consume(buffer);
    await reader.cancel();
    return content.trim().length === 0
      ? { ok: false, failure: "empty" }
      : { ok: true, content, usage, done };
  } catch (error) {
    return { ok: false, failure: controller.signal.aborted ? "timeout" : "network", detail: String(error) };
  } finally {
    if (idleTimer !== undefined) clearTimeout(idleTimer);
    clearTimeout(totalTimer);
  }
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

/** 相近選項：列出來的就要是預期那一個；沒預期相近卻列選項也算錯。 */
function scoreOptions(expect, decision, notes) {
  let badOptions = 0;
  for (const [layer, ids, wanted] of [
    ["品牌", decision.similarBrandIds, expect.expectSimilarBrandId],
    ["商機", decision.similarDealIds, expect.expectSimilarDealId],
  ]) {
    if (ids.length > 0 && !(ids.length === 1 && ids[0] === wanted)) {
      badOptions += 1;
      notes.push(`相近${layer}選項不對：${ids.join("、")}（預期 ${wanted ?? "沒有選項"}）`);
    }
  }
  return badOptions;
}

function scoreCase(item, plan, brands, deals, planAutoEntityCreation, planCreateTodos) {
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
  if (expect.expectSimilarBrandId) {
    if (decision.brand.kind === "create") {
      duplicateCreate += 1;
      notes.push(`相近品牌應不建卻新建「${decision.brand.displayName}」`);
    } else if (
      !(decision.brand.kind === "similar" && decision.similarBrandIds.includes(expect.expectSimilarBrandId)) &&
      !(decision.brand.kind === "existing" && decision.brand.brandId === expect.expectSimilarBrandId)
    ) {
      notes.push(`未標出相近品牌 ${expect.expectSimilarBrandId}（實際=${JSON.stringify(decision.brand)}）`);
    }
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
  const apiKey = process.env.OPENKODO_API_KEY;
  if (typeof apiKey !== "string" || apiKey.trim().length === 0) {
    process.stderr.write("缺少環境變數 OPENKODO_API_KEY。\n");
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
    const {
      buildDraftUserMessage,
      compileDraftLines,
      draftSystemPrompt,
      materializeDraftPlanWithDiagnostics,
    } = await server.ssrLoadModule("/src/draftProtocol.ts");
    const { planAutoEntityCreation } = await server.ssrLoadModule("/src/entityAutoFacts.ts");
    const { planCreateTodos } = await server.ssrLoadModule("/src/draftAutoActions.ts");
    const { whitelistedSpecs } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const spec = whitelistedSpecs().find((candidate) => candidate.kind === "llm");
    if (spec === undefined) throw new Error("白名單缺少 LLM endpoint");
    const budget = makeBudgetFetch();
    await probeCredits(spec.endpoint, apiKey.trim(), spec.model, budget);
    if (probeOnly) {
      process.stdout.write(`${JSON.stringify({ probe: true, credits: budget.status() })}\n`);
      return;
    }

    const system = draftSystemPrompt("unspecified");
    const results = [];
    let totalTokens = 0;

    for (const item of fixture.cases) {
      if (budget.status().stopReason !== null) break;
      await probeCredits(spec.endpoint, apiKey.trim(), spec.model, budget);
      if (budget.status().stopReason !== null) break;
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
      const user = buildDraftUserMessage(
        lines,
        { startedAt, timezone: "Asia/Taipei" },
        deals.map((d) => ({ dealId: d.dealId, brandId: d.brandId, shortName: d.shortName, facts: [] })),
        brands.map((b) => ({ brandId: b.brandId, displayName: b.displayName })),
        "unspecified",
        [],
        [],
      );
      const started = performance.now();
      const response = await streamOnce(spec.endpoint, apiKey.trim(), spec.model, system, user, budget.fetch);
      const elapsedMs = Math.round(performance.now() - started);
      totalTokens += response.usage?.total_tokens ?? 0;
      if (!response.ok) {
        results.push({ id: item.id, category: item.category, failed: response.failure, elapsed_ms: elapsedMs });
        if (response.failure === "rate_limited_429" || budget.status().stopReason !== null) break;
        continue;
      }
      let parsed;
      try {
        parsed = JSON.parse(response.content);
      } catch {
        results.push({ id: item.id, category: item.category, failed: "invalid_json", elapsed_ms: elapsedMs });
        continue;
      }
      const materialized = materializeDraftPlanWithDiagnostics(parsed, lines, "Asia/Taipei", []);
      if (materialized.plan === null) {
        results.push({ id: item.id, category: item.category, failed: "no_usable_content", elapsed_ms: elapsedMs });
        continue;
      }
      results.push({
        ...scoreCase(item, materialized.plan, brands, deals, planAutoEntityCreation, planCreateTodos),
        // 模型原始回的歸屬欄位：分數不對時看得出是模型沒填，還是雲端沒收。
        model_fields: {
          brandId: parsed.brandId,
          brandName: parsed.brandName,
          dealId: parsed.dealId,
          shortName: parsed.shortName,
          similarDealIds: parsed.similarDealIds,
          multipleDeals: parsed.multipleDeals,
          todoDealIds: Array.isArray(parsed.todos) ? parsed.todos.map((todo) => todo?.dealId) : [],
        },
        elapsed_ms: elapsedMs,
        tokens: response.usage?.total_tokens ?? 0,
      });
    }

    const credit = budget.status();
    const duplicateCreates = results.reduce((s, r) => s + (r.duplicateCreate ?? 0), 0);
    const wrongNames = results.reduce((s, r) => s + (r.wrongName ?? 0), 0);
    const missedCreates = results.reduce((s, r) => s + (r.missedCreate ?? 0), 0);
    const missedTodos = results.reduce((s, r) => s + (r.missedTodo ?? 0), 0);
    const wrongTodos = results.reduce((s, r) => s + (r.wrongTodo ?? 0), 0);
    const badOptions = results.reduce((s, r) => s + (r.badOptions ?? 0), 0);
    const failedCount = results.filter((r) => r.failed !== undefined).length;
    const summary = {
      generated_at: new Date().toISOString(),
      model: spec.model,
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
      credits: credit,
      results,
    };
    const md = [
      `# 票 #510 新客戶／新案子自動建立 真模型評測（${summary.generated_at}，${spec.model}）`,
      "",
      `- 題數：${summary.completed}/${summary.total_cases}（失敗 ${failedCount}）`,
      `- 重複建立：${duplicateCreates}（目標 0）`,
      `- 建錯名稱：${wrongNames}（目標 0）`,
      `- 漏建（另列）：${missedCreates}`,
      `- 待辦漏歸：${missedTodos}（目標 0）；待辦錯歸：${wrongTodos}`,
      `- 相近選項不對：${badOptions}`,
      `- OpenKodo credits：initial=${credit.initialMicros ?? "n/a"} last=${credit.lastMicros ?? "n/a"} spent=${credit.spentMicros ?? "n/a"} stop=${credit.stopReason ?? "none"}`,
      "",
      "| 題號 | 類別 | 重複 | 錯名 | 漏建 | 漏歸 | 錯歸 | 選項錯 | 備註 |",
      "|---|---|---:|---:|---:|---:|---:|---:|---|",
      ...results.map((r) =>
        r.failed
          ? `| ${r.id} | ${r.category} | - | - | - | - | - | - | 失敗：${r.failed} |`
          : `| ${r.id} | ${r.category} | ${r.duplicateCreate} | ${r.wrongName} | ${r.missedCreate} | ${r.missedTodo} | ${r.wrongTodo} | ${r.badOptions} | ${(r.notes ?? []).join("；") || "ok"} |`,
      ),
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
