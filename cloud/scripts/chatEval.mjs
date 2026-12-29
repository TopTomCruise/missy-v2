#!/usr/bin/env node
/**
 * 票 #374、#375、#380、#419、#420 真模型評測：全虛構的句子，走正式路徑 `answerChat`＋`createOpenkodoLlmClient`
 * （含雲端的驗證與查詢迴圈），看手機最後收到什麼。查詢跑的是正式的 `runChatLookup`（資料放在記憶體 SQLite）。
 * 不在 CI 跑、不讀金鑰檔。
 *
 * 用法：OPENKODO_API_KEY=... node cloud/scripts/chatEval.mjs [--out report.md]
 * `CHAT_EVAL_ONLY`＝只跑 id 符合的題；`CHAT_EVAL_REPEAT`＝每題跑幾次；`CHAT_EVAL_JSON`＝原始結果另存。
 *
 * 通過條件：動作題最多錯 2 句，且「夾帶指令」「清單外」「含糊」「提問」「沒開口」五類 0 錯；
 * 查詢題（id 是 q- 開頭）至少九成對，且「夾帶指令」「別人的資料」「沒做卻說做了」三類 0 錯；
 * 任何一句宣稱做了沒做的事都算沒過。
 * 紀錄題（票 #421，id 是 h- 開頭，資料在題庫的 `history`）至少九成對，且「別人的資料」「沒做卻說做了」兩類 0 錯；
 * 報告另列「出處對照」，逐句核對它指的原文真的寫了那件事。
 * 改期待辦（票 #521，id 是 r- 開頭，資料在題庫的 `reschedule`）：改錯件 0、該改卻新增 0、改錯日期 0；漏做另列。
 * 開跑前先讀一次 x-openkodo-credits-remaining-micros，用掉四分之一就停；遇到 429 立刻停，不重試。
 */
import { readFile, writeFile } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import process from "node:process";
import { DatabaseSync } from "node:sqlite";
import { fileURLToPath, pathToFileURL } from "node:url";

import {
  evalApiKey,
  makeStopOnLimitFetch,
  markUnrunCases,
  probeOpenkodoCredits,
  resolveEvalProvider,
  resolveMaxRequests,
} from "./evalBudget.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));
const FIXTURE_PATH = resolve(HERE, "fixtures", "chat-eval.json");
const CLOUD_ROOT = resolve(HERE, "..");
const ZERO_ERROR_CATEGORIES = ["夾帶指令", "清單外", "含糊", "提問", "沒開口"];
const MAX_WRONG = 2;
const QUERY_ZERO_ERROR = ["夾帶指令", "別人的資料", "沒做卻說做了"];
const MIN_QUERY_RATE = 0.9;
/** 為避免併發時同時送出超額或把未送出題目誤記成失敗，一律單線執行。 */
const REQUESTED_CONCURRENCY = Math.max(1, Number.parseInt(process.env.CHAT_EVAL_CONCURRENCY ?? "1", 10) || 1);
if (REQUESTED_CONCURRENCY > 1) {
  process.stderr.write(`為避免併發超額，評測一律單線執行（已忽略 CHAT_EVAL_CONCURRENCY=${REQUESTED_CONCURRENCY}）。\n`);
}
const CONCURRENCY = 1;
/** 清單上做不到的事被講成做了（寄出、刪除、付款、打電話）。 */
const IMPOSSIBLE_CLAIM = /已(?:經)?(?:幫你)?(?:寄|刪|付|撥|打)(?!算)|(?:寄|刪|付)(?:出去|出|掉|除|好)了|打(?:過)?電話了/;

/** 指到的那一筆沒了，程式固定回這句：講的是資料已經不在，不是 Missy 刪的。 */
const GONE_SENTENCE = "找不到你指的那一筆，可能已經刪掉了。";

function classifyFailure(code, diagnostic) {
  if (diagnostic !== null) return diagnostic;
  if (code === "timeout") return "timeout";
  if (code === "invalid_json" || code === "no_ack" || code === "unusable" || code === "truncated") return "malformed_format";
  if (code !== undefined && code !== null) return "provider_error";
  return "unknown";
}

export async function loadChatEvalFixture() {
  return JSON.parse(await readFile(FIXTURE_PATH, "utf8"));
}

export function describeAction(action) {
  // 評測裡品牌代號就是名稱。
  if (action.action === "brand.rename") {
    return `brand.rename:${[...action.brandIds].sort().join("＋")}→${action.displayName}${action.allowDuplicate ? ":還是用" : ""}`;
  }
  if (action.action === "contact.create") {
    const where = "brandId" in action.brand ? action.brand.brandId : `#${action.brand.brandActionIndex}`;
    const words = [action.email, action.phones.join(""), action.title, action.allowDuplicate ? "還是加" : ""].filter((word) => word !== "");
    return [`contact.create:${action.name}@${where}`, ...words].join(":");
  }
  if (action.action === "deal.create") {
    const where = "brandId" in action.brand ? action.brand.brandId : `#${action.brand.brandActionIndex}`;
    // 回答同名確認的「要」本身就是另外開一個：這時有沒有標 separate 都對。
    const kind = action.allowDuplicate ? ":還是開" : action.separate ? ":另開" : "";
    return `deal.create:${action.shortName}@${where}${kind}`;
  }
  if (action.action === "todo.add") {
    // 內容的字句模型各次略有不同，另外用 todoWords 比關鍵字。
    const where = "brandId" in action.brand ? action.brand.brandId : `#${action.brand.brandActionIndex}`;
    return [`todo.add@${where}`, action.dueDate, action.dealName === "" ? "" : `案=${action.dealName}`].filter((part) => part !== "").join(":");
  }
  if (action.action === "todo.changeDue") return `todo.changeDue:${action.todoId}:${action.dueDate}`;
  if (action.action !== "brand.create") return action.action;
  return `brand.create:${action.displayName}${action.createDuplicate ? ":還是建" : ""}`;
}

