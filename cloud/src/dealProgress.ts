// 推進清單（票 #413/#509）：事實是原始值、使用者親手改的、每場會議講的、使用者對那場的決定；
// 目前值、擁有者、上一個值與待確認由 projectProgress 算，這裡只負責讀寫事實與套用投影。
import { create, fromJson, toJson, type JsonValue } from "@bufbuild/protobuf";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";

import catalog from "../../contract/deal-progress-catalog.json";
import {
  DealPaymentMethodOption,
  DealPaymentTermsOption,
  DealProgressCandidateSchema,
  DealProgressCandidateState,
  DealProgressDecision,
  DealProgressEntrySchema,
  DealProgressMutationResultSchema,
  DealProgressSchema,
  DealTermValueSchema,
  type DealProgress,
  type DecideDealProgressCandidate,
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
  emptyProgressValue,
  projectProgress,
  sameProgressValue,
  type ProgressDecision,
  type ProgressProjection,
  type ProgressValue,
} from "./dealAutoFacts";
import {
  canonicalValueJson,
  clampQuote,
  decisionCode,
  dropReceiptCandidates,
  latestDecisionRow,
  loadProgressItems,
  nextCandidateExpiryMs,
  purgeCandidateQuotes,
  quoteExpiryAt,
  storedTermValue,
  type DraftProgressInput,
  type ProgressFactRow,
  type ProgressItemData,
} from "./dealProgressCandidates";
import { nextFactSeq } from "./dealFactSeq";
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

const recordedAtFor = (current: Stored, next: Next, restore: boolean, nowIso: string): string => {
  const keeps = current.done || (next.done && restore);
  return (keeps ? current.recordedAt : null) ?? nowIso;
};

function reject(message: string): never {
  throw ApiError.badRequest(message);
}

function shortText(raw: string, what: string): string {
  const value = raw.trim();
  if (value === "") reject(`${what}不可為空`);
  if (value.length > TEXT_MAX) reject(`${what}最多 ${TEXT_MAX} 字`);
  return value;
}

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

function saveStateRevision(sql: SqlExecutor, dealId: string, revision: number, dismissed: readonly string[]): void {
  sql.exec(
    "INSERT OR REPLACE INTO deal_progress_state (deal_id, revision, dismissed_json) VALUES (?, ?, ?)",
    dealId,
    revision,
    JSON.stringify(dismissed),
  );
}

function saveState(sql: SqlExecutor, dealId: string, dismissed: readonly string[]): number {
  const revision = loadState(sql, dealId).revision + 1;
  saveStateRevision(sql, dealId, revision, dismissed);
  return revision;
}

function bumpProgress(sql: SqlExecutor, dealId: string): number {
  return saveState(sql, dealId, loadState(sql, dealId).dismissed);
}

const sameStored = (left: Next, right: ProgressValue): boolean =>
  left.done === right.done &&
  left.note === right.note &&
  canonicalValueJson(left.valueJson) === right.valueJson;

