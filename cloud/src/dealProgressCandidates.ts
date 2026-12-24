// 會後草稿建議勾推進清單（票 #413）。一場同一項一筆；屬於哪個商機看草稿現在歸在哪，改選就跟著走。
// 這裡只管 `draft_progress_candidate` 這張表和回執裡的副本；版本前進與寫值在 `dealProgress.ts`。
import { create, fromJson, type JsonValue } from "@bufbuild/protobuf";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";

import {
  DealProgressCandidateSchema,
  DealProgressCandidateState,
  DealTermValueSchema,
  type DealProgressCandidate,
  type DealTermValue,
} from "../../contract/gen/ts/missy/v2/deal_progress_pb.js";
import type { SqlExecutor } from "./migrations";
import { maybeText, num } from "./rows";

const MAX_QUOTE_CHARS = 60;
const QUOTE_TTL_MS = 30 * 24 * 60 * 60 * 1000;
const { PENDING, CONFIRMED, KEPT } = DealProgressCandidateState;

export interface CandidateRow {
  readonly draftId: string;
  readonly itemId: string;
  /** null＝勾完成。 */
  readonly valueJson: string | null;
  readonly quote: string;
  readonly occurredAt: string;
  readonly expiresAt: string;
  readonly state: DealProgressCandidateState;
  /** 確認前那一項的樣子和確認後的版本，給復原用。 */
  readonly previousJson: string | null;
  readonly confirmedRevision: number;
}

/** 草稿解析出來的一項建議。 */
export interface PlannedProgress {
  readonly itemId: string;
  readonly valueJson: string | null;
  readonly sourceRef: { readonly excerpt: string };
}

export interface DraftProgressInput {
  readonly startedAt: string;
  readonly completedAt: string;
  readonly plan: { readonly progress?: readonly PlannedProgress[] };
}

const rowOf = (row: unknown): CandidateRow => ({
  draftId: maybeText(row, "draft_id") ?? "",
  itemId: maybeText(row, "item_id") ?? "",
  valueJson: maybeText(row, "value_json"),
  quote: maybeText(row, "quote") ?? "",
  occurredAt: maybeText(row, "occurred_at") ?? "",
  expiresAt: maybeText(row, "expires_at") ?? "",
  state: num(row, "state") as DealProgressCandidateState,
  previousJson: maybeText(row, "previous_json"),
  confirmedRevision: num(row, "confirmed_revision"),
});

/** 重寫這一場的建議：待按的換成新的，你按過的不動、也不重提。回有沒有寫到東西。 */
export function upsertCandidates(sql: SqlExecutor, draftId: string, input: DraftProgressInput): boolean {
  const planned = input.plan.progress ?? [];
  const removed = sql.exec("DELETE FROM draft_progress_candidate WHERE draft_id = ? AND state = ?", draftId, PENDING);
  const expiresAt = new Date(Date.parse(input.completedAt) + QUOTE_TTL_MS).toISOString();
  for (const item of planned) {
    sql.exec(
      `INSERT OR IGNORE INTO draft_progress_candidate
         (draft_id, item_id, value_json, quote, occurred_at, expires_at, state, previous_json, confirmed_revision)
       VALUES (?, ?, ?, ?, ?, ?, ?, NULL, 0)`,
      draftId,
      item.itemId,
      item.valueJson,
      [...item.sourceRef.excerpt.trim()].slice(0, MAX_QUOTE_CHARS).join(""),
      input.startedAt,
      expiresAt,
      PENDING,
    );
  }
  return planned.length > 0 || removed.rowsWritten > 0;
}

export function candidatesOfDeal(sql: SqlExecutor, dealId: string): CandidateRow[] {
  return sql
    .exec(
      `SELECT c.* FROM draft_progress_candidate c JOIN draft d ON d.draft_id = c.draft_id
        WHERE d.deal_id = ? ORDER BY c.occurred_at, c.rowid`,
      dealId,
    )
    .toArray()
    .map(rowOf);
}

export function setCandidateState(
  sql: SqlExecutor,
  candidate: CandidateRow,
  state: DealProgressCandidateState,
  previousJson: string | null = null,
  confirmedRevision = 0,
): void {
  sql.exec(
    "UPDATE draft_progress_candidate SET state = ?, previous_json = ?, confirmed_revision = ? WHERE draft_id = ? AND item_id = ?",
    state,
    previousJson,
    confirmedRevision,
    candidate.draftId,
    candidate.itemId,
  );
}

