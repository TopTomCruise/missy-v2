// 推進清單（票 #413）。只存你勾的與填的；會議與 MEDDIC 那幾項由手機從同一份商機快照算。
// 每一項自己帶版本：兩台改不同項目互不相擋，改同一項後到的拿到目前的值。
import { create, fromJson, toJson, type JsonValue } from "@bufbuild/protobuf";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";

import catalog from "../../contract/deal-progress-catalog.json";
import {
  DealPaymentMethodOption,
  DealPaymentTermsOption,
  DealProgressCandidateState,
  DealProgressDecision,
  DealProgressEntrySchema,
  DealProgressMutationResultSchema,
  DealProgressSchema,
  DealTermValueSchema,
  type DecideDealProgressCandidate,
  type DealProgress,
  type DealTermValue,
  type SetDealProgress,
} from "../../contract/gen/ts/missy/v2/deal_progress_pb.js";
import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { DraftAutoState } from "../../contract/gen/ts/missy/v2/auto_state_pb.js";
import {
  DealUpdateItemSchema,
  DealUpdateSetProgressSchema,
  type DealUpdateItem,
} from "../../contract/gen/ts/missy/v2/deal_update_pb.js";
import { ReceiptSchema, type MutationRef } from "../../contract/gen/ts/missy/v2/mutation_pb.js";
import type { DealUpdatePlanItem } from "./dealUpdateProtocol";
import type { DealUpdateProgressSnapshot } from "./dealUpdateProgress";
import { isCloseDate } from "./dealExpectedClose";
import {
  candidateMessage,
  candidatesOfDeal,
  candidatesOfDraft,
  dropReceiptCandidates,
  effectiveCandidateAutoState,
  hasCandidates,
  purgeCandidateQuotes,
  setCandidateState,
  storedTermValue,
  upsertCandidates,
  type CandidateRow,
  type DraftProgressInput,
} from "./dealProgressCandidates";
import { planProgressAutoApply } from "./dealAutoRules";
import type { DealWriteHost } from "./dealWriteHost";
import { ApiError } from "./errors";
import { DealId } from "./ids";
import type { SqlExecutor } from "./migrations";
import { maybeText, num } from "./rows";

export type ProgressOperation = "deal_progress_set" | "deal_progress_dismiss" | "deal_progress_decide";

interface CatalogItem {
  readonly id: string;
  readonly kind: string;
  readonly term?: string;
}

const ITEMS: ReadonlyMap<string, CatalogItem> = new Map(catalog.items.map((item) => [item.id, item]));
const NOTE_MAX = 100;
const TEXT_MAX = 200;
const DAYS_MAX = 365;

/** 一項現在該長的樣子。 */
interface Next {
  readonly done: boolean;
  readonly note: string;
  readonly valueJson: string | null;
}

interface Stored extends Next {
  readonly revision: number;
  readonly recordedAt: string | null;
}

const EMPTY: Stored = { done: false, note: "", valueJson: null, revision: 0, recordedAt: null };

const parseNext = (raw: string): Next => JSON.parse(raw) as Next;
const completed = (entry: Next): boolean => entry.done || entry.valueJson !== null;
const nextOfCandidate = (valueJson: string | null): Next => ({ done: valueJson === null, note: "", valueJson });

function loadProgressBase(sql: SqlExecutor, dealId: string, itemId: string): Next | null {
  const row = sql
    .exec("SELECT done, note, value_json FROM deal_progress_auto_base WHERE deal_id = ? AND item_id = ?", dealId, itemId)
    .toArray()[0];
  if (row === undefined) return null;
  return { done: num(row, "done") === 1, note: maybeText(row, "note") ?? "", valueJson: maybeText(row, "value_json") };
}

function ensureProgressBase(sql: SqlExecutor, dealId: string, itemId: string, current: Stored): void {
  sql.exec(
    "INSERT OR IGNORE INTO deal_progress_auto_base (deal_id, item_id, done, note, value_json) VALUES (?, ?, ?, ?, ?)",
    dealId,
    itemId,
    current.done ? 1 : 0,
    current.note,
    current.valueJson,
  );
}

function deleteProgressBase(sql: SqlExecutor, dealId: string, itemId: string): void {
  sql.exec("DELETE FROM deal_progress_auto_base WHERE deal_id = ? AND item_id = ?", dealId, itemId);
}

function reject(message: string): never {
  throw ApiError.badRequest(message);
}

function shortText(raw: string, what: string): string {
  const value = raw.trim();
  if (value === "") reject(`${what}不可為空`);
  if (value.length > TEXT_MAX) reject(`${what}最多 ${TEXT_MAX} 字`);
  return value;
}