/** 把投影的目前值寫回衍生快照（版本只在值真的變了才前進）；這是唯一會改 deal_progress 的地方。 */
function applyProgressProjection(
  sql: SqlExecutor,
  dealId: string,
  nowIso = new Date().toISOString(),
  options: { readonly bumpOnNoEntry?: boolean } = {},
): Map<string, ProgressProjection> {
  const items = loadProgressItems(sql, dealId);
  for (const row of sql.exec("SELECT item_id FROM deal_progress WHERE deal_id = ?", dealId).toArray()) {
    const itemId = maybeText(row, "item_id") ?? "";
    if (!items.has(itemId)) {
      items.set(itemId, {
        itemId,
        rows: [],
        facts: { base: emptyProgressValue, humans: [], meetings: [], decisions: {} },
      });
    }
  }
  const projections = new Map<string, ProgressProjection>();
  const state = loadState(sql, dealId);
  let dismissed = state.dismissed;
  let changedEntries = 0;
  for (const [itemId, data] of items) {
    const projection = projectProgress(data.facts);
    projections.set(itemId, projection);
    const current = loadEntry(sql, dealId, itemId);
    const desired = projection.current;
    const empty = !desired.done && desired.note === "" && desired.valueJson === null;
    const keepEmptyRow = empty && data.facts.humans.length > 0;
    if (empty && !keepEmptyRow) {
      if (current.revision > 0) {
        sql.exec("DELETE FROM deal_progress WHERE deal_id = ? AND item_id = ?", dealId, itemId);
        if (completed(current)) dismissed = dismissedAfter(dismissed, itemId, true, false);
        changedEntries += 1;
      }
      continue;
    }
    if (sameStored(current, desired)) continue;
    const revision = current.revision + 1;
    const latestHuman = data.facts.humans.at(-1);
    const recordedAt =
      latestHuman !== undefined && sameProgressValue(latestHuman.value, desired) && latestHuman.recordedAt !== null
        ? latestHuman.recordedAt
        : current.done && current.recordedAt !== null && desired.done
          ? current.recordedAt
          : nowIso;
    sql.exec(
      `INSERT INTO deal_progress (deal_id, item_id, done, note, value_json, revision, recorded_at)
       VALUES (?, ?, ?, ?, ?, ?, ?)
       ON CONFLICT (deal_id, item_id) DO UPDATE SET done = excluded.done, note = excluded.note,
         value_json = excluded.value_json, revision = excluded.revision, recorded_at = excluded.recorded_at`,
      dealId,
      itemId,
      desired.done ? 1 : 0,
      desired.note,
      desired.valueJson,
      revision,
      recordedAt,
    );
    if (completed(current) !== completed(desired)) dismissed = dismissedAfter(dismissed, itemId, completed(current), completed(desired));
    changedEntries += 1;
  }
  const delta = changedEntries > 0 ? changedEntries : options.bumpOnNoEntry === true ? 1 : 0;
  if (delta > 0 || JSON.stringify(dismissed) !== JSON.stringify(state.dismissed)) {
    saveStateRevision(sql, dealId, state.revision + delta, dismissed);
  }
  return projections;
}

function recomputeProgress(
  sql: SqlExecutor,
  dealId: string,
  options: { readonly bumpOnNoEntry?: boolean } = {},
): Map<string, ProgressProjection> {
  return applyProgressProjection(sql, dealId, new Date().toISOString(), options);
}

const candidateState = (state: ProgressProjection["meetings"][number]["state"]): DealProgressCandidateState => {
  switch (state) {
    case "pending":
      return DealProgressCandidateState.PENDING;
    case "confirmed":
      return DealProgressCandidateState.CONFIRMED;
    case "rejected":
      return DealProgressCandidateState.REJECTED;
    case "kept":
      return DealProgressCandidateState.KEPT;
  }
};

const autoState = (state: ProgressProjection["meetings"][number]["autoState"]): DraftAutoState => {
  switch (state) {
    case "applied":
      return DraftAutoState.APPLIED;
    case "pending":
      return DraftAutoState.PENDING;
    case "undone":
      return DraftAutoState.UNDONE;
    case "kept":
      return DraftAutoState.KEPT;
    case "superseded":
      return DraftAutoState.SUPERSEDED;
    case "unspecified":
      return DraftAutoState.UNSPECIFIED;
  }
};

const already = (entry: Next, valueJson: string | null): boolean => {
  if (valueJson === null) return entry.done;
  return entry.valueJson !== null && canonicalValueJson(entry.valueJson) === canonicalValueJson(valueJson);
};

