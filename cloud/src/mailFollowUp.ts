/**
 * 票 #474：客戶回信後輪到誰跟進、哪一天、為什麼。
 * 語意由模型判斷並指名來源；這裡只驗結構、來源存在／同商機／有效版本、日期合法與去重。
 * 所有讀寫、結清、排期、早報投影與判信上下文都以同帳號同一 deal_id 為界線。
 */
import { TodoState } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { isClosedStage } from "./dealExpectedClose";
import { taipeiDay, textOf, type Row } from "./chatLookups";
import {
  isLegalDate,
  type FollowUpDecision,
  type FollowUpJudgeSource,
  type FollowUpSourceKind,
  type MailFollowUp,
} from "./mailJudgement";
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
  readonly updatedMs: number;
  readonly contextHash: string;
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
  updatedMs: Number(row["updated_ms"] ?? 0),
  contextHash: textOf(row, "context_hash"),
});

/** 來信歸屬的唯一解析：先沿用同品牌同 thread_id 唯一既有商機，再退回最近動過的開放商機。 */
export function resolveMailDeal(sql: SqlExecutor, brandId: string, threadId: string): string {
  if (brandId === "") return "";
  if (threadId !== "") {
    const rows = rowsOf(
      sql,
      `SELECT DISTINCT mail_record.deal_id AS deal_id
         FROM mail_record
         JOIN deal ON deal.deal_id = mail_record.deal_id
        WHERE mail_record.brand_id = ? AND mail_record.thread_id = ? AND deal.brand_id = ?`,
      brandId,
      threadId,
      brandId,
    );
    const ids = [...new Set(rows.map((row) => textOf(row, "deal_id")).filter((id) => id !== ""))];
    if (ids.length === 1) return ids[0]!;
  }
  const deals = rowsOf(sql, "SELECT deal_id, stage FROM deal WHERE brand_id = ? ORDER BY updated_at DESC, rowid DESC", brandId);
  const open = deals.find((deal) => !isClosedStage(Number(deal["stage"]) as DealStage));
  return open === undefined ? "" : textOf(open, "deal_id");
}

export function loadFollowUp(sql: SqlExecutor, dealId: string): FollowUpRow | null {
  if (dealId === "") return null;
  const row = rowsOf(sql, "SELECT * FROM mail_followup WHERE deal_id = ?", dealId)[0];
  return row === undefined || textOf(row, "action") === "clear" ? null : rowOf(row);
}

function clearTombstone(
  sql: SqlExecutor,
  input: { readonly brandId: string; readonly dealId: string; readonly threadId: string; readonly messageId: string; readonly sourceMs: number; readonly nowMs: number },
): boolean {
  const result = sql.exec(
    `INSERT INTO mail_followup (deal_id, brand_id, thread_id, source_message_id, source_ms, action, due_date, next_step, basis, updated_ms)
     VALUES (?, ?, ?, ?, ?, 'clear', '', '', '', ?)
     ON CONFLICT (deal_id) DO UPDATE SET
       brand_id = excluded.brand_id, thread_id = excluded.thread_id, source_message_id = excluded.source_message_id,
       source_ms = excluded.source_ms, action = 'clear', due_date = '', next_step = '', basis = '',
       updated_ms = excluded.updated_ms
     WHERE excluded.source_ms >= mail_followup.source_ms AND mail_followup.brand_id = excluded.brand_id`,
    input.dealId,
    input.brandId,
    input.threadId,
    input.messageId,
    input.sourceMs,
    input.nowMs,
  );
  return result.rowsWritten > 0;
}

function validSource(sql: SqlExecutor, brandId: string, dealId: string, source: MailFollowUp["sources"][number]): boolean {
  if (source.id === "" || dealId === "") return false;
  if (source.kind === "mail") {
    if (source.revision !== 0) return false;
    const row = rowsOf(sql, "SELECT brand_id, thread_id, deal_id FROM mail_record WHERE message_id = ?", source.id)[0];
    return row !== undefined &&
      textOf(row, "brand_id") === brandId &&
      textOf(row, "deal_id") === dealId &&
      resolveMailDeal(sql, brandId, textOf(row, "thread_id")) === dealId;
  }
  if (source.kind === "note") {
    const row = rowsOf(
      sql,
      `SELECT deal_note.deal_id, deal_note.revision
         FROM deal_note
         JOIN deal ON deal.deal_id = deal_note.deal_id
        WHERE deal_note.note_id = ? AND deal.brand_id = ?`,
      source.id,
      brandId,
    )[0];
    return row !== undefined && textOf(row, "deal_id") === dealId && Number(row["revision"]) === source.revision;
  }
  if (source.kind === "todo") {
    const row = rowsOf(
      sql,
      `SELECT todo.deal_id, todo.revision
         FROM todo
         JOIN deal ON deal.deal_id = todo.deal_id
        WHERE todo.todo_id = ? AND deal.brand_id = ?`,
      source.id,
      brandId,
    )[0];
    return row !== undefined && textOf(row, "deal_id") === dealId && Number(row["revision"]) === source.revision;
  }
  const row = rowsOf(sql, "SELECT updated_ms FROM mail_followup WHERE brand_id = ? AND deal_id = ? AND action != 'clear'", brandId, dealId)[0];
  return source.id === brandId && row !== undefined && Number(row["updated_ms"]) === source.revision;
}