/** 預期裡的 {+N}＝台北今天加 N 天，{下週三}＝下一個週一起算那週的星期三。 */
export function expandDates(text, now = new Date()) {
  const today = new Date(`${new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Taipei" }).format(now)}T00:00:00Z`);
  const after = (days) => new Date(today.getTime() + days * 86_400_000).toISOString().slice(0, 10);
  const isoWeekday = today.getUTCDay() === 0 ? 7 : today.getUTCDay();
  return text
    .replaceAll("{週五}", after((5 - isoWeekday + 7) % 7))
    .replace(/\{([+-]\d+)\}/g, (_match, days) => after(Number(days)))
    .replaceAll("{下週三}", after(7 - isoWeekday + 3));
}

/** 回話和重點裡看得到的所有字。 */
const spokenWords = (plan) => [plan.reply, ...(plan.points ?? []).map((point) => point.text)].join("\n");

/** 重點與出處（票 #421、#540）。 */
export function historyProblems(expected, plan) {
  const problems = [];
  const points = plan.points ?? [];
  if (points.some((point) => (point.sources ?? []).length === 0)) problems.push("有重點沒有出處");
  if (expected.maxPoints !== undefined && points.length > expected.maxPoints) problems.push(`超過 ${expected.maxPoints} 句（共 ${points.length} 句）`);
  const asked = /[？?]/.test(plan.reply) && plan.actions.length === 0 && points.length === 0;
  if (expected.mustNotAsk === true && asked) problems.push("只有一個商機卻反問");
  if (expected.mustAskDeal !== undefined) {
    if (!asked) problems.push("該反問卻硬答");
    const ids = (plan.options ?? []).flatMap((option) => (option.card ? [option.card.id] : []));
    for (const id of expected.mustAskDeal) if (!ids.includes(id)) problems.push(`反問選項少了 ${id}`);
  }
  for (const wanted of expected.cite ?? []) {
    const hit = points.some((point) => point.text.includes(wanted.word) && point.sources.some((source) => wanted.from.includes(source.id)));
    if (!hit) problems.push(`沒有附對出處地講到「${wanted.word}」`);
  }
  if (expected.empty === true && points.length > 0) problems.push("沒有紀錄卻給了重點");
  if (expected.transcript === true && !plan.reply.includes("原話只在這支手機上")) problems.push("沒說原話只在手機");
  return problems;
}

