// 預期成交日（票 #412）。`deal_expected_close` 只存你動手定的那一份和上一版（給 4 秒復原）；
// 會後草稿估的按場次存在 `draft_close_estimate`，讀的時候合起來看。略過或清除過的句子只記雜湊。
import { create, fromJson, toJson, type JsonValue } from "@bufbuild/protobuf";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";

import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { DraftAutoState } from "../../contract/gen/ts/missy/v2/auto_state_pb.js";
import {
  DealUpdateItemSchema,
  DealUpdateSetExpectedCloseSchema,
  type DealUpdateItem,
} from "../../contract/gen/ts/missy/v2/deal_update_pb.js";
import {
  ExpectedCloseMutationResultSchema,
  ExpectedCloseOrigin,
  ExpectedCloseSchema,
  type ExpectedClose,
} from "../../contract/gen/ts/missy/v2/expected_close_pb.js";
import { ReceiptSchema } from "../../contract/gen/ts/missy/v2/mutation_pb.js";
import { planCloseAutoApply } from "./dealAutoRules";
import { projectClose, type CloseProjection } from "./dealAutoFacts";
import { dealAutoActions } from "./dealAutoActions";
import type { DealUpdateCloseSnapshot, DealUpdatePlanItem } from "./dealUpdateProtocol";
import type { SqlExecutor } from "./migrations";
import { scrubReceiptQuotesForDrafts } from "./receiptQuotes";
import { maybeText, num } from "./rows";

export interface CloseBasis {
  /** 哪一份更新建議；草稿估的是空字串。 */
  readonly suggestionId: string;
  readonly draftId?: string;
  /** 空字串＝原文已刪。 */
  readonly quote: string;
  readonly at: string;
  /** 逐字稿到期日；過了就清掉原句。 */
  readonly expiresAt?: string;
}

export interface CloseValue {
  readonly date: string | null;
  readonly origin: ExpectedCloseOrigin;
  readonly basis: CloseBasis | null;
}

/** 你動手定的那一份。`setSeq` 之前的估計不再冒出來。 */
interface HandValue extends CloseValue {
  readonly setSeq: number;
}

/** 上一版，以及那次改動新記下的清除句子（復原時一起拿掉）。第一段寫的 `dismissed` 是單一字串。 */
type PreviousClose = HandValue & {
  readonly dismissed: string | readonly string[] | null;
  readonly restoreDismissed?: readonly { readonly hash: string; readonly afterSeq: number }[];
};

interface StoredClose extends HandValue {
  readonly revision: number;
  readonly previous: PreviousClose | null;
}

export interface CloseEstimate {
  readonly date: string;
  readonly basis: CloseBasis;
}

/** 畫面上看到的：你定的或 Missy 估的，加至多一個建議。 */
export interface PresentClose extends CloseValue {
  readonly revision: number;
  readonly suggestion: CloseEstimate | null;
  readonly stored: StoredClose;
}

const MAX_QUOTE_CHARS = 60;
const EMPTY: CloseValue = { date: null, origin: ExpectedCloseOrigin.UNSPECIFIED, basis: null };

function parsePrevious(raw: string | null): PreviousClose | null {
  return raw === null ? null : (JSON.parse(raw) as PreviousClose);
}