/** 型別要和清單上那一項一致；回正規化後的值。 */
function normalizeTerm(term: string | undefined, value: DealTermValue): DealTermValue {
  const given = value.value;
  if (term === "date" && given.case === "date") {
    if (!isCloseDate(given.value)) reject("日期要是 YYYY-MM-DD");
    return value;
  }
  if (term === "text" && given.case === "text") {
    return create(DealTermValueSchema, { value: { case: "text", value: shortText(given.value, "內容") } });
  }
  if (term === "payment_method" && given.case === "paymentMethod") {
    if (given.value === DealPaymentMethodOption.UNSPECIFIED) reject("請選付款方式");
    return value;
  }
  if (term === "payment_terms" && given.case === "paymentTerms") {
    const { option, days, other } = given.value;
    const afterDays =
      option === DealPaymentTermsOption.INVOICE_THEN_DAYS || option === DealPaymentTermsOption.ACCEPTANCE_THEN_DAYS;
    if (option === DealPaymentTermsOption.UNSPECIFIED) reject("請選付款條件");
    if (afterDays !== (days !== undefined) || (days !== undefined && (days < 0 || days > DAYS_MAX))) {
      reject(`天數要在 0 到 ${DAYS_MAX} 之間`);
    }
    if (option !== DealPaymentTermsOption.OTHER) {
      if (other !== "") reject("只有「其他」可以帶文字");
      return value;
    }
    return create(DealTermValueSchema, {
      value: { case: "paymentTerms", value: { option, other: shortText(other, "付款條件") } },
    });
  }
  return reject("這個項目不是這種輸入");
}

function normalize(item: CatalogItem, change: SetDealProgress["change"]): Next {
  if (change.case === "check" && item.kind === "action") {
    const note = change.value.done ? change.value.note.trim() : "";
    if (note.length > NOTE_MAX) reject(`備註最多 ${NOTE_MAX} 字`);
    return { done: change.value.done, note, valueJson: null };
  }
  if (change.case === "term" && item.kind === "term") {
    const value = normalizeTerm(item.term, change.value);
    return { done: false, note: "", valueJson: JSON.stringify(toJson(DealTermValueSchema, value)) };
  }
  if (change.case === "clear" && change.value && item.kind === "term") return EMPTY;
  return reject("這個項目不能這樣改");
}

function loadEntry(sql: SqlExecutor, dealId: string, itemId: string): Stored {
  const row = sql.exec("SELECT * FROM deal_progress WHERE deal_id = ? AND item_id = ?", dealId, itemId).toArray()[0];
  if (row === undefined) return EMPTY;
  return {
    done: num(row, "done") === 1,
    note: maybeText(row, "note") ?? "",
    valueJson: maybeText(row, "value_json"),
    revision: num(row, "revision"),
    recordedAt: maybeText(row, "recorded_at"),
  };
}

function loadState(sql: SqlExecutor, dealId: string): { readonly revision: number; readonly dismissed: readonly string[] } {
  const row = sql.exec("SELECT * FROM deal_progress_state WHERE deal_id = ?", dealId).toArray()[0];
  if (row === undefined) return { revision: 0, dismissed: [] };
  return { revision: num(row, "revision"), dismissed: JSON.parse(maybeText(row, "dismissed_json") ?? "[]") as string[] };
}

/** 整個商機的版本前進，順手換掉忽略紀錄；回新版本。 */
function saveState(sql: SqlExecutor, dealId: string, dismissed: readonly string[]): number {
  const revision = loadState(sql, dealId).revision + 1;
  sql.exec(
    "INSERT OR REPLACE INTO deal_progress_state (deal_id, revision, dismissed_json) VALUES (?, ?, ?)",
    dealId,
    revision,
    JSON.stringify(dismissed),
  );
  return revision;
}

export function dealProgress(sql: SqlExecutor, dealId: string): DealProgress {
  const state = loadState(sql, dealId);
  const entries = sql
    .exec("SELECT * FROM deal_progress WHERE deal_id = ? ORDER BY rowid", dealId)
    .toArray()
    .map((row) => {
      const value = maybeText(row, "value_json");
      return create(DealProgressEntrySchema, {
        itemId: maybeText(row, "item_id") ?? "",
        done: num(row, "done") === 1,
        note: maybeText(row, "note") ?? "",
        ...(value === null ? {} : { value: storedTermValue(value) }),
        revision: BigInt(num(row, "revision")),
        recordedAt: timestampFromDate(new Date(maybeText(row, "recorded_at") ?? 0)),
      });
    });
  const nowIso = new Date().toISOString();
  return create(DealProgressSchema, {
    revision: BigInt(state.revision),
    entries,
    dismissedItemIds: [...state.dismissed],
    candidates: visibleCandidates(sql, dealId).map((row) =>
      candidateMessage(row, nowIso, effectiveCandidateAutoState(row, loadEntry(sql, dealId, row.itemId).revision)),
    ),
  });
}

