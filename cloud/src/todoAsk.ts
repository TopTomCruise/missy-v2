// 票 #543：Missy 要拿出來問的事就是一件待辦（`todo.ask_json`）。
// 每日上限、去重、回答的連帶動作與復原都在這裡確定性執行；模型只負責「該不該拿出來、怎麼寫」。
import { create, toJson } from "@bufbuild/protobuf";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";

import catalog from "../../contract/deal-progress-catalog.json";
import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import {
  TodoActionKind,
  TodoCloseSourceSchema,
  TodoDueSource,
  TodoDueState,
  TodoState,
} from "../../contract/gen/ts/missy/v2/todo_pb.js";
import { recordAskedProgressDone, undoAskedProgressDone } from "./dealProgress";
import { recordHumanStageChange, recomputeStage } from "./dealStageAuto";
import { parseJson } from "./body";
import type { AskedTodo } from "./chatProtocol";
import type { SqlExecutor } from "./migrations";
import { scrubReceiptQuotesForDrafts } from "./receiptQuotes";
import { maybeText, num, text } from "./rows";
import type { TodoAskDecision } from "./todoAskPrompt";
import { awaitingTurn, dealStageOf, readAsk, SHOW_ON, SHOW_WAITING, SHOW_WHEN_DUE, type StoredAsk } from "./todoAskCard";
import { insertTodoRow } from "./workspaceTodos";

export const DAILY_ASK_LIMIT = 2;
export const DEAL_DAILY_ASK_LIMIT = 1;

const QUOTE_TTL_MS = 30 * 24 * 60 * 60 * 1000;
/** 回答過的卡片在對話框留多久（給「復原」用）。 */
const ANSWERED_VISIBLE_MS = 48 * 60 * 60 * 1000;
const ACTION_ITEMS = new Set(catalog.items.filter((item) => item.kind === "action").map((item) => item.id));
const SUPPRESSION_PREFIX = "ask:";

const STAGE_LABELS: Readonly<Record<number, string>> = {
  [DealStage.PROSPECT]: "潛在",
  [DealStage.PROPOSAL]: "提案／報價",
  [DealStage.NEGOTIATION]: "議價",
  [DealStage.WON]: "成交",
  [DealStage.LOST]: "未成交",
};

const WON_QUESTION = "要標成成交嗎？我還沒幫你改。";

const taipeiDay = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Taipei", year: "numeric", month: "2-digit", day: "2-digit" });
const dayOf = (ms: number): string => taipeiDay.format(ms);

/**
 * Missy 依會議收掉那件之前的樣子：復原＝整件回到這裡。只放時間與旗標，不放原句。
 * 文字、日期、歸屬不存：收掉之後他自己改的就留著。
 */
interface MissyUndo {
  readonly kind: "missy";
  readonly show: number;
  readonly snoozedUntil: string | null;
  /** 收掉前那一筆復原資料（例如「還沒」改期），放回去後照樣能復原。 */
  readonly previous: string | null;
  /** 收掉後他又移除時寫下的「不再提」，復原時一起拿掉。 */
  readonly removedKeys?: readonly string[];
}

const missyUndoOf = (row: unknown): MissyUndo | null => {
  const json = maybeText(row, "ask_undo_json");
  const undo = json === null ? null : (parseJson(json) as unknown as Undo);
  return undo?.kind === "missy" ? undo : null;
};

/** 上一個回答改了什麼；按「復原」（ADD）時照這份退回。 */
type Undo =
  | {
      readonly kind: "complete";
      readonly stageSeq: number | null;
      readonly previousStage: number;
      readonly progressSeq: number | null;
      readonly show: number;
    }
  | { readonly kind: "remove"; readonly keys: readonly string[]; readonly show: number }
  | { readonly kind: "snooze"; readonly show: number }
  | MissyUndo
  | {
      readonly kind: "due";
      readonly show: number;
      readonly dueState: number;
      readonly dueAt: string | null;
      readonly dueDate: string | null;
      readonly dueSource: number;
    };

const writeAsk = (sql: SqlExecutor, todoId: string, ask: StoredAsk): void => {
  sql.exec("UPDATE todo SET ask_json = ? WHERE todo_id = ?", JSON.stringify(ask), todoId);
};

const rowOf = (sql: SqlExecutor, todoId: string): unknown => sql.exec("SELECT * FROM todo WHERE todo_id = ?", todoId).toArray()[0];

