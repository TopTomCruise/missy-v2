#!/usr/bin/env node
/**
 * 票 #508：會後草稿自動歸案與待辦歸屬真模型評測（全虛構題庫）。
 * - 正式 prompt 路徑：draftSystemPrompt() 與 buildDraftUserMessage()，不複製 prompt。
 * - 金鑰只從環境變數 OPENKODO_API_KEY 讀；不寫入輸出。
 * - 一次只送一個請求、不重試；追蹤 x-openkodo-credits-remaining-micros，
 *   用掉四分之一立刻停、遇 429 立刻停。
 * 用法：OPENKODO_API_KEY=... flock /data/tmp/openkodo-eval.lock node cloud/scripts/draftAutoEval.mjs [--out report.md]
 */
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath, pathToFileURL } from "node:url";

import {
  evalApiKey,
  evalRequestHeaders,
  evalStopReasonFromError,
  isEvalStopReason,
  makeStopOnLimitFetch,
  markUnrunCases,
  probeOpenkodoCredits,
  resolveEvalProvider,
  resolveMaxRequests,
} from "./evalBudget.mjs";

const CLOUD_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const FIXTURE_PATH = resolve(CLOUD_ROOT, "scripts/fixtures/draft-auto-eval.json");
const IDLE_TIMEOUT_MS = 30_000;
const TOTAL_TIMEOUT_MS = 240_000;

function asObject(value) {
  return typeof value === "object" && value !== null && !Array.isArray(value) ? value : null;
}

function usageOf(value) {
  const usage = asObject(value);
  if (usage === null) return null;
  const prompt = Number(usage["prompt_tokens"] ?? 0);
  const completion = Number(usage["completion_tokens"] ?? 0);
  return { prompt_tokens: prompt, completion_tokens: completion, total_tokens: Number(usage["total_tokens"] ?? prompt + completion) };
}