/** 兩邊都走一次契約編碼，才能直接比「是不是同一個值」。 */
const canonical = (valueJson: string): string => JSON.stringify(toJson(DealTermValueSchema, storedTermValue(valueJson)));

/** 清單上現在就是這樣了：勾選類已勾、條件類同一個值。 */
function already(entry: Stored, valueJson: string | null): boolean {
  if (valueJson === null) return entry.done;
  return entry.valueJson !== null && canonical(entry.valueJson) === canonical(valueJson);
}

/** 按過的一直看得到（能復原）；待按的在未成交、或清單已經是那樣時不提；同一項待按只留最新那場。 */
function visibleCandidates(sql: SqlExecutor, dealId: string): CandidateRow[] {
  const rows = candidatesOfDeal(sql, dealId);
  if (rows.length === 0) return rows;
  const deal = sql.exec("SELECT stage FROM deal WHERE deal_id = ?", dealId).toArray()[0];
  const lost = deal !== undefined && (num(deal, "stage") as DealStage) === DealStage.LOST;
  const newestPending = new Map<string, CandidateRow>();
  for (const row of rows) {
    if (row.state === DealProgressCandidateState.PENDING) newestPending.set(row.itemId, row);
  }
  return rows.filter(
    (row) =>
      row.state !== DealProgressCandidateState.PENDING ||
      (newestPending.get(row.itemId)?.draftId === row.draftId && !lost && !already(loadEntry(sql, dealId, row.itemId), row.valueJson)),
  );
}

/** 建議變了：整個商機的版本前進，忽略紀錄照舊。 */
function bumpProgress(sql: SqlExecutor, dealId: string): number {
  return saveState(sql, dealId, loadState(sql, dealId).dismissed);
}

const dealOfDraft = (sql: SqlExecutor, draftId: string): string | null => {
  const row = sql.exec("SELECT deal_id FROM draft WHERE draft_id = ?", draftId).toArray()[0];
  return row === undefined ? null : maybeText(row, "deal_id");
};

/** 整理出草稿時記下建議；新草稿直接記到商機，衝突或已填過不同的留待按。 */
export function recordDraftProgress(
  sql: SqlExecutor,
  draftId: string,
  dealId: string | null,
  input: DraftProgressInput,
  autoEnabled = true,
): void {
  const wrote = upsertCandidates(sql, draftId, input);
  if (!autoEnabled) {
    if (wrote && dealId !== null) bumpProgress(sql, dealId);
    return;
  }
  if (dealId === null) return;
  const applied = autoApplyDraftProgress(sql, draftId, dealId);
  if (wrote && applied === 0) bumpProgress(sql, dealId);
}

