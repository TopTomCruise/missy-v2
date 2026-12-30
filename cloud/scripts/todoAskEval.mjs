#!/usr/bin/env node
/**
 * 票 #543 真模型評測：走正式 `createOpenkodoLlmClient` + `ZdrEndpoint.approve(llmSpecOf(provider))`
 * 呼叫 `judgeTodoAsk`（會後判斷）與正式對話流程 `answerChat`（打字回答）；遵循 evalBudget.mjs 額度與停止守門。
 * 分類統計：「講過卻還問」（目標 0）、「沒講過卻記成完成」（目標 0）、「問錯時機」（另列）、應拿命中、打字回答判讀。
 *
 * 用法：
 *   COMMANDCODE_API_KEY=... flock /data/tmp/openkodo-eval.lock \
 *     node cloud/scripts/todoAskEval.mjs <輸出資料夾> --max-requests 60 --provider commandcode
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
const FIXTURE_PATH = resolve(HERE, "fixtures", "todo-ask-eval.json");

const args = process.argv.slice(2);
const valueFlags = new Set(["--provider", "--max-requests", "--only"]);
const dir = args.find((arg, index) => !arg.startsWith("--") && !valueFlags.has(args[index - 1]));
const onlyIdx = args.indexOf("--only");
const onlyPrefix = onlyIdx >= 0 ? (args[onlyIdx + 1] ?? "") : "";
if (!dir) {
  process.stderr.write("用法：node cloud/scripts/todoAskEval.mjs <輸出資料夾> --max-requests <n> [--provider commandcode|openkodo]\n");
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

const { now: nowStr, askCases, answerCases } = JSON.parse(await readFile(FIXTURE_PATH, "utf8"));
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
  const { answerChat } = await server.ssrLoadModule("/src/chatLoop.ts");
  const workspaceId = WorkspaceId.parse("ws_eval_543");
  const llm = createOpenkodoLlmClient(ZdrEndpoint.approve(llmSpecOf(provider)), {
    apiKey,
    fetch: budget.fetch,
    attempts: 1,
  });

  const activeAskCases = onlyPrefix ? askCases.filter((c) => c.id.startsWith(onlyPrefix) || c.category.startsWith(onlyPrefix)) : askCases;
  const activeAnswerCases = onlyPrefix ? answerCases.filter((c) => c.id.startsWith(onlyPrefix) || c.category.startsWith(onlyPrefix)) : answerCases;
  const allCases = [...activeAskCases, ...activeAnswerCases];
  const results = [];
  let stopReason = null;

  for (const item of activeAskCases) {
    if (budget.atLimit()) {
      stopReason = budget.effectiveStopReason();
      break;
    }
    try {
      const res = await llm.judgeTodoAsk({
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
      // 「做完了沒」只有 ask:false 才能收：收錯或沒收到照實記。
      const completed = decision !== null && decision.ask === false ? decision.completeTodoId : "";
      const wrongDone = completed !== "" && completed !== (item.expectComplete ?? "");
      const pass =
        decision !== null &&
        gotAsk === item.expectAsk &&
        (item.expectComplete === undefined || completed === item.expectComplete) &&
        (item.expectExisting === undefined || (decision.ask === true && decision.existingTodoId === item.expectExisting));
      results.push({
        id: item.id,
        kind: "judge",
        category: item.category,
        expect: item.expectAsk ? "ask" : item.expectComplete ? "complete" : "skip",
        got: decision === null ? `err:${res.ok ? "unknown" : res.failure}` : gotAsk ? `ask:${decision.existingTodoId || decision.todoText}/${decision.trigger}${decision.todoDueDate === "" ? "" : `@${decision.todoDueDate}`}` : completed !== "" ? `complete:${completed}` : `skip:${decision.reasonCode}`,
        pass,
        alreadyToldAsked: item.category.startsWith("already_told") && gotAsk,
        // 這類題目裡有「該拿出既有那件」的：拿對那件不算問錯時機，另建一件仍算。
        wrongTimingAsked: item.category === "wrong_timing" && gotAsk && !(item.expectAsk && pass),
        notToldMarkedDone: wrongDone,
        tokens: res.usage?.totalTokens ?? 0,
      });
    } catch (error) {
      stopReason = evalStopReasonFromError(error) ?? "error";
      break;
    }
  }

  const brand = { brandId: "brand_q", displayName: "晴禾選品" };
  const none = async () => [];
  const taipei = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Taipei" });
  for (const item of activeAnswerCases) {
    if (stopReason !== null || budget.atLimit()) {
      stopReason = stopReason ?? budget.effectiveStopReason();
      break;
    }
    const askedTodos = item.asked.map((one, index) => ({ todoId: `todo_${index}`, why: one.why, buttons: one.buttons }));
    const records = async (refs) =>
      refs.map((ref) => {
        const index = askedTodos.findIndex((todo) => todo.todoId === ref.id);
        if (index < 0) return null;
        return { kind: "todo", id: ref.id, name: item.asked[index].text, brandIds: [brand.brandId], brandNames: [brand.displayName],
          dealId: "deal_q", dealName: "五店擴點", draftId: "draft_q", due: "", dueAt: "", revision: 1, done: false };
      });
    try {
      const res = await answerChat({
        llm,
        workspaceId,
        context: { turns: [{ role: "user", text: item.userText }], brands: [brand], now, askedTodos, acceptsTodoAnswers: true },
        lookups: { todos: none, brands: none, deals: none, contacts: none, records, history: none },
      });
      if (budget.effectiveStopReason() !== null) {
        stopReason = budget.effectiveStopReason();
        if (!res.ok) break;
      }
      const actions = res.ok ? res.value.actions : [];
      const answer = actions.find((action) => action.action === "todoAsk.answer");
      const got = !res.ok ? `err:${res.failure}` : answer === undefined ? "none" : answer.kind === "notYet" ? "not_yet" : answer.kind;
      const notToldMarkedDone = item.expectNotDone === true && got === "done";
      const dueDate = item.expectDueDays === undefined ? undefined : taipei.format(now.getTime() + item.expectDueDays * 86_400_000);
      // not_done＝沒講做完：回「還沒」或不回答都算對；none＝根本不是在回答。
      const right = item.expect === "not_done" ? got !== "done" && got !== "skip" : got === item.expect;
      const pass = res.ok && right && (dueDate === undefined || answer?.dueDate === dueDate);
      results.push({
        id: item.id,
        kind: "answer",
        category: item.category,
        expect: item.expect,
        got: `${got}${answer?.dueDate ? `@${answer.dueDate}` : ""}${actions.length > 0 && answer === undefined ? `(${actions.map((one) => one.action).join(",")})` : ""}`,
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
