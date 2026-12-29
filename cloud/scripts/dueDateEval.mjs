#!/usr/bin/env node
/**
 * 真模型讀改期限說法評測（預設不在 CI 跑，需要明確指令與環境變數 OPENKODO_API_KEY）。
 *
 * 透過 Vite ssrLoadModule 直接載入正式路徑的 `createOpenkodoLlmClient(...).todoReply`，
 * 不複製 prompt、不另寫模型呼叫，之後改 prompt 或換模型可直接重跑比對。
 *
 * 用法：
 *   node cloud/scripts/dueDateEval.mjs [--out report.md] [--json results.json] [--category relative] [--case rel-01] [--concurrency 3] [--max-tokens 200000]
 *
 * 金鑰只從環境變數 OPENKODO_API_KEY 讀取，絕不印出或寫入任何檔案。
 */
import { mkdir, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";

import { createServer } from "vite";

import {
  evalApiKey,
  makeStopOnLimitFetch,
  resolveEvalProvider,
  resolveMaxRequests,
} from "./evalBudget.mjs";

const CLOUD_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");

function usage() {
  process.stderr.write(
    [
      "用法：node cloud/scripts/dueDateEval.mjs [選項]",
      "  --out <path>          將 Markdown 報告寫入檔案",
      "  --json <path>         將原始評測結果寫入 JSON 檔案",
      "  --category <name>     只跑指定類別（可重複指定）",
      "  --case <id>           只跑指定案例 id（可重複指定）",
      "  --concurrency <n>     併發請求數（預設 3，上限 8）",
      "  --max-tokens <n>      累計 token 上限（預設 200000）",
      "  --help                顯示說明",
      "",
      "需要設定環境變數 OPENKODO_API_KEY（不讀金鑰檔、不輸出金鑰）。",
    ].join("\n") + "\n",
  );
}

function parseArgs(argv) {
  const options = {
    out: null,
    json: null,
    categories: [],
    cases: [],
    concurrency: 1,
    maxTokens: 200_000,
    help: false,
  };
  for (let index = 0; index < argv.length; index++) {
    const arg = argv[index];
    if (arg === "--help" || arg === "-h") {
      options.help = true;
    } else if (arg === "--out") {
      options.out = argv[++index] ?? null;
    } else if (arg === "--json") {
      options.json = argv[++index] ?? null;
    } else if (arg === "--category") {
      const value = argv[++index];
      if (value) options.categories.push(value);
    } else if (arg === "--case") {
      const value = argv[++index];
      if (value) options.cases.push(value);
    } else if (arg === "--concurrency") {
      const value = Number.parseInt(argv[++index] ?? "", 10);
      if (!Number.isFinite(value) || value < 1) throw new Error("--concurrency 必須是正整數");
      options.concurrency = value;
    } else if (arg === "--max-tokens") {
      const value = Number.parseInt(argv[++index] ?? "", 10);
      if (!Number.isFinite(value) || value < 1) throw new Error("--max-tokens 必須是正整數");
      options.maxTokens = value;
    } else if (arg === "--provider" || arg === "--max-requests") {
      index += 1;
    } else if (arg.startsWith("--provider=") || arg.startsWith("--max-requests=")) {
      continue;
    } else {
      throw new Error(`未知選項：${arg}`);
    }
  }
  return options;
}

async function main() {
  const argv = process.argv.slice(2);
  const options = parseArgs(argv);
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

  const server = await createServer({
    root: CLOUD_ROOT,
    configFile: false,
    server: { middlewareMode: true },
    appType: "custom",
    logLevel: "error",
  });

  try {
    const { createOpenkodoLlmClient } = await server.ssrLoadModule("/src/providers/openkodo.ts");
    const { llmSpecOf, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const {
      DUE_DATE_EVAL_CASES,
      formatEvalMarkdown,
      runDueDateEval,
      verdictLabel,
    } = await server.ssrLoadModule("/test/due-date-eval.ts");

    const endpoint = ZdrEndpoint.approve(llmSpecOf(provider));

    let selected = [...DUE_DATE_EVAL_CASES];
    if (options.categories.length > 0) {
      const allowed = new Set(options.categories);
      selected = selected.filter((item) => allowed.has(item.category));
    }
    if (options.cases.length > 0) {
      const allowed = new Set(options.cases);
      selected = selected.filter((item) => allowed.has(item.id));
    }
    if (selected.length === 0) {
      throw new Error("篩選後沒有可執行的評測案例");
    }

    const guard = makeStopOnLimitFetch({ provider, maxRequests });
    if (options.concurrency > 1) {
      process.stderr.write(`為避免併發超額，評測一律單線執行（已忽略 --concurrency ${options.concurrency}）。\n`);
    }
    const effectiveConcurrency = 1;
    const rawClient = createOpenkodoLlmClient(endpoint, { apiKey, fetch: guard.fetch, attempts: 1, retryDelayMs: 0 });
    const unrunIds = new Set();
    const stoppedFailureById = new Map();
    const client = {
      ...rawClient,
      async todoReply(request) {
        if (guard.atLimit()) {
          unrunIds.add(request.todoId.replace(/^todo_eval_/, ""));
          return { ok: false, failure: "untested" };
        }
        const response = await rawClient.todoReply(request);
        const stop = guard.status().stopReason;
        if (stop !== null) stoppedFailureById.set(request.todoId.replace(/^todo_eval_/, ""), stop);
        return response;
      },
    };
    const command = ["node cloud/scripts/dueDateEval.mjs", ...argv].join(" ");
    process.stderr.write(
      `開始評測：${selected.length} 句｜模型 ${provider} / ${endpoint.model}｜併發 ${effectiveConcurrency}｜token 上限 ${options.maxTokens}｜請求上限 ${maxRequests}\n`,
    );

    const run = await runDueDateEval(client, selected, {
      concurrency: effectiveConcurrency,
      maxTotalTokens: options.maxTokens,
      onRecord(record, done, total) {
        const tokens = record.usage ? record.usage.totalTokens : 0;
        const label = unrunIds.has(record.item.id) ? "未測" : verdictLabel(record.verdict);
        process.stderr.write(
          `[${String(done).padStart(2, "0")}/${total}] ${record.item.id} ${label} (${record.latencyMs}ms, ${tokens} tok) | "${record.item.replyText}" -> ${unrunIds.has(record.item.id) ? "未測" : record.actual}\n`,
        );
      },
    });
    const budget = guard.status();
    const stopReason = guard.effectiveStopReason();
    const normalizedRecords = run.records.map((record) => {
      if (unrunIds.has(record.item.id)) return { ...record, status: "未測", failed: "未測", actual: "未測" };
      const stopped = stoppedFailureById.get(record.item.id);
      if (stopped !== undefined) return { ...record, failed: stopped, failureCode: stopped };
      return record;
    });
    const unrunList = normalizedRecords.filter((record) => record.status === "未測");

    const markdown = [
      formatEvalMarkdown(run, {
        runAtIso: new Date().toISOString(),
        model: `${provider} / ${endpoint.model}`,
        endpoint: endpoint.endpoint,
        command,
        maxTotalTokens: options.maxTokens,
      }),
      `- 已送請求：${budget.requestsSent}/${budget.maxRequests}；未測：${unrunList.length}${stopReason === null ? "" : `（停止原因：${stopReason}）`}`,
      ...(unrunList.length === 0 ? [] : ["", "## 未測題目", "", ...unrunList.map((item) => `- ${item.item.id}：未測`), ""]),
    ].join("\n");

    if (options.out !== null) {
      const outPath = resolve(process.cwd(), options.out);
      await mkdir(dirname(outPath), { recursive: true });
      await writeFile(outPath, markdown, "utf8");
      process.stderr.write(`已寫入 Markdown 報告：${outPath}\n`);
    }
    if (options.json !== null) {
      const jsonPath = resolve(process.cwd(), options.json);
      await mkdir(dirname(jsonPath), { recursive: true });
      await writeFile(
        jsonPath,
        `${JSON.stringify({ meta: { model: `${provider} / ${endpoint.model}`, endpoint: endpoint.endpoint, command, stopReason, credits: budget }, ...run, records: normalizedRecords }, null, 2)}\n`,
        "utf8",
      );
      process.stderr.write(`已寫入 JSON 結果：${jsonPath}\n`);
    }

    process.stdout.write(markdown);
    if (stopReason !== null) process.exitCode = 1;
  } finally {
    await server.close();
  }
}

main().catch((error) => {
  process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
  process.exitCode = 1;
});
