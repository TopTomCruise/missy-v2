// 票 #509：推進的會議事實、人的事實與決定；目前值與待確認由 dealAutoFacts 的 projectProgress 算。
import { fromJson, toJson, type JsonValue } from "@bufbuild/protobuf";
import catalog from "../../contract/deal-progress-catalog.json";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";

import { DealTermValueSchema, type DealTermValue } from "../../contract/gen/ts/missy/v2/deal_progress_pb.js";
import type {
  ProgressDecision,
  ProgressDecisionFact,
  ProgressFacts,
  ProgressHumanFact,
  ProgressMeetingFact,
  ProgressValue,
} from "./dealAutoFacts";
import { emptyProgressValue } from "./dealAutoFacts";
import type { SqlExecutor } from "./migrations";
import { scrubReceiptQuotesForDrafts } from "./receiptQuotes";
import { maybeNum, maybeText, num } from "./rows";

const CONFIRM_BEFORE_APPLY = new Set(
  catalog.items.filter((item) => "confirmBeforeApply" in item && item.confirmBeforeApply === true).map((item) => item.id),
);

const MAX_QUOTE_CHARS = 60;
const QUOTE_TTL_MS = 30 * 24 * 60 * 60 * 1000;

export const PROGRESS_DECISION_CONFIRM = 1;
export const PROGRESS_DECISION_KEEP = 2;
export const PROGRESS_DECISION_REJECT = 3;
export const PROGRESS_DECISION_UNDONE = 4;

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

export interface ProgressFactRow {
  readonly draftId: string;
  readonly itemId: string;
  readonly valueJson: string | null;
  readonly quote: string;
  readonly occurredAt: string;
  readonly expiresAt: string;
  readonly factSeq: number;
  readonly autoEnabled: boolean;
  readonly legacy: boolean;
}

export interface ProgressDecisionRow {
  readonly draftId: string;
  readonly itemId: string;
  readonly decision: ProgressDecision;
  readonly humanFactSeq: number | null;
}

export interface ProgressItemData {
  readonly itemId: string;
  readonly facts: ProgressFacts;
  readonly rows: readonly ProgressFactRow[];
}

/** 讀資料庫裡存的條件值（proto JSON）。 */
export const storedTermValue = (valueJson: string): DealTermValue =>
  fromJson(DealTermValueSchema, JSON.parse(valueJson) as JsonValue);

export const canonicalValueJson = (valueJson: string | null): string | null =>
  valueJson === null ? null : JSON.stringify(toJson(DealTermValueSchema, storedTermValue(valueJson)));

const valueFromRow = (row: unknown): ProgressValue => {
  const valueJson = maybeText(row, "value_json");
  return {
    done: num(row, "done") === 1,
    note: maybeText(row, "note") ?? "",
    valueJson: canonicalValueJson(valueJson),
  };
};

const decisionName = (raw: number): ProgressDecision | null => {
  if (raw === PROGRESS_DECISION_CONFIRM) return "confirm";
  if (raw === PROGRESS_DECISION_KEEP) return "keep";
  if (raw === PROGRESS_DECISION_REJECT) return "reject";
  if (raw === PROGRESS_DECISION_UNDONE) return "undone";
  return null;
};

export function decisionCode(decision: ProgressDecision): number {
  switch (decision) {
    case "confirm":
      return PROGRESS_DECISION_CONFIRM;
    case "keep":
      return PROGRESS_DECISION_KEEP;
    case "reject":
      return PROGRESS_DECISION_REJECT;
    case "undone":
      return PROGRESS_DECISION_UNDONE;
  }
}