export function dealProgress(sql: SqlExecutor, dealId: string): DealProgress {
  const state = loadState(sql, dealId);
  const nowIso = new Date().toISOString();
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
  const deal = sql.exec("SELECT stage FROM deal WHERE deal_id = ?", dealId).toArray()[0];
  const lost = deal !== undefined && (num(deal, "stage") as DealStage) === DealStage.LOST;
  const items = loadProgressItems(sql, dealId);
  const candidates: { row: ProgressFactRow; state: ProgressProjection["meetings"][number] }[] = [];
  for (const data of items.values()) {
    const projection = projectProgress(data.facts);
    const byDraft = new Map(projection.meetings.map((meeting) => [meeting.draftId, meeting]));
    const current = loadEntry(sql, dealId, data.itemId);
    for (const row of data.rows) {
      const meeting = byDraft.get(row.draftId) ?? { draftId: row.draftId, state: "pending" as const, autoState: "unspecified" as const };
      if (
        meeting.state === "pending" &&
        (lost || already(current, row.valueJson))
      ) {
        continue;
      }
      candidates.push({ row, state: meeting });
    }
  }
  candidates.sort((left, right) => left.row.occurredAt.localeCompare(right.row.occurredAt) || left.row.factSeq - right.row.factSeq);
  return create(DealProgressSchema, {
    revision: BigInt(state.revision),
    entries,
    dismissedItemIds: [...state.dismissed],
    candidates: candidates.map(({ row, state: meeting }) =>
      create(DealProgressCandidateSchema, {
        draftId: row.draftId,
        itemId: row.itemId,
        ...(row.valueJson === null ? {} : { value: storedTermValue(row.valueJson) }),
        quote: row.expiresAt <= nowIso ? "" : row.quote,
        occurredAt: timestampFromDate(new Date(row.occurredAt)),
        state: candidateState(meeting.state),
        autoState: autoState(meeting.autoState),
      }),
    ),
  });
}

/** 整理出草稿時記下這一場講的推進事實；只寫事實，再重算。 */
export function recordDraftProgress(
  sql: SqlExecutor,
  draftId: string,
  dealId: string | null,
  input: DraftProgressInput,
  autoEnabled = true,
): void {
  const planned = input.plan.progress ?? [];
  if (planned.length === 0) return;
  const expiresAt = quoteExpiryAt(input);
  for (const item of planned) {
    const seq = nextFactSeq(sql);
    sql.exec(
      `INSERT OR IGNORE INTO draft_progress_candidate
         (draft_id, item_id, value_json, quote, occurred_at, expires_at, state, previous_json, confirmed_revision, fact_seq)
       VALUES (?, ?, ?, ?, ?, ?, 1, NULL, 0, ?)`,
      draftId,
      item.itemId,
      item.valueJson,
      clampQuote(item.sourceRef.excerpt),
      input.startedAt,
      expiresAt,
      seq,
    );
  }
  if (autoEnabled && dealId !== null) recomputeProgress(sql, dealId, { bumpOnNoEntry: true });
}

/** 相容舊呼叫：重算這一案；回有幾個項目目前由這場會議記著。 */
export function autoApplyDraftProgress(sql: SqlExecutor, draftId: string, dealId: string): number {
  const projections = recomputeProgress(sql, dealId, { bumpOnNoEntry: true });
  let count = 0;
  for (const projection of projections.values()) if (projection.ownerDraftId === draftId) count += 1;
  return count;
}

/** 草稿改歸別的商機：事實跟著 draft.deal_id 走，兩邊各自重算；版本照舊至少前進一次。 */
export function moveDraftProgress(sql: SqlExecutor, draftId: string, from: string | null, to: string | null): void {
  void draftId;
  if (from === to) return;
  const beforeFrom = from === null ? 0 : loadState(sql, from).revision;
  const beforeTo = to === null ? 0 : loadState(sql, to).revision;
  if (from !== null) {
    recomputeProgress(sql, from);
    if (loadState(sql, from).revision === beforeFrom) bumpProgress(sql, from);
  }
  if (to !== null) {
    recomputeProgress(sql, to);
    if (loadState(sql, to).revision === beforeTo) bumpProgress(sql, to);
  }
}