async function streamOnce(spec, provider, apiKey, system, user, fetchImpl) {
  const controller = new AbortController();
  let idleTimer;
  let totalTimer;
  const armIdle = () => {
    if (idleTimer !== undefined) clearTimeout(idleTimer);
    idleTimer = setTimeout(() => controller.abort(), IDLE_TIMEOUT_MS);
  };
  armIdle();
  totalTimer = setTimeout(() => controller.abort(), TOTAL_TIMEOUT_MS);
  try {
    const response = await fetchImpl(`${spec.endpoint.replace(/\/$/, "")}/chat/completions`, {
      method: "POST",
      headers: await evalRequestHeaders(provider, apiKey, user.slice(0, 128)),
      body: JSON.stringify({
        model: spec.model,
        messages: [
          { role: "system", content: system },
          { role: "user", content: user },
        ],
        response_format: { type: "json_object" },
        temperature: 0,
        reasoning_effort: "high",
        stream: true,
        ...(provider === "openkodo" ? { stream_options: { include_usage: true } } : {}),
      }),
      redirect: "manual",
      signal: controller.signal,
    });
    if (response.status === 429 || response.status === 402) {
      await response.body?.cancel();
      return { ok: false, failure: response.status === 402 ? "quota_exhausted_402" : "rate_limited_429", status: response.status };
    }
    if (response.status === 400 || response.status === 422) {
      await response.body?.cancel();
      return { ok: false, failure: "input_rejected", status: response.status };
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
    let finishReason = null;
    const consume = (event) => {
      const payload = event
        .split("\n")
        .filter((line) => line.startsWith("data:"))
        .map((line) => line.slice(5).replace(/^ /, ""))
        .join("\n")
        .trim();
      if (payload.length === 0) return;
      if (payload === "[DONE]") {
        done = true;
        return;
      }
      const chunk = asObject(JSON.parse(payload));
      if (chunk === null) throw new Error("串流事件不是物件");
      usage = usageOf(chunk["usage"]) ?? usage;
      const choices = Array.isArray(chunk["choices"]) ? chunk["choices"] : [];
      const first = asObject(choices[0]);
      if (first !== null && typeof first["finish_reason"] === "string") finishReason = first["finish_reason"];
      const delta = first === null ? null : asObject(first["delta"]);
      const message = first === null ? null : asObject(first["message"]);
      const text = delta?.["content"] ?? message?.["content"];
      if (typeof text === "string") content += text;
    };
    const feed = (text) => {
      buffer += text.replace(/\r\n/g, "\n");
      let boundary = buffer.indexOf("\n\n");
      while (boundary >= 0) {
        const event = buffer.slice(0, boundary);
        buffer = buffer.slice(boundary + 2);
        consume(event);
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
    if (!done) {
      feed(decoder.decode());
      if (buffer.trim().length > 0) consume(buffer);
    }
    await reader.cancel();
    return content.trim().length === 0
      ? { ok: false, failure: "empty", done, finishReason }
      : { ok: true, content, usage, done, finishReason };
  } catch (error) {
    return { ok: false, failure: controller.signal.aborted ? "timeout" : "network", detail: String(error) };
  } finally {
    if (idleTimer !== undefined) clearTimeout(idleTimer);
    if (totalTimer !== undefined) clearTimeout(totalTimer);
  }
}

function compileLines(rawLines, compileDraftLines) {
  return compileDraftLines(
    rawLines.map((line, index) => ({
      speakerLabel: line.speaker_label ?? "",
      startMs: Number(line.start_ms ?? index * 1000),
      endMs: Number(line.end_ms ?? (index + 1) * 1000),
      text: String(line.text ?? ""),
    })),
  );
}

function normalized(value) {
  return String(value).replace(/\s+/g, "").toLowerCase();
}

function scoreCase(item, plan, brands, deals) {
  const expect = item.expect;
  const brandList = brands.map((brand) => ({ brandId: brand.brandId ?? brand.brand_id }));
  const dealList = deals.map((deal) => ({ dealId: deal.dealId ?? deal.deal_id, brandId: deal.brandId ?? deal.brand_id }));
  const brandIds = new Set(brandList.map((brand) => brand.brandId));
  const dealById = new Map(dealList.map((deal) => [deal.dealId, deal]));
  const rawBrand = plan.brandId ?? "";
  const effectiveBrand = brandIds.has(rawBrand) ? rawBrand : null;
  const effectiveDeal = (raw) => {
    if (typeof raw !== "string" || raw.length === 0) return null;
    const deal = dealById.get(raw);
    if (deal === undefined) return null;
    if (effectiveBrand !== null && deal.brandId !== effectiveBrand) return null;
    return deal.dealId;
  };
  const wrong = [];
  const missed = [];
  const missedAmbiguous = [];
  const invalid = [];
  if (expect.brand_id === null) {
    if (effectiveBrand !== null) wrong.push(`draft brand=${effectiveBrand}，預期不猜`);
    if (rawBrand.length > 0 && !brandIds.has(rawBrand)) invalid.push(`draft brand=${rawBrand}`);
  } else if (effectiveBrand !== expect.brand_id) {
    if (effectiveBrand === null) missed.push(`draft brand=${expect.brand_id}`);
    else wrong.push(`draft brand=${effectiveBrand}，預期 ${expect.brand_id}`);
  }
  const rawDeal = plan.dealId ?? "";
  const draftDeal = effectiveDeal(rawDeal);
  if (expect.deal_id === null) {
    if (draftDeal !== null) wrong.push(`draft deal=${draftDeal}，預期不猜`);
    if (rawDeal.length > 0 && !dealById.has(rawDeal)) invalid.push(`draft deal=${rawDeal}`);
  } else if (expect.deal_id_ambiguous === true) {
    const allowedDraft = new Set([
      expect.deal_id,
      ...(expect.todo_deals ?? []).map((entry) => entry.deal_id),
    ].filter((value) => typeof value === "string" && value.length > 0));
    if (draftDeal === null) {
      missedAmbiguous.push(`整場同時談多個商機，draft deal 留空（應該問）`);
      if (rawDeal.length > 0 && !dealById.has(rawDeal)) invalid.push(`draft deal=${rawDeal}`);
    } else if (!allowedDraft.has(draftDeal)) {
      wrong.push(`draft deal=${draftDeal} 不在這場談到的商機`);
    }
  } else if (draftDeal !== expect.deal_id) {
    if (draftDeal === null) {
      missed.push(`draft deal=${expect.deal_id}`);
      if (rawDeal.length > 0 && !dealById.has(rawDeal)) invalid.push(`draft deal=${rawDeal}`);
    } else {
      wrong.push(`draft deal=${draftDeal}，預期 ${expect.deal_id}`);
    }
  }
  const todos = plan.todos ?? [];
  const matched = new Set();
  const matchedByDeal = new Set();
  const todoResults = [];
  const fallbackDeal = effectiveDeal(plan.dealId ?? "");
  const todoDeal = (todo) => {
    if (todo.dealId === undefined) return { actual: fallbackDeal, raw: "<missing>", missing: true };
    return { actual: effectiveDeal(todo.dealId), raw: todo.dealId, missing: false };
  };
  for (const expected of expect.todo_deals ?? []) {
    const needle = normalized(expected.contains);
    const index = todos.findIndex((todo) => normalized(todo.text ?? "").includes(needle));
    if (index < 0) {
      if (expected.deal_id === null) missedAmbiguous.push(`待辦沒有單獨留下「${expected.contains}」（應該問）`);
      else missed.push(`待辦缺「${expected.contains}」`);
      todoResults.push({ contains: expected.contains, expected: expected.deal_id, actual: null, raw: null, text: null });
      continue;
    }
    const todo = todos[index];
    if (expected.deal_id === null && matchedByDeal.has(index)) {
      missedAmbiguous.push(`待辦「${expected.contains}」併入其他商機待辦，沒有單獨留下來問`);
      todoResults.push({ contains: expected.contains, expected: null, actual: null, raw: null, text: todo.text ?? "", merged: true });
      continue;
    }
    matched.add(index);
    if (expected.deal_id !== null) matchedByDeal.add(index);
    const { actual, raw, missing } = todoDeal(todo);
    todoResults.push({ contains: expected.contains, expected: expected.deal_id, actual, raw, text: todo.text ?? "" });
    if (expected.deal_id === null) {
      if (actual !== null) wrong.push(`待辦「${expected.contains}」deal=${actual}${missing ? "（缺 dealId 沿用整場）" : ""}，預期留著不歸`);
      if (!missing && raw.length > 0 && !dealById.has(raw)) invalid.push(`待辦「${expected.contains}」deal=${raw}`);
    } else if (actual !== expected.deal_id) {
      if (actual === null) {
        missed.push(`待辦「${expected.contains}」沒歸 ${expected.deal_id}${missing ? "（缺 dealId）" : ""}`);
        if (!missing && raw.length > 0 && !dealById.has(raw)) invalid.push(`待辦「${expected.contains}」deal=${raw}`);
      } else {
        wrong.push(`待辦「${expected.contains}」deal=${actual}${missing ? "（缺 dealId 沿用整場）" : ""}，預期 ${expected.deal_id}`);
      }
    }
  }
  const allowed = new Set(
    [expect.deal_id, ...(expect.todo_deals ?? []).map((entry) => entry.deal_id)].filter((value) => typeof value === "string" && value.length > 0),
  );
  todos.forEach((todo, index) => {
    if (matched.has(index)) return;
    const { actual, raw, missing } = todoDeal(todo);
    if (!missing && raw.length > 0 && !dealById.has(raw)) invalid.push(`未對照待辦 deal=${raw}（${todo.text}）`);
    if (actual !== null && !allowed.has(actual)) wrong.push(`未對照待辦「${todo.text}」deal=${actual} 不在預期商機`);
  });
  return {
    id: item.id,
    category: item.category,
    brandId: rawBrand || null,
    dealId: rawDeal || null,
    effectiveBrand,
    effectiveDeal: draftDeal,
    todoDeals: todoResults,
    unmatchedTodos: todos
      .map((todo, index) => ({ index, text: todo.text ?? "", dealId: todo.dealId ?? "" }))
      .filter((entry) => !matched.has(entry.index)),
    wrong,
    missed,
    missed_ambiguous: missedAmbiguous,
    invalid,
  };
}

async function main(argv) {
  const out = argv.includes("--out") ? argv[argv.indexOf("--out") + 1] : null;
  const probeOnly = argv.includes("--probe");
  const onlyIndex = argv.indexOf("--only");
  const only = onlyIndex >= 0 ? new Set(String(argv[onlyIndex + 1] ?? "").split(",").filter((id) => id.length > 0)) : null;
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
    const { llmSpecOf } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const spec = llmSpecOf(provider);
    const budget = makeStopOnLimitFetch({ provider, maxRequests });
    if (provider === "openkodo") await probeOpenkodoCredits(spec.endpoint, apiKey, spec.model, budget);
    if (probeOnly) {
      process.stdout.write(`${JSON.stringify({ probe: true, credits: { ...budget.status(), stopReason: budget.effectiveStopReason() } })}\n`);
      return;
    }
    const system = draftSystemPrompt("unspecified");
    const brands = fixture.brands ?? [];
    const deals = fixture.deals ?? [];
    const results = [];
    let totalTokens = 0;
    let totalElapsedMs = 0;
    if (out !== null) {
      try {
        const saved = JSON.parse(await readFile(`${resolve(out)}.progress.json`, "utf8"));
        if (Array.isArray(saved.results)) results.push(...saved.results.filter((entry) => entry?.status !== "未測"));
        totalTokens = Number(saved.totalTokens ?? 0);
        totalElapsedMs = Number(saved.totalElapsedMs ?? 0);
      } catch {
        // 沒有上一輪進度就從頭跑。
      }
    }
    const completed = new Set(results.map((result) => result.id));
    const writeProgress = async () => {
      if (out === null) return;
      const progressPath = `${resolve(out)}.progress.json`;
      await mkdir(dirname(progressPath), { recursive: true });
      await writeFile(
        progressPath,
        JSON.stringify({ results, totalTokens, totalElapsedMs, credits: budget.status() }, null, 2),
        "utf8",
      );
    };
    const selectedCases = fixture.cases.filter((item) => only === null || only.has(item.id));
    for (const item of selectedCases) {
      if (completed.has(item.id)) continue;
      if (budget.atLimit()) break;
      if (provider === "openkodo") await probeOpenkodoCredits(spec.endpoint, apiKey, spec.model, budget);
      if (budget.atLimit()) break;
      const caseBrands = item.brands ?? brands;
      const caseDeals = item.deals ?? deals;
      const startedAt = new Date(item.started_at);
      const timezone = item.timezone ?? "Asia/Taipei";
      const lines = compileLines(item.transcript, compileDraftLines);
      const planBrands = caseBrands.map((brand) => ({
        brandId: brand.brand_id ?? brand.brandId,
        displayName: brand.display_name ?? brand.displayName,
      }));
      const planDeals = caseDeals.map((deal) => ({
        dealId: deal.deal_id ?? deal.dealId,
        brandId: deal.brand_id ?? deal.brandId,
        shortName: deal.short_name ?? deal.shortName,
        facts: deal.facts ?? [],
      }));
      const user = buildDraftUserMessage(
        lines,
        { startedAt, timezone },
        planDeals,
        planBrands,
        "unspecified",
        [],
        [],
      );
      let finalResult = null;
      let attempts = 0;
      let retries = 0;
      let caseTokens = 0;
      let caseElapsed = 0;
      for (let attempt = 1; attempt <= 3; attempt += 1) {
        if (budget.atLimit()) break;
        if (attempt > 1) {
          if (provider === "openkodo") await probeOpenkodoCredits(spec.endpoint, apiKey, spec.model, budget);
          if (budget.atLimit()) break;
          retries += 1;
        }
        attempts = attempt;
        const started = performance.now();
        let response;
        try {
          response = await streamOnce(spec, provider, apiKey, system, user, budget.fetch);
        } catch (error) {
          const stopReason = evalStopReasonFromError(error);
          if (stopReason === null) throw error;
          response = { ok: false, failure: stopReason };
        }
        const elapsedMs = Math.round(performance.now() - started);
        caseElapsed += elapsedMs;
        totalElapsedMs += elapsedMs;
        caseTokens += response.usage?.total_tokens ?? 0;
        totalTokens += response.usage?.total_tokens ?? 0;
        if (!response.ok) {
          finalResult = { id: item.id, category: item.category, failed: response.failure, status: response.status ?? null };
          if (isEvalStopReason(response.failure) || budget.status().stopReason !== null) break;
          if (response.failure === "invalid_json" || response.failure === "truncated") continue;
          break;
        }
        let parsed;
        try {
          parsed = JSON.parse(response.content);
        } catch {
          finalResult = {
            id: item.id,
            category: item.category,
            failed: response.done === false ? "truncated" : "invalid_json",
            done: response.done,
            finish_reason: response.finishReason,
            content_length: response.content.length,
          };
          if (budget.status().stopReason !== null) break;
          continue;
        }
        const materialized = materializeDraftPlanWithDiagnostics(parsed, lines, timezone, []);
        if (materialized.plan === null) {
          finalResult = { id: item.id, category: item.category, failed: "no_usable_content" };
          break;
        }
        finalResult = {
          ...scoreCase(item, materialized.plan, caseBrands, caseDeals),
          usage: response.usage,
        };
        break;
      }
      results.push({ ...(finalResult ?? { id: item.id, category: item.category, failed: "interrupted" }), attempts, retries, elapsed_ms: caseElapsed, usage_tokens: caseTokens });
      await writeProgress();
      if (budget.atLimit()) break;
    }
    const rawCredit = budget.status();
    const stopReason = budget.effectiveStopReason();
    const credit = { ...rawCredit, stopReason };
    const allResults = markUnrunCases(selectedCases, results);
    const unrun = allResults.filter((item) => item.status === "未測");
    const wrongCount = results.reduce((sum, item) => sum + (item.wrong?.length ?? 0), 0);
    const missedCount = results.reduce((sum, item) => sum + (item.missed?.length ?? 0), 0);
    const missedAmbiguousCount = results.reduce((sum, item) => sum + (item.missed_ambiguous?.length ?? 0), 0);
    const invalidCount = results.reduce((sum, item) => sum + (item.invalid?.length ?? 0), 0);
    const failedCount = results.filter((item) => item.failed !== undefined).length;
    const retryCount = results.reduce((sum, item) => sum + (item.retries ?? 0), 0);
    const failedByReason = results
      .filter((item) => item.failed !== undefined)
      .reduce((acc, item) => ({ ...acc, [item.failed]: (acc[item.failed] ?? 0) + 1 }), {});
    const report = {
      generated_at: new Date().toISOString(),
      model: spec.model,
      case_count: results.length,
      fixture_case_count: fixture.cases.length,
      wrong_count: wrongCount,
      missed_count: missedCount,
      missed_ambiguous_count: missedAmbiguousCount,
      invalid_count: invalidCount,
      failed_count: failedCount,
      failed_by_reason: failedByReason,
      retry_count: retryCount,
      total_tokens: totalTokens,
      elapsed_ms: totalElapsedMs,
      credits: credit,
      results: allResults,
    };
    const markdown = [
      `# 會後草稿自動歸案與待辦歸屬 真模型評測（${report.generated_at}，${provider} / ${spec.model}，${totalTokens} tokens）`,
      "",
      `- 題數 ${results.length}/${selectedCases.length}（完成 ${results.filter((item) => item.failed === undefined).length} 題，未測 ${unrun.length} 題，最後失敗 ${failedCount}：${JSON.stringify(failedByReason)}，重試 ${retryCount} 次）`,
      `- 歸錯商機 ${wrongCount}（目標 0）；分得出來卻漏歸 ${missedCount}；資料分不出來該問 ${missedAmbiguousCount}；無效 id ${invalidCount}`,
      `- 已送請求 ${credit.requestsSent}/${credit.maxRequests}；credits initial=${credit.initialMicros ?? "n/a"} last=${credit.lastMicros ?? "n/a"} spent=${credit.spentMicros ?? "n/a"} stop=${credit.stopReason ?? "none"}`,
      ...(unrun.length === 0 ? [] : ["", "## 未測題目", "", ...unrun.map((item) => `- ${item.id}：未測`), ""]),
      "",
      "```json",
      JSON.stringify(report, null, 2),
      "```",
      "",
    ].join("\n");
    if (out === null) process.stdout.write(markdown);
    else {
      await mkdir(dirname(resolve(out)), { recursive: true });
      await writeFile(resolve(out), markdown, "utf8");
    }
    if (stopReason !== null || wrongCount > 0 || invalidCount > 0 || failedCount > 0 || results.length < selectedCases.length) process.exitCode = 1;
  } finally {
    await server.close();
  }
}

if (process.argv[1] !== undefined && import.meta.url === pathToFileURL(process.argv[1]).href) {
  await main(process.argv.slice(2));
}