/** 把一案的推進事實讀成每個項目一份輸入；值先正規化，投影只比語意不看 JSON 排版。 */
export function loadProgressItems(sql: SqlExecutor, dealId: string): Map<string, ProgressItemData> {
  const bases = new Map<string, ProgressValue>();
  for (const row of sql
    .exec("SELECT item_id, done, note, value_json FROM deal_progress_base WHERE deal_id = ?", dealId)
    .toArray()) {
    bases.set(maybeText(row, "item_id") ?? "", valueFromRow(row));
  }
  const humansByItem = new Map<string, ProgressHumanFact[]>();
  for (const row of sql
    .exec(
      "SELECT seq, item_id, done, note, value_json, recorded_at, source FROM deal_progress_human WHERE deal_id = ? ORDER BY seq",
      dealId,
    )
    .toArray()) {
    const itemId = maybeText(row, "item_id") ?? "";
    const list = humansByItem.get(itemId) ?? [];
    list.push({
      seq: num(row, "seq"),
      value: valueFromRow(row),
      recordedAt: maybeText(row, "recorded_at"),
      source: maybeText(row, "source") === "confirm" ? "confirm" : "manual",
    });
    humansByItem.set(itemId, list);
  }
  const rowsByItem = new Map<string, ProgressFactRow[]>();
  for (const row of sql
    .exec(
      `SELECT c.draft_id, c.item_id, c.value_json, c.quote, c.occurred_at, c.expires_at, c.fact_seq,
              d.auto_actions_enabled
         FROM draft_progress_candidate c JOIN draft d ON d.draft_id = c.draft_id
        WHERE d.deal_id = ? ORDER BY c.occurred_at, c.fact_seq`,
      dealId,
    )
    .toArray()) {
    const itemId = maybeText(row, "item_id") ?? "";
    const list = rowsByItem.get(itemId) ?? [];
    list.push({
      draftId: maybeText(row, "draft_id") ?? "",
      itemId,
      valueJson: canonicalValueJson(maybeText(row, "value_json")),
      quote: maybeText(row, "quote") ?? "",
      occurredAt: maybeText(row, "occurred_at") ?? "",
      expiresAt: maybeText(row, "expires_at") ?? "",
      factSeq: num(row, "fact_seq"),
      autoEnabled: num(row, "auto_actions_enabled") === 1,
      legacy: num(row, "fact_seq") <= 0,
    });
    rowsByItem.set(itemId, list);
  }
  const decisionsByItem = new Map<string, Record<string, ProgressDecisionFact>>();
  for (const row of sql
    .exec(
      `SELECT c.draft_id, c.item_id, c.decision, c.human_fact_seq
         FROM draft_progress_decision c JOIN draft d ON d.draft_id = c.draft_id
        WHERE d.deal_id = ?`,
      dealId,
    )
    .toArray()) {
    const itemId = maybeText(row, "item_id") ?? "";
    const decision = decisionName(num(row, "decision"));
    if (decision === null) continue;
    const map = decisionsByItem.get(itemId) ?? {};
    const humanSeq = maybeNum(row, "human_fact_seq");
    map[maybeText(row, "draft_id") ?? ""] =
      humanSeq === null ? { decision } : { decision, humanFactSeq: humanSeq };
    decisionsByItem.set(itemId, map);
  }
  const itemIds = new Set<string>([
    ...bases.keys(),
    ...humansByItem.keys(),
    ...rowsByItem.keys(),
    ...decisionsByItem.keys(),
  ]);
  const result = new Map<string, ProgressItemData>();
  for (const itemId of itemIds) {
    const rows = rowsByItem.get(itemId) ?? [];
    const meetings: ProgressMeetingFact[] = rows.map((row) => ({
      draftId: row.draftId,
      valueJson: row.valueJson,
      quote: row.quote,
      occurredAt: row.occurredAt,
      expiresAt: row.expiresAt,
      factSeq: row.factSeq,
      autoEnabled: row.autoEnabled,
      legacy: row.factSeq <= 0,
    }));
    result.set(itemId, {
      itemId,
      rows,
      facts: {
        base: bases.get(itemId) ?? emptyProgressValue,
        humans: humansByItem.get(itemId) ?? [],
        meetings,
        decisions: decisionsByItem.get(itemId) ?? {},
        confirmBeforeApply: CONFIRM_BEFORE_APPLY.has(itemId),
      },
    });
  }
  return result;
}

