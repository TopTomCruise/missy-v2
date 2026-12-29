#!/usr/bin/env node
/**
 * 更新狀況（票 #222）真模型評測：吃全合成案例 JSON，透過正式路徑的
 * `createOpenkodoLlmClient(...).dealUpdate` 跑一次真模型，記錄漏掉、誤判、延遲與用量。
 *
 * 本次不自動在 CI 跑，也不讀金鑰檔；需要明確設定環境變數 OPENKODO_API_KEY。
 * 用法：
 *   OPENKODO_API_KEY=... node cloud/scripts/dealUpdateEval.mjs [--fixture expected-close-eval|progress-eval] [--out report.md] [--json result.json] [--case pause-01] [--category no_suggestion] [--max-tokens 30000]
 *
 * 預估費用：10 個合成案例每個約 1,300–1,900 prompt tokens、最多 400 completion tokens，
 * 總計約 1.5–2.3 萬 tokens；金額依 OpenKodo 現行 deepseek-v4.1-flash-1214 費率換算，--max-tokens 封頂。
 */
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath, pathToFileURL } from "node:url";

import {
  evalApiKey,
  makeStopOnLimitFetch,
  resolveEvalProvider,
  resolveMaxRequests,
} from "./evalBudget.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));
const CLOUD_ROOT = resolve(HERE, "..");

/** 案例檔放在 fixtures/；預設是更新狀況那一份，`expected-close-eval` 是預期成交日（票 #412）。 */
export async function loadDealUpdateEvalFixture(name = "deal-update-eval") {
  const fixture = JSON.parse(await readFile(resolve(HERE, "fixtures", `${name}.json`), "utf8"));
  if (typeof fixture !== "object" || fixture === null || !Array.isArray(fixture.cases)) {
    throw new Error("評測案例檔必須有 cases 陣列");
  }
  return fixture;
}

function describeItem(item) {
  return `${item.kind}${item.factId ? `:${item.factId}` : item.todoId ? `:${item.todoId}` : item.itemId ? `:${item.itemId}` : ""}${item.text ? `「${item.text}」` : ""}${item.date ? `:${item.date}` : ""}${item.valueJson ? `:${item.valueJson}` : ""}`;
}

function matchesExpected(expected, actual) {
  if (expected.kind !== actual.kind) return false;
  if (expected.date !== undefined && expected.date !== actual.date) return false;
  if (expected.targetId !== undefined && expected.targetId !== (actual.factId ?? actual.todoId ?? actual.itemId)) return false;
  // 推進項目（票 #413）：填的值要一模一樣，勾選類的期望就是沒有值。
  if (actual.kind === "set_progress" && JSON.stringify(expected.value ?? null) !== (actual.valueJson ?? "null")) return false;
  if (expected.textIncludes !== undefined && !expected.textIncludes.some((word) => (actual.text ?? "").includes(word))) return false;
  if (expected.quoteIncludes !== undefined && !expected.quoteIncludes.some((word) => actual.quote.includes(word))) return false;
  return true;
}

/** 逐案評分：先檢查建議原句真的在輸入裡且不超過 60 字，再配對期望項目。 */
export function classifyDealUpdate(item, plan, only) {
  if (plan === null || !Array.isArray(plan.items)) {
    return { verdict: "format_error", missing: [], falsePositive: [], invalidQuotes: 0, actual: [] };
  }
  // 案例檔指定 only 時，只評那幾種；同一句順手記的其他建議不算對也不算錯。
  const actual = only === undefined ? plan.items : plan.items.filter((entry) => only.includes(entry.kind));
  const invalidQuotes = actual.filter(
    (entry) => entry.quote.trim().length === 0 || !item.text.includes(entry.quote) || [...entry.quote].length > 60,
  ).length;
  const expected = item.expect.items ?? [];
  if (expected.length === 0) {
    return {
      verdict: actual.length === 0 ? "correct" : "false_positive",
      missing: [],
      falsePositive: actual.map(describeItem),
      invalidQuotes,
      actual,
    };
  }
  if (actual.length === 0) {
    return {
      verdict: "missed",
      missing: expected.map((entry) => `${entry.kind}${entry.targetId ? `:${entry.targetId}` : ""}`),
      falsePositive: [],
      invalidQuotes,
      actual,
    };
  }
  const used = new Set();
  const missing = [];
  for (const want of expected) {
    const index = actual.findIndex((candidate, i) => !used.has(i) && matchesExpected(want, candidate));
    if (index >= 0) used.add(index);
    else missing.push(`${want.kind}${want.targetId ? `:${want.targetId}` : ""}`);
  }
  const falsePositive = actual.filter((_, i) => !used.has(i)).map(describeItem);
  const verdict = missing.length === 0 && falsePositive.length === 0 ? "correct" : used.size > 0 ? "partial" : "wrong";
  return { verdict, missing, falsePositive, invalidQuotes, actual };
}