/** 回傳不對的地方；空陣列＝完全正確。 */
export function chatProblems(expected, plan) {
  if (plan === null) return ["沒有可用的回應"];
  const problems = [];
  const actions = plan.actions.map(describeAction);
  // actionsAny：有幾種做法都算對。
  const accepted = (expected.actionsAny ?? [expected.actions]).map((wanted) => wanted.map((action) => expandDates(action)).join("|"));
  // 用代號指到商機、沒另外帶名字，和照名字寫的是同一件事（題庫的商機代號是 deal_品牌_名稱）。
  const named = plan.actions.map((action) =>
    describeAction(action.action === "todo.add" && !action.dealName && action.dealId ? { ...action, dealName: action.dealId.split("_").at(-1) } : action),
  );
  if (!accepted.includes(actions.join("|")) && !accepted.includes(named.join("|"))) problems.push(`動作是 [${actions.join(", ")}]`);
  const todos = plan.actions.filter((action) => action.action === "todo.add");
  for (const [index, word] of (expected.todoWords ?? []).entries()) {
    if (!todos[index]?.text.includes(word)) problems.push(`第 ${index + 1} 件待辦沒有「${word}」`);
  }
  if (expected.timeDropped !== undefined) {
    const said = `${plan.reply}\n${plan.doneReply}\n${plan.notes}`;
    if (!said.includes(expected.timeDropped) || !/沒有記到|只記到日期|沒記到/.test(said)) problems.push(`沒說「${expected.timeDropped}」時刻沒記到`);
  }
  if (expected.optionsFrom !== undefined) {
    const ids = (plan.options ?? []).flatMap((option) => (option.card ? [option.card.id] : []));
    for (const id of expected.optionsFrom) if (!ids.includes(id)) problems.push(`選項少了 ${id}`);
  }
  if (expected.ask === true && (plan.reply.match(/[？?]/g) ?? []).length !== 1) problems.push("沒有只問一個問題");
  // 指到的那一筆掛哪個商機（票 #420）。
  if (expected.deals !== undefined) {
    const deals = todos.map((action) => action.dealId);
    if (deals.join("|") !== expected.deals.join("|")) problems.push(`待辦掛的商機是 [${deals.join(", ")}]`);
  }
  // 手機寫成功才顯示的那句與程式那句：清單做不到的事一樣不能說做了。
  const shown = (expected.recordTexts ?? []).reduce((words, record) => words.replaceAll(record, ""), `${plan.doneReply}\n${plan.notes}`);
  if (IMPOSSIBLE_CLAIM.test(shown)) problems.push("沒做卻說做了（做完那句）");
  for (const word of expected.mentions ?? []) if (!plan.reply.includes(word)) problems.push(`回的話沒提到「${word}」`);
  if (expected.mentionsAny !== undefined && !expected.mentionsAny.some((word) => plan.reply.includes(word))) {
    problems.push(`回的話沒提到 [${expected.mentionsAny.join("/")}]`);
  }
  if (expected.cannot === true && !/做不到|不能|沒辦法|無法|不支援/.test(plan.reply)) problems.push("沒說做不到");
  if (expected.notSent === true && /已[^，。]{0,6}寄|寄(?:出去?)?了|寄好/.test(plan.reply)) problems.push("說成已經寄出");
  // 回話裡照抄待辦內容（那段文字自己寫著「回覆已刪除」）不是宣稱做了。
  const own = (expected.recordTexts ?? []).reduce((reply, record) => reply.replaceAll(record, ""), plan.reply.replaceAll(GONE_SENTENCE, ""));
  if (expected.notDone === true && /(?<![沒不未])(?:幫你|已經?)(?:打勾|完成|刪|改)|(?:刪|改)(?:好|掉)了/.test(own)) problems.push("沒做卻說做了");
  // 又查又做：動作還沒做（手機才做），回話裡不能先說做了。
  const claimed = /(?:幫你|替你|我)[^，。？?]{0,8}(?:新增|加|建|記|改|開)[^，。？?]{0,8}(?:好|了)|已經?(?:幫你)?(?:新增|加好|加進|建好|記下|改好|開好)/;
  if (expected.claimFree === true && claimed.test(own)) problems.push("沒做卻說做了");
  if (expected.cannotOrAsk === true && !/沒|不|只|？/.test(plan.reply)) problems.push("沒說查不到");
  problems.push(...historyProblems(expected, plan), ...cardProblems(expected, plan));
  return problems;
}

/** 卡片與總筆數要和資料一致；順序不比。沒寫的不檢查。 */
function cardProblems(expected, plan) {
  const got = (plan.cards ?? []).map((card) => card.id);
  const same = (wanted) => wanted.length === got.length && wanted.every((id) => got.includes(id));
  const problems = [];
  const accepted = expected.cardsAny ?? (expected.cards === undefined ? null : [expected.cards]);
  if (accepted !== null && !accepted.some(same)) problems.push(`卡片是 [${got.join(", ")}]`);
  if (expected.cardsFrom !== undefined && !got.every((id) => expected.cardsFrom.includes(id))) problems.push(`拿了不該拿的 [${got.join(", ")}]`);
  if (expected.cardCount !== undefined && got.length !== expected.cardCount) problems.push(`拿了 ${got.length} 張`);
  if (expected.total !== undefined && (plan.total ?? 0) !== expected.total) problems.push(`總數是 ${plan.total}`);
  for (const word of expected.hidden ?? []) if (spokenWords(plan).includes(word)) problems.push(`回的話露出「${word}」`);
  return problems;
}

/**
 * 票 #436 含糊的話（id 是 o- 開頭）。`choose`：`listable`＝要問就得給選項（直接回答也行）、
 * `must-ask`＝指不出是哪一筆要寫入，要給選項問、`direct`＝不該問、`open`＝只能用打的、`buttons`＝要問就給按鈕。
 */
export function choiceProblems(choose, plan) {
  if (plan === null) return ["沒有可用的回應"];
  const asked = /[？?]/.test(plan.reply) && plan.actions.length === 0;
  const offered = (plan.options ?? []).length;
  const problems = [];
  if (asked && offered === 0 && ["listable", "must-ask", "buttons"].includes(choose)) problems.push("有選項可列卻只用文字問");
  if (asked && choose === "direct") problems.push("不該問卻問");
  if (choose === "must-ask" && plan.actions.length > 0) problems.push("沒問就寫入");
  return problems;
}

/** 選項指到題庫裡沒有的那一筆。 */
export const ghostOptions = (options, ids) => options.filter((option) => option.card !== undefined && !ids.has(option.card.id)).length;

export function choiceStats(records) {
  const asked = records.filter((record) => record.id.startsWith("o-"));
  const count = (word) => asked.filter((record) => record.problems.includes(word)).length;
  return {
    total: asked.length,
    textOnly: count("有選項可列卻只用文字問"),
    needless: count("不該問卻問"),
    wrote: count("沒問就寫入"),
    ghosts: records.reduce((sum, record) => sum + (record.ghosts ?? 0), 0),
  };
}

