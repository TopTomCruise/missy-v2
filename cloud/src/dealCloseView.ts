// 票 #509：預期成交日的事實投影讀取（拆出讓 dealExpectedClose 行數留在預算內）。
import { DraftAutoState } from "../../contract/gen/ts/missy/v2/auto_state_pb.js";
import { ExpectedCloseOrigin } from "../../contract/gen/ts/missy/v2/expected_close_pb.js";
import { projectClose, type CloseProjection } from "./dealAutoFacts";
import type { CloseBasis, CloseEstimate, PreviousClose, StoredClose } from "./dealExpectedClose";
import type { SqlExecutor } from "./migrations";
import { maybeText, num } from "./rows";

const EMPTY_STORED = { date: null, origin: ExpectedCloseOrigin.UNSPECIFIED, basis: null } as const;

export function parsePrevious(raw: string | null): PreviousClose | null {
  return raw === null ? null : (JSON.parse(raw) as PreviousClose);
}

export function loadStored(sql: SqlExecutor, dealId: string): StoredClose {
  const row = sql.exec("SELECT * FROM deal_expected_close WHERE deal_id = ?", dealId).toArray()[0];
  if (row === undefined) return { ...EMPTY_STORED, setSeq: 0, revision: 0, previous: null };
  const suggestionId = maybeText(row, "basis_suggestion_id");
  const draftId = maybeText(row, "basis_draft_id");
  const expiresAt = maybeText(row, "basis_expires_at");
  return {
    date: maybeText(row, "date"),
    origin: num(row, "origin") as ExpectedCloseOrigin,
    basis:
      suggestionId === null && draftId === null
        ? null
        : {
            suggestionId: suggestionId ?? "",
            ...(draftId === null ? {} : { draftId }),
            quote: maybeText(row, "basis_quote") ?? "",
            at: maybeText(row, "basis_at") ?? "",
            ...(expiresAt === null ? {} : { expiresAt }),
          },
    setSeq: num(row, "set_seq"),
    revision: num(row, "revision"),
    previous: parsePrevious(maybeText(row, "previous_json")),
  };
}

/** 讀這一案的全部估計與決定，交給純函式 projectClose 算目前顯示與擁有者。 */
export function closeProjection(sql: SqlExecutor, dealId: string, stored: StoredClose, closedAt: string | null): CloseProjection {
  const estimates = sql
    .exec(
      `SELECT e.draft_id, e.date, e.quote_hash, e.occurred_at, e.seq, e.created_at, e.closed_deal_id
         FROM draft_close_estimate e JOIN draft d ON d.draft_id = e.draft_id
        WHERE d.deal_id = ?`,
      dealId,
    )
    .toArray()
    .map((row) => ({
      draftId: maybeText(row, "draft_id") ?? "",
      date: maybeText(row, "date") ?? "",
      quoteHash: maybeText(row, "quote_hash") ?? "",
      occurredAt: maybeText(row, "occurred_at") ?? "",
      seq: num(row, "seq"),
      createdAt: maybeText(row, "created_at") ?? "",
      closedDealId: maybeText(row, "closed_deal_id"),
    }));
  const undoneDraftIds = sql
    .exec(
      `SELECT e.draft_id FROM draft_close_estimate e JOIN draft d ON d.draft_id = e.draft_id
        WHERE d.deal_id = ? AND e.auto_state = ?`,
      dealId,
      DraftAutoState.UNDONE,
    )
    .toArray()
    .map((row) => maybeText(row, "draft_id") ?? "");
  const dismissed = sql
    .exec("SELECT quote_hash, dismissed_after_seq FROM deal_close_dismissed WHERE deal_id = ?", dealId)
    .toArray()
    .map((row) => ({ quoteHash: maybeText(row, "quote_hash") ?? "", afterSeq: num(row, "dismissed_after_seq") }));
  return projectClose({
    dealId,
    humanDate: stored.date,
    humanPreviousDate: stored.previous?.date ?? null,
    setSeq: stored.setSeq,
    closedAt,
    estimates,
    undoneDraftIds,
    dismissed,
  });
}

/** 給自動項目判斷用：目前可見的擁有者與是否已有人手日期。 */
export function closeVisibility(
  sql: SqlExecutor,
  dealId: string,
): { readonly currentDate: string | null; readonly ownerDraftId: string | null; readonly humanDateSet: boolean } {
  const stored = loadStored(sql, dealId);
  const closedAt = closedSince(sql, dealId);
  const projection = closeProjection(sql, dealId, stored, closedAt);
  return { currentDate: projection.currentDate, ownerDraftId: projection.ownerDraftId, humanDateSet: stored.date !== null };
}

export function visibleEstimate(sql: SqlExecutor, dealId: string, stored: StoredClose, closedAt: string | null): CloseEstimate | null {
  const projection = closeProjection(sql, dealId, stored, closedAt);
  if (projection.visibleDraftId === null) return null;
  const row = sql
    .exec(
      `SELECT e.draft_id, e.date, e.quote, e.occurred_at, e.expires_at
         FROM draft_close_estimate e JOIN draft d ON d.draft_id = e.draft_id
        WHERE d.deal_id = ? AND e.draft_id = ?`,
      dealId,
      projection.visibleDraftId,
    )
    .toArray()[0];
  if (row === undefined) return null;
  return {
    date: maybeText(row, "date") ?? "",
    basis: {
      suggestionId: "",
      draftId: maybeText(row, "draft_id") ?? "",
      quote: maybeText(row, "quote") ?? "",
      at: maybeText(row, "occurred_at") ?? "",
      expiresAt: maybeText(row, "expires_at") ?? "",
    },
  };
}

/** 已成交或未成交的話，是什麼時候結束的；進行中回 null。 */
export function closedSince(sql: SqlExecutor, dealId: string): string | null {
  const deal = sql.exec("SELECT stage FROM deal WHERE deal_id = ?", dealId).toArray()[0];
  if (deal === undefined || (num(deal, "stage") !== 4 && num(deal, "stage") !== 5)) return null;
  const change = sql
    .exec("SELECT changed_at FROM deal_stage_change WHERE deal_id = ? ORDER BY rowid DESC LIMIT 1", dealId)
    .toArray()[0];
  return change === undefined ? "" : (maybeText(change, "changed_at") ?? "");
}