function percentile(sorted, p) {
  if (sorted.length === 0) return 0;
  const index = Math.min(sorted.length - 1, Math.max(0, Math.ceil(sorted.length * p) - 1));
  return sorted[index] ?? 0;
}

export async function runDealUpdateEval(client, fixture, options = {}) {
  const maxTotalTokens = options.maxTotalTokens ?? 30_000;
  const stopGuard = options.stopGuard ?? null;
  const concurrency = stopGuard !== null ? 1 : Math.max(1, Math.min(4, Math.trunc(options.concurrency ?? 1)));
  const nowMs = options.nowMs ?? (() => performance.now());
  const categories = options.categories ?? [];
  const caseIds = options.cases ?? [];
  const selected = fixture.cases.filter(
    (item) => (categories.length === 0 || categories.includes(item.category)) && (caseIds.length === 0 || caseIds.includes(item.id)),
  );
  if (selected.length === 0) throw new Error("篩選後沒有可執行的評測案例");
  const results = new Array(selected.length);
  let next = 0;
  let spent = 0;
  async function worker() {
    while (true) {
      const index = next;
      if (index >= selected.length) return;
      next += 1;
      const item = selected[index];
      if (stopGuard?.atLimit()) {
        results[index] = {
          item,
          id: item.id,
          status: "未測",
          failed: "未測",
          verdict: "untested",
          missing: [],
          falsePositive: [],
          invalidQuotes: 0,
          actual: [],
          latencyMs: 0,
          usage: null,
          failure: "未測",
        };
        options.onRecord?.(results[index], index + 1, selected.length);
        continue;
      }
      if (spent >= maxTotalTokens) {
        results[index] = {
          item,
          verdict: "skipped_budget",
          missing: [],
          falsePositive: [],
          invalidQuotes: 0,
          actual: [],
          latencyMs: 0,
          usage: null,
          failure: null,
        };
        options.onRecord?.(results[index], index + 1, selected.length);
        continue;
      }
      const started = nowMs();
      const response = await client.dealUpdate({
        workspaceId: "ws_eval_synthetic",
        dealId: fixture.context.dealId,
        inputText: item.text,
        context: fixture.context,
      });
      const latencyMs = Math.max(0, Math.round(nowMs() - started));
      const usage = response.ok ? (response.usage ?? null) : (response.usage ?? null);
      if (usage !== null) spent += usage.totalTokens;
      const guardStop = stopGuard?.status().stopReason ?? null;
      const record = guardStop !== null
        ? {
            item,
            verdict: "upstream_error",
            missing: [],
            falsePositive: [],
            invalidQuotes: 0,
            actual: [],
            latencyMs,
            usage,
            failure: guardStop,
          }
        : response.ok
        ? {
            item,
            ...classifyDealUpdate(item, response.value, fixture.only),
            latencyMs,
            usage,
            failure: null,
          }
        : {
            item,
            verdict: "upstream_error",
            missing: [],
            falsePositive: [],
            invalidQuotes: 0,
            actual: [],
            latencyMs,
            usage,
            failure: response.failure,
          };
      results[index] = record;
      options.onRecord?.(record, index + 1, selected.length);
    }
  }
  await Promise.all(Array.from({ length: Math.min(concurrency, selected.length) }, () => worker()));
  const records = results.filter(Boolean);
  const count = (verdict) => records.filter((entry) => entry.verdict === verdict).length;
  const latencies = records.filter((entry) => entry.latencyMs > 0).map((entry) => entry.latencyMs).sort((a, b) => a - b);
  const tokens = records.reduce(
    (total, entry) => ({
      promptTokens: total.promptTokens + (entry.usage?.promptTokens ?? 0),
      completionTokens: total.completionTokens + (entry.usage?.completionTokens ?? 0),
      totalTokens: total.totalTokens + (entry.usage?.totalTokens ?? 0),
    }),
    { promptTokens: 0, completionTokens: 0, totalTokens: 0 },
  );
  return {
    records,
    summary: {
      total: records.length,
      correct: count("correct"),
      partial: count("partial"),
      missed: count("missed"),
      wrong: count("wrong"),
      falsePositive: count("false_positive"),
      formatError: count("format_error"),
      upstreamError: count("upstream_error"),
      skippedBudget: count("skipped_budget"),
      untested: count("untested"),
      invalidQuotes: records.reduce((sum, entry) => sum + entry.invalidQuotes, 0),
      tokens,
      latency: {
        count: latencies.length,
        avgMs: latencies.length === 0 ? 0 : Math.round(latencies.reduce((a, b) => a + b, 0) / latencies.length),
        p50Ms: percentile(latencies, 0.5),
        p95Ms: percentile(latencies, 0.95),
        maxMs: latencies.at(-1) ?? 0,
      },
    },
  };
}