export function latestDecisionRow(sql: SqlExecutor, draftId: string, itemId: string): ProgressDecisionRow | null {
  const row = sql
    .exec(
      "SELECT draft_id, item_id, decision, human_fact_seq FROM draft_progress_decision WHERE draft_id = ? AND item_id = ?",
      draftId,
      itemId,
    )
    .toArray()[0];
  if (row === undefined) return null;
  const decision = decisionName(num(row, "decision"));
  if (decision === null) return null;
  const humanSeq = maybeNum(row, "human_fact_seq");
  return {
    draftId,
    itemId,
    decision,
    humanFactSeq: humanSeq,
  };
}

export function candidateMessageFields(row: ProgressFactRow, nowIso: string): {
  readonly quote: string;
  readonly occurredAt: Date;
} {
  return {
    quote: row.expiresAt <= nowIso ? "" : row.quote,
    occurredAt: new Date(row.occurredAt),
  };
}

export function occurredAtTimestamp(row: ProgressFactRow) {
  return timestampFromDate(new Date(row.occurredAt));
}

/** 回執裡這一場的建議整筆拿掉（資料表的列由 DRAFT_ID_TABLES 刪）。 */
export function dropReceiptCandidates(sql: SqlExecutor, draftId: string): void {
  const rows = sql
    .exec(
      `SELECT client_mutation_id, receipt_json FROM receipt
        WHERE operation IN ('deal_progress_set', 'deal_progress_dismiss', 'deal_progress_decide', 'deal_update_apply', 'draft_auto_undo')
          AND (instr(receipt_json, '"candidates"') > 0 OR instr(receipt_json, '"autoActions"') > 0)`,
    )
    .toArray();
  for (const row of rows) {
    const json = maybeText(row, "receipt_json") ?? "{}";
    const result = JSON.parse(json) as {
      progress?: { candidates?: { draftId?: string; quote?: string }[] };
      draft?: { autoActions?: { draftId?: string; quote?: string }[] };
      autoActions?: { draftId?: string; quote?: string }[];
    };
    let changed = false;
    const filter = <T extends { draftId?: string }>(list: T[]): T[] => {
      const next = list.filter((item) => item.draftId !== draftId);
      if (next.length !== list.length) changed = true;
      return next;
    };
    if (result.progress?.candidates !== undefined) {
      result.progress = { ...result.progress, candidates: filter(result.progress.candidates) };
    }
    if (result.draft?.autoActions !== undefined) {
      result.draft = { ...result.draft, autoActions: filter(result.draft.autoActions) };
    }
    if (result.autoActions !== undefined) result.autoActions = filter(result.autoActions);
    if (!changed) continue;
    sql.exec(
      "UPDATE receipt SET receipt_json = ? WHERE client_mutation_id = ?",
      JSON.stringify(result),
      maybeText(row, "client_mutation_id"),
    );
  }
}

/** 逐字稿到期：原句清掉，建議本身照留。回受影響的草稿。 */
export function purgeCandidateQuotes(sql: SqlExecutor, nowIso: string): string[] {
  const rows = sql
    .exec("SELECT DISTINCT draft_id FROM draft_progress_candidate WHERE quote <> '' AND expires_at <= ?", nowIso)
    .toArray();
  if (rows.length === 0) return [];
  const expired = rows.map((row) => maybeText(row, "draft_id") ?? "");
  sql.exec("UPDATE draft_progress_candidate SET quote = '' WHERE quote <> '' AND expires_at <= ?", nowIso);
  scrubReceiptQuotesForDrafts(sql, new Set(expired));
  return expired;
}

/** 下一句原文什麼時候到期；沒有就 null。 */
export function nextCandidateExpiryMs(sql: SqlExecutor): number | null {
  const row = sql.exec("SELECT MIN(expires_at) AS next FROM draft_progress_candidate WHERE quote <> ''").toArray()[0];
  const next = row === undefined ? null : maybeText(row, "next");
  return next === null ? null : Date.parse(next);
}

export function quoteExpiryAt(input: { readonly completedAt: string }): string {
  return new Date(Date.parse(input.completedAt) + QUOTE_TTL_MS).toISOString();
}

export const clampQuote = (raw: string): string => [...raw.trim()].slice(0, MAX_QUOTE_CHARS).join("");