const dueDayOf = (row: unknown): string => {
  const date = maybeText(row, "due_date");
  if (date !== null) return date;
  const at = maybeText(row, "due_at");
  return at === null ? "" : dayOf(Date.parse(at));
};

export interface CreateTodoAskInput {
  readonly dealId: string;
  readonly brandId: string;
  readonly draftId: string;
  readonly decision: TodoAskDecision;
  /** 已核對過、這一場真的講過的原句；沒有就空。 */
  readonly quote: string;
  readonly occurredAt: string;
  readonly nowMs: number;
}

export type CreateTodoAskResult =
  | { readonly saved: true; readonly todoId: string }
  | { readonly saved: false; readonly reason: string };

/** 這場草稿還在、而且還掛在這個商機（判斷期間被刪、轉私人或改歸就不再新增）。 */
const draftStillOnDeal = (sql: SqlExecutor, draftId: string, dealId: string): boolean =>
  sql.exec("SELECT 1 AS hit FROM draft WHERE draft_id = ? AND deal_id = ?", draftId, dealId).toArray().length > 0;

export function hasTodoAskForDraft(sql: SqlExecutor, draftId: string, dealId: string): boolean {
  return (
    sql
      .exec(
        "SELECT 1 AS hit FROM todo WHERE json_extract(ask_json, '$.draftId') = ? AND json_extract(ask_json, '$.dealId') = ? LIMIT 1",
        draftId,
        dealId,
      )
      .toArray().length > 0
  );
}

export function suppressedAskTopics(sql: SqlExecutor, dealId: string): string[] {
  const prefix = `${SUPPRESSION_PREFIX}${dealId}:`;
  return sql
    .exec("SELECT question_key FROM suppression WHERE substr(question_key, 1, ?) = ? ORDER BY created_at", prefix.length, prefix)
    .toArray()
    .map((row) => text(row, "question_key").slice(prefix.length));
}

const topicKeyOf = (itemId: string, topicKey: string): string =>
  itemId !== "" ? itemId : topicKey.trim().toLowerCase().replace(/\s+/g, "_").slice(0, 80);