/** 票 #509：把這一場還停在待按、商機還沒有值的項目直接記進去；已填過不同的留著讓使用者選。 */
export function autoApplyDraftProgress(sql: SqlExecutor, draftId: string, dealId: string): number {
  const draft = sql.exec("SELECT auto_actions_enabled FROM draft WHERE draft_id = ?", draftId).toArray()[0];
  const autoEnabled = draft !== undefined && num(draft, "auto_actions_enabled") === 1;
  const deal = sql.exec("SELECT stage FROM deal WHERE deal_id = ?", dealId).toArray()[0];
  if (!autoEnabled || deal === undefined || (num(deal, "stage") as DealStage) === DealStage.LOST) return 0;
  let applied = 0;
  for (const candidate of candidatesOfDraft(sql, draftId)) {
    if (candidate.state !== DealProgressCandidateState.PENDING || candidate.autoState !== DraftAutoState.UNSPECIFIED) continue;
    const current = loadEntry(sql, dealId, candidate.itemId);
    const owner = completed(current)
      ? candidatesOfDeal(sql, dealId)
          .filter(
            (row) =>
              row.itemId === candidate.itemId &&
              row.state === DealProgressCandidateState.CONFIRMED &&
              row.autoState === DraftAutoState.APPLIED &&
              row.confirmedRevision === current.revision,
          )
          .at(-1)
      : undefined;
    if (already(current, candidate.valueJson)) {
      if (owner !== undefined && candidate.occurredAt > owner.occurredAt) {
        ensureProgressBase(sql, dealId, candidate.itemId, current);
        setCandidateState(
          sql,
          candidate,
          DealProgressCandidateState.CONFIRMED,
          JSON.stringify({ done: current.done, note: current.note, valueJson: current.valueJson }),
          current.revision,
          DraftAutoState.APPLIED,
          current.revision,
        );
        for (const row of candidatesOfDeal(sql, dealId)) {
          if (
            row.itemId === candidate.itemId &&
            row.draftId !== candidate.draftId &&
            row.state === DealProgressCandidateState.CONFIRMED &&
            row.autoState === DraftAutoState.APPLIED
          ) {
            setCandidateState(sql, row, DealProgressCandidateState.CONFIRMED, row.previousJson, row.confirmedRevision, DraftAutoState.SUPERSEDED, 0);
          }
        }
        bumpProgress(sql, dealId);
        applied += 1;
      } else if (owner !== undefined) {
        setCandidateState(sql, candidate, DealProgressCandidateState.CONFIRMED, null, 0, DraftAutoState.SUPERSEDED, 0);
      }
      continue;
    }
    const decision = planProgressAutoApply({
      autoEnabled,
      alreadySame: false,
      existingCompleted: completed(current),
      ownerAuto: owner !== undefined,
      ownerOccurredAt: owner === undefined ? null : owner.occurredAt,
      candidateOccurredAt: candidate.occurredAt,
    });
    if (decision === "skip_same") continue;
    if (decision === "skip_conflict") continue;
    if (decision === "skip_older") {
      setCandidateState(sql, candidate, DealProgressCandidateState.CONFIRMED, null, 0, DraftAutoState.SUPERSEDED, 0);
      continue;
    }
    ensureProgressBase(sql, dealId, candidate.itemId, current);
    for (const row of candidatesOfDeal(sql, dealId)) {
      if (
        row.itemId === candidate.itemId &&
        row.draftId !== candidate.draftId &&
        row.state === DealProgressCandidateState.CONFIRMED &&
        row.autoState === DraftAutoState.APPLIED
      ) {
        setCandidateState(sql, row, DealProgressCandidateState.CONFIRMED, row.previousJson, row.confirmedRevision, DraftAutoState.SUPERSEDED, 0);
      }
    }
    const previous: Next = { done: current.done, note: current.note, valueJson: current.valueJson };
    applySuggestedProgress(sql, dealId, candidate.itemId, candidate.valueJson);
    const revision = loadEntry(sql, dealId, candidate.itemId).revision;
    setCandidateState(
      sql,
      candidate,
      DealProgressCandidateState.CONFIRMED,
      JSON.stringify(previous),
      revision,
      DraftAutoState.APPLIED,
      revision,
    );
    applied += 1;
  }
  return applied;
}

/** 草稿改歸別的商機（或退回未歸）：未動過的自動值從原商機撤掉，跟著草稿到新商機再直接記；兩邊都不留殘值。 */
export function moveDraftProgress(sql: SqlExecutor, draftId: string, from: string | null, to: string | null): void {
  if (from === to) return;
  const rows = candidatesOfDraft(sql, draftId);
  if (rows.length === 0) return;
  const beforeTo = to === null ? 0 : loadState(sql, to).revision;
  const touchedFrom = new Set<string>();
  for (const row of rows) {
    if (row.state === DealProgressCandidateState.CONFIRMED && row.autoState === DraftAutoState.APPLIED) {
      const current = from === null ? null : loadEntry(sql, from, row.itemId);
      const untouched = from !== null && current !== null && current.revision === row.confirmedRevision;
      if (untouched) {
        setCandidateState(sql, row, DealProgressCandidateState.PENDING, null, 0, DraftAutoState.UNSPECIFIED, 0);
        touchedFrom.add(row.itemId);
      } else {
        // 使用者後來改過這一項：留在原商機，不跟著搬走，也不再自動記到新商機。
        setCandidateState(sql, row, DealProgressCandidateState.PENDING, null, 0, DraftAutoState.KEPT, 0);
      }
      continue;
    }
    if (row.state === DealProgressCandidateState.CONFIRMED && row.autoState === DraftAutoState.SUPERSEDED) {
      setCandidateState(sql, row, DealProgressCandidateState.PENDING, null, 0, DraftAutoState.UNSPECIFIED, 0);
      touchedFrom.add(row.itemId);
      continue;
    }
    if (
      (row.state === DealProgressCandidateState.CONFIRMED || row.state === DealProgressCandidateState.KEPT || row.state === DealProgressCandidateState.PENDING) &&
      row.autoState !== DraftAutoState.UNDONE
    ) {
      setCandidateState(sql, row, DealProgressCandidateState.PENDING, null, 0, DraftAutoState.UNSPECIFIED, 0);
    }
  }
  if (from !== null) {
    for (const itemId of touchedFrom) reconcileProgressItem(sql, from, itemId);
  }
  if (to !== null) {
    const applied = autoApplyDraftProgress(sql, draftId, to);
    if (applied === 0 && loadState(sql, to).revision === beforeTo) bumpProgress(sql, to);
  }
}