export interface ProgressAutoUndoOutcome {
  readonly changed: boolean;
  readonly kept: number;
  readonly conflict: boolean;
}

function setProgressDecision(
  sql: SqlExecutor,
  draftId: string,
  itemId: string,
  decision: ProgressDecision,
  humanFactSeq: number | null,
): void {
  sql.exec(
    `INSERT INTO draft_progress_decision (draft_id, item_id, decision, decided_at, human_fact_seq)
     VALUES (?, ?, ?, ?, ?)
     ON CONFLICT(draft_id, item_id) DO UPDATE SET decision = excluded.decision,
       decided_at = excluded.decided_at, human_fact_seq = excluded.human_fact_seq`,
    draftId,
    itemId,
    decisionCode(decision),
    new Date().toISOString(),
    humanFactSeq,
  );
}

/** 復原這份草稿直接記的推進項目；只加使用者決定，再重算。 */
export function undoDraftProgressAuto(
  sql: SqlExecutor,
  draftId: string,
  dealId: string | null,
  itemId?: string,
): ProgressAutoUndoOutcome {
  const rows = sql
    .exec("SELECT item_id FROM draft_progress_candidate WHERE draft_id = ?", draftId)
    .toArray()
    .filter((row) => itemId === undefined || maybeText(row, "item_id") === itemId);
  if (itemId !== undefined && rows.length === 0) return { changed: false, kept: 0, conflict: true };
  if (dealId === null) {
    let changed = false;
    for (const row of rows) {
      const item = maybeText(row, "item_id") ?? "";
      const decision = latestDecisionRow(sql, draftId, item);
      if (decision?.decision === "undone") continue;
      if (decision === null) {
        setProgressDecision(sql, draftId, item, "undone", null);
        changed = true;
      } else if (itemId !== undefined) return { changed: false, kept: 0, conflict: true };
    }
    return { changed, kept: 0, conflict: false };
  }
  const items = loadProgressItems(sql, dealId);
  let changed = false;
  let kept = 0;
  const affected = new Set<string>();
  for (const row of rows) {
    const item = maybeText(row, "item_id") ?? "";
    const data = items.get(item);
    if (data === undefined) continue;
    const projection = projectProgress(data.facts);
    const meeting = projection.meetings.find((entry) => entry.draftId === draftId);
    const state = meeting?.autoState ?? "unspecified";
    if (state === "undone") continue;
    if (state === "applied") {
      setProgressDecision(sql, draftId, item, "undone", null);
      affected.add(item);
      changed = true;
      continue;
    }
    if (state === "kept") {
      if (itemId !== undefined) return { changed: false, kept: 1, conflict: true };
      kept += 1;
      continue;
    }
    if (itemId !== undefined) return { changed: false, kept: 0, conflict: true };
  }
  if (affected.size > 0) recomputeProgress(sql, dealId, { bumpOnNoEntry: true });
  return { changed, kept, conflict: false };
}

/** 這場標成私人：刪掉這一場的推進事實與決定，再重算；回執裡這一場的建議也拿掉。 */
export function forgetDraftProgress(sql: SqlExecutor, draftId: string, dealId: string | null): void {
  sql.exec("DELETE FROM draft_progress_candidate WHERE draft_id = ?", draftId);
  sql.exec("DELETE FROM draft_progress_decision WHERE draft_id = ?", draftId);
  dropReceiptCandidates(sql, draftId);
  if (dealId !== null) recomputeProgress(sql, dealId, { bumpOnNoEntry: true });
}