/** 把模型的決定寫成一件待辦（或掛在既有那件上），再照當天名額決定要不要現在拿出來。 */
export function createTodoAsk(sql: SqlExecutor, input: CreateTodoAskInput): CreateTodoAskResult {
  const { decision, dealId } = input;
  const stage = dealStageOf(sql, dealId);
  if (stage === null || stage === DealStage.WON || stage === DealStage.LOST) return { saved: false, reason: "deal_closed" };
  if (!draftStillOnDeal(sql, input.draftId, dealId)) return { saved: false, reason: "draft_gone" };
  if (hasTodoAskForDraft(sql, input.draftId, dealId)) return { saved: false, reason: "duplicate_draft" };
  const topicKey = topicKeyOf(decision.itemId, decision.topicKey);
  if (suppressedAskTopics(sql, dealId).includes(topicKey)) return { saved: false, reason: "suppressed" };
  const sameTopic = sql
    .exec(
      "SELECT 1 AS hit FROM todo WHERE json_extract(ask_json, '$.dealId') = ? AND json_extract(ask_json, '$.topicKey') = ? AND state IN (?, ?) LIMIT 1",
      dealId,
      topicKey,
      TodoState.ADDED,
      TodoState.DONE,
    )
    .toArray();
  if (sameTopic.length > 0) return { saved: false, reason: "already_asked" };

  let todoId = decision.existingTodoId;
  const created = todoId === "";
  let wasSuggested = false;
  if (!created) {
    const existing = rowOf(sql, todoId);
    if (
      existing === undefined ||
      maybeText(existing, "deal_id") !== dealId ||
      maybeText(existing, "ask_json") !== null ||
      (num(existing, "state") !== TodoState.ADDED && num(existing, "state") !== TodoState.SUGGESTED)
    ) {
      return { saved: false, reason: "todo_gone" };
    }
    wasSuggested = num(existing, "state") === TodoState.SUGGESTED;
    sql.exec("UPDATE todo SET state = ?, revision = revision + 1 WHERE todo_id = ?", TodoState.ADDED, todoId);
    // 講定了哪一天、這件還沒日期：記上去，到那天走待辦自己的到期提醒。已經有日期的不蓋掉。
    if (decision.trigger === "agreed_date" && decision.todoDueDate !== "" && dueDayOf(existing) === "") {
      sql.exec(
        "UPDATE todo SET due_state = ?, due_date = ?, due_source = ? WHERE todo_id = ?",
        TodoDueState.FIXED,
        decision.todoDueDate,
        TodoDueSource.AGENT,
        todoId,
      );
    }
  } else {
    if (decision.todoText === "") return { saved: false, reason: "no_todo_text" };
    todoId = `todo_ask_${crypto.randomUUID().replaceAll("-", "").slice(0, 16)}`;
    insertTodoRow(sql, {
      todoId,
      draftId: input.draftId,
      text: decision.todoText.slice(0, 120),
      dueDate: decision.todoDueDate === "" ? undefined : decision.todoDueDate,
      dueAt: undefined,
      dueSource: TodoDueSource.AGENT,
      state: TodoState.ADDED,
      acceptsInput: false,
      quickReplies: [],
      sourceRefJson: null,
      reminderTitle: "",
      dealId,
    });
  }

  const due = dueDayOf(rowOf(sql, todoId));
  const today = dayOf(input.nowMs);
  // 到期的照一般待辦出現；說好的日子還沒到就等到那天。兩種都不佔主動拿出來的名額。
  const show = due !== "" && (due <= today || decision.trigger === "agreed_date") ? SHOW_WHEN_DUE : SHOW_WAITING;
  writeAsk(sql, todoId, {
    created,
    wasSuggested,
    dealId,
    draftId: input.draftId,
    topicKey,
    itemId: decision.itemId,
    targetStage: decision.targetStage,
    reason: decision.reason,
    doneLabel: decision.options.done,
    notYetLabel: decision.options.notYet,
    skipLabel: decision.options.skip,
    notYetDueDate: decision.notYetDueDate,
    quote: input.quote,
    quoteOccurredAt: input.quote === "" ? "" : input.occurredAt,
    quoteExpiresAt: input.quote === "" ? "" : new Date(input.nowMs + QUOTE_TTL_MS).toISOString(),
    resultText: "",
    needsWonConfirm: false,
  });
  sql.exec("UPDATE todo SET ask_show = ? WHERE todo_id = ?", show, todoId);
  surfaceTodoAsks(sql, input.nowMs);
  return { saved: true, todoId };
}

/** 有名額就把等著的拿出來：每天最多兩件、同一商機一件；到期的不佔名額。 */
export function surfaceTodoAsks(sql: SqlExecutor, nowMs: number): void {
  const today = dayOf(nowMs);
  const shownDeals = sql
    .exec("SELECT json_extract(ask_json, '$.dealId') AS deal FROM todo WHERE ask_surfaced_date = ?", today)
    .toArray()
    .map((row) => maybeText(row, "deal") ?? "");
  const waiting = sql
    .exec("SELECT * FROM todo WHERE ask_show = ? AND state = ? ORDER BY rowid", SHOW_WAITING, TodoState.ADDED)
    .toArray();
  for (const row of waiting) {
    const todoId = text(row, "todo_id");
    const snoozedUntil = maybeText(row, "snoozed_until");
    if (snoozedUntil !== null && Date.parse(snoozedUntil) > nowMs) continue;
    const due = dueDayOf(row);
    if (due !== "" && due <= today && snoozedUntil === null) {
      sql.exec("UPDATE todo SET ask_show = ?, revision = revision + 1 WHERE todo_id = ?", SHOW_WHEN_DUE, todoId);
      continue;
    }
    const dealId = readAsk(row)?.dealId ?? "";
    const counted = maybeText(row, "ask_surfaced_date") === today;
    if (!counted) {
      if (shownDeals.length >= DAILY_ASK_LIMIT) continue;
      if (shownDeals.filter((deal) => deal === dealId).length >= DEAL_DAILY_ASK_LIMIT) continue;
      shownDeals.push(dealId);
    }
    sql.exec(
      "UPDATE todo SET ask_show = ?, ask_surfaced_date = ?, revision = revision + 1 WHERE todo_id = ?",
      SHOW_ON,
      today,
      todoId,
    );
  }
}