export interface ProgressAutoUndoOutcome {
  readonly changed: boolean;
  readonly kept: number;
  readonly conflict: boolean;
}

/** 票 #509：復原這份草稿直接記的推進項目；可只復原一項。使用者後來改過的不蓋掉。 */
export function undoDraftProgressAuto(
  sql: SqlExecutor,
  draftId: string,
  dealId: string | null,
  itemId?: string,
): ProgressAutoUndoOutcome {
  const rows = candidatesOfDraft(sql, draftId).filter((row) => itemId === undefined || row.itemId === itemId);
  if (itemId !== undefined && rows.length === 0) return { changed: false, kept: 0, conflict: true };
  let changed = false;
  let kept = 0;
  for (const row of rows) {
    if (row.autoState === DraftAutoState.UNDONE) continue;
    if (row.autoState === DraftAutoState.KEPT) {
      if (itemId !== undefined) return { changed: false, kept: 1, conflict: true };
      kept += 1;
      continue;
    }
    if (row.autoState !== DraftAutoState.APPLIED) {
      if (itemId !== undefined) return { changed: false, kept: 0, conflict: true };
      continue;
    }
    const current = dealId === null ? null : loadEntry(sql, dealId, row.itemId);
    const untouched = dealId !== null && current !== null && current.revision === row.confirmedRevision;
    if (!untouched) {
      setCandidateState(sql, row, DealProgressCandidateState.CONFIRMED, null, 0, DraftAutoState.KEPT, 0);
      if (itemId !== undefined) return { changed: false, kept: 1, conflict: true };
      kept += 1;
      continue;
    }
    setCandidateState(sql, row, DealProgressCandidateState.PENDING, null, 0, DraftAutoState.UNDONE, 0);
    if (dealId !== null) reconcileProgressItem(sql, dealId, row.itemId);
    changed = true;
  }
  return { changed, kept, conflict: false };
}

/** 這場標成私人：要在刪列之前做。 */
export function forgetDraftProgress(sql: SqlExecutor, draftId: string, dealId: string | null): void {
  moveDraftProgress(sql, draftId, dealId, null);
  dropReceiptCandidates(sql, draftId);
}

/** alarm 用：逐字稿到期的原句清掉。 */
export function purgeExpiredProgressQuotes(sql: SqlExecutor, nowIso: string): void {
  const deals = new Set(purgeCandidateQuotes(sql, nowIso).map((draftId) => dealOfDraft(sql, draftId)));
  for (const dealId of deals) if (dealId !== null) bumpProgress(sql, dealId);
}

function resultJson(receiptJson: string, progress: DealProgress): string {
  const result = create(DealProgressMutationResultSchema, {
    receipt: fromJson(ReceiptSchema, JSON.parse(receiptJson) as JsonValue),
    progress,
  });
  return JSON.stringify(toJson(DealProgressMutationResultSchema, result));
}

function dealOf(dealIdRaw: string, mutation: MutationRef): DealId {
  const dealId = DealId.parse(dealIdRaw);
  if (!dealId) throw ApiError.badRequest("deal_id 格式不正確");
  if (mutation.entityId !== dealId) throw ApiError.badRequest("mutation.entity_id 必須等於 deal_id");
  return dealId;
}

/** 完成日期只在「未完成 → 完成」時記（V0 S-117）：改備註、取消勾選、按復原都沿用原本的。 */
function recordedAt(current: Stored, next: Next, restore: boolean): string {
  const keeps = current.done || (next.done && restore);
  return (keeps ? current.recordedAt : null) ?? new Date().toISOString();
}

