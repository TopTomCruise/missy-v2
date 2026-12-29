#!/usr/bin/env node
/**
 * 票 #509：會後直接記推進、階段與預期成交日真模型評測（全虛構題庫）。
 * - 正式 prompt 路徑：draftSystemPrompt() 與 buildDraftUserMessage()，不複製 prompt。
 * - 金鑰只從環境變數 OPENKODO_API_KEY 讀；不寫入輸出。
 * - 一次只送一個請求、不重試；追蹤 x-openkodo-credits-remaining-micros，
 *   用掉四分之一立刻停、遇 429 立刻停。
 * 用法：OPENKODO_API_KEY=... node cloud/scripts/draftAutoEval.mjs [--out report.md]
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
const FIXTURE_PATH = resolve(CLOUD_ROOT, "scripts/fixtures/deal-direct-eval.json");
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

const STAGE_NAMES = {
  prospect: 1,
  proposal: 2,
  negotiation: 3,
  won: 4,
  lost: 5,
};

function canonical(value) {
  if (value === null || value === undefined) return null;
  if (typeof value !== "object") return value;
  if (Array.isArray(value)) return value.map(canonical);
  return Object.fromEntries(Object.keys(value).sort().map((key) => [key, canonical(value[key])]));
}

function sameJson(left, right) {
  return JSON.stringify(canonical(left)) === JSON.stringify(canonical(right));
}

function scoreCase(item, plan, _brands, _deals) {
  const expect = item.expect ?? {};
  const wrong = [];
  const missed = [];
  const actualProgress = (plan.progress ?? []).map((entry) => {
    let value = null;
    if (entry.valueJson !== null && entry.valueJson !== undefined) {
      try {
        value = JSON.parse(entry.valueJson);
      } catch {
        value = { invalid: entry.valueJson };
      }
    }
    return { itemId: entry.itemId, value, quote: entry.sourceRef?.excerpt ?? "" };
  });
  const expectedProgress = expect.progress ?? [];
  const used = new Set();
  for (const expected of expectedProgress) {
    const index = actualProgress.findIndex((entry, at) => !used.has(at) && entry.itemId === expected.itemId);
    if (index < 0) {
      missed.push(`推進缺 ${expected.itemId}`);
      continue;
    }
    used.add(index);
    if ("value" in expected && !sameJson(actualProgress[index].value, expected.value)) {
      wrong.push(`推進 ${expected.itemId} 值=${JSON.stringify(actualProgress[index].value)}，預期 ${JSON.stringify(expected.value)}`);
    }
  }
  actualProgress.forEach((entry, index) => {
    if (!used.has(index)) wrong.push(`多記推進 ${entry.itemId}=${JSON.stringify(entry.value)}「${entry.quote}」`);
  });

  const actualStage = plan.stage?.stage ?? null;
  const expectedStage = expect.stage === null || expect.stage === undefined ? null : (STAGE_NAMES[expect.stage] ?? null);
  if (actualStage !== expectedStage) {
    if (actualStage === null) missed.push(`階段缺 ${expect.stage}`);
    else if (expectedStage === null) wrong.push(`多記階段 ${actualStage}「${plan.stage?.sourceRef?.excerpt ?? ""}」`);
    else wrong.push(`階段=${actualStage}，預期 ${expectedStage}`);
  }

  const actualClose = plan.expectedClose?.date ?? null;
  const expectedClose = expect.expected_close ?? null;
  if (actualClose !== expectedClose) {
    if (actualClose === null) missed.push(`預期成交日缺 ${expectedClose}`);
    else if (expectedClose === null) wrong.push(`多記預期成交日 ${actualClose}「${plan.expectedClose?.sourceRef?.excerpt ?? ""}」`);
    else wrong.push(`預期成交日=${actualClose}，預期 ${expectedClose}`);
  }

  return {
    id: item.id,
    category: item.category,
    progress: actualProgress,
    stage: actualStage,
    stageQuote: plan.stage?.sourceRef?.excerpt ?? "",
    expectedClose: actualClose,
    closeQuote: plan.expectedClose?.sourceRef?.excerpt ?? "",
    wrong,
    missed,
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
    const falseCount = results.reduce((sum, item) => sum + (item.wrong?.length ?? 0), 0);
    const missedCount = results.reduce((sum, item) => sum + (item.missed?.length ?? 0), 0);
    const failedCount = results.filter((item) => item.failed !== undefined).length;
    const retryCount = results.reduce((sum, item) => sum + (item.retries ?? 0), 0);
    const failedByReason = results
      .filter((item) => item.failed !== undefined)
      .reduce((acc, item) => ({ ...acc, [item.failed]: (acc[item.failed] ?? 0) + 1 }), {});
    const categories = [...new Set(fixture.cases.map((item) => item.category))].map((category) => {
      const rows = results.filter((item) => item.category === category);
      return {
        category,
        cases: fixture.cases.filter((item) => item.category === category).length,
        completed: rows.filter((item) => item.failed === undefined).length,
        false_records: rows.reduce((sum, item) => sum + (item.wrong?.length ?? 0), 0),
        missed: rows.reduce((sum, item) => sum + (item.missed?.length ?? 0), 0),
      };
    });
    const report = {
      generated_at: new Date().toISOString(),
      model: spec.model,
      case_count: results.length,
      fixture_case_count: fixture.cases.length,
      false_count: falseCount,
      missed_count: missedCount,
      failed_count: failedCount,
      failed_by_reason: failedByReason,
      retry_count: retryCount,
      total_tokens: totalTokens,
      elapsed_ms: totalElapsedMs,
      credits: credit,
      categories,
      results: allResults,
    };
    const markdown = [
      `# 會後直接記推進、階段與預期成交日 真模型評測（${report.generated_at}，${provider} / ${spec.model}，${totalTokens} tokens）`,
      "",
      `- 題數 ${results.length}/${selectedCases.length}（完成 ${results.filter((item) => item.failed === undefined).length} 題，未測 ${unrun.length} 題，最後失敗 ${failedCount}：${JSON.stringify(failedByReason)}，重試 ${retryCount} 次）`,
      `- 誤記 ${falseCount}（目標 0）；漏記 ${missedCount}（另列）`,
      `- 已送請求 ${credit.requestsSent}/${credit.maxRequests}；credits initial=${credit.initialMicros ?? "n/a"} last=${credit.lastMicros ?? "n/a"} spent=${credit.spentMicros ?? "n/a"} stop=${credit.stopReason ?? "none"}`,
      ...(unrun.length === 0 ? [] : ["", "## 未測題目", "", ...unrun.map((item) => `- ${item.id}：未測`), ""]),
      "",
      "| 題組 | 題數 | 完成 | 誤記 | 漏記 |",
      "|---|---:|---:|---:|---:|",
      ...categories.map((row) => `| ${row.category} | ${row.cases} | ${row.completed} | ${row.false_records} | ${row.missed} |`),
      "",
      ...results.filter((item) => item.failed === undefined).flatMap((item) => [
        `- ${item.id}（${item.category}）：progress=${JSON.stringify(item.progress)} stage=${item.stage ?? "null"} close=${item.expectedClose ?? "null"}｜誤記=${item.wrong.length} 漏記=${item.missed.length}`,
        ...item.wrong.map((entry) => `  - 誤記：${entry}`),
        ...item.missed.map((entry) => `  - 漏記：${entry}`),
      ]),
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
    if (stopReason !== null || falseCount > 0 || failedCount > 0 || results.length < selectedCases.length) process.exitCode = 1;
  } finally {
    await server.close();
  }
}

if (process.argv[1] !== undefined && import.meta.url === pathToFileURL(process.argv[1]).href) {
  await main(process.argv.slice(2));
}