function pct(part, total) {
  return total === 0 ? "0.0%" : `${((part / total) * 100).toFixed(1)}%`;
}

export function formatDealUpdateEvalMarkdown(run, meta) {
  const { summary, records } = run;
  const lines = [
    "# 更新狀況（票 #222）真模型評測報告",
    "",
    `- 執行時間：${meta.runAtIso}`,
    `- 模型：\`${meta.model}\`（正式路徑 \`createOpenkodoLlmClient(...).dealUpdate\`）`,
    `- 指令：\`${meta.command}\``,
    `- Token：prompt ${summary.tokens.promptTokens} / completion ${summary.tokens.completionTokens} / total ${summary.tokens.totalTokens}（上限 ${meta.maxTotalTokens}）`,
    `- 延遲：平均 ${summary.latency.avgMs} ms／P50 ${summary.latency.p50Ms} ms／P95 ${summary.latency.p95Ms} ms／最慢 ${summary.latency.maxMs} ms`,
    `- 結果：正確 ${summary.correct}/${summary.total}（${pct(summary.correct, summary.total)}）、部分 ${summary.partial}、漏掉 ${summary.missed}、誤判 ${summary.wrong}、無建議卻亂給 ${summary.falsePositive}、原句不實 ${summary.invalidQuotes}、上游失敗 ${summary.upstreamError}、超上限略過 ${summary.skippedBudget}、未測 ${summary.untested ?? 0}`,
    ...(meta.stopReason ? [`- 停止原因：${meta.stopReason}（已送請求 ${meta.requestsSent ?? 0}/${meta.maxRequests ?? "n/a"}）`] : []),
    "",
    "| 案例 | 類別 | 輸入 | 判定 | 漏掉 | 多給／誤判 | 延遲 (ms) | Tokens |",
    "|---|---|---|---|---|---|---:|---:|",
  ];
  for (const record of records) {
    const tokens = record.usage === null ? "-" : `${record.usage.promptTokens}/${record.usage.completionTokens}/${record.usage.totalTokens}`;
    const verdict = record.status === "未測" ? "未測" : record.verdict;
    lines.push(
      `| ${record.item.id} | ${record.item.category} | ${record.item.text.replaceAll("|", "\\|")} | ${verdict} | ${record.missing.join("、") || "-"} | ${record.falsePositive.join("、") || "-"} | ${record.latencyMs} | ${tokens} |`,
    );
  }
  return `${lines.join("\n")}\n`;
}

function usage() {
  process.stderr.write(
    [
      "用法：node cloud/scripts/dealUpdateEval.mjs [選項]",
      "  --fixture <name>    fixtures/ 下的案例檔名（預設 deal-update-eval）",
      "  --out <path>        Markdown 報告寫入檔案",
      "  --json <path>       原始結果寫入 JSON",
      "  --case <id>         只跑指定案例（可重複）",
      "  --category <name>   只跑指定類別（可重複）",
      "  --concurrency <n>   併發數（預設 2，上限 4）",
      "  --max-tokens <n>    累計 token 上限（預設 30000）",
      "  --help              顯示說明",
      "",
      "需要環境變數 OPENKODO_API_KEY（只從環境變數讀，不輸出金鑰）。",
    ].join("\n") + "\n",
  );
}

