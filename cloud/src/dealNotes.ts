// 往來紀錄與品牌備註的資料規則（票 #396）。交易、回執與帳號檢查在 WorkspaceDO。
import { create } from "@bufbuild/protobuf";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";

import { DealNoteSchema, type DealNote } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { ApiError } from "./errors";
import { mintId } from "./ids";
import type { SqlExecutor } from "./migrations";

export const NOTE_MAX_CHARS = 1000;

/** 票 #443：匯入的紀錄認編號前綴（不必多一欄）。只有這種可以沒有日期。 */
const IMPORTED_PREFIX = "note_imp";
export const isImportedNote = (noteId: string): boolean => noteId.startsWith(`${IMPORTED_PREFIX}_`);

/** 手機時區最多比 UTC 快 14 小時：雲端只擋「任何時區看來都還沒到」的日期，手機照本地日期擋。 */
const MAX_AHEAD_MS = 14 * 60 * 60 * 1000;

export interface NoteRow {
  readonly noteId: string;
  readonly dealId: string;
  readonly text: string;
  readonly occurredOn: string;
  readonly revision: number;
  readonly createdAt: string;
  readonly updatedAt: string;
}

/** 紀錄內容：去頭尾空白，1–1000 字。 */
export function noteText(raw: string): string {
  const value = raw.trim();
  if (value.length === 0) throw ApiError.badRequest("紀錄內容不可空白");
  if ([...value].length > NOTE_MAX_CHARS) throw ApiError.badRequest("紀錄內容最多 1000 字");
  return value;
}

/** 品牌備註：空字串是清掉。 */
export function brandNoteText(raw: string): string {
  const value = raw.trim();
  if ([...value].length > NOTE_MAX_CHARS) throw ApiError.badRequest("備註最多 1000 字");
  return value;
}

/** `undated`＝匯入時原文算不出日期：空著，不替使用者編一天。 */
export function noteDate(raw: string, nowMs: number, undated = false): string {
  if (undated && raw === "") return "";
  const parsed = /^\d{4}-\d{2}-\d{2}$/.test(raw) ? new Date(`${raw}T00:00:00.000Z`) : null;
  // 2026-02-30 會被進位成 3 月：轉回字串不一樣就是不存在的日期。
  if (parsed === null || Number.isNaN(parsed.getTime()) || parsed.toISOString().slice(0, 10) !== raw) {
    throw ApiError.badRequest("日期格式不正確");
  }
  if (raw > new Date(nowMs + MAX_AHEAD_MS).toISOString().slice(0, 10)) throw ApiError.badRequest("日期不能晚於今天");
  return raw;
}

function noteRow(value: unknown): NoteRow {
  const row = value as Record<string, unknown>;
  return {
    noteId: String(row["note_id"]),
    dealId: String(row["deal_id"]),
    text: String(row["text"]),
    occurredOn: String(row["occurred_on"]),
    revision: Number(row["revision"]),
    createdAt: String(row["created_at"]),
    updatedAt: String(row["updated_at"]),
  };
}

export function loadNote(sql: SqlExecutor, noteId: string): NoteRow | null {
  const row = sql.exec("SELECT * FROM deal_note WHERE note_id = ?", noteId).toArray()[0];
  return row === undefined ? null : noteRow(row);
}

export function noteMessages(sql: SqlExecutor, dealId: string): DealNote[] {
  return sql
    .exec("SELECT * FROM deal_note WHERE deal_id = ? ORDER BY occurred_on DESC, created_at DESC, rowid DESC", dealId)
    .toArray()
    .map((value) => {
      const note = noteRow(value);
      return create(DealNoteSchema, {
        noteId: note.noteId,
        dealId: note.dealId,
        text: note.text,
        occurredOn: note.occurredOn,
        revision: BigInt(note.revision),
        createdAt: timestampFromDate(new Date(note.createdAt)),
        updatedAt: timestampFromDate(new Date(note.updatedAt)),
        imported: isImportedNote(note.noteId),
      });
    });
}

export function lastNoteOn(sql: SqlExecutor, dealId: string): string {
  const row = sql.exec("SELECT MAX(occurred_on) AS last FROM deal_note WHERE deal_id = ?", dealId).toArray()[0] as
    | { last?: unknown }
    | undefined;
  return typeof row?.last === "string" ? row.last : "";
}

/** 紀錄動過一次：只加商機的紀錄版號，不動 revision 與 updated_at。 */
function touch(sql: SqlExecutor, dealId: string): void {
  sql.exec("UPDATE deal SET notes_revision = notes_revision + 1 WHERE deal_id = ?", dealId);
}

export function insertNote(sql: SqlExecutor, dealId: string, text: string, occurredOn: string, now: string, imported = false): string {
  const noteId = mintId(imported ? IMPORTED_PREFIX : "note");
  sql.exec(
    "INSERT INTO deal_note (note_id, deal_id, text, occurred_on, revision, created_at, updated_at) VALUES (?, ?, ?, ?, 1, ?, ?)",
    noteId,
    dealId,
    text,
    occurredOn,
    now,
    now,
  );
  touch(sql, dealId);
  return noteId;
}

export function updateNote(sql: SqlExecutor, note: NoteRow, text: string, occurredOn: string, now: string): void {
  if (note.text === text && note.occurredOn === occurredOn) return;
  sql.exec(
    "UPDATE deal_note SET text = ?, occurred_on = ?, revision = ?, updated_at = ? WHERE note_id = ?",
    text,
    occurredOn,
    note.revision + 1,
    now,
    note.noteId,
  );
  touch(sql, note.dealId);
}

export function deleteNote(sql: SqlExecutor, note: NoteRow): void {
  sql.exec("DELETE FROM deal_note WHERE note_id = ?", note.noteId);
  touch(sql, note.dealId);
}
