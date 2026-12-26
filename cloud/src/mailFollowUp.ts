/**
 * 票 #474：客戶回信後輪到誰跟進、哪一天、為什麼。
 * 只存約定日與短句（不存信件全文），由既有讀信判斷寫入；到約定日再由今天先追重看。
 */
import { TodoState } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import { taipeiDay, textOf, fold, type Row } from "./chatLookups";
import type { MailFollowUp } from "./mailJudgement";
import type { SqlExecutor } from "./migrations";

const DAY = 86_400_000;
const rowsOf = (sql: SqlExecutor, query: string, ...args: (string | number)[]): Row[] =>
  sql.exec(query, ...args).toArray() as Row[];
const dayStart = (day: string): number => Date.parse(`${day}T00:00:00+08:00`);
const daysBetween = (from: string, to: string): number => Math.round((dayStart(to) - dayStart(from)) / DAY);
const clip = (raw: string, max: number): string => [...raw.replace(/\s+/g, " ").trim()].slice(0, max).join("").trim();

export interface FollowUpRow {
  readonly brandId: string;
  readonly dealId: string;
  readonly threadId: string;
  readonly sourceMessageId: string;
  readonly sourceMs: number;
  readonly action: "wait" | "act";
  readonly dueDate: string;
  readonly nextStep: string;
  readonly basis: string;
}

export interface BriefFollowUp {
  readonly action: "wait" | "act";
  readonly dueDate: string;
  readonly overdueDays: number;
  readonly nextStep: string;
  readonly basis: string;
}

const rowOf = (row: Row): FollowUpRow => ({
  brandId: textOf(row, "brand_id"),
  dealId: textOf(row, "deal_id"),
  threadId: textOf(row, "thread_id"),
  sourceMessageId: textOf(row, "source_message_id"),
  sourceMs: Number(row["source_ms"] ?? 0),
  action: textOf(row, "action") === "act" ? "act" : "wait",
  dueDate: textOf(row, "due_date"),
  nextStep: textOf(row, "next_step"),
  basis: textOf(row, "basis"),
});

export function loadFollowUp(sql: SqlExecutor, brandId: string): FollowUpRow | null {
  const row = rowsOf(sql, "SELECT * FROM mail_followup WHERE brand_id = ?", brandId)[0];
  return row === undefined || textOf(row, "action") === "clear" ? null : rowOf(row);
}

/** 只有既有同步真的看到同一串新寄件，而且寄在承諾之後，才算已交付；留 clear 記號擋較舊的信補回來。 */
export function clearFollowUpOnSent(sql: SqlExecutor, input: { readonly threadId: string; readonly sentMs: number }): void {
  if (input.threadId === "") return;
  sql.exec(
    `UPDATE mail_followup SET action = 'clear', source_ms = ?, due_date = '', next_step = '', basis = '', updated_ms = ?
      WHERE thread_id = ? AND action != 'clear' AND source_ms < ?`,
    input.sentMs,
    input.sentMs,
    input.threadId,
    input.sentMs,
  );
}

function clearTombstone(sql: SqlExecutor, input: { readonly brandId: string; readonly threadId: string; readonly messageId: string; readonly sourceMs: number; readonly nowMs: number }): void {
  sql.exec(
    `INSERT INTO mail_followup (brand_id, deal_id, thread_id, source_message_id, source_ms, action, due_date, next_step, basis, updated_ms)
     VALUES (?, '', ?, ?, ?, 'clear', '', '', '', ?)
     ON CONFLICT (brand_id) DO UPDATE SET
       thread_id = excluded.thread_id, source_message_id = excluded.source_message_id, source_ms = excluded.source_ms,
       action = 'clear', due_date = '', next_step = '', basis = '', updated_ms = excluded.updated_ms
     WHERE excluded.source_ms >= mail_followup.source_ms`,
    input.brandId,
    input.threadId,
    input.messageId,
    input.sourceMs,
    input.nowMs,
  );
}

/** 讀信判斷的結果寫進來：同一家只留一筆；亂序的舊信不蓋掉較新的約定。 */
export function applyMailFollowUp(
  sql: SqlExecutor,
  input: {
    readonly brandId: string;
    readonly dealId: string;
    readonly threadId: string;
    readonly messageId: string;
    readonly receivedMs: number;
    readonly followUp: MailFollowUp | null;
    readonly nowMs: number;
  },
): void {
  const update = input.followUp;
  if (input.brandId === "" || update === null) return;
  if (update.action === "clear") {
    clearTombstone(sql, { brandId: input.brandId, threadId: input.threadId, messageId: input.messageId, sourceMs: input.receivedMs, nowMs: input.nowMs });
    return;
  }
  if (update.dueDate === "") return;
  if (input.threadId !== "") {
    const sent = rowsOf(sql, "SELECT last_sent_ms FROM mail_sent_thread WHERE thread_id = ?", input.threadId)[0];
    if (sent !== undefined && Number(sent["last_sent_ms"]) > input.receivedMs) return;
  }
  sql.exec(
    `INSERT INTO mail_followup (brand_id, deal_id, thread_id, source_message_id, source_ms, action, due_date, next_step, basis, updated_ms)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT (brand_id) DO UPDATE SET
       deal_id = CASE WHEN excluded.deal_id != '' THEN excluded.deal_id ELSE mail_followup.deal_id END,
       thread_id = excluded.thread_id, source_message_id = excluded.source_message_id, source_ms = excluded.source_ms,
       action = excluded.action, due_date = excluded.due_date, next_step = excluded.next_step,
       basis = excluded.basis, updated_ms = excluded.updated_ms
     WHERE excluded.source_ms >= mail_followup.source_ms`,
    input.brandId,
    input.dealId,
    input.threadId,
    input.messageId,
    input.receivedMs,
    update.action,
    update.dueDate,
    update.nextStep,
    update.basis,
    input.nowMs,
  );
}