/** 版本前進一格寫進去，忽略紀錄跟著完成狀態走。呼叫端包在交易裡。 */
function storeEntry(sql: SqlExecutor, dealId: string, itemId: string, current: Stored, next: Next, restore: boolean): void {
  sql.exec(
    `INSERT INTO deal_progress (deal_id, item_id, done, note, value_json, revision, recorded_at)
     VALUES (?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT (deal_id, item_id) DO UPDATE SET done = excluded.done, note = excluded.note,
       value_json = excluded.value_json, revision = excluded.revision, recorded_at = excluded.recorded_at`,
    dealId,
    itemId,
    next.done ? 1 : 0,
    next.note,
    next.valueJson,
    current.revision + 1,
    recordedAt(current, next, restore),
  );
  saveState(sql, dealId, dismissedAfter(loadState(sql, dealId).dismissed, itemId, completed(current), completed(next)));
}

/** 「更新狀況」按完成、且手機點名的那一項；版本由套用的狀態機先核過。[value] 是 null＝勾完成。 */
export function applySuggestedProgress(sql: SqlExecutor, dealId: string, itemId: string, valueJson: string | null): void {
  const next: Next = { done: valueJson === null, note: "", valueJson };
  storeEntry(sql, dealId, itemId, loadEntry(sql, dealId, itemId), next, false);
}

/** 產生建議前讀定的清單快照：未成交的不再建議。 */
export function progressContext(sql: SqlExecutor, dealId: string, stage: DealStage): DealUpdateProgressSnapshot {
  return {
    lost: stage === DealStage.LOST,
    entries: sql
      .exec("SELECT * FROM deal_progress WHERE deal_id = ? ORDER BY rowid", dealId)
      .toArray()
      .map((row) => ({
        itemId: maybeText(row, "item_id") ?? "",
        done: num(row, "done") === 1,
        valueJson: maybeText(row, "value_json"),
        revision: num(row, "revision"),
      })),
  };
}

/** 套用狀態機要的兩件事：每一項現在的版本、手機點名了哪幾項。 */
export function progressApplyInput(
  sql: SqlExecutor,
  dealId: string,
  chosen: readonly number[],
): { readonly revisions: ReadonlyMap<string, number>; readonly chosen: ReadonlySet<number> } {
  const rows = sql.exec("SELECT item_id, revision FROM deal_progress WHERE deal_id = ?", dealId).toArray();
  return {
    revisions: new Map(rows.map((row) => [maybeText(row, "item_id") ?? "", num(row, "revision")])),
    chosen: new Set(chosen),
  };
}

export function progressItemMessage(item: Extract<DealUpdatePlanItem, { kind: "set_progress" }>): DealUpdateItem {
  const value = create(DealUpdateSetProgressSchema, {
    itemId: item.itemId,
    ...(item.valueJson === null ? {} : { value: storedTermValue(item.valueJson) }),
    quote: item.quote,
    baseRevision: BigInt(item.baseRevision),
  });
  return create(DealUpdateItemSchema, { item: { case: "setProgress", value } });
}

/** 勾、取消、填值、清值。版本對不上就不改，帶回現在的樣子。 */
export function writeDealProgress(
  host: DealWriteHost<ProgressOperation>,
  dealIdRaw: string,
  mutation: MutationRef,
  request: SetDealProgress,
): string {
  const dealId = dealOf(dealIdRaw, mutation);
  const item = ITEMS.get(request.itemId) ?? reject("找不到這個推進項目");
  const next = normalize(item, request.change);
  const replayed = host.replay("deal_progress_set", mutation);
  if (replayed !== null) return replayed;
  if (!host.dealExists(dealId)) throw ApiError.notFound("找不到這個商機");
  return host.transaction(() => {
    const { sql } = host;
    const current = loadEntry(sql, dealId, item.id);
    const applied = mutation.baseRevision === BigInt(current.revision);
    let revision = current.revision;
    const same = next.done === current.done && next.note === current.note && next.valueJson === current.valueJson;
    if (applied && !same) {
      revision += 1;
      storeEntry(sql, dealId, item.id, current, next, request.change.case === "check" && request.change.value.restore);
    }
    return host.save(
      "deal_progress_set",
      mutation,
      resultJson(host.receipt(mutation, applied, revision), dealProgress(sql, dealId)),
    );
  });
}

/**
 * 忽略紀錄跟著完成狀態走（照 V0）：完成了一項沒記過的就整筆作廢；
 * 記過的取消了就拿掉，之後再完成會重新提。
 */
function dismissedAfter(dismissed: readonly string[], itemId: string, was: boolean, is: boolean): readonly string[] {
  if (was === is) return dismissed;
  if (!is) return dismissed.filter((id) => id !== itemId);
  return dismissed.includes(itemId) ? dismissed : [];
}

