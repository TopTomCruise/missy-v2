// 票 #543：待辦上「提問」欄位的讀法與歸屬變動。只依賴契約型別，讓待辦卡、自動歸屬等底層模組能用而不繞成環。
import { create } from "@bufbuild/protobuf";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";

import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { TodoAskSchema, TodoState, type TodoAsk } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import { parseJson } from "./body";
import type { SqlExecutor } from "./migrations";
import { maybeText, num } from "./rows";

/** `todo.ask_show`：只在到期那天出現／等一個當天名額／已經拿出來。 */
export const SHOW_WHEN_DUE = 0;
export const SHOW_WAITING = 1;
export const SHOW_ON = 2;

export interface StoredAsk {
  /** 這件是 Missy 為了提問新開的。 */
  readonly created: boolean;
  /** 原本還在建議中，是 Missy 掛提問時加入的。 */
  readonly wasSuggested: boolean;
  readonly dealId: string;
  readonly draftId: string;
  readonly topicKey: string;
  readonly itemId: string;
  readonly targetStage: number;
  readonly reason: string;
  readonly doneLabel: string;
  readonly notYetLabel: string;
  readonly skipLabel: string;
  readonly notYetDueDate: string;
  quote: string;
  readonly quoteOccurredAt: string;
  readonly quoteExpiresAt: string;
  resultText: string;
  needsWonConfirm: boolean;
  /** 回過「還沒」並改了日期：改到哪天；那句結果帶到那天為止。 */
  deferredUntil?: string;
  /** 使用者碰過（回答、改字、改期限、復原）：改歸時不能當沒碰過的收掉。 */
  touched?: boolean;
}
const taipeiDay = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Taipei", year: "numeric", month: "2-digit", day: "2-digit" });

/** 「好，X 再拿出來」到了那天就不再帶；其他結果照原樣。 */
const resultTextAt = (ask: StoredAsk, nowMs: number): string => {
  const reached = ask.deferredUntil !== undefined && ask.deferredUntil !== "" && ask.deferredUntil <= taipeiDay.format(nowMs);
  return reached ? "" : ask.resultText;
};

/** 回過「還沒」走稍後的那件：稍後時間到了也要先拿到當天名額。 */
export const awaitingTurn = (row: unknown): boolean =>
  num(row, "ask_show") === SHOW_WAITING && maybeText(row, "snoozed_until") !== null;

/** Missy 依會議收掉的那件：提問先收起來，按「復原」再放回去。 */
const closedByMissy = (row: unknown): boolean => {
  const json = maybeText(row, "ask_undo_json");
  return json !== null && (parseJson(json) as { kind?: string }).kind === "missy";
};

export const markTodoAskTouched = (sql: SqlExecutor, todoId: string): void => {
  sql.exec("UPDATE todo SET ask_json = json_set(ask_json, '$.touched', 1) WHERE todo_id = ? AND ask_json IS NOT NULL", todoId);
};

export const readAsk = (row: unknown): StoredAsk | null => {
  const json = maybeText(row, "ask_json");
  return json === null ? null : (parseJson(json) as unknown as StoredAsk);
};

export const dealStageOf = (sql: SqlExecutor, dealId: string): number | null => {
  const deal = sql.exec("SELECT stage FROM deal WHERE deal_id = ?", dealId).toArray()[0];
  return deal === undefined ? null : num(deal, "stage");
};

/** 待辦卡上的 `ask`；沒有就是一般待辦。 */
export function todoAskMessage(sql: SqlExecutor, row: unknown, nowMs = Date.now()): TodoAsk | undefined {
  const ask = readAsk(row);
  if (ask === null || closedByMissy(row)) return undefined;
  const won = ask.needsWonConfirm && dealStageOf(sql, ask.dealId) === DealStage.WON;
  const expired = ask.quoteExpiresAt !== "" && ask.quoteExpiresAt <= new Date(nowMs).toISOString();
  const quote = expired ? "" : ask.quote;
  return create(TodoAskSchema, {
    reason: ask.reason,
    doneLabel: ask.doneLabel,
    notYetLabel: ask.notYetLabel,
    skipLabel: ask.skipLabel,
    surfacedDate: num(row, "ask_show") === SHOW_ON ? (maybeText(row, "ask_surfaced_date") ?? "") : "",
    notYetDueDate: ask.notYetDueDate,
    quote,
    ...(quote === "" || ask.quoteOccurredAt === "" ? {} : { quoteOccurredAt: timestampFromDate(new Date(ask.quoteOccurredAt)) }),
    quoteDraftId: ask.draftId,
    resultText: won ? "已記下完成，已標成成交。" : resultTextAt(ask, nowMs),
    needsWonConfirm: ask.needsWonConfirm && !won,
    awaitingTurn: awaitingTurn(row),
  });
}

/**
 * Missy 開的（或替使用者加入的）、還沒人回答過的那件。它不算使用者動過的內容，
 * 不能因為它就讓自動歸屬或自動建立的商機復原不掉。
 */
export const UNTOUCHED_MISSY_TODO_SQL = `(ask_json IS NOT NULL AND ask_undo_json IS NULL AND json_extract(ask_json, '$.touched') IS NULL AND state = ${TodoState.ADDED}
  AND (COALESCE(json_extract(ask_json, '$.created'), 0) = 1 OR COALESCE(json_extract(ask_json, '$.wasSuggested'), 0) = 1))`;

/**
 * 這場改歸：提問是針對原商機的，拿掉。解除歸屬時沒人碰過的連待辦一起收回；
 * 改歸別的商機或使用者已經回答過的，待辦照一般待辦跟著草稿走。
 */
export function detachTodoAsksForMove(sql: SqlExecutor, draftId: string, newDealId: string): void {
  const moved = "json_extract(ask_json, '$.draftId') = ? AND json_extract(ask_json, '$.dealId') <> ?";
  if (newDealId === "") {
    sql.exec(
      `DELETE FROM todo WHERE ${moved} AND ${UNTOUCHED_MISSY_TODO_SQL} AND json_extract(ask_json, '$.created') = 1`,
      draftId,
      newDealId,
    );
    sql.exec(
      `UPDATE todo SET state = ? WHERE ${moved} AND ${UNTOUCHED_MISSY_TODO_SQL}`,
      TodoState.SUGGESTED,
      draftId,
      newDealId,
    );
  }
  // Missy 收掉的那件也一樣拿掉提問，只留「收掉前」的時間，復原才不會把舊商機的提問帶回來。
  const closed = "COALESCE(json_extract(ask_undo_json, '$.kind'), '') = 'missy'";
  sql.exec(
    `UPDATE todo SET ask_json = NULL, ask_show = 0,
      ask_undo_json = CASE WHEN ${closed} THEN json_set(ask_undo_json, '$.previous', NULL) END, revision = revision + 1
      WHERE ${moved} AND (state IN (?, ?) OR ${closed})`,
    draftId,
    newDealId,
    TodoState.ADDED,
    TodoState.SUGGESTED,
  );
}