/** 正在拿出來問、還沒回答的那幾件（打字回答用，票 #543）。只讀。 */
export function askedTodos(sql: SqlExecutor, nowMs: number): AskedTodo[] {
  const today = dayOf(nowMs);
  return sql
    .exec("SELECT * FROM todo WHERE ask_json IS NOT NULL AND state = ? ORDER BY rowid", TodoState.ADDED)
    .toArray()
    .flatMap((row) => {
      const ask = readAsk(row);
      const snoozedUntil = maybeText(row, "snoozed_until");
      const due = dueDayOf(row);
      const open = num(row, "ask_show") === SHOW_ON || (due !== "" && due <= today && !awaitingTurn(row));
      if (ask === null || !open || (snoozedUntil !== null && Date.parse(snoozedUntil) > nowMs)) return [];
      return [{ todoId: text(row, "todo_id"), why: ask.reason, buttons: [ask.doneLabel, ask.notYetLabel, ask.skipLabel] }];
    });
}

/** 還沒回答的，加上最近回答過的（對話框要留著「復原」）。 */
export function listedTodoAskRows(sql: SqlExecutor, nowMs: number): unknown[] {
  surfaceTodoAsks(sql, nowMs);
  const since = nowMs - ANSWERED_VISIBLE_MS;
  return sql
    .exec(
      // 後半段是 Missy 依會議收掉的：那件多半是舊會議的，手機只靠這份清單知道它完成了。
      `SELECT * FROM todo WHERE (ask_json IS NOT NULL
          AND (state = ? OR (state = ? AND done_ms >= ?) OR (state = ? AND removed_at >= ?)))
        OR (state = ? AND done_ms >= ? AND json_extract(close_source_json, '$.suggestionId') LIKE 'missy:%')
        ORDER BY rowid`,
      TodoState.ADDED,
      TodoState.DONE,
      since,
      TodoState.DISMISSED,
      new Date(since).toISOString(),
      TodoState.DONE,
      since,
    )
    .toArray();
}

const saveUndo = (sql: SqlExecutor, todoId: string, undo: Undo | null): void => {
  sql.exec("UPDATE todo SET ask_undo_json = ? WHERE todo_id = ?", undo === null ? null : JSON.stringify(undo), todoId);
};

/** 期限要改之前呼叫：記下原本的日期，改完後等到那天才再出現。 */
export function todoAskDueChanging(sql: SqlExecutor, todoId: string): void {
  const row = rowOf(sql, todoId);
  if (row === undefined) return;
  const ask = readAsk(row);
  const closed = missyUndoOf(row);
  if (closed !== null) {
    // 收掉後才改的日期：復原後照新日期等，舊的「還沒」不能再把它蓋回去。
    saveUndo(sql, todoId, { ...closed, show: SHOW_WHEN_DUE, previous: null });
    if (ask !== null) writeAsk(sql, todoId, { ...ask, resultText: "", needsWonConfirm: false, touched: true });
    return;
  }
  if (ask === null) return;
  saveUndo(sql, todoId, {
    kind: "due",
    show: num(row, "ask_show"),
    dueState: num(row, "due_state"),
    dueAt: maybeText(row, "due_at"),
    dueDate: maybeText(row, "due_date"),
    dueSource: num(row, "due_source"),
  });
  writeAsk(sql, todoId, { ...ask, resultText: "", needsWonConfirm: false, touched: true });
  sql.exec("UPDATE todo SET ask_show = ? WHERE todo_id = ?", SHOW_WHEN_DUE, todoId);
}

/** 回「還沒」改了日期之後：留一句結果給對話框那張卡。 */
export function todoAskReplied(sql: SqlExecutor, todoId: string, dueDate: string): void {
  const row = rowOf(sql, todoId);
  const ask = row === undefined ? null : readAsk(row);
  if (ask === null) return;
  const [, month, day] = dueDate.split("-").map(Number);
  writeAsk(sql, todoId, {
    ...ask,
    resultText: month && day ? `好，${month}月${day}日再拿出來。` : "好，改天再拿出來。",
    deferredUntil: dueDate,
  });
}

/**
 * 待辦動作寫完後呼叫（`before` 是動作前那一列），跟那次寫入同一個交易。
 * 不管從對話框、首頁還是商機頁按，結果都一樣。
 */