/** 按「忽略」：記下手機當下看到完成的項目。 */
export function dismissStageSuggestion(
  host: DealWriteHost<ProgressOperation>,
  dealIdRaw: string,
  mutation: MutationRef,
  completedItemIds: readonly string[],
): string {
  const dealId = dealOf(dealIdRaw, mutation);
  const ids = [...new Set(completedItemIds)];
  if (ids.length === 0 || ids.some((id) => !ITEMS.has(id))) reject("completed_item_ids 要是清單上的項目");
  const replayed = host.replay("deal_progress_dismiss", mutation);
  if (replayed !== null) return replayed;
  if (!host.dealExists(dealId)) throw ApiError.notFound("找不到這個商機");
  return host.transaction(() => {
    const revision = saveState(host.sql, dealId, ids);
    return host.save(
      "deal_progress_dismiss",
      mutation,
      resultJson(host.receipt(mutation, true, revision), dealProgress(host.sql, dealId)),
    );
  });
}

/** 回到自動記之前的那一項：原本沒有值就整列拿掉，才真的是原樣。 */
function restorePrevious(sql: SqlExecutor, dealId: string, itemId: string, current: Stored, previous: Next): void {
  if (!previous.done && previous.note === "" && previous.valueJson === null) {
    sql.exec("DELETE FROM deal_progress WHERE deal_id = ? AND item_id = ?", dealId, itemId);
    saveState(sql, dealId, dismissedAfter(loadState(sql, dealId).dismissed, itemId, completed(current), false));
    return;
  }
  storeEntry(sql, dealId, itemId, current, previous, true);
}

const sameNext = (left: Next, right: Next): boolean => {
  if (left.done !== right.done || left.note !== right.note) return false;
  if (left.valueJson === right.valueJson) return true;
  if (left.valueJson === null || right.valueJson === null) return false;
  return canonical(left.valueJson) === canonical(right.valueJson);
};

/** 依還留在這案的會議重算這一項的自動擁有者與值；復原、改歸、刪掉一場都走這裡。 */
function reconcileProgressItem(sql: SqlExecutor, dealId: string, itemId: string): boolean {
  const current = loadEntry(sql, dealId, itemId);
  const eligible = candidatesOfDeal(sql, dealId).filter(
    (row) =>
      row.itemId === itemId &&
      row.state === DealProgressCandidateState.CONFIRMED &&
      (row.autoState === DraftAutoState.APPLIED || row.autoState === DraftAutoState.SUPERSEDED),
  );
  const base = loadProgressBase(sql, dealId, itemId);
  if (eligible.length === 0) {
    if (base === null) return false;
    restorePrevious(sql, dealId, itemId, current, base);
    deleteProgressBase(sql, dealId, itemId);
    return true;
  }
  const owner = eligible[eligible.length - 1]!;
  const previousValue =
    eligible.length >= 2 ? nextOfCandidate(eligible[eligible.length - 2]!.valueJson) : base;
  const desired = nextOfCandidate(owner.valueJson);
  let revision = current.revision;
  let wrote = false;
  if (!sameNext(current, desired)) {
    restorePrevious(sql, dealId, itemId, current, desired);
    revision = loadEntry(sql, dealId, itemId).revision;
    wrote = true;
  }
  let stateChanged = false;
  for (const row of eligible) {
    if (row.draftId === owner.draftId) {
      const previousJson = previousValue === null ? row.previousJson : JSON.stringify(previousValue);
      if (
        row.autoState !== DraftAutoState.APPLIED ||
        row.confirmedRevision !== revision ||
        row.autoRevision !== revision ||
        row.previousJson !== previousJson
      ) {
        setCandidateState(
          sql,
          row,
          DealProgressCandidateState.CONFIRMED,
          previousJson,
          revision,
          DraftAutoState.APPLIED,
          revision,
        );
        stateChanged = true;
      }
    } else if (row.autoState !== DraftAutoState.SUPERSEDED || row.autoRevision !== 0) {
      setCandidateState(
        sql,
        row,
        DealProgressCandidateState.CONFIRMED,
        row.previousJson,
        row.confirmedRevision,
        DraftAutoState.SUPERSEDED,
        0,
      );
      stateChanged = true;
    }
  }
  if (!wrote && stateChanged) bumpProgress(sql, dealId);
  return wrote || stateChanged;
}

/** 復原確認用：確認前那一項的樣子。 */
function restoreEntry(sql: SqlExecutor, dealId: string, candidate: CandidateRow): boolean {
  const current = loadEntry(sql, dealId, candidate.itemId);
  // 確認之後又有人改過：不蓋掉。
  if (candidate.previousJson === null || current.revision !== candidate.confirmedRevision) return false;
  restorePrevious(sql, dealId, candidate.itemId, current, parseNext(candidate.previousJson));
  return true;
}