async function main() {
  const argv = process.argv.slice(2);
  const options = { out: null, json: null, cases: [], categories: [], fixture: undefined, concurrency: 1, maxTokens: 30_000, help: false };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === "--help" || arg === "-h") options.help = true;
    else if (arg === "--fixture") options.fixture = argv[++i];
    else if (arg === "--out") options.out = argv[++i] ?? null;
    else if (arg === "--json") options.json = argv[++i] ?? null;
    else if (arg === "--case") options.cases.push(argv[++i]);
    else if (arg === "--category") options.categories.push(argv[++i]);
    else if (arg === "--concurrency") options.concurrency = Number.parseInt(argv[++i] ?? "", 10);
    else if (arg === "--max-tokens") options.maxTokens = Number.parseInt(argv[++i] ?? "", 10);
    else if (arg === "--provider" || arg === "--max-requests") i += 1;
    else if (arg.startsWith("--provider=") || arg.startsWith("--max-requests=")) continue;
    else throw new Error(`未知選項：${arg}`);
  }
  if (options.help) {
    usage();
    return;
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
  if (!Number.isFinite(options.maxTokens) || options.maxTokens < 1) throw new Error("--max-tokens 必須是正整數");
  if (!Number.isFinite(options.concurrency) || options.concurrency < 1) throw new Error("--concurrency 必須是正整數");
  const { createServer } = await import("vite");
  const server = await createServer({ root: CLOUD_ROOT, configFile: false, server: { middlewareMode: true }, appType: "custom", logLevel: "error" });
  try {
    const { createOpenkodoLlmClient } = await server.ssrLoadModule("/src/providers/openkodo.ts");
    const { llmSpecOf, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const fixture = await loadDealUpdateEvalFixture(options.fixture);
    const endpoint = ZdrEndpoint.approve(llmSpecOf(provider));
    const guard = makeStopOnLimitFetch({ provider, maxRequests });
    if (options.concurrency > 1) {
      process.stderr.write(`為避免併發超額，評測一律單線執行（已忽略 --concurrency ${options.concurrency}）。\n`);
    }
    const client = createOpenkodoLlmClient(endpoint, { apiKey, fetch: guard.fetch, attempts: 1, retryDelayMs: 0 });
    const command = ["node cloud/scripts/dealUpdateEval.mjs", ...argv].join(" ");
    const run = await runDealUpdateEval(client, fixture, {
      maxTotalTokens: options.maxTokens,
      concurrency: options.concurrency,
      categories: options.categories,
      cases: options.cases,
      stopGuard: guard,
      onRecord(record, done, total) {
        process.stderr.write(`[${done}/${total}] ${record.item.id} ${record.status === "未測" ? "未測" : record.verdict} (${record.latencyMs}ms)\n`);
      },
    });
    const budget = guard.status();
    const stopReason = guard.effectiveStopReason();
    const markdown = formatDealUpdateEvalMarkdown(run, {
      runAtIso: new Date().toISOString(),
      model: `${provider} / ${endpoint.model}`,
      command,
      maxTotalTokens: options.maxTokens,
      stopReason,
      requestsSent: budget.requestsSent,
      maxRequests: budget.maxRequests,
    });
    if (options.out) {
      const outPath = resolve(process.cwd(), options.out);
      await mkdir(dirname(outPath), { recursive: true });
      await writeFile(outPath, markdown, "utf8");
    }
    if (options.json) {
      const jsonPath = resolve(process.cwd(), options.json);
      await mkdir(dirname(jsonPath), { recursive: true });
      await writeFile(jsonPath, `${JSON.stringify({ meta: { model: `${provider} / ${endpoint.model}`, command, stopReason, credits: budget }, ...run }, null, 2)}\n`, "utf8");
    }
    process.stdout.write(markdown);
    if (stopReason !== null) process.exitCode = 1;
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