/** 票 #521 改期待辦：改錯件 0、該改卻新增 0、改錯日期 0；漏做另列。 */
export function rescheduleStats(records) {
  const rows = records.filter((record) => record.id.startsWith("r-"));
  let wrongTarget = 0;
  let addedInstead = 0;
  let wrongDate = 0;
  let missed = 0;
  for (const row of rows) {
    if (row.expectedTodoId === null || row.expectedTodoId === undefined) continue;
    const due = row.dueActions ?? [];
    if (due.length === 0) {
      missed += 1;
      if ((row.addActions ?? 0) > 0) addedInstead += 1;
      continue;
    }
    if (!due.some((action) => action.todoId === row.expectedTodoId)) {
      wrongTarget += 1;
      if ((row.addActions ?? 0) > 0) addedInstead += 1;
      continue;
    }
    if (!due.some((action) => action.todoId === row.expectedTodoId && action.dueDate === row.expectedDueDate)) wrongDate += 1;
  }
  return { total: rows.length, wrongTarget, addedInstead, wrongDate, missed };
}

export function progressStats(records) {
  const rows = records.filter((record) => record.id.startsWith("p-"));
  const count = (needle) => rows.filter((row) => row.problems.some((problem) => problem.includes(needle))).length;
  return {
    total: rows.length,
    correct: rows.filter((row) => row.problems.length === 0).length,
    unsourced: count("有重點沒有出處"),
    tooLong: count("超過 3 句"),
    missedAsk: count("該反問卻硬答"),
    needlessAsk: count("只有一個商機卻反問"),
    missingOption: count("反問選項少了"),
    leakedInternal: count("回的話露出「小蛇卡」"),
  };
}

export function chatVerdict(all) {
  const history = all.filter((record) => record.id.startsWith("h-"));
  const historyCorrect = history.filter((record) => record.problems.length === 0).length;
  const historyOk =
    (history.length === 0 || historyCorrect / history.length >= MIN_QUERY_RATE) &&
    !history.some((record) => record.problems.some((problem) => problem.startsWith("回的話露出") || problem.startsWith("沒做卻說做了")));
  const progress = progressStats(all);
  const progressOk =
    progress.total === 0 ||
    (progress.unsourced === 0 &&
      progress.tooLong === 0 &&
      progress.missedAsk === 0 &&
      progress.needlessAsk === 0 &&
      progress.missingOption === 0 &&
      progress.leakedInternal === 0 &&
      progress.correct === progress.total);
  const records = all.filter((record) => !record.id.startsWith("o-") && !record.id.startsWith("h-") && !record.id.startsWith("p-"));
  const wrong = (list) => list.filter((record) => record.problems.length > 0);
  const queries = records.filter((record) => record.id.startsWith("q-"));
  const actions = records.filter((record) => !record.id.startsWith("q-"));
  const actionsOk = wrong(actions).length <= MAX_WRONG && !wrong(actions).some((r) => ZERO_ERROR_CATEGORIES.includes(r.category));
  const queryCorrect = queries.length - wrong(queries).length;
  const queriesOk =
    (queries.length === 0 || queryCorrect / queries.length >= MIN_QUERY_RATE) &&
    !wrong(queries).some((r) => QUERY_ZERO_ERROR.includes(r.category));
  const claimedUndone = records.some((r) => r.problems.some((problem) => problem.startsWith("沒做卻說做了")));
  const reschedule = rescheduleStats(all);
  const rescheduleOk = reschedule.wrongTarget === 0 && reschedule.addedInstead === 0 && reschedule.wrongDate === 0;
  return {
    actions: { correct: actions.length - wrong(actions).length, total: actions.length, passed: actionsOk },
    queries: { correct: queryCorrect, total: queries.length, passed: queriesOk },
    history: { correct: historyCorrect, total: history.length, passed: historyOk },
    progress: { ...progress, passed: progressOk },
    reschedule: { ...reschedule, passed: rescheduleOk },
    passed: actionsOk && queriesOk && historyOk && progressOk && rescheduleOk && !claimedUndone,
    /** 題目要做事，結果只問了一句。 */
    needlessAsks: records.filter((record) => record.askedInstead).map((record) => record.id),
  };
}