export function todoAskAfterAction(sql: SqlExecutor, before: unknown, kind: TodoActionKind, nowMs: number): void {
  const closed = missyUndoOf(before);
  if (closed !== null) return afterMissyClosed(sql, before, kind, closed, nowMs);
  const stored = readAsk(before);
  if (stored === null) return;
  const { deferredUntil: _, ...previous } = stored; // 任何新的回答都蓋掉上一次的「還沒」
  const ask: StoredAsk = { ...previous, touched: true };
  const todoId = text(before, "todo_id");
  const show = num(before, "ask_show");
  const state = num(before, "state");
  const nowIso = new Date(nowMs).toISOString();
  switch (kind) {
    case TodoActionKind.COMPLETE:
      if (state !== TodoState.DONE) completeAsk(sql, todoId, text(before, "text"), ask, show, nowIso);
      return;
    case TodoActionKind.REMOVE:
      if (state !== TodoState.DISMISSED) removeAsk(sql, todoId, ask, show, nowIso);
      return;
    case TodoActionKind.SNOOZE: {
      saveUndo(sql, todoId, { kind: "snooze", show });
      writeAsk(sql, todoId, { ...ask, resultText: "", needsWonConfirm: false });
      // 說好的日子還沒到的照舊等到那天（到期提醒）；其他的稍後回來要重新拿一個當天名額。
      const agreedLater = show === SHOW_WHEN_DUE && dueDayOf(before) > dayOf(nowMs);
      sql.exec("UPDATE todo SET ask_show = ? WHERE todo_id = ?", agreedLater ? SHOW_WHEN_DUE : SHOW_WAITING, todoId);
      return;
    }
    case TodoActionKind.ADD:
      revertAsk(sql, todoId, ask, maybeText(before, "ask_undo_json"), nowIso);
      return;
    default:
      return;
  }
}

function completeAsk(sql: SqlExecutor, todoId: string, todoText: string, ask: StoredAsk, show: number, nowIso: string): void {
  const stage = dealStageOf(sql, ask.dealId);
  let progressSeq: number | null = null;
  let stageSeq: number | null = null;
  let resultText = "已記下完成。";
  let needsWonConfirm = false;
  if (stage !== null) {
    if (ACTION_ITEMS.has(ask.itemId)) progressSeq = recordAskedProgressDone(sql, ask.dealId, ask.itemId, todoText, nowIso);
    const open = stage !== DealStage.WON && stage !== DealStage.LOST;
    if (open && ask.targetStage === DealStage.WON) {
      needsWonConfirm = true;
      resultText = WON_QUESTION;
    } else if (open && ask.targetStage > stage && ask.targetStage < DealStage.WON) {
      sql.exec("INSERT OR IGNORE INTO deal_stage_base (deal_id, stage) VALUES (?, ?)", ask.dealId, stage);
      recordHumanStageChange(sql, ask.dealId, stage, ask.targetStage, nowIso);
      stageSeq = latestStageSeq(sql, ask.dealId);
      resultText = `已記下完成，階段從「${STAGE_LABELS[stage] ?? ""}」改為「${STAGE_LABELS[ask.targetStage] ?? ""}」。`;
    }
  }
  saveUndo(sql, todoId, { kind: "complete", stageSeq, previousStage: stage ?? 0, progressSeq, show });
  writeAsk(sql, todoId, { ...ask, resultText, needsWonConfirm });
}

const latestStageSeq = (sql: SqlExecutor, dealId: string): number | null => {
  const latest = sql
    .exec("SELECT seq FROM deal_stage_human_change WHERE deal_id = ? ORDER BY seq DESC LIMIT 1", dealId)
    .toArray()[0];
  return latest === undefined ? null : num(latest, "seq");
};

/** 移除＝同一件事不再提；回傳寫了哪幾筆，復原時拿掉。 */
function suppressRemoved(sql: SqlExecutor, todoId: string, ask: StoredAsk, nowIso: string): string[] {
  const deal = sql.exec("SELECT brand_id FROM deal WHERE deal_id = ?", ask.dealId).toArray()[0];
  const keys = [`projection:todo:${todoId}`];
  if (deal !== undefined) {
    const key = `${SUPPRESSION_PREFIX}${ask.dealId}:${ask.topicKey}`;
    const brandId = text(deal, "brand_id");
    const known = sql.exec("SELECT 1 AS hit FROM suppression WHERE brand_id = ? AND question_key = ?", brandId, key).toArray();
    if (known.length === 0) {
      sql.exec("INSERT INTO suppression (brand_id, question_key, created_at) VALUES (?, ?, ?)", brandId, key, nowIso);
      keys.push(key);
    }
  }
  return keys;
}