function completedMatchingTodo(sql: SqlExecutor, row: FollowUpRow): boolean {
  const target = fold(row.nextStep);
  if (target.length < 2) return false;
  const done = rowsOf(
    sql,
    `SELECT todo.text FROM todo JOIN deal ON deal.deal_id = todo.deal_id
      WHERE deal.brand_id = ? AND todo.state = ? ORDER BY todo.rowid DESC LIMIT 30`,
    row.brandId,
    TodoState.DONE,
  );
  return done.some((todo) => {
    const text = fold(textOf(todo, "text"));
    if (text.length < 2) return false;
    return text === target || text.includes(target) || target.includes(text);
  });
}

/** 已經交付（同串寄件在承諾後）或同一件事已完成：把舊追蹤收掉，不再重複催。 */
function settled(sql: SqlExecutor, row: FollowUpRow): boolean {
  if (row.threadId !== "") {
    const sent = rowsOf(sql, "SELECT last_sent_ms FROM mail_sent_thread WHERE thread_id = ?", row.threadId)[0];
    if (sent !== undefined && Number(sent["last_sent_ms"]) > row.sourceMs) {
      const sentMs = Number(sent["last_sent_ms"]);
      sql.exec(
        "UPDATE mail_followup SET action = 'clear', source_ms = ?, updated_ms = ?, due_date = '', next_step = '', basis = '' WHERE brand_id = ? AND source_ms = ?",
        sentMs,
        sentMs,
        row.brandId,
        row.sourceMs,
      );
      return true;
    }
  }
  if (completedMatchingTodo(sql, row)) {
    sql.exec("DELETE FROM mail_followup WHERE brand_id = ? AND source_ms = ?", row.brandId, row.sourceMs);
    return true;
  }
  return false;
}

export interface LiveFollowUp extends BriefFollowUp {
  readonly due: boolean;
}

/** 這個品牌現在的追蹤：還沒到約定日回 due=false（先等），到期／逾期回 due=true（今天先追）。 */
export function briefFollowUp(sql: SqlExecutor, brandId: string, dealId: string, today: string): LiveFollowUp | null {
  const row = loadFollowUp(sql, brandId);
  if (row === null || (row.dealId !== "" && row.dealId !== dealId)) return null;
  if (settled(sql, row)) return null;
  if (row.dueDate === "") return null;
  const overdueDays = row.dueDate < today ? daysBetween(row.dueDate, today) : 0;
  return {
    action: row.action,
    dueDate: row.dueDate,
    overdueDays,
    nextStep: row.nextStep,
    basis: row.basis,
    due: row.dueDate <= today,
  };
}

export const followUpFingerprint = (followUp: BriefFollowUp): string =>
  JSON.stringify({
    action: followUp.action,
    dueDate: followUp.dueDate,
    nextStep: followUp.nextStep,
    basis: followUp.basis,
  });

/** 給讀信判斷參考的既有資料：只帶短句與日期（已存紀錄、待辦、近期來信與目前約定），不含全文。 */
export function followUpContextFor(sql: SqlExecutor, brandId: string, dealId = ""): string {
  if (brandId === "") return "";
  const dealRow = rowsOf(sql, "SELECT deal_id FROM deal WHERE brand_id = ? ORDER BY updated_at DESC, rowid DESC LIMIT 1", brandId)[0];
  const deal = dealId !== "" ? dealId : dealRow === undefined ? "" : textOf(dealRow, "deal_id");
  const lines: string[] = [];
  const current = loadFollowUp(sql, brandId);
  if (current !== null) {
    lines.push(`目前約定：${current.dueDate} ${current.action === "wait" ? "等對方" : "我這邊要做"}「${current.nextStep}」（${current.basis}）`);
  }
  if (deal !== "") {
    const todos = rowsOf(
      sql,
      "SELECT text, due_date, due_at, state FROM todo WHERE deal_id = ? AND state IN (?, ?, ?) ORDER BY rowid DESC LIMIT 8",
      deal,
      TodoState.ADDED,
      TodoState.SUGGESTED,
      TodoState.DONE,
    );
    for (const todo of todos.reverse()) {
      const state = Number(todo["state"]) === TodoState.DONE ? "已完成" : Number(todo["state"]) === TodoState.ADDED ? "已加入" : "建議";
      const due = textOf(todo, "due_date") || (textOf(todo, "due_at") === "" ? "" : taipeiDay.format(new Date(textOf(todo, "due_at"))));
      lines.push(`待辦（${state}${due === "" ? "" : `，期限 ${due}`}）：${clip(textOf(todo, "text"), 80)}`);
    }
    for (const note of rowsOf(sql, "SELECT occurred_on, text FROM deal_note WHERE deal_id = ? ORDER BY occurred_on DESC, rowid DESC LIMIT 6", deal)) {
      lines.push(`紀錄 ${textOf(note, "occurred_on")}：${clip(textOf(note, "text"), 80)}`);
    }
  }
  const mails = rowsOf(
    sql,
    "SELECT day, summary, excerpt FROM mail_record WHERE brand_id = ? ORDER BY received_ms DESC, message_id DESC LIMIT 6",
    brandId,
  );
  for (const mail of mails.reverse()) {
    const snippet = textOf(mail, "summary") || textOf(mail, "excerpt");
    if (snippet !== "") lines.push(`來信 ${textOf(mail, "day")}：${clip(snippet, 80)}`);
  }
  return lines.join("\n").slice(0, 1400);
}
