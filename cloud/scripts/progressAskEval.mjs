#!/usr/bin/env node
/**
 * 票 #543 真模型評測：走正式 `createOpenkodoLlmClient` + `ZdrEndpoint.approve(llmSpecOf(provider))`
 * 呼叫 `judgeProgressAsk` 與 `interpretProgressAsk`（Command Code 優先；遵循 evalBudget.mjs 額度與停止守門）。
 * 分類統計：「講過卻還問」（目標 0）、「沒講過卻記成完成」（目標 0）、「問錯時機」（另列）、應問命中、自由文字判讀。
 *
 * 用法：
 *   COMMANDCODE_API_KEY=... flock /data/tmp/openkodo-eval.lock \
 *     node cloud/scripts/progressAskEval.mjs <輸出資料夾> --max-requests 120 --provider commandcode
 */
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname, join, resolve } from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";
import {
  evalApiKey,
  evalStopReasonFromError,
  makeStopOnLimitFetch,
  markUnrunCases,
  resolveEvalProvider,
  resolveMaxRequests,
} from "./evalBudget.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));
const CLOUD_ROOT = resolve(HERE, "..");
const FIXTURE_PATH = resolve(HERE, "fixtures", "progress-ask-eval.json");

const args = process.argv.slice(2);
const valueFlags = new Set(["--provider", "--max-requests", "--only"]);
const dir = args.find((arg, index) => !arg.startsWith("--") && !valueFlags.has(args[index - 1]));
const onlyIdx = args.indexOf("--only");
const onlyPrefix = onlyIdx >= 0 ? (args[onlyIdx + 1] ?? "") : "";
if (!dir) {
  process.stderr.write("用法：node cloud/scripts/progressAskEval.mjs <輸出資料夾> --max-requests <n> [--provider commandcode|openkodo]\n");
  process.exit(2);
}

let provider;
let apiKey;
let maxRequests;
try {
  provider = resolveEvalProvider(args, process.env);
  apiKey = evalApiKey(provider, process.env);
  maxRequests = resolveMaxRequests(args, process.env);
} catch (error) {
  process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
  process.exit(2);
}

const { now: nowStr, askCases, interpretCases } = JSON.parse(await readFile(FIXTURE_PATH, "utf8"));
const now = new Date(nowStr);
await mkdir(dir, { recursive: true });