/** 同一項以最新那場的決定為準：按過之後，更舊那場還待按的就收掉，不再重新冒出來。 */
function settleOlderPending(
  sql: SqlExecutor,
  dealId: string,
  candidate: CandidateRow,
  state: DealProgressCandidateState,
): void {
  for (const row of candidatesOfDeal(sql, dealId)) {
    if (row.itemId !== candidate.itemId || row.draftId === candidate.draftId) continue;
    if (row.state !== DealProgressCandidateState.PENDING || row.occurredAt > candidate.occurredAt) continue;
    const autoState = row.autoState === DraftAutoState.UNSPECIFIED ? DraftAutoState.UNSPECIFIED : DraftAutoState.SUPERSEDED;
    setCandidateState(sql, row, state, null, 0, autoState, 0);
  }
}

/** 現在的狀態容不容得下這個決定；容得下就做，回 true。 */
function decide(sql: SqlExecutor, dealId: string, candidate: CandidateRow, decision: DealProgressDecision, baseRevision: bigint): boolean {
  const { PENDING, CONFIRMED, REJECTED, KEPT } = DealProgressCandidateState;
  if (decision === DealProgressDecision.RESTORE) {
    if (candidate.state === PENDING) return false;
    if (candidate.state === CONFIRMED && !restoreEntry(sql, dealId, candidate)) return false;
    const autoState = candidate.autoState === DraftAutoState.APPLIED ? DraftAutoState.UNDONE : candidate.autoState;
    setCandidateState(sql, candidate, PENDING, null, 0, autoState, 0);
    settleOlderPending(sql, dealId, candidate, REJECTED);
    return true;
  }
  if (candidate.state !== PENDING) return false;
  if (decision !== DealProgressDecision.CONFIRM) {
    const autoState = candidate.autoState === DraftAutoState.UNSPECIFIED ? DraftAutoState.UNSPECIFIED : DraftAutoState.SUPERSEDED;
    const nextState = decision === DealProgressDecision.REJECT ? REJECTED : KEPT;
    setCandidateState(sql, candidate, nextState, null, 0, autoState, 0);
    settleOlderPending(sql, dealId, candidate, nextState);
    return true;
  }
  if (!visibleCandidates(sql, dealId).some((row) => row.draftId === candidate.draftId && row.itemId === candidate.itemId)) return false;
  const current = loadEntry(sql, dealId, candidate.itemId);
  if (baseRevision !== BigInt(current.revision)) return false;
  const previous: Next = { done: current.done, note: current.note, valueJson: current.valueJson };
  applySuggestedProgress(sql, dealId, candidate.itemId, candidate.valueJson);
  const autoState = candidate.autoState === DraftAutoState.UNSPECIFIED ? DraftAutoState.UNSPECIFIED : DraftAutoState.SUPERSEDED;
  setCandidateState(sql, candidate, CONFIRMED, JSON.stringify(previous), current.revision + 1, autoState, 0);
  settleOlderPending(sql, dealId, candidate, REJECTED);
  return true;
}

/** 確認、不採用、留目前、復原。版本或狀態對不上就不改，帶回現在的樣子。 */
export function decideProgressCandidate(
  host: DealWriteHost<ProgressOperation>,
  dealIdRaw: string,
  mutation: MutationRef,
  request: DecideDealProgressCandidate,
): string {
  const dealId = dealOf(dealIdRaw, mutation);
  const { draftId, itemId, decision } = request;
  if (decision === DealProgressDecision.UNSPECIFIED) reject("decision 要指定");
  const replayed = host.replay("deal_progress_decide", mutation);
  if (replayed !== null) return replayed;
  if (!host.dealExists(dealId)) throw ApiError.notFound("找不到這個商機");
  return host.transaction(() => {
    const { sql } = host;
    const candidate = candidatesOfDeal(sql, dealId).find((row) => row.draftId === draftId && row.itemId === itemId);
    if (candidate === undefined) throw ApiError.notFound("找不到這項建議");
    const applied = decide(sql, dealId, candidate, decision, mutation.baseRevision);
    if (applied) bumpProgress(sql, dealId);
    return host.save(
      "deal_progress_decide",
      mutation,
      resultJson(host.receipt(mutation, applied, loadEntry(sql, dealId, itemId).revision), dealProgress(sql, dealId)),
    );
  });
}