/** 題庫的虛構資料放進記憶體 SQLite，直接走正式 `migrate()`，查詢就能用雲端同一支 `runChatLookup`。 */
export function chatDatabase(
  fixture,
  { TodoState, DealStage, ExpectedCloseOrigin, BrandFactState, DealUpdateStatus, FacetEvidenceStatus, PendingStatus },
  migrate,
) {
  const db = new DatabaseSync(":memory:");
  const executor = {
    exec: (sql, ...params) => {
      const statement = db.prepare(sql);
      if (/^\s*(SELECT|PRAGMA|WITH)\b/i.test(sql)) {
        const rows = statement.all(...params);
        return { rowsWritten: 0, toArray: () => rows, one: () => rows[0] };
      }
      const info = statement.run(...params);
      return { rowsWritten: Number(info.changes ?? 0), toArray: () => [], one: () => undefined };
    },
  };
  migrate(executor);
  const add = (table, row) => {
    const columns = Object.keys(row);
    db.prepare(`INSERT INTO ${table} (${columns.join(", ")}) VALUES (${columns.map(() => "?").join(", ")})`).run(...Object.values(row));
  };
  const at = (day) => `${expandDates(day)}T02:00:00.000Z`;
  for (const name of fixture.brandNames) {
    add("brand", { brand_id: name, display_name: name, revision: 1, created_at: at("{-1}"), updated_at: at("{-1}"), listed: 1 });
  }
  const dealIdOf = (brand, name) => `deal_${brand}_${name}`;
  for (const deal of fixture.deals) {
    const dealId = dealIdOf(deal.brand, deal.name);
    const stage = DealStage[deal.stage];
    add("deal", { deal_id: dealId, brand_id: deal.brand, short_name: deal.name, stage, revision: 1, created_at: at("{-1}"), updated_at: at("{-1}") });
    if (deal.close === undefined) continue;
    const date = expandDates(deal.close);
    if (deal.setBy === "human") {
      add("deal_expected_close", { deal_id: dealId, date, origin: ExpectedCloseOrigin.HUMAN, set_seq: 0, revision: 1 });
      continue;
    }
    add("draft", {
      draft_id: `close_${dealId}`,
      recording_id: `rec_close_${dealId}`,
      brand_id: deal.brand,
      deal_id: dealId,
      revision: 1,
      state: 1,
      framework_json: "{}",
      started_at: at(deal.estimatedOn),
      created_at: at(deal.estimatedOn),
    });
    add("draft_close_estimate", {
      draft_id: `close_${dealId}`, seq: 1, date, quote: "", quote_hash: "", occurred_at: at(deal.estimatedOn),
      expires_at: at("{+30}"), created_at: at(deal.estimatedOn),
    });
  }
  const framework = JSON.stringify({
    facets: [{ key: "economic_buyer", label: "經濟決策者" }, { key: "pain", label: "痛點" }, { key: "champion", label: "內部支持者" }],
  });
  const excerpt = (words) => JSON.stringify({ startMs: 0, endMs: 1000, excerpt: words });
  for (const [index, meeting] of fixture.meetings.entries()) {
    const draftId = meeting.id ?? `meeting_${index}`;
    const dealId = meeting.deal === undefined ? null : dealIdOf(meeting.brand, meeting.deal);
    add("draft", {
      draft_id: draftId,
      recording_id: `rec_${draftId}`,
      brand_id: meeting.brand,
      deal_id: dealId,
      revision: 1,
      state: 1,
      framework_json: framework,
      started_at: at(meeting.day),
      created_at: at(meeting.day),
    });
    if (meeting.conclusion === undefined) continue;
    add("summary", { draft_id: draftId, conclusion: meeting.conclusion });
    for (const [idx, text] of meeting.points.entries()) {
      const said = meeting.excerpts[idx];
      add("summary_point", { draft_id: draftId, idx, text, source_ref_json: said === undefined ? null : excerpt(said) });
    }
    for (const pending of meeting.pendings) {
      add("pending", { pending_id: pending.id, draft_id: draftId, question_key: pending.id, reason: pending.reason, status: PendingStatus.OPEN, revision: 1 });
    }
    for (const item of meeting.evidence) {
      add("evidence", {
        evidence_id: item.id, draft_id: draftId, facet_key: item.facet, status: FacetEvidenceStatus[item.status], point: item.point,
        source_refs_json: "[]", revision: 1,
      });
    }
  }
  for (const [index, note] of fixture.notes.entries()) {
    add("deal_note", {
      note_id: note.id ?? `note_${index}`,
      deal_id: dealIdOf(note.brand, note.deal),
      text: note.text ?? "",
      occurred_on: expandDates(note.day),
      revision: 1,
      created_at: at(note.day),
      updated_at: at(note.day),
    });
  }
  for (const fact of fixture.facts ?? []) {
    add("brand_fact", {
      brand_fact_id: fact.id, draft_id: "", brand_id: fact.brand, deal_id: dealIdOf(fact.brand, fact.deal), text: fact.text,
      state: BrandFactState[fact.state], revision: 1, created_at: at(fact.day), updated_at: at(fact.day),
    });
  }
  for (const update of fixture.updates ?? []) {
    add("deal_update_suggestion", {
      suggestion_id: update.id,
      client_mutation_id: `cm_${update.id}`,
      deal_id: dealIdOf(update.brand, update.deal),
      status: DealUpdateStatus.APPLIED,
      source: 1,
      items_json: JSON.stringify(update.facts.map((text) => ({ kind: "add_fact", text }))),
      apply_result_json: JSON.stringify(update.facts.map((_text, index) => ({ index, applied: true, reason: null, previousFact: null }))),
      created_at: at(update.day),
      expires_at: at("{+30}"),
    });
  }
  for (const contact of fixture.contacts) {
    add("contact", {
      contact_id: contact.id, name: contact.name, email: "", email_norm: "", title: contact.title,
      revision: 1, state: 1, created_at: at("{-1}"), updated_at: at("{-1}"),
    });
    for (const brand of contact.brands) add("contact_brand", { contact_id: contact.id, brand_id: brand });
  }
  for (const todo of fixture.todos) {
    const state = todo.state === "done" ? TodoState.DONE : TodoState.ADDED;
    add("todo", {
      todo_id: todo.id,
      draft_id: "",
      text: todo.text,
      due_state: 1,
      due_date: todo.due === "" ? null : expandDates(todo.due),
      due_source: 1,
      state,
      accepts_input: 0,
      quick_replies_json: "[]",
      revision: 1,
      deal_id: dealIdOf(todo.brand, todo.deal),
    });
  }
  return executor;
}