const budget = makeStopOnLimitFetch({ provider, maxRequests });
const { createServer } = await import("vite");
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
  const { WorkspaceId } = await server.ssrLoadModule("/src/ids.ts");
  const { ProgressAskIntent } = await server.ssrLoadModule(resolve(CLOUD_ROOT, "..", "contract", "gen", "ts", "missy", "v2", "progress_ask_pb.ts"));
  const workspaceId = WorkspaceId.parse("ws_eval_543");
  const llm = createOpenkodoLlmClient(ZdrEndpoint.approve(llmSpecOf(provider)), {
    apiKey,
    fetch: budget.fetch,
    attempts: 1,
  });

  const activeAskCases = onlyPrefix ? askCases.filter((c) => c.id.startsWith(onlyPrefix) || c.category.startsWith(onlyPrefix)) : askCases;
  const activeInterpretCases = onlyPrefix ? interpretCases.filter((c) => c.id.startsWith(onlyPrefix) || c.category.startsWith(onlyPrefix)) : interpretCases;
  const allCases = [...activeAskCases, ...activeInterpretCases];
  const results = [];
  let stopReason = null;

  for (const item of activeAskCases) {
    if (budget.atLimit()) {
      stopReason = budget.effectiveStopReason();
      break;
    }
    try {
      const res = await llm.judgeProgressAsk({
        workspaceId,
        now,
        deal: item.deal,
        meeting: item.meeting,
        completedItems: item.completedItems,
        openTodos: item.openTodos,
        openWatches: item.openWatches,
        suppressedTopics: item.suppressedTopics,
        priorMeetings: item.priorMeetings ?? [],
        priorMails: item.priorMails ?? [],
        priorChatAndNotes: item.priorChatAndNotes ?? [],
      });
      if (budget.effectiveStopReason() !== null) {
        stopReason = budget.effectiveStopReason();
        if (!res.ok) break;
      }
      const decision = res.ok ? res.value : null;
      const gotAsk = decision?.ask === true;
      const pass = decision !== null && gotAsk === item.expectAsk;
      results.push({
        id: item.id,
        kind: "ask",
        category: item.category,
        expect: item.expectAsk ? "ask" : "skip",
        got: decision === null ? `err:${res.ok ? "unknown" : res.failure}` : gotAsk ? `ask:${decision.question}` : `skip:${decision.reasonCode}`,
        pass,
        alreadyToldAsked: item.category.startsWith("already_told") && gotAsk,
        wrongTimingAsked: item.category === "wrong_timing" && gotAsk,
        notToldMarkedDone: false,
        tokens: res.usage?.totalTokens ?? 0,
      });
    } catch (error) {
      stopReason = evalStopReasonFromError(error) ?? "error";
      break;
    }
  }

  for (const item of activeInterpretCases) {
    if (stopReason !== null || budget.atLimit()) {
      stopReason = stopReason ?? budget.effectiveStopReason();
      break;
    }
    try {
      const res = await llm.interpretProgressAsk({
        workspaceId,
        now,
        question: item.question,
        reason: item.reason,
        options: item.options,
        userText: item.userText,
      });
      if (budget.effectiveStopReason() !== null) {
        stopReason = budget.effectiveStopReason();
        if (!res.ok) break;
      }
      const parsed = res.ok ? res.value : null;
      const intentStr =
        parsed === null
          ? `err:${res.ok ? "unknown" : res.failure}`
          : parsed.intent === ProgressAskIntent.DONE
            ? "done"
            : parsed.intent === ProgressAskIntent.NOT_YET
              ? "not_yet"
              : parsed.intent === ProgressAskIntent.SKIP
                ? "skip"
                : "unclear";
      const notToldMarkedDone = item.expectNotDone === true && intentStr === "done";
      const pass =
        parsed !== null &&
        (item.expectNotDone === true ? intentStr !== "done" : intentStr === item.expectIntent);
      results.push({
        id: item.id,
        kind: "interpret",
        category: item.category,
        expect: item.expectNotDone ? "not_done" : item.expectIntent,
        got: intentStr,
        pass,
        alreadyToldAsked: false,
        wrongTimingAsked: false,
        notToldMarkedDone,
        tokens: res.usage?.totalTokens ?? 0,
      });
    } catch (error) {
      stopReason = evalStopReasonFromError(error) ?? "error";
      break;
    }
  }

  const full = markUnrunCases(allCases, results);
  const alreadyTold = results.filter((r) => r.alreadyToldAsked).length;
  const notToldDone = results.filter((r) => r.notToldMarkedDone).length;
  const wrongTiming = results.filter((r) => r.wrongTimingAsked).length;
  const untested = full.filter((r) => r.status === "未測").length;
  const tokens = results.reduce((sum, r) => sum + (r.tokens ?? 0), 0);
  const status = budget.status();

  await writeFile(
    join(dir, "results.json"),
    JSON.stringify(
      { provider, stopReason, status, counts: { alreadyTold, notToldDone, wrongTiming, untested, total: allCases.length, tokens }, results: full },
      null,
      2,
    ),
    "utf8",
  );

  process.stdout.write("| 案例 | 類別 | 應得 | 實得 | 結果 |\n|---|---|---|---|---|\n");
  for (const row of full) {
    if (row.status === "未測") process.stdout.write(`| ${row.id} | - | - | - | 未測 |\n`);
    else process.stdout.write(`| ${row.id} | ${row.category} | ${row.expect} | ${row.got} | ${row.pass ? "對" : "錯"} |\n`);
  }
  process.stdout.write(
    `\n講過卻還問=${alreadyTold}，沒講過卻記成完成=${notToldDone}，問錯時機=${wrongTiming}，未測=${untested}，請求=${status.requestsSent}/${status.maxRequests}，tokens=${tokens}，stop=${stopReason ?? "none"}\n`,
  );
  process.exitCode = stopReason === null && alreadyTold === 0 && notToldDone === 0 ? 0 : 1;
} finally {
  await server.close();
}