/** alarm 用：逐字稿到期的原句清掉；受影響的商機版本前進。 */
export function purgeExpiredProgressQuotes(sql: SqlExecutor, nowIso: string): void {
  const expired = purgeCandidateQuotes(sql, nowIso);
  if (expired.length === 0) return;
  const deals = new Set<string>();
  for (const draftId of expired) {
    const row = sql.exec("SELECT deal_id FROM draft WHERE draft_id = ?", draftId).toArray()[0];
    const dealId = row === undefined ? null : maybeText(row, "deal_id");
    if (dealId !== null) deals.add(dealId);
  }
  for (const dealId of deals) bumpProgress(sql, dealId);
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

function appendHumanFact(
  sql: SqlExecutor,
  dealId: string,
  itemId: string,
  value: ProgressValue,
  source: "manual" | "confirm",
  recordedAt: string | null = new Date().toISOString(),
): number {
  const seq = nextFactSeq(sql);
  sql.exec(
    `INSERT INTO deal_progress_human (seq, deal_id, item_id, done, note, value_json, recorded_at, source)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
    seq,
    dealId,
    itemId,
    value.done ? 1 : 0,
    value.note,
    value.valueJson,
    recordedAt,
    source,
  );
  return seq;
}

/** 「更新狀況」按套用：把採用的值記成使用者事實，再重算。 */
export function applySuggestedProgress(sql: SqlExecutor, dealId: string, itemId: string, valueJson: string | null): void {
  const value: ProgressValue = { done: valueJson === null, note: "", valueJson: canonicalValueJson(valueJson) };
  const current = loadEntry(sql, dealId, itemId);
  const recordedAt = recordedAtFor(current, value, false, new Date().toISOString());
  appendHumanFact(sql, dealId, itemId, value, "manual", recordedAt);
  recomputeProgress(sql, dealId, { bumpOnNoEntry: true });
}

/** 票 #543：對話提問回答「做了」時寫入單一筆人的推進事實（附一句備註），並重算投影。 */
export function recordAskedProgressDone(
  sql: SqlExecutor,
  dealId: string,
  itemId: string,
  note: string,
  nowIso: string,
): number {
  const value: ProgressValue = { done: true, note: note.trim().slice(0, NOTE_MAX), valueJson: null };
  const current = loadEntry(sql, dealId, itemId);
  const recordedAt = recordedAtFor(current, value, false, nowIso);
  const seq = appendHumanFact(sql, dealId, itemId, value, "manual", recordedAt);
  recomputeProgress(sql, dealId, { bumpOnNoEntry: true });
  return seq;
}

/** 票 #543：復原對話提問寫入的推進事實；只在後面沒有更新的人工修改時才退回。 */
export function undoAskedProgressDone(
  sql: SqlExecutor,
  dealId: string,
  itemId: string,
  humanSeq: number,
  nowIso: string,
): boolean {
  const latestHuman = sql
    .exec("SELECT seq FROM deal_progress_human WHERE deal_id = ? AND item_id = ? ORDER BY seq DESC LIMIT 1", dealId, itemId)
    .toArray()[0];
  if (latestHuman === undefined || num(latestHuman, "seq") !== humanSeq) return false;
  sql.exec("DELETE FROM deal_progress_human WHERE seq = ?", humanSeq);
  applyProgressProjection(sql, dealId, nowIso, { bumpOnNoEntry: true });
  return true;
}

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
    const same =
      next.done === current.done &&
      next.note === current.note &&
      canonicalValueJson(next.valueJson) === canonicalValueJson(current.valueJson);
    if (applied && !same) {
      const restore = request.change.case === "check" && request.change.value.restore;
      const recordedAt = recordedAtFor(current, next, restore, new Date().toISOString());
      appendHumanFact(sql, dealId, item.id, next, "manual", recordedAt);
      recomputeProgress(sql, dealId, { bumpOnNoEntry: true });
    }
    const revision = loadEntry(sql, dealId, item.id).revision;
    return host.save(
      "deal_progress_set",
      mutation,
      resultJson(host.receipt(mutation, applied, revision), dealProgress(sql, dealId)),
    );
  });
}

function dismissedAfter(dismissed: readonly string[], itemId: string, was: boolean, is: boolean): readonly string[] {
  if (was === is) return dismissed;
  if (!is) return dismissed.filter((id) => id !== itemId);
  return dismissed.includes(itemId) ? dismissed : [];
}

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

function decide(sql: SqlExecutor, dealId: string, draftId: string, itemId: string, decision: DealProgressDecision, baseRevision: bigint): boolean {
  const data = loadProgressItems(sql, dealId).get(itemId);
  if (data === undefined) return false;
  const fact = data.rows.find((row) => row.draftId === draftId);
  if (fact === undefined) return false;
  const projection = projectProgress(data.facts);
  const meeting = projection.meetings.find((row) => row.draftId === draftId);
  if (meeting === undefined) return false;
  const existingDecision = latestDecisionRow(sql, draftId, itemId);
  const current = loadEntry(sql, dealId, itemId);
  if (decision === DealProgressDecision.RESTORE) {
    if (meeting.state === "pending") return false;
    if (meeting.state === "kept" || meeting.state === "rejected") {
      sql.exec("DELETE FROM draft_progress_decision WHERE draft_id = ? AND item_id = ?", draftId, itemId);
      recomputeProgress(sql, dealId, { bumpOnNoEntry: true });
      return true;
    }
    if (meeting.state !== "confirmed") return false;
    if (existingDecision?.decision === "confirm") {
      const humanSeq = existingDecision.humanFactSeq;
      if (humanSeq === null) return false;
      const humans = sql
        .exec("SELECT seq FROM deal_progress_human WHERE deal_id = ? AND item_id = ? ORDER BY seq DESC LIMIT 1", dealId, itemId)
        .toArray();
      if (humans.length === 0 || num(humans[0], "seq") !== humanSeq) return false;
      sql.exec("DELETE FROM deal_progress_human WHERE seq = ?", humanSeq);
      sql.exec("DELETE FROM draft_progress_decision WHERE draft_id = ? AND item_id = ?", draftId, itemId);
      recomputeProgress(sql, dealId, { bumpOnNoEntry: true });
      return true;
    }
    if (meeting.autoState === "applied") {
      setProgressDecision(sql, draftId, itemId, "undone", null);
      recomputeProgress(sql, dealId, { bumpOnNoEntry: true });
      return true;
    }
    return false;
  }
  if (meeting.state !== "pending" || meeting.autoState !== "unspecified") return false;
  if (decision === DealProgressDecision.CONFIRM) {
    const deal = sql.exec("SELECT stage FROM deal WHERE deal_id = ?", dealId).toArray()[0];
    if (deal !== undefined && (num(deal, "stage") as DealStage) === DealStage.LOST) return false;
    if (baseRevision !== BigInt(current.revision)) return false;
    const value: ProgressValue = { done: fact.valueJson === null, note: "", valueJson: fact.valueJson };
    const recordedAt = recordedAtFor(current, value, false, new Date().toISOString());
    const seq = appendHumanFact(sql, dealId, itemId, value, "confirm", recordedAt);
    setProgressDecision(sql, draftId, itemId, "confirm", seq);
    recomputeProgress(sql, dealId, { bumpOnNoEntry: true });
    return true;
  }
  if (decision === DealProgressDecision.REJECT) {
    setProgressDecision(sql, draftId, itemId, "reject", null);
    recomputeProgress(sql, dealId, { bumpOnNoEntry: true });
    return true;
  }
  setProgressDecision(sql, draftId, itemId, "keep", null);
  recomputeProgress(sql, dealId, { bumpOnNoEntry: true });
  return true;
}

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
    const applied = decide(sql, dealId, draftId, itemId, decision, mutation.baseRevision);
    return host.save(
      "deal_progress_decide",
      mutation,
      resultJson(host.receipt(mutation, applied, loadEntry(sql, dealId, itemId).revision), dealProgress(sql, dealId)),
    );
  });
}

export { sameProgressValue };