function loadStored(sql: SqlExecutor, dealId: string): StoredClose {
  const row = sql.exec("SELECT * FROM deal_expected_close WHERE deal_id = ?", dealId).toArray()[0];
  if (row === undefined) return { ...EMPTY, setSeq: 0, revision: 0, previous: null };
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
function closeProjection(sql: SqlExecutor, dealId: string, stored: StoredClose, closedAt: string | null): CloseProjection {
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

function visibleEstimate(sql: SqlExecutor, dealId: string, stored: StoredClose, closedAt: string | null): CloseEstimate | null {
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
function closedSince(sql: SqlExecutor, dealId: string): string | null {
  const deal = sql.exec("SELECT stage FROM deal WHERE deal_id = ?", dealId).toArray()[0];
  if (deal === undefined || !isClosedStage(num(deal, "stage") as DealStage)) return null;
  const change = sql
    .exec("SELECT changed_at FROM deal_stage_change WHERE deal_id = ? ORDER BY rowid DESC LIMIT 1", dealId)
    .toArray()[0];
  return change === undefined ? "" : (maybeText(change, "changed_at") ?? "");
}

/**
 * 寫入端點與「更新狀況」套用的回執整包存著預期成交日與自動項目。回執留著（重送要回同樣的結果），
 * 原句到期或這一場被刪掉時，一起把回執裡的原句拿掉。
 */
function scrubReceiptQuotes(sql: SqlExecutor, draftIds: ReadonlySet<string>): void {
  scrubReceiptQuotesForDrafts(sql, draftIds);
}

/** 逐字稿到期：原句清掉，日期和依據是哪一場照留。 */
function purgeExpiredQuotes(sql: SqlExecutor, dealId: string, nowIso: string): void {
  const expired = new Set<string>();
  for (const row of sql
    .exec("SELECT draft_id FROM draft_close_estimate WHERE quote <> '' AND expires_at <= ?", nowIso)
    .toArray()) {
    expired.add(maybeText(row, "draft_id") ?? "");
  }
  for (const row of sql
    .exec(
      "SELECT basis_draft_id FROM deal_expected_close WHERE basis_draft_id IS NOT NULL AND basis_quote <> '' AND basis_expires_at <= ?",
      nowIso,
    )
    .toArray()) {
    expired.add(maybeText(row, "basis_draft_id") ?? "");
  }
  sql.exec("UPDATE draft_close_estimate SET quote = '' WHERE quote <> '' AND expires_at <= ?", nowIso);
  sql.exec("UPDATE deal_expected_close SET basis_quote = '' WHERE basis_quote <> '' AND basis_expires_at <= ?", nowIso);
  scrubPrevious(sql, dealId, (basis) => basis.expiresAt !== undefined && basis.expiresAt <= nowIso);
  scrubReceiptQuotes(sql, expired);
}

/** 復原用的上一版也存著原句，要一起清。 */
function scrubPrevious(sql: SqlExecutor, dealId: string, matches: (basis: CloseBasis) => boolean): void {
  const row = sql.exec("SELECT previous_json FROM deal_expected_close WHERE deal_id = ?", dealId).toArray()[0];
  const previous = row === undefined ? null : parsePrevious(maybeText(row, "previous_json"));
  if (previous?.basis == null || previous.basis.quote === "" || !matches(previous.basis)) return;
  const scrubbed: PreviousClose = { ...previous, basis: { ...previous.basis, quote: "" } };
  sql.exec("UPDATE deal_expected_close SET previous_json = ? WHERE deal_id = ?", JSON.stringify(scrubbed), dealId);
}

/** alarm 用：沒人打開商機，到期的原句也要清掉。 */
export function purgeAllExpiredCloseQuotes(sql: SqlExecutor, nowIso: string): void {
  const expired = new Set<string>();
  for (const row of sql
    .exec("SELECT draft_id FROM draft_close_estimate WHERE quote <> '' AND expires_at <= ?", nowIso)
    .toArray()) {
    expired.add(maybeText(row, "draft_id") ?? "");
  }
  for (const row of sql
    .exec(
      "SELECT basis_draft_id FROM deal_expected_close WHERE basis_draft_id IS NOT NULL AND basis_quote <> '' AND basis_expires_at <= ?",
      nowIso,
    )
    .toArray()) {
    expired.add(maybeText(row, "basis_draft_id") ?? "");
  }
  sql.exec("UPDATE draft_close_estimate SET quote = '' WHERE quote <> '' AND expires_at <= ?", nowIso);
  sql.exec("UPDATE deal_expected_close SET basis_quote = '' WHERE basis_quote <> '' AND basis_expires_at <= ?", nowIso);
  const rows = sql.exec("SELECT deal_id FROM deal_expected_close WHERE previous_json IS NOT NULL").toArray();
  for (const row of rows) {
    scrubPrevious(sql, maybeText(row, "deal_id") ?? "", (basis) => basis.expiresAt !== undefined && basis.expiresAt <= nowIso);
  }
  scrubReceiptQuotes(sql, expired);
}

/** 下一句原文什麼時候到期；沒有就 null。 */
export function nextCloseQuoteExpiryMs(sql: SqlExecutor): number | null {
  const row = sql
    .exec(
      `SELECT MIN(at) AS at FROM
        (SELECT expires_at AS at FROM draft_close_estimate WHERE quote <> ''
         UNION ALL SELECT basis_expires_at FROM deal_expected_close WHERE basis_quote <> '')`,
    )
    .one();
  const at = maybeText(row, "at");
  return at === null ? null : Date.parse(at);
}

export function presentClose(sql: SqlExecutor, dealId: string): PresentClose {
  purgeExpiredQuotes(sql, dealId, new Date().toISOString());
  return readClose(sql, dealId);
}

/** 只讀：畫面上看到的那一份。到期原句的清理在 `presentClose` 與 alarm。 */
export function readClose(sql: SqlExecutor, dealId: string): PresentClose {
  const stored = loadStored(sql, dealId);
  const closedAt = closedSince(sql, dealId);
  const projection = closeProjection(sql, dealId, stored, closedAt);
  const estimate = visibleEstimate(sql, dealId, stored, closedAt);
  const revision = stored.revision;
  if (stored.date !== null) {
    const suggestion =
      projection.suggestion !== null && estimate !== null && estimate.date === projection.suggestion.date
        ? estimate
        : null;
    return { date: stored.date, origin: stored.origin, basis: stored.basis, revision, suggestion, stored };
  }
  const shown: CloseValue =
    projection.currentDate === null || estimate === null
      ? EMPTY
      : { date: projection.currentDate, origin: ExpectedCloseOrigin.MISSY, basis: estimate.basis };
  return { ...shown, revision, suggestion: null, stored };
}

function basisMessage(basis: CloseBasis) {
  return {
    suggestionId: basis.suggestionId,
    draftId: basis.draftId ?? "",
    quote: basis.quote,
    occurredAt: timestampFromDate(new Date(basis.at)),
  };
}

export function expectedCloseMessage(close: PresentClose): ExpectedClose {
  return create(ExpectedCloseSchema, {
    date: close.date ?? "",
    origin: close.origin,
    ...(close.basis === null ? {} : { basis: basisMessage(close.basis) }),
    revision: BigInt(close.revision),
    ...(close.suggestion === null
      ? {}
      : { suggestion: { date: close.suggestion.date, basis: basisMessage(close.suggestion.basis) } }),
  });
}

/** 目前最大的序號；連已經刪掉、但被某次動手記下的也算，才不會倒退重用。 */
const LATEST_SEQ = `(SELECT COALESCE(MAX(n), 0) FROM
  (SELECT seq AS n FROM draft_close_estimate UNION ALL SELECT set_seq FROM deal_expected_close))`;

function latestSeq(sql: SqlExecutor): number {
  return num(sql.exec(`SELECT ${LATEST_SEQ} AS n`).one(), "n");
}

function store(sql: SqlExecutor, dealId: string, value: HandValue, revision: number, previous: PreviousClose | null): void {
  sql.exec(
    `INSERT INTO deal_expected_close (deal_id, date, origin, basis_suggestion_id, basis_draft_id, basis_quote, basis_at,
                                      basis_expires_at, set_seq, revision, previous_json)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT (deal_id) DO UPDATE SET date = excluded.date, origin = excluded.origin,
       basis_suggestion_id = excluded.basis_suggestion_id, basis_draft_id = excluded.basis_draft_id,
       basis_quote = excluded.basis_quote, basis_at = excluded.basis_at, basis_expires_at = excluded.basis_expires_at,
       set_seq = excluded.set_seq, revision = excluded.revision, previous_json = excluded.previous_json`,
    dealId,
    value.date,
    value.origin,
    value.basis === null || value.basis.suggestionId === "" ? null : value.basis.suggestionId,
    value.basis?.draftId ?? null,
    value.basis?.quote ?? null,
    value.basis?.at ?? null,
    value.basis?.expiresAt ?? null,
    value.setSeq,
    revision,
    previous === null ? null : JSON.stringify(previous),
  );
}

/** 你動了手：換成 `value`，記下上一版，之前的估計都算看過了。 */
function writeByHand(
  sql: SqlExecutor,
  dealId: string,
  stored: StoredClose,
  value: CloseValue,
  dismissQuotes: readonly (string | undefined)[] = [],
): void {
  const dismissed: string[] = [];
  const restoreDismissed: { readonly hash: string; readonly afterSeq: number }[] = [];
  for (const quote of dismissQuotes) {
    if (quote === undefined || quote === "") continue;
    const hash = quoteHash(quote);
    const existing = sql
      .exec("SELECT dismissed_after_seq FROM deal_close_dismissed WHERE deal_id = ? AND quote_hash = ?", dealId, hash)
      .toArray()[0];
    if (existing === undefined) {
      sql.exec("INSERT INTO deal_close_dismissed (deal_id, quote_hash, dismissed_after_seq) VALUES (?, ?, 0)", dealId, hash);
      dismissed.push(hash);
      continue;
    }
    const afterSeq = num(existing, "dismissed_after_seq");
    if (afterSeq > 0) {
      sql.exec("UPDATE deal_close_dismissed SET dismissed_after_seq = 0 WHERE deal_id = ? AND quote_hash = ?", dealId, hash);
      restoreDismissed.push({ hash, afterSeq });
    }
  }
  const { date, origin, basis, setSeq } = stored;
  store(
    sql,
    dealId,
    { ...value, setSeq: latestSeq(sql) },
    stored.revision + 1,
    {
      date,
      origin,
      basis,
      setSeq,
      dismissed,
      ...(restoreDismissed.length === 0 ? {} : { restoreDismissed }),
    },
  );
}

/** 自己填或清除（date 為 null）；填同一天就是「就用這天」。和現在一樣就不動、版本不前進。 */
export function setExpectedCloseByHand(sql: SqlExecutor, dealId: string, current: PresentClose, date: string | null): boolean {
  if (date === current.date && (date === null || current.origin === ExpectedCloseOrigin.HUMAN)) return true;
  // 依據那句話講的是那一天；換一天就不再掛著它。
  const next: CloseValue =
    date === null ? EMPTY : { date, origin: ExpectedCloseOrigin.HUMAN, basis: date === current.date ? current.basis : null };
  // 清掉的是日期和底下的建議，兩邊的那句話都不再提。
  writeByHand(sql, dealId, current.stored, next, date === null ? [current.basis?.quote, current.suggestion?.basis.quote] : []);
  return true;
}

/** 「改用」或「略過」。畫面上那個建議已經換掉了就回 false。 */
export function decideExpectedCloseSuggestion(
  sql: SqlExecutor,
  dealId: string,
  current: PresentClose,
  draftId: string,
  adopt: boolean,
): boolean {
  const suggestion = current.suggestion;
  if (suggestion === null || suggestion.basis.draftId !== draftId) return false;
  if (adopt) {
    const next = { date: suggestion.date, origin: ExpectedCloseOrigin.HUMAN, basis: suggestion.basis };
    writeByHand(sql, dealId, current.stored, next);
  } else {
    writeByHand(sql, dealId, current.stored, current.stored, [suggestion.basis.quote]);
  }
  return true;
}

/** 「更新狀況」按完成：日期算你定的，依據是那一份建議裡的原句。 */
export function applyExpectedCloseSuggestion(sql: SqlExecutor, dealId: string, date: string, basis: CloseBasis): void {
  writeByHand(sql, dealId, loadStored(sql, dealId), { date, origin: ExpectedCloseOrigin.HUMAN, basis });
}

/** 撤掉最後一次改動；沒有可撤的回 false。復原也前進版本，只能撤一次。 */
export function undoExpectedClose(sql: SqlExecutor, dealId: string, current: PresentClose): boolean {
  const previous = current.stored.previous;
  if (previous === null) return false;
  for (const hash of [previous.dismissed ?? []].flat()) {
    sql.exec("DELETE FROM deal_close_dismissed WHERE deal_id = ? AND quote_hash = ?", dealId, hash);
  }
  for (const item of previous.restoreDismissed ?? []) {
    sql.exec(
      `INSERT INTO deal_close_dismissed (deal_id, quote_hash, dismissed_after_seq) VALUES (?, ?, ?)
       ON CONFLICT(deal_id, quote_hash) DO UPDATE SET dismissed_after_seq = excluded.dismissed_after_seq`,
      dealId,
      item.hash,
      item.afterSeq,
    );
  }
  const { date, origin, basis } = previous;
  store(sql, dealId, { date, origin, basis, setSeq: previous.setSeq ?? 0 }, current.revision + 1, null);
  return true;
}

/** 版本對得上才改；帶回現在的值。呼叫端包在交易裡。 */
export function changeExpectedClose(
  sql: SqlExecutor,
  dealId: string,
  baseRevision: bigint,
  change: (current: PresentClose) => boolean,
): { readonly applied: boolean; readonly close: PresentClose } {
  const current = presentClose(sql, dealId);
  const applied = baseRevision === BigInt(current.revision) && change(current);
  return { applied, close: applied ? presentClose(sql, dealId) : current };
}

// ------------------------------------------------------------------ 會後草稿的估計

/** 別台看到的值變了：版本前進，拿舊版本來改的會收到最新的。 */
function bumpRevision(sql: SqlExecutor, dealId: string): void {
  sql.exec(
    `INSERT INTO deal_expected_close (deal_id, date, origin, revision) VALUES (?, NULL, 0, 1)
     ON CONFLICT (deal_id) DO UPDATE SET revision = revision + 1`,
    dealId,
  );
}

export interface DraftEstimate {
  readonly draftId: string;
  readonly dealId: string | null;
  readonly date: string;
  readonly quote: string;
  readonly startedAt: string;
  readonly expiresAt: string;
}

/**
 * 整理出草稿時記下估的成交日。沒有原句、日期不對或早於會議那天、商機已經結束的，都不記。
 */
export function recordDraftEstimate(sql: SqlExecutor, estimate: DraftEstimate): void {
  const meetingDay = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Taipei" }).format(new Date(estimate.startedAt));
  if (estimate.quote === "" || !isCloseDate(estimate.date) || estimate.date < meetingDay) return;
  // 猜到的那一案已經結束：照樣記（改選到別案要跟著走），但那一案永遠不顯示，改回進行中也一樣。
  const closedDealId = estimate.dealId !== null && closedSince(sql, estimate.dealId) !== null ? estimate.dealId : null;
  sql.exec(
    `INSERT OR REPLACE INTO draft_close_estimate
       (draft_id, seq, date, quote, quote_hash, occurred_at, expires_at, created_at, closed_deal_id, auto_state, auto_revision)
     VALUES (?, ${LATEST_SEQ} + 1, ?, ?, ?, ?, ?, ?, ?, 0, 0)`,
    estimate.draftId,
    estimate.date,
    estimate.quote,
    quoteHash(estimate.quote),
    estimate.startedAt,
    estimate.expiresAt,
    new Date().toISOString(),
    closedDealId,
  );
  if (estimate.dealId !== null && closedDealId === null) bumpRevision(sql, estimate.dealId);
}

interface DraftEstimateRow {
  readonly draftId: string;
  readonly seq: number;
  readonly date: string;
  readonly quote: string;
  readonly quoteHash: string;
  readonly occurredAt: string;
  readonly expiresAt: string;
  readonly autoState: DraftAutoState;
  readonly autoRevision: number;
}

function loadEstimate(sql: SqlExecutor, draftId: string): DraftEstimateRow | null {
  const row = sql.exec("SELECT * FROM draft_close_estimate WHERE draft_id = ?", draftId).toArray()[0];
  if (row === undefined) return null;
  return {
    draftId,
    seq: num(row, "seq"),
    date: maybeText(row, "date") ?? "",
    quote: maybeText(row, "quote") ?? "",
    quoteHash: maybeText(row, "quote_hash") ?? "",
    occurredAt: maybeText(row, "occurred_at") ?? "",
    expiresAt: maybeText(row, "expires_at") ?? "",
    autoState: num(row, "auto_state") as DraftAutoState,
    autoRevision: num(row, "auto_revision"),
  };
}

/** 讓還留在這案、最新的一場估計重新成為擁有者；舊的保持 SUPERSEDED，讓草稿頁看得出出處。 */
function promoteCloseOwner(sql: SqlExecutor, dealId: string): void {
  const rows = sql
    .exec(
      `SELECT e.draft_id, e.quote_hash, e.seq FROM draft_close_estimate e JOIN draft d ON d.draft_id = e.draft_id
        WHERE d.deal_id = ? AND e.auto_state IN (?, ?)
        ORDER BY e.occurred_at DESC, e.draft_id DESC, e.seq DESC`,
      dealId,
      DraftAutoState.APPLIED,
      DraftAutoState.SUPERSEDED,
    )
    .toArray();
  const revision = loadStored(sql, dealId).revision;
  let ownerId: string | null = null;
  for (const row of rows) {
    const id = maybeText(row, "draft_id") ?? "";
    if (ownerId === null) {
      const hash = maybeText(row, "quote_hash") ?? "";
      const seq = num(row, "seq");
      const dismissed =
        hash !== "" &&
        sql
          .exec(
            `SELECT 1 FROM deal_close_dismissed
              WHERE deal_id = ? AND quote_hash = ? AND (dismissed_after_seq = 0 OR ? > dismissed_after_seq)`,
            dealId,
            hash,
            seq,
          )
          .toArray().length > 0;
      if (!dismissed) ownerId = id;
    }
    const state = id === ownerId ? DraftAutoState.APPLIED : DraftAutoState.SUPERSEDED;
    sql.exec(
      "UPDATE draft_close_estimate SET auto_state = ?, auto_revision = ? WHERE draft_id = ?",
      state,
      state === DraftAutoState.APPLIED ? revision : 0,
      id,
    );
  }
}

/** 票 #509：這一場明確講到的成交日直接算商機的預期成交日；你親手定過的不蓋，留成建議。 */
export function autoApplyDraftClose(sql: SqlExecutor, draftId: string, dealId: string): boolean {
  const draftRow = sql.exec("SELECT auto_actions_enabled FROM draft WHERE draft_id = ?", draftId).toArray()[0];
  const autoEnabled = draftRow !== undefined && num(draftRow, "auto_actions_enabled") === 1;
  const estimate = loadEstimate(sql, draftId);
  if (estimate === null) return false;
  const deal = sql.exec("SELECT stage FROM deal WHERE deal_id = ?", dealId).toArray()[0];
  const stored = loadStored(sql, dealId);
  const current = readClose(sql, dealId);
  const decision = planCloseAutoApply({
    autoEnabled,
    estimateUndone: estimate.autoState === DraftAutoState.UNDONE,
    dealClosed: deal === undefined || isClosedStage(num(deal, "stage") as DealStage),
    humanDateSet: stored.date !== null && stored.origin === ExpectedCloseOrigin.HUMAN,
    currentMatchesEstimate:
      current.date === estimate.date &&
      current.origin === ExpectedCloseOrigin.MISSY &&
      current.basis?.draftId === draftId,
    alreadyApplied:
      estimate.autoState === DraftAutoState.APPLIED &&
      current.date === estimate.date &&
      current.origin === ExpectedCloseOrigin.MISSY &&
      current.basis?.draftId === draftId,
  });
  if (decision === "skip") {
    if (autoEnabled && estimate.autoState !== DraftAutoState.UNDONE) {
      const newer = sql
        .exec(
          `SELECT 1 FROM draft_close_estimate e JOIN draft d ON d.draft_id = e.draft_id
            WHERE d.deal_id = ? AND e.draft_id <> ? AND e.auto_state <> ?
              AND (e.occurred_at > ? OR (e.occurred_at = ? AND e.draft_id > ?))
            LIMIT 1`,
          dealId,
          draftId,
          DraftAutoState.UNDONE,
          estimate.occurredAt,
          estimate.occurredAt,
          draftId,
        )
        .toArray();
      if (newer.length > 0) {
        sql.exec(
          "UPDATE draft_close_estimate SET auto_state = ?, auto_revision = 0 WHERE draft_id = ?",
          DraftAutoState.SUPERSEDED,
          draftId,
        );
      }
    }
    return false;
  }
  sql.exec(
    "UPDATE draft_close_estimate SET auto_state = ?, auto_revision = ? WHERE draft_id = ?",
    DraftAutoState.APPLIED,
    current.revision,
    draftId,
  );
  sql.exec(
    `UPDATE draft_close_estimate SET auto_state = ?, auto_revision = 0
      WHERE auto_state = ? AND draft_id <> ? AND draft_id IN (SELECT draft_id FROM draft WHERE deal_id = ?)`,
    DraftAutoState.SUPERSEDED,
    DraftAutoState.APPLIED,
    draftId,
    dealId,
  );
  return true;
}

export interface CloseAutoUndoOutcome {
  readonly changed: boolean;
  readonly kept: number;
  readonly conflict: boolean;
}

/** 票 #509：復原這一場直接記的預期成交日，回到原本的日期（沒有就空），同一句話不再估回來。 */
export function undoDraftCloseAuto(sql: SqlExecutor, draftId: string): CloseAutoUndoOutcome {
  const estimate = loadEstimate(sql, draftId);
  if (estimate === null) return { changed: false, kept: 0, conflict: true };
  if (estimate.autoState === DraftAutoState.UNDONE) return { changed: false, kept: 0, conflict: false };
  if (estimate.autoState === DraftAutoState.KEPT) return { changed: false, kept: 1, conflict: true };
  if (estimate.autoState !== DraftAutoState.APPLIED) return { changed: false, kept: 0, conflict: true };
  const draft = sql.exec("SELECT deal_id FROM draft WHERE draft_id = ?", draftId).toArray()[0];
  const dealId = draft === undefined ? null : maybeText(draft, "deal_id");
  if (dealId === null) {
    sql.exec("UPDATE draft_close_estimate SET auto_state = ?, auto_revision = 0 WHERE draft_id = ?", DraftAutoState.UNDONE, draftId);
    return { changed: true, kept: 0, conflict: false };
  }
  const stored = loadStored(sql, dealId);
  const current = readClose(sql, dealId);
  const untouched =
    stored.date === null &&
    current.date === estimate.date &&
    current.origin === ExpectedCloseOrigin.MISSY &&
    current.basis?.draftId === draftId;
  if (!untouched) {
    sql.exec("UPDATE draft_close_estimate SET auto_state = ?, auto_revision = 0 WHERE draft_id = ?", DraftAutoState.KEPT, draftId);
    return { changed: false, kept: 1, conflict: true };
  }
  sql.exec("UPDATE draft_close_estimate SET auto_state = ?, auto_revision = 0 WHERE draft_id = ?", DraftAutoState.UNDONE, draftId);
  if (estimate.quoteHash !== "") {
    const maxSeqRow = sql
      .exec(
        `SELECT COALESCE(MAX(e.seq), 0) AS n FROM draft_close_estimate e JOIN draft d ON d.draft_id = e.draft_id
          WHERE d.deal_id = ?`,
        dealId,
      )
      .one();
    sql.exec(
      "INSERT OR IGNORE INTO deal_close_dismissed (deal_id, quote_hash, dismissed_after_seq) VALUES (?, ?, ?)",
      dealId,
      estimate.quoteHash,
      num(maxSeqRow, "n"),
    );
  }
  bumpRevision(sql, dealId);
  promoteCloseOwner(sql, dealId);
  return { changed: true, kept: 0, conflict: false };
}

/** 草稿產生時模型估的那一段；逐字稿過 30 天原句就清掉。 */
export function recordPlannedClose(
  sql: SqlExecutor,
  draftId: string,
  dealId: string | null,
  input: {
    readonly startedAt: string;
    readonly completedAt: string;
    readonly plan: { readonly expectedClose?: { readonly date: string; readonly sourceRef: { readonly excerpt: string } } };
  },
  autoEnabled = true,
): void {
  const planned = input.plan.expectedClose;
  if (planned === undefined) return;
  recordDraftEstimate(sql, {
    draftId,
    dealId,
    date: planned.date,
    quote: [...planned.sourceRef.excerpt.trim()].slice(0, MAX_QUOTE_CHARS).join(""),
    startedAt: input.startedAt,
    expiresAt: new Date(Date.parse(input.completedAt) + 30 * 24 * 60 * 60 * 1000).toISOString(),
  });
  if (autoEnabled && dealId !== null) autoApplyDraftClose(sql, draftId, dealId);
}

/** 草稿改歸別的商機（或退回未歸）：未動過的自動成交日從原商機撤掉、跟著草稿到新商機；兩邊版本都前進。 */
export function moveDraftEstimate(sql: SqlExecutor, draftId: string, from: string | null, to: string | null): void {
  if (from === to) return;
  const estimate = loadEstimate(sql, draftId);
  if (estimate === null) return;
  let needsApply = to !== null && estimate.autoState === DraftAutoState.UNSPECIFIED;
  if (estimate.autoState === DraftAutoState.APPLIED) {
    const storedFrom = from === null ? null : loadStored(sql, from);
    const untouched =
      from !== null && storedFrom !== null && storedFrom.date === null && storedFrom.setSeq < estimate.seq;
    if (untouched) {
      sql.exec(
        "UPDATE draft_close_estimate SET auto_state = ?, auto_revision = 0 WHERE draft_id = ?",
        to === null ? DraftAutoState.UNDONE : DraftAutoState.UNSPECIFIED,
        draftId,
      );
      if (from !== null) {
        bumpRevision(sql, from);
        promoteCloseOwner(sql, from);
      }
      needsApply = to !== null;
    } else {
      sql.exec("UPDATE draft_close_estimate SET auto_state = ?, auto_revision = 0 WHERE draft_id = ?", DraftAutoState.KEPT, draftId);
    }
  } else if (estimate.autoState === DraftAutoState.SUPERSEDED || estimate.autoState === DraftAutoState.PENDING) {
    sql.exec(
      "UPDATE draft_close_estimate SET auto_state = ?, auto_revision = 0 WHERE draft_id = ?",
      to === null ? DraftAutoState.UNDONE : DraftAutoState.UNSPECIFIED,
      draftId,
    );
    if (from !== null && to === null) promoteCloseOwner(sql, from);
    needsApply = to !== null;
  }
  if (to !== null) {
    bumpRevision(sql, to);
    if (needsApply) autoApplyDraftClose(sql, draftId, to);
  }
}

/** 這場標成私人：估計整筆刪（`DRAFT_ID_TABLES`），你採用過的日期留著、原句清掉。 */
export function forgetDraftQuotes(sql: SqlExecutor, draftId: string, dealId: string | null): void {
  moveDraftEstimate(sql, draftId, dealId, null);
  scrubReceiptQuotes(sql, new Set([draftId]));
  const adopted = sql.exec("SELECT deal_id FROM deal_expected_close").toArray();
  for (const row of adopted) {
    const id = maybeText(row, "deal_id") ?? "";
    scrubPrevious(sql, id, (basis) => basis.draftId === draftId);
  }
  sql.exec(
    "UPDATE deal_expected_close SET basis_quote = '', revision = revision + 1 WHERE basis_draft_id = ? AND basis_quote <> ''",
    draftId,
  );
}

/** 寫入端點的回應：回執（已是 JSON）加上現在的預期成交日與自動項目狀態。 */
export function expectedCloseResultJson(sql: SqlExecutor, dealId: string, receiptJson: string, close: PresentClose): string {
  const result = create(ExpectedCloseMutationResultSchema, {
    receipt: fromJson(ReceiptSchema, JSON.parse(receiptJson) as JsonValue),
    expectedClose: expectedCloseMessage(close),
    autoActions: dealAutoActions(sql, dealId),
  });
  return JSON.stringify(toJson(ExpectedCloseMutationResultSchema, result));
}

/** 已成交或未成交的案子不再估、不再建議成交日。 */
export function isClosedStage(stage: DealStage): boolean {
  return stage === DealStage.WON || stage === DealStage.LOST;
}

export function closeItemMessage(item: Extract<DealUpdatePlanItem, { kind: "set_expected_close" }>): DealUpdateItem {
  const value = create(DealUpdateSetExpectedCloseSchema, {
    date: item.date,
    quote: item.quote,
    baseRevision: BigInt(item.baseRevision),
  });
  return create(DealUpdateItemSchema, { item: { case: "setExpectedClose", value } });
}

/** 更新狀況產生建議前讀定的成交日快照。 */
export function closeContext(sql: SqlExecutor, dealId: string, stage: DealStage): DealUpdateCloseSnapshot {
  const current = presentClose(sql, dealId);
  return {
    date: current.date,
    byHand: current.origin === ExpectedCloseOrigin.HUMAN,
    revision: current.revision,
    closed: isClosedStage(stage),
    dismissed: sql
      .exec("SELECT quote_hash FROM deal_close_dismissed WHERE deal_id = ?", dealId)
      .toArray()
      .map((row) => maybeText(row, "quote_hash") ?? ""),
  };
}

/** 同一句話的識別：忽略前後空白與句尾標點（照 V0），不留原文。FNV-1a 64。 */
export function quoteHash(quote: string): string {
  const normalized = quote.trim().replace(/[\s。．.!！?？；;，,、]+$/u, "");
  let hash = 0xcbf29ce484222325n;
  for (const byte of new TextEncoder().encode(normalized)) {
    hash = BigInt.asUintN(64, (hash ^ BigInt(byte)) * 0x100000001b3n);
  }
  return hash.toString(16);
}

/** YYYY-MM-DD 而且日曆上有這一天。 */
export function isCloseDate(value: string): boolean {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const parsed = new Date(`${value}T00:00:00Z`);
  return !Number.isNaN(parsed.getTime()) && parsed.toISOString().slice(0, 10) === value;
}
