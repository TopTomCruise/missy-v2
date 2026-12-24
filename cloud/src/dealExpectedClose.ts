// 預期成交日（票 #412）：目前日期、誰定的、依據、版本，和上一版（給 4 秒復原）。清除過的句子只記雜湊。
import { create, fromJson, toJson, type JsonValue } from "@bufbuild/protobuf";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";

import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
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
import type { DealUpdateCloseSnapshot, DealUpdatePlanItem } from "./dealUpdateProtocol";
import type { SqlExecutor } from "./migrations";
import { maybeText, num } from "./rows";

export interface CloseBasis {
  readonly suggestionId: string;
  readonly quote: string;
  readonly at: string;
}

export interface CloseValue {
  readonly date: string | null;
  readonly origin: ExpectedCloseOrigin;
  readonly basis: CloseBasis | null;
}

/** 上一版，以及那次改動新記下的清除句子（復原時一起拿掉）。 */
type PreviousClose = CloseValue & { readonly dismissed: string | null };

export interface StoredClose extends CloseValue {
  readonly revision: number;
  readonly previous: PreviousClose | null;
}

const EMPTY: CloseValue = { date: null, origin: ExpectedCloseOrigin.UNSPECIFIED, basis: null };

export function loadExpectedClose(sql: SqlExecutor, dealId: string): StoredClose {
  const row = sql.exec("SELECT * FROM deal_expected_close WHERE deal_id = ?", dealId).toArray()[0];
  if (row === undefined) return { ...EMPTY, revision: 0, previous: null };
  const suggestionId = maybeText(row, "basis_suggestion_id");
  const previous = maybeText(row, "previous_json");
  return {
    date: maybeText(row, "date"),
    origin: num(row, "origin") as ExpectedCloseOrigin,
    basis:
      suggestionId === null
        ? null
        : { suggestionId, quote: maybeText(row, "basis_quote") ?? "", at: maybeText(row, "basis_at") ?? "" },
    revision: num(row, "revision"),
    previous: previous === null ? null : (JSON.parse(previous) as PreviousClose),
  };
}

export function expectedCloseMessage(close: StoredClose): ExpectedClose {
  return create(ExpectedCloseSchema, {
    date: close.date ?? "",
    origin: close.origin,
    ...(close.basis === null
      ? {}
      : {
          basis: {
            suggestionId: close.basis.suggestionId,
            quote: close.basis.quote,
            occurredAt: timestampFromDate(new Date(close.basis.at)),
          },
        }),
    revision: BigInt(close.revision),
  });
}

function store(sql: SqlExecutor, dealId: string, value: CloseValue, revision: number, previous: PreviousClose | null): StoredClose {
  sql.exec(
    `INSERT INTO deal_expected_close (deal_id, date, origin, basis_suggestion_id, basis_quote, basis_at, revision, previous_json)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT (deal_id) DO UPDATE SET date = excluded.date, origin = excluded.origin,
       basis_suggestion_id = excluded.basis_suggestion_id, basis_quote = excluded.basis_quote,
       basis_at = excluded.basis_at, revision = excluded.revision, previous_json = excluded.previous_json`,
    dealId,
    value.date,
    value.origin,
    value.basis?.suggestionId ?? null,
    value.basis?.quote ?? null,
    value.basis?.at ?? null,
    revision,
    previous === null ? null : JSON.stringify(previous),
  );
  return { ...value, revision, previous };
}

function valueOf(close: StoredClose): CloseValue {
  return { date: close.date, origin: close.origin, basis: close.basis };
}

/** 自己填或清除（date 為 null）。和現在一樣就不動、版本不前進。 */
export function setExpectedCloseByHand(sql: SqlExecutor, dealId: string, current: StoredClose, date: string | null): StoredClose {
  if (date === current.date && (date === null || current.origin === ExpectedCloseOrigin.HUMAN)) return current;
  // 依據那句話講的是那一天；換一天就不再掛著它。
  const next: CloseValue =
    date === null ? EMPTY : { date, origin: ExpectedCloseOrigin.HUMAN, basis: date === current.date ? current.basis : null };
  let dismissed: string | null = null;
  if (date === null && current.basis !== null) {
    const hash = quoteHash(current.basis.quote);
    const inserted = sql.exec("INSERT OR IGNORE INTO deal_close_dismissed (deal_id, quote_hash) VALUES (?, ?)", dealId, hash);
    if (inserted.rowsWritten > 0) dismissed = hash;
  }
  return store(sql, dealId, next, current.revision + 1, { ...valueOf(current), dismissed });
}

/** 「更新狀況」按完成：日期算你定的，依據是那一份建議裡的原句。 */
export function applyExpectedCloseSuggestion(sql: SqlExecutor, dealId: string, date: string, basis: CloseBasis): StoredClose {
  const current = loadExpectedClose(sql, dealId);
  const next: CloseValue = { date, origin: ExpectedCloseOrigin.HUMAN, basis };
  return store(sql, dealId, next, current.revision + 1, { ...valueOf(current), dismissed: null });
}

/** 撤掉最後一次改動；沒有可撤的回 null。復原也前進版本，只能撤一次。 */
export function undoExpectedClose(sql: SqlExecutor, dealId: string, current: StoredClose): StoredClose | null {
  const previous = current.previous;
  if (previous === null) return null;
  if (previous.dismissed !== null) {
    sql.exec("DELETE FROM deal_close_dismissed WHERE deal_id = ? AND quote_hash = ?", dealId, previous.dismissed);
  }
  const restored: CloseValue = { date: previous.date, origin: previous.origin, basis: previous.basis };
  return store(sql, dealId, restored, current.revision + 1, null);
}

/** 版本對得上才改；沒套用的帶回目前的值。呼叫端包在交易裡。 */
export function changeExpectedClose(
  sql: SqlExecutor,
  dealId: string,
  baseRevision: bigint,
  change: (current: StoredClose) => StoredClose | null,
): { readonly applied: boolean; readonly close: StoredClose } {
  const current = loadExpectedClose(sql, dealId);
  const next = baseRevision === BigInt(current.revision) ? change(current) : null;
  return next === null ? { applied: false, close: current } : { applied: true, close: next };
}

/** 寫入端點的回應：回執（已是 JSON）加上現在的預期成交日。 */
export function expectedCloseResultJson(receiptJson: string, close: StoredClose): string {
  const result = create(ExpectedCloseMutationResultSchema, {
    receipt: fromJson(ReceiptSchema, JSON.parse(receiptJson) as JsonValue),
    expectedClose: expectedCloseMessage(close),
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
  const current = loadExpectedClose(sql, dealId);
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