/** 來源必須全部存在、屬於同帳號同商機，且版本仍是現在這一版。 */
export function validateFollowUpSources(
  sql: SqlExecutor,
  brandId: string,
  dealId: string,
  sources: readonly MailFollowUp["sources"][number][],
): boolean {
  if (sources.length === 0) return false;
  return sources.every((source) => validSource(sql, brandId, dealId, source));
}

export interface FollowUpEvalState {
  readonly brandId: string;
  readonly contextHash: string;
}

export function loadFollowUpEvalState(sql: SqlExecutor, dealId: string): FollowUpEvalState | null {
  if (dealId === "") return null;
  const row = rowsOf(sql, "SELECT brand_id, context_hash FROM followup_eval_state WHERE deal_id = ?", dealId)[0];
  return row === undefined ? null : { brandId: textOf(row, "brand_id"), contextHash: textOf(row, "context_hash") };
}

function setEvalState(sql: SqlExecutor, brandId: string, dealId: string, hash: string, nowMs: number): void {
  if (brandId === "" || dealId === "") return;
  sql.exec(
    `INSERT INTO followup_eval_state (deal_id, brand_id, context_hash, updated_ms) VALUES (?, ?, ?, ?)
     ON CONFLICT (deal_id) DO UPDATE SET brand_id = excluded.brand_id, context_hash = excluded.context_hash, updated_ms = excluded.updated_ms`,
    dealId,
    brandId,
    hash,
    nowMs,
  );
}

/** 只把模型實際看過的這份上下文指紋記成已評估（含 keep／uncertain／缺依據）。 */
export function markFollowUpEvaluated(sql: SqlExecutor, brandId: string, dealId: string, nowMs = Date.now(), hash = ""): void {
  if (brandId === "" || dealId === "") return;
  const currentHash = hash !== "" ? hash : followUpContextHashFor(sql, brandId, dealId);
  sql.exec("UPDATE mail_followup SET context_hash = ? WHERE brand_id = ? AND deal_id = ? AND action != 'clear'", currentHash, brandId, dealId);
  setEvalState(sql, brandId, dealId, currentHash, nowMs);
}

/** 模型判斷的結果寫入：同一商機只留一筆；亂序舊信不蓋新信；來源或日期不合格就不動提醒。 */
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
    /** 呼叫端已確認這份上下文仍是模型看到的那一版；false 時不寫狀態也不標已評估。 */
    readonly seen?: boolean;
  },
): boolean {
  if (input.brandId === "" || input.dealId === "") return false;
  if (input.seen === false) return false;
  const deal = rowsOf(sql, "SELECT brand_id FROM deal WHERE deal_id = ?", input.dealId)[0];
  if (deal !== undefined && textOf(deal, "brand_id") !== input.brandId) return false;
  const update = input.followUp;
  if (update === null || update.decision === "none" || update.decision === "keep" || update.decision === "uncertain") {
    markFollowUpEvaluated(sql, input.brandId, input.dealId, input.nowMs);
    return false;
  }
  if (!validateFollowUpSources(sql, input.brandId, input.dealId, update.sources) || !update.sources.some((source) => source.kind !== "followup")) {
    markFollowUpEvaluated(sql, input.brandId, input.dealId, input.nowMs);
    return false;
  }
  if (update.decision === "clear") {
    const cleared = clearTombstone(sql, { brandId: input.brandId, dealId: input.dealId, threadId: input.threadId, messageId: input.messageId, sourceMs: input.receivedMs, nowMs: input.nowMs });
    if (!cleared) return false;
    markFollowUpEvaluated(sql, input.brandId, input.dealId, input.nowMs);
    return true;
  }
  if (update.decision !== "wait" && update.decision !== "act") return false;
  if (!isLegalDate(update.dueDate) || update.dueDate === "") return false;
  const written = sql.exec(
    `INSERT INTO mail_followup (deal_id, brand_id, thread_id, source_message_id, source_ms, action, due_date, next_step, basis, updated_ms, sources_json)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT (deal_id) DO UPDATE SET
       brand_id = excluded.brand_id,
       thread_id = excluded.thread_id, source_message_id = excluded.source_message_id, source_ms = excluded.source_ms,
       action = excluded.action, due_date = excluded.due_date, next_step = excluded.next_step,
       basis = excluded.basis, updated_ms = excluded.updated_ms, sources_json = excluded.sources_json
     WHERE excluded.source_ms >= mail_followup.source_ms AND mail_followup.brand_id = excluded.brand_id`,
    input.dealId,
    input.brandId,
    input.threadId,
    input.messageId,
    input.receivedMs,
    update.decision,
    update.dueDate,
    update.nextStep,
    update.basis,
    input.nowMs,
    JSON.stringify(update.sources),
  );
  if (written.rowsWritten === 0) return false;
  const saved = loadFollowUp(sql, input.dealId);
  if (saved !== null) markFollowUpEvaluated(sql, input.brandId, input.dealId, input.nowMs);
  return true;
}