/** 「已記到商機」「留目前」說的是原本那個商機的清單；草稿換了商機就回到待按。寫過的值留在原商機。 */
export function reopenCandidates(sql: SqlExecutor, draftId: string): void {
  sql.exec(
    `UPDATE draft_progress_candidate SET state = ?, previous_json = NULL, confirmed_revision = 0
      WHERE draft_id = ? AND state IN (?, ?)`,
    PENDING,
    draftId,
    CONFIRMED,
    KEPT,
  );
}

export const hasCandidates = (sql: SqlExecutor, draftId: string): boolean =>
  sql.exec("SELECT 1 FROM draft_progress_candidate WHERE draft_id = ? LIMIT 1", draftId).toArray().length > 0;

/** 讀資料庫裡存的條件值（proto JSON）。 */
export const storedTermValue = (valueJson: string): DealTermValue =>
  fromJson(DealTermValueSchema, JSON.parse(valueJson) as JsonValue);

/** 到期的原句就算還沒被 alarm 清掉，也不往外送。 */
export function candidateMessage(row: CandidateRow, nowIso: string): DealProgressCandidate {
  return create(DealProgressCandidateSchema, {
    draftId: row.draftId,
    itemId: row.itemId,
    ...(row.valueJson === null ? {} : { value: storedTermValue(row.valueJson) }),
    quote: row.expiresAt <= nowIso ? "" : row.quote,
    occurredAt: timestampFromDate(new Date(row.occurredAt)),
    state: row.state,
  });
}

interface ReceiptCandidateJson {
  draftId?: string;
  quote?: string;
}

/**
 * 推進清單與「更新狀況」套用的回執整包存著建議。回執留著（重送要回同樣的結果），
 * 只把 `rewrite` 回 null 的那幾筆拿掉、其餘照它改。
 */
function rewriteReceipts(sql: SqlExecutor, rewrite: (candidate: ReceiptCandidateJson) => ReceiptCandidateJson | null): void {
  const rows = sql
    .exec(
      `SELECT client_mutation_id, receipt_json FROM receipt
        WHERE operation IN ('deal_progress_set', 'deal_progress_dismiss', 'deal_progress_decide', 'deal_update_apply')
          AND instr(receipt_json, '"candidates"') > 0`,
    )
    .toArray();
  for (const row of rows) {
    const json = maybeText(row, "receipt_json") ?? "{}";
    const result = JSON.parse(json) as { progress?: { candidates?: ReceiptCandidateJson[] } };
    const before = result.progress?.candidates;
    if (before === undefined) continue;
    result.progress = { ...result.progress, candidates: before.flatMap((one) => rewrite(one) ?? []) };
    const next = JSON.stringify(result);
    if (next === json) continue;
    sql.exec("UPDATE receipt SET receipt_json = ? WHERE client_mutation_id = ?", next, maybeText(row, "client_mutation_id"));
  }
}

/** 這場標成私人：回執裡這一場的建議整筆拿掉（資料表的列由 `DRAFT_ID_TABLES` 刪）。 */
export function dropReceiptCandidates(sql: SqlExecutor, draftId: string): void {
  rewriteReceipts(sql, (one) => (one.draftId === draftId ? null : one));
}

/** 逐字稿到期：原句清掉，建議本身照留。回受影響的草稿。 */
export function purgeCandidateQuotes(sql: SqlExecutor, nowIso: string): string[] {
  const rows = sql
    .exec("SELECT DISTINCT draft_id FROM draft_progress_candidate WHERE quote <> '' AND expires_at <= ?", nowIso)
    .toArray();
  if (rows.length === 0) return [];
  const expired = rows.map((row) => maybeText(row, "draft_id") ?? "");
  sql.exec("UPDATE draft_progress_candidate SET quote = '' WHERE quote <> '' AND expires_at <= ?", nowIso);
  rewriteReceipts(sql, (one) => {
    if (!expired.includes(one.draftId ?? "")) return one;
    const rest = { ...one };
    delete rest.quote;
    return rest;
  });
  return expired;
}

/** 下一句原文什麼時候到期；沒有就 null。 */
export function nextCandidateExpiryMs(sql: SqlExecutor): number | null {
  const row = sql.exec("SELECT MIN(expires_at) AS next FROM draft_progress_candidate WHERE quote <> ''").toArray()[0];
  const next = row === undefined ? null : maybeText(row, "next");
  return next === null ? null : Date.parse(next);
}