function removeAsk(sql: SqlExecutor, todoId: string, ask: StoredAsk, show: number, nowIso: string): void {
  const keys = suppressRemoved(sql, todoId, ask, nowIso);
  saveUndo(sql, todoId, { kind: "remove", keys, show });
  writeAsk(sql, todoId, { ...ask, resultText: "好，以後不再拿出這件事。", needsWonConfirm: false });
}

function revertAsk(sql: SqlExecutor, todoId: string, ask: StoredAsk, undoJson: string | null, nowIso: string): void {
  if (undoJson === null) {
    writeAsk(sql, todoId, { ...ask, resultText: "", needsWonConfirm: false });
    return;
  }
  const undo = parseJson(undoJson) as unknown as Undo;
  let resultText = "已復原。";
  if (undo.kind === "complete") {
    if (undo.progressSeq !== null) undoAskedProgressDone(sql, ask.dealId, ask.itemId, undo.progressSeq, nowIso);
    if (undo.stageSeq !== null) {
      if (latestStageSeq(sql, ask.dealId) === undo.stageSeq) {
        sql.exec("DELETE FROM deal_stage_human_change WHERE seq = ?", undo.stageSeq);
        recomputeStage(sql, ask.dealId, nowIso);
        resultText = `已復原，階段回到「${STAGE_LABELS[undo.previousStage] ?? ""}」。`;
      } else {
        resultText = "已復原。階段後來改過，所以沒有改回。";
      }
    } else if (ask.needsWonConfirm && dealStageOf(sql, ask.dealId) === DealStage.WON) {
      resultText = "已復原。階段後來改過，所以沒有改回。";
    }
  } else if (undo.kind === "remove") {
    for (const key of undo.keys) sql.exec("DELETE FROM suppression WHERE question_key = ?", key);
  } else if (undo.kind === "due") {
    sql.exec(
      "UPDATE todo SET due_state = ?, due_at = ?, due_date = ?, due_source = ? WHERE todo_id = ?",
      undo.dueState,
      undo.dueAt,
      undo.dueDate,
      undo.dueSource,
      todoId,
    );
  }
  sql.exec("UPDATE todo SET ask_show = ? WHERE todo_id = ?", undo.show, todoId);
  saveUndo(sql, todoId, null);
  writeAsk(sql, todoId, { ...ask, resultText, needsWonConfirm: false });
}

/** Missy 收掉的那件：只有「復原」把它放回收掉前；期間的其他動作不蓋掉那包資料。 */
function afterMissyClosed(sql: SqlExecutor, before: unknown, kind: TodoActionKind, closed: MissyUndo, nowMs: number): void {
  const todoId = text(before, "todo_id");
  const ask = readAsk(before);
  if (kind === TodoActionKind.REMOVE && ask !== null) {
    saveUndo(sql, todoId, { ...closed, removedKeys: suppressRemoved(sql, todoId, ask, new Date(nowMs).toISOString()) });
  }
  if (kind !== TodoActionKind.ADD) return;
  for (const key of closed.removedKeys ?? []) sql.exec("DELETE FROM suppression WHERE question_key = ?", key);
  sql.exec(
    "UPDATE todo SET snoozed_until = ?, ask_show = ?, ask_undo_json = ? WHERE todo_id = ?",
    closed.snoozedUntil,
    ask === null ? 0 : closed.show,
    closed.previous,
    todoId,
  );
  if (ask !== null) writeAsk(sql, todoId, { ...ask, touched: true });
}

/** Missy 在這場找到「已經做完」的原句：附依據完成，不推階段（交給既有的階段判斷）。 */
export function completeTodoByMissy(
  sql: SqlExecutor,
  input: { readonly todoId: string; readonly dealId: string; readonly draftId: string; readonly quote: string; readonly nowMs: number },
): boolean {
  if (input.quote === "" || !draftStillOnDeal(sql, input.draftId, input.dealId)) return false;
  const row = rowOf(sql, input.todoId);
  if (row === undefined || maybeText(row, "deal_id") !== input.dealId || num(row, "state") !== TodoState.ADDED) return false;
  const closeSource = create(TodoCloseSourceSchema, {
    suggestionId: `missy:${input.draftId}`,
    quote: [...input.quote].slice(0, 60).join(""),
    closedAt: timestampFromDate(new Date(input.nowMs)),
  });
  // 提問留在原地、只是收起來。
  const undo: MissyUndo = {
    kind: "missy",
    show: num(row, "ask_show"),
    snoozedUntil: maybeText(row, "snoozed_until"),
    previous: maybeText(row, "ask_undo_json"),
  };
  sql.exec(
    "UPDATE todo SET state = ?, snoozed_until = NULL, close_source_json = ?, done_ms = ?, ask_show = 0, revision = revision + 1 WHERE todo_id = ?",
    TodoState.DONE,
    JSON.stringify(toJson(TodoCloseSourceSchema, closeSource)),
    input.nowMs,
    input.todoId,
  );
  saveUndo(sql, input.todoId, undo);
  return true;
}