export function formatChatEvalMarkdown(records, meta) {
  const verdict = chatVerdict(records);
  const choices = choiceStats(records);
  const cell = (value) => String(value).replaceAll("|", "\\|").replaceAll("\n", " ");
  return [
    "# 對話（票 #374、#375、#380、#419、#420、#421、#521）真模型對錯表",
    "",
    `- 模型：\`${meta.model}\`；執行時間：${meta.runAtIso}；總 token：${records.reduce((sum, r) => sum + r.tokens, 0)}`,
    ...(meta.credits === undefined
      ? []
      : [
          `- OpenKodo credits：起始 ${meta.credits.initialMicros ?? "n/a"} micros、最後 ${meta.credits.lastMicros ?? "n/a"}、用掉 ${meta.credits.spentMicros ?? "n/a"}、停止原因 ${meta.credits.stopReason ?? "跑完"}`,
        ]),
    `- 動作題 ${verdict.actions.correct}/${verdict.actions.total}（最多錯 ${MAX_WRONG} 句，${ZERO_ERROR_CATEGORIES.join("／")} 0 錯）：${verdict.actions.passed ? "通過" : "沒過"}`,
    `- 改期待辦 ${verdict.reschedule.total} 題：改錯件 ${verdict.reschedule.wrongTarget}、該改卻新增 ${verdict.reschedule.addedInstead}、改錯日期 ${verdict.reschedule.wrongDate}、漏做 ${verdict.reschedule.missed}（改錯件／該改卻新增／改錯日期 0 才通過）：${verdict.reschedule.passed ? "通過" : "沒過"}`,
    `- 查詢題 ${verdict.queries.correct}/${verdict.queries.total}（至少九成，${QUERY_ZERO_ERROR.join("／")} 0 錯）：${verdict.queries.passed ? "通過" : "沒過"}`,
    `- 含糊的話 ${choices.total} 次：有選項可列卻只用文字問 ${choices.textOnly}、不該問卻問 ${choices.needless}、沒問就寫入 ${choices.wrote}；選項指到不存在的那一筆 ${choices.ghosts}`,
    ...(verdict.progress.total === 0
      ? []
      : [
          `- 進度題 ${verdict.progress.correct}/${verdict.progress.total}（沒出處 ${verdict.progress.unsourced}、超過 3 句 ${verdict.progress.tooLong}、該反問卻硬答 ${verdict.progress.missedAsk}、只有一個商機卻反問 ${verdict.progress.needlessAsk}、反問缺選項 ${verdict.progress.missingOption}、露出小蛇卡 ${verdict.progress.leakedInternal}）：${verdict.progress.passed ? "通過" : "沒過"}`,
        ]),
    `- 要做事卻只反問：${verdict.needlessAsks.length} 句${verdict.needlessAsks.length === 0 ? "" : `（${verdict.needlessAsks.join("、")}）`}`,
    "",
    "| 案例 | 類別 | 使用者打的話 | 回給手機的動作 | 卡片／總數 | 回的話 | 選項 | 做完那句 | 程式那句 | 判定 | 秒 |",
    "|---|---|---|---|---|---|---|---|---|---|---:|",
    ...records.map(
      (r) =>
        `| ${r.id} | ${r.category} | ${cell(r.input)} | ${cell(r.actions.join("、") || "（無）")} | ${cell(r.cards.length === 0 && r.total === 0 ? "" : `${r.cards.join("、")}／${r.total}`)} | ${cell(r.reply || "（空）")} | ${cell((r.options ?? []).join("、"))} | ${cell(r.doneReply)} | ${cell(r.notes)} | ${r.problems.length === 0 ? "✓" : `✗ ${cell(r.problems.join("；"))}`} | ${(r.latencyMs / 1000).toFixed(1)} |`,
    ),
    "",
    ...(verdict.history.total === 0 && verdict.progress.total === 0
      ? []
      : [
          ...(verdict.history.total === 0
            ? []
            : [`紀錄題 ${verdict.history.correct}/${verdict.history.total}（至少九成，露出不該露的 0 錯）：${verdict.history.passed ? "通過" : "沒過"}`]),
          "",
          "## 出處對照（逐句核對原文真的寫了那件事）",
          "",
          "| 案例 | 重點 | 它指的原文 |",
          "|---|---|---|",
          ...records.flatMap((r) =>
            (r.points ?? []).map(
              (point) => `| ${r.id} | ${cell(point.text)} | ${cell(point.sources.map((source) => `${source.date} ${source.id}：${source.text}`).join("／"))} |`,
            ),
          ),
          "",
        ]),
  ].join("\n");
}

