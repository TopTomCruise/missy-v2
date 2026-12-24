// 推進清單（票 #413）。只存你勾的與填的；會議與 MEDDIC 那幾項由手機從同一份商機快照算。
// 每一項自己帶版本：兩台改不同項目互不相擋，改同一項後到的拿到目前的值。
import { create, fromJson, toJson, type JsonValue } from "@bufbuild/protobuf";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";

import catalog from "../../contract/deal-progress-catalog.json";
import {
  DealPaymentMethodOption,
  DealPaymentTermsOption,
  DealProgressEntrySchema,
  DealProgressMutationResultSchema,
  DealProgressSchema,
  DealTermValueSchema,
  type DealProgress,
  type DealTermValue,
  type SetDealProgress,
} from "../../contract/gen/ts/missy/v2/deal_progress_pb.js";
import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import {
  DealUpdateItemSchema,
  DealUpdateSetProgressSchema,
  type DealUpdateItem,
} from "../../contract/gen/ts/missy/v2/deal_update_pb.js";
import { ReceiptSchema, type MutationRef } from "../../contract/gen/ts/missy/v2/mutation_pb.js";
import type { DealUpdatePlanItem } from "./dealUpdateProtocol";
import type { DealUpdateProgressSnapshot } from "./dealUpdateProgress";
import { isCloseDate } from "./dealExpectedClose";
import type { DealWriteHost } from "./dealWriteHost";
import { ApiError } from "./errors";
import { DealId } from "./ids";
import type { SqlExecutor } from "./migrations";
import { maybeText, num } from "./rows";

export type ProgressOperation = "deal_progress_set" | "deal_progress_dismiss";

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
const completed = (entry: Next): boolean => entry.done || entry.valueJson !== null;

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
        ...(value === null ? {} : { value: fromJson(DealTermValueSchema, JSON.parse(value) as JsonValue) }),
        revision: BigInt(num(row, "revision")),
        recordedAt: timestampFromDate(new Date(maybeText(row, "recorded_at") ?? 0)),
      });
    });
  return create(DealProgressSchema, { revision: BigInt(state.revision), entries, dismissedItemIds: [...state.dismissed] });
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
    ...(item.valueJson === null ? {} : { value: fromJson(DealTermValueSchema, JSON.parse(item.valueJson) as JsonValue) }),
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