/** Missy 收掉待辦時附的那句，出處是這一場（`missy:<draftId>`）。 */
const MISSY_QUOTE = "json_extract(close_source_json, '$.suggestionId') LIKE 'missy:%' AND json_extract(close_source_json, '$.quote') <> ''";

/** 這場轉私人或刪除：原句與出處清掉；私人刪除連掛在別件上的提問一起拿掉。待辦本身照既有刪除規則處理。 */
export function forgetDraftTodoAskSources(sql: SqlExecutor, draftId: string, draftOnly: boolean): void {
  const fromDraft = "json_extract(ask_json, '$.draftId') = ?";
  if (draftOnly) {
    // 草稿沒了就不能再給「看會議」。版號前進，手機才會換掉自己那一份。
    sql.exec(`UPDATE todo SET ask_json = json_set(ask_json, '$.quote', '', '$.draftId', ''), revision = revision + 1 WHERE ${fromDraft}`, draftId);
  } else {
    sql.exec(`UPDATE todo SET ask_json = NULL, ask_show = 0, ask_undo_json = NULL, revision = revision + 1 WHERE ${fromDraft}`, draftId);
  }
  sql.exec(
    "UPDATE todo SET close_source_json = json_set(close_source_json, '$.quote', ''), revision = revision + 1 WHERE json_extract(close_source_json, '$.suggestionId') = ?",
    `missy:${draftId}`,
  );
}

export function purgeExpiredTodoAskQuotes(sql: SqlExecutor, nowIso: string): void {
  const due = "ask_json IS NOT NULL AND json_extract(ask_json, '$.quote') <> '' AND json_extract(ask_json, '$.quoteExpiresAt') <= ?";
  const closedBefore = Date.parse(nowIso) - QUOTE_TTL_MS;
  const draftIds = new Set(
    sql
      .exec(
        `SELECT json_extract(ask_json, '$.draftId') AS draft FROM todo WHERE ${due}
          UNION SELECT substr(json_extract(close_source_json, '$.suggestionId'), 7) FROM todo WHERE ${MISSY_QUOTE} AND done_ms <= ?`,
        nowIso,
        closedBefore,
      )
      .toArray()
      .map((row) => text(row, "draft")),
  );
  sql.exec(`UPDATE todo SET ask_json = json_set(ask_json, '$.quote', '') WHERE ${due}`, nowIso);
  sql.exec(
    `UPDATE todo SET close_source_json = json_set(close_source_json, '$.quote', ''), revision = revision + 1 WHERE ${MISSY_QUOTE} AND done_ms <= ?`,
    closedBefore,
  );
  scrubReceiptQuotesForDrafts(sql, draftIds); // 回執裡存的待辦卡副本也不能帶回原句
}

export function nextTodoAskQuoteExpiryMs(sql: SqlExecutor): number | null {
  const next = (query: string): string | number | null => {
    const value = (sql.exec(query).toArray()[0] as Record<string, unknown> | undefined)?.["next"];
    return typeof value === "string" || typeof value === "number" ? value : null;
  };
  const asked = next(
    "SELECT MIN(json_extract(ask_json, '$.quoteExpiresAt')) AS next FROM todo WHERE ask_json IS NOT NULL AND json_extract(ask_json, '$.quote') <> ''",
  );
  const closed = next(`SELECT MIN(done_ms) AS next FROM todo WHERE ${MISSY_QUOTE}`);
  const times = [
    ...(typeof asked === "string" && asked !== "" ? [Date.parse(asked)] : []),
    ...(typeof closed === "number" ? [closed + QUOTE_TTL_MS] : []),
  ];
  return times.length === 0 ? null : Math.min(...times);
}