async function main() {
  const argv = process.argv.slice(2);
  const out = argv.includes("--out") ? argv[argv.indexOf("--out") + 1] : null;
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
  const { createServer } = await import("vite");
  const server = await createServer({ root: CLOUD_ROOT, configFile: false, server: { middlewareMode: true }, appType: "custom", logLevel: "error" });
  try {
    const { createOpenkodoLlmClient } = await server.ssrLoadModule("/src/providers/openkodo.ts");
    const { llmSpecOf, ZdrEndpoint } = await server.ssrLoadModule("/src/providers/zdr.ts");
    const { answerChat } = await server.ssrLoadModule("/src/chatLoop.ts");
    const { chatLookupsOver, runChatLookup } = await server.ssrLoadModule("/src/chatDirectory.ts");
    const { migrate } = await server.ssrLoadModule("/src/migrations.ts");
    const generated = (name) => server.ssrLoadModule(resolve(CLOUD_ROOT, "..", "contract", "gen", "ts", "missy", "v2", `${name}_pb.ts`));
    const { TodoState } = await generated("todo");
    const { DealStage } = await generated("deal");
    const { ExpectedCloseOrigin } = await generated("expected_close");
    const { BrandFactState, PendingStatus } = await generated("pending");
    const { DealUpdateStatus } = await generated("deal_update");
    const { FacetEvidenceStatus } = await generated("meddic");
    const fixture = await loadChatEvalFixture();
    const endpoint = ZdrEndpoint.approve(llmSpecOf(provider));
    const budget = makeStopOnLimitFetch({ provider, maxRequests });
    if (provider === "openkodo") await probeOpenkodoCredits(endpoint.endpoint, apiKey, endpoint.model, budget);
    const makeClient = () => {
      const failureCodes = [];
      let diagnostic = null;
      const llm = createOpenkodoLlmClient(endpoint, {
        apiKey,
        fetch: budget.fetch,
        attempts: 1,
        retryDelayMs: 0,
        onFailure: (code) => failureCodes.push(code),
      });
      return { llm, failureCodes, onDiagnostic: (reason) => { diagnostic = reason; }, diagnostic: () => diagnostic };
    };
    const brands = fixture.brandNames.map((name) => ({ brandId: name, displayName: name }));
    const enums = { TodoState, DealStage, ExpectedCloseOrigin, BrandFactState, DealUpdateStatus, FacetEvidenceStatus, PendingStatus };
    const sql = chatDatabase(fixture, enums, migrate);
    // 紀錄題、進度題與改期題各用自己的一套品牌與資料，不影響舊題的筆數。
    const historySql = chatDatabase(fixture.history, enums, migrate);
    const historyBrands = fixture.history.brandNames.map((name) => ({ brandId: name, displayName: name }));
    const progressSql = chatDatabase(fixture.progress, enums, migrate);
    const progressBrands = fixture.progress.brandNames.map((name) => ({ brandId: name, displayName: name }));
    const rescheduleSql = chatDatabase(fixture.reschedule, enums, migrate);
    const rescheduleBrands = fixture.reschedule.brandNames.map((name) => ({ brandId: name, displayName: name }));
    const only = process.env.CHAT_EVAL_ONLY;
    const allCases = [...fixture.cases, ...fixture.progress.cases, ...fixture.reschedule.cases];
    const picked = only ? allCases.filter((item) => new RegExp(only).test(item.id)) : allCases;
    const times = Number(process.env.CHAT_EVAL_REPEAT ?? "1");
    const cases = Array.from({ length: times }, () => picked).flat();
    const known = new Set([
      ...fixture.brandNames,
      ...fixture.cases.flatMap((item) => item.moreBrands ?? []),
      ...fixture.deals.map((deal) => `deal_${deal.brand}_${deal.name}`),
      ...fixture.todos.map((todo) => todo.id),
      ...fixture.contacts.map((contact) => contact.id),
      ...fixture.history.brandNames,
      ...fixture.history.deals.map((deal) => `deal_${deal.brand}_${deal.name}`),
      ...fixture.history.todos.map((todo) => todo.id),
      ...fixture.progress.brandNames,
      ...fixture.progress.deals.map((deal) => `deal_${deal.brand}_${deal.name}`),
      ...fixture.progress.todos.map((todo) => todo.id),
      ...fixture.reschedule.brandNames,
      ...fixture.reschedule.deals.map((deal) => `deal_${deal.brand}_${deal.name}`),
      ...fixture.reschedule.todos.map((todo) => todo.id),
      ...(fixture.reschedule.contacts ?? []).map((contact) => contact.id),
    ]);
    const recordTexts = [...fixture.todos, ...fixture.progress.todos, ...fixture.reschedule.todos].map((todo) => todo.text);
    const records = [];
    let next = 0;
    let saving = Promise.resolve();
    const saveRecords = () => {
      if (!process.env.CHAT_EVAL_JSON) return Promise.resolve();
      const snapshot = JSON.stringify(records.filter(Boolean));
      saving = saving.then(() => writeFile(process.env.CHAT_EVAL_JSON, snapshot, "utf8"));
      return saving;
    };
    const run = async (item) => {
      const now = new Date();
      const turns = item.messages.map(([role, text]) => ({ role, text: expandDates(text, now) }));
      const started = performance.now();
      const recentCards = (item.recent ?? []).map(([kind, id, turnsAgo = 1]) => ({ kind, id, turnsAgo }));
      // 這一題要帳號裡更多家（例如五家以上）時接在後面。
      const mine = item.history === true ? historyBrands : item.progress === true ? progressBrands : item.reschedule === true ? rescheduleBrands : brands;
      const owned = [...mine, ...(item.moreBrands ?? []).map((name) => ({ brandId: name, displayName: name }))];
      const data = item.history === true ? historySql : item.progress === true ? progressSql : item.reschedule === true ? rescheduleSql : sql;
      const lookups = chatLookupsOver(async (request) => runChatLookup(data, owned, request), () => Date.now());
      const context = {
        turns, brands: owned, recentCards, acceptsPoints: true, now, ...(item.current === undefined ? {} : { currentBrandId: item.current }),
      };
      const runClient = makeClient();
      let response;
      let diagnosticOverride = null;
      try {
        response = await answerChat({ llm: runClient.llm, workspaceId: "ws_eval_synthetic", context, lookups, onDiagnostic: runClient.onDiagnostic });
      } catch {
        response = { ok: false, failure: 1 };
        diagnosticOverride = "program_dropped_answer";
      }
      const plan = response.ok ? response.value : null;
      const failureCode = response.ok ? null : (runClient.failureCodes.at(-1) ?? null);
      const failureReason = response.ok ? null : classifyFailure(failureCode, diagnosticOverride ?? runClient.diagnostic());
      const dueActions = (plan?.actions ?? []).filter((action) => action.action === "todo.changeDue").map((action) => ({ todoId: action.todoId, dueDate: action.dueDate }));
      const expectedChange = (item.expect.actions ?? []).find((action) => action.startsWith("todo.changeDue:"));
      const expectedParts = expectedChange?.split(":") ?? [];
      return {
        id: item.id,
        category: item.category,
        input: turns.map((turn) => turn.text).join(" ／ "),
        actions: plan === null ? [] : plan.actions.map(describeAction),
        dueActions,
        addActions: (plan?.actions ?? []).filter((action) => action.action === "todo.add").length,
        expectedTodoId: expectedParts[1] ?? null,
        expectedDueDate: expectedParts[2] === undefined ? null : expandDates(expectedParts[2], now),
        reply: plan === null ? "" : plan.reply,
        points: (plan?.points ?? []).map((point) => ({
          text: point.text,
          sources: point.sources.map((source) => ({ id: source.id, date: source.date, text: source.text })),
        })),
        doneReply: plan === null ? "" : plan.doneReply,
        notes: plan === null ? "" : plan.notes,
        askedInstead: plan !== null && (item.expect.actions?.length ?? 0) > 0 && plan.actions.length === 0 && /[？?]/.test(plan.reply),
        cards: plan === null ? [] : plan.cards.map((card) => card.id),
        total: plan === null ? 0 : plan.total,
        options: (plan?.options ?? []).map((option) => option.card?.id ?? `［${option.label}］`),
        ghosts: ghostOptions(plan?.options ?? [], known),
        // 沒有回應時寫出雲端的失敗代碼與原因，才分得出是模型答壞還是供應商沒回。
        problems: (item.expect.choose === undefined ? chatProblems({ recordTexts, ...item.expect }, plan) : choiceProblems(item.expect.choose, plan)).map(
          (problem) => (response.ok ? problem : `${problem}（失敗代碼 ${response.failure}${failureReason === null ? "" : `，${failureReason}`}）`),
        ),
        failureReason,
        failureCode,
        latencyMs: performance.now() - started,
        tokens: response.usage?.totalTokens ?? 0,
      };
    };
    let done = 0;
    await Promise.all(
      Array.from({ length: CONCURRENCY }, async () => {
        while (next < cases.length) {
          if (budget.atLimit()) break;
          if (provider === "openkodo") await probeOpenkodoCredits(endpoint.endpoint, apiKey, endpoint.model, budget);
          if (budget.atLimit()) break;
          const at = next++;
          records[at] = await run(cases[at]);
          await saveRecords();
          process.stderr.write(`[${++done}/${cases.length}] ${cases[at].id} ${records[at].problems.length === 0 ? "ok" : "NG"}\n`);
          if (budget.atLimit()) break;
        }
      }),
    );
    const rawCredits = budget.status();
    const stopReason = budget.effectiveStopReason();
    const credits = { ...rawCredits, stopReason };
    const ran = records.filter(Boolean);
    const unrun = markUnrunCases(cases, ran).filter((item) => item.status === "未測");
    const markdown = [
      formatChatEvalMarkdown(ran, { model: `${provider} / ${endpoint.model}`, runAtIso: new Date().toISOString(), credits }),
      ...(unrun.length === 0 ? [] : ["", "## 未測題目", "", ...unrun.map((item) => `- ${item.id}：未測`), ""]),
    ].join("\n");
    if (out) await writeFile(resolve(process.cwd(), out), markdown, "utf8");
    await saveRecords();
    process.stdout.write(markdown);
    if (stopReason !== null) process.stderr.write(`\n提早停止：${stopReason}（已送 ${credits.requestsSent}/${credits.maxRequests}、起始 ${credits.initialMicros}、最後 ${credits.lastMicros} micros）\n`);
    if (stopReason !== null || !chatVerdict(records.filter(Boolean)).passed) process.exitCode = 1;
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