export interface LiveFollowUp extends BriefFollowUp {
  readonly due: boolean;
}

/** 這個商機現在的追蹤：還沒到約定日回 due=false（先等），到期／逾期回 due=true（今天先追）。 */
export function briefFollowUp(sql: SqlExecutor, brandId: string, dealId: string, today: string): LiveFollowUp | null {
  const row = loadFollowUp(sql, dealId);
  if (row === null || row.brandId !== brandId) return null;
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

function todoStateLabel(value: number): string {
  return TodoState[value] ?? String(value);
}

/** 同一商機可用的原信、後續紀錄、待辦與目前約定；每筆都帶可核對的 kind／id／revision／日期。 */
export function followUpSourcesFor(sql: SqlExecutor, brandId: string, dealId = ""): FollowUpJudgeSource[] {
  if (brandId === "" || dealId === "") return [];
  const sources: FollowUpJudgeSource[] = [];
  const current = loadFollowUp(sql, dealId);
  if (current !== null && current.brandId === brandId) {
    sources.push({
      kind: "followup",
      id: brandId,
      revision: current.updatedMs,
      date: current.dueDate,
      state: current.action,
      text: `${current.nextStep}｜${current.basis}`,
    });
  }
  const mails = rowsOf(sql, "SELECT message_id, day, summary, excerpt FROM mail_record WHERE brand_id = ? AND deal_id = ? ORDER BY received_ms DESC, message_id DESC LIMIT 8", brandId, dealId);
  for (const mail of mails) {
    const snippet = textOf(mail, "summary") || textOf(mail, "excerpt");
    sources.push({ kind: "mail", id: textOf(mail, "message_id"), revision: 0, date: textOf(mail, "day"), text: clip(snippet, 160) });
  }
  const notes = rowsOf(sql, "SELECT note_id, text, occurred_on, revision FROM deal_note WHERE deal_id = ? ORDER BY created_at DESC, rowid DESC LIMIT 8", dealId);
  for (const note of notes) {
    sources.push({ kind: "note", id: textOf(note, "note_id"), revision: Number(note["revision"]), date: textOf(note, "occurred_on"), text: clip(textOf(note, "text"), 160) });
  }
  const todos = rowsOf(
    sql,
    "SELECT todo_id, text, due_date, due_at, state, revision, done_ms FROM todo WHERE deal_id = ? AND state != ? ORDER BY rowid DESC LIMIT 8",
    dealId,
    TodoState.DISMISSED,
  );
  for (const todo of todos) {
    const state = Number(todo["state"]);
    const dueAt = textOf(todo, "due_at");
    const doneMs = Number(todo["done_ms"] ?? 0);
    const date = textOf(todo, "due_date") || (dueAt === "" ? "" : taipeiDay.format(new Date(dueAt))) || (doneMs > 0 ? taipeiDay.format(new Date(doneMs)) : "");
    sources.push({ kind: "todo", id: textOf(todo, "todo_id"), revision: Number(todo["revision"]), date, state: todoStateLabel(state), text: clip(textOf(todo, "text"), 160) });
  }
  return sources;
}

export function followUpContextFor(sql: SqlExecutor, brandId: string, dealId = ""): string {
  const sources = followUpSourcesFor(sql, brandId, dealId);
  return sources
    .map((source) => `- kind=${source.kind}｜id=${source.id}｜revision=${source.revision}｜日期：${source.date}${source.state === undefined || source.state === "" ? "" : `｜狀態：${source.state}`}｜${clip(source.text, 140)}`)
    .join("\n")
    .slice(0, 1800);
}

/** 上下文指紋：只有同一商機的原信、紀錄、待辦或目前約定真的變了才重新叫模型。 */
export function followUpContextHashFor(sql: SqlExecutor, brandId: string, dealId = ""): string {
  const raw = JSON.stringify(followUpSourcesFor(sql, brandId, dealId));
  let hash = 2166136261;
  for (let index = 0; index < raw.length; index += 1) {
    hash ^= raw.charCodeAt(index);
    hash = Math.imul(hash, 16777619);
  }
  return (hash >>> 0).toString(16);
}

export type { FollowUpDecision, FollowUpSourceKind };
