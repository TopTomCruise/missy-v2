/**
 * 票 #421：一家的來龍去脈。只讀這個帳號的資料；帳號檢查在 WorkspaceDO。
 * 逐字稿和原話摘錄（`source_ref_json`）不讀；私人通話整場在雲端已經刪掉（privateDeletion.ts），這裡查不到。
 */
import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { DealUpdateStatus } from "../../contract/gen/ts/missy/v2/deal_update_pb.js";
import { ExpectedCloseOrigin } from "../../contract/gen/ts/missy/v2/expected_close_pb.js";
import { FacetEvidenceStatus } from "../../contract/gen/ts/missy/v2/meddic_pb.js";
import { BrandFactState, PendingStatus } from "../../contract/gen/ts/missy/v2/pending_pb.js";
import { TodoState } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import { parseJson } from "./body";
import { taipeiDay, textOf, type Row } from "./chatLookups";
import { readClose } from "./dealExpectedClose";
import { parseStoredApplyOutcomes } from "./dealUpdateApply";
import type { DealUpdatePlanItem } from "./dealUpdateProtocol";
import type { SqlExecutor } from "./migrations";
import { jsonArray } from "./rows";

export type ChatHistoryKind = "meeting" | "note" | "update" | "fact" | "pending" | "meddic" | "todo" | "deal";

/** 這一筆有多確定；`plain`＝一般紀錄。 */
export type ChatHistoryBasis = "plain" | "confirmed" | "estimate" | "unconfirmed" | "hope";

export interface ChatHistoryEntry {
  readonly kind: ChatHistoryKind;
  readonly id: string;
  readonly brandId: string;
  /** YYYY-MM-DD；沒有是空字串。 */
  readonly date: string;
  readonly dealId: string;
  readonly dealName: string;
  /** 出自哪一場。 */
  readonly draftId: string;
  readonly recordingId: string;
  readonly basis: ChatHistoryBasis;
  /** MEDDIC 欄位名稱（只在雲端內部給舊手機標籤用，不送上線路）。 */
  readonly facetLabel?: string;
  readonly text: string;
}

const DEFAULT_FACET_LABELS: Readonly<Record<string, string>> = {
  M: "指標",
  E: "決策者",
  D1: "決策標準",
  D2: "決策流程",
  I: "痛點",
  C: "支持者",
  metrics: "指標",
  economic_buyer: "決策者",
  decision_criteria: "決策標準",
  decision_process: "決策流程",
  pain: "痛點",
  champion: "支持者",
};

export const STAGE_LABELS: Readonly<Record<number, string>> = {
  [DealStage.PROSPECT]: "潛在",
  [DealStage.PROPOSAL]: "提案／報價",
  [DealStage.NEGOTIATION]: "議價",
  [DealStage.WON]: "成交",
  [DealStage.LOST]: "未成交",
};

const dayOf = (at: string): string => (at === "" ? "" : taipeiDay.format(new Date(at)));

const rowsOf = (sql: SqlExecutor, query: string, ...args: (string | number)[]): Row[] => sql.exec(query, ...args).toArray() as Row[];

/** 這一家的草稿：歸到商機的看商機的品牌，其他看草稿自己的。 */
const BRAND_DRAFTS = `SELECT draft.draft_id FROM draft LEFT JOIN deal ON deal.deal_id = draft.deal_id
  WHERE COALESCE(deal.brand_id, draft.brand_id) = ?`;

function facetLabels(frameworkJson: string): Map<string, string> {
  const labels = new Map<string, string>();
  try {
    const parsed = parseJson(frameworkJson) as { facets?: { key?: unknown; label?: unknown }[] };
    for (const facet of parsed.facets ?? []) {
      if (typeof facet.key === "string" && typeof facet.label === "string") labels.set(facet.key, facet.label);
    }
  } catch {
    // 舊資料讀不出框架：只用代號。
  }
  return labels;
}

const bare = (words: string): string => words.normalize("NFKC").replace(/[\p{P}\p{Z}\s]/gu, "");
/** 太短的片段本來就可能是一般用詞，沒加引號就不動。 */
const MIN_BARE_EXCERPT = 8;
const HIDDEN_QUOTE = "（原話在手機上）";

function excerptsOf(json: string): string[] {
  if (json === "") return [];
  const parsed = parseJson(json) as { excerpt?: unknown } | { excerpt?: unknown }[];
  return (Array.isArray(parsed) ? parsed : [parsed]).flatMap((ref) => (typeof ref?.excerpt === "string" ? [ref.excerpt] : []));
}

/** 每一場的逐字稿摘錄：Missy 寫的重點、原因裡引到的那幾句拿掉再給（逐字稿不進回答）。 */
function excerptsByDraft(sql: SqlExecutor, brandId: string): Map<string, string[]> {
  const found = new Map<string, string[]>();
  for (const [table, column] of [
    ["summary_point", "source_ref_json"],
    ["pending", "nearest_source_ref_json"],
    ["evidence", "source_refs_json"],
    ["todo", "source_ref_json"],
  ] as const) {
    for (const row of rowsOf(sql, `SELECT draft_id, ${column} AS refs FROM ${table} WHERE draft_id IN (${BRAND_DRAFTS})`, brandId)) {
      const draftId = textOf(row, "draft_id");
      found.set(draftId, [...(found.get(draftId) ?? []), ...excerptsOf(textOf(row, "refs"))]);
    }
  }
  return found;
}

function withoutQuotes(text: string, excerpts: readonly string[]): string {
  const said = excerpts.map(bare).filter((excerpt) => excerpt !== "");
  const quoted = text.replace(/[「『“"]([^「」『』“”"]+)[」』”"]/g, (whole, inner: string) =>
    bare(inner) !== "" && said.some((excerpt) => excerpt.includes(bare(inner))) ? HIDDEN_QUOTE : whole,
  );
  return excerpts.reduce((words, excerpt) => (bare(excerpt).length >= MIN_BARE_EXCERPT ? words.replaceAll(excerpt, HIDDEN_QUOTE) : words), quoted);
}

function updateLine(item: DealUpdatePlanItem, todoText: (todoId: string) => string): string {
  switch (item.kind) {
    case "add_fact":
    case "replace_fact":
      return item.text;
    case "answer_pending":
      return item.answer;
    case "add_todo":
      return `新增待辦：${item.text}`;
    case "close_todo": {
      const text = todoText(item.todoId);
      return text === "" ? "" : `完成待辦：${text}`;
    }
    case "update_todo":
      return item.text === undefined ? "" : `改待辦：${item.text}`;
    default:
      return "";
  }
}

export function queryHistory(sql: SqlExecutor, brandId: string): ChatHistoryEntry[] {
  const deals = rowsOf(sql, "SELECT deal_id, short_name, stage, updated_at FROM deal WHERE brand_id = ? ORDER BY rowid", brandId);
  const dealNames = new Map(deals.map((deal) => [textOf(deal, "deal_id"), textOf(deal, "short_name")]));
  const inDeals = "(SELECT deal_id FROM deal WHERE brand_id = ?)";
  const blank = { brandId, date: "", dealId: "", dealName: "", draftId: "", recordingId: "", basis: "plain" as const };
  const excerpts = excerptsByDraft(sql, brandId);
  const entries: ChatHistoryEntry[] = [];
  const add = (entry: Partial<ChatHistoryEntry> & Pick<ChatHistoryEntry, "kind" | "id" | "text">): void => {
    // 出自某一場的是 Missy 照逐字稿寫的；他自己打的往來紀錄不動。
    const text = entry.draftId ? withoutQuotes(entry.text, excerpts.get(entry.draftId) ?? []) : entry.text;
    if (text.trim() === "") return;
    const dealId = entry.dealId ?? "";
    entries.push({ ...blank, ...entry, text, dealId, dealName: dealNames.get(dealId) ?? "" });
  };

  for (const deal of deals) {
    const dealId = textOf(deal, "deal_id");
    const close = readClose(sql, dealId);
    const byHand = close.origin === ExpectedCloseOrigin.HUMAN;
    const expected = close.date === null ? "" : `，預期成交日 ${close.date}（${byHand ? "你定的" : "Missy 估的"}）`;
    add({
      kind: "deal",
      id: dealId,
      dealId,
      date: dayOf(textOf(deal, "updated_at")),
      basis: close.date === null ? "plain" : byHand ? "confirmed" : "estimate",
      text: `商機「${textOf(deal, "short_name")}」階段：${STAGE_LABELS[Number(deal["stage"])] ?? "潛在"}${expected}`,
    });
  }

  const drafts = rowsOf(
    sql,
    `SELECT draft.draft_id, draft.recording_id, draft.deal_id, draft.framework_json,
            COALESCE(draft.started_at, draft.created_at) AS at, summary.conclusion
       FROM draft LEFT JOIN summary ON summary.draft_id = draft.draft_id
      WHERE draft.draft_id IN (${BRAND_DRAFTS}) ORDER BY draft.rowid`,
    brandId,
  );
  const meetings = new Map(
    drafts.map((draft) => [
      textOf(draft, "draft_id"),
      {
        draftId: textOf(draft, "draft_id"),
        recordingId: textOf(draft, "recording_id"),
        dealId: textOf(draft, "deal_id"),
        date: dayOf(textOf(draft, "at")),
        facets: facetLabels(textOf(draft, "framework_json")),
      },
    ]),
  );
  const points = new Map<string, string[]>();
  for (const row of rowsOf(sql, `SELECT draft_id, text FROM summary_point WHERE draft_id IN (${BRAND_DRAFTS}) ORDER BY draft_id, idx`, brandId)) {
    const id = textOf(row, "draft_id");
    points.set(id, [...(points.get(id) ?? []), textOf(row, "text")]);
  }
  for (const draft of drafts) {
    const meeting = meetings.get(textOf(draft, "draft_id"));
    if (meeting === undefined) continue;
    const { facets: _facets, ...at } = meeting;
    add({ ...at, kind: "meeting", id: at.draftId, text: [textOf(draft, "conclusion"), ...(points.get(at.draftId) ?? [])].join("\n").trim() });
  }

  /** 出自某一場的那幾種紀錄，日期、商機、錄音跟著那一場。 */
  const fromMeeting = (row: Row) => {
    const meeting = meetings.get(textOf(row, "draft_id"));
    if (meeting === undefined) return null;
    const { facets, ...at } = meeting;
    return { at, facets };
  };

  for (const row of rowsOf(
    sql,
    `SELECT pending_id, draft_id, reason FROM pending WHERE status = ? AND draft_id IN (${BRAND_DRAFTS}) ORDER BY rowid`,
    PendingStatus.OPEN,
    brandId,
  )) {
    const found = fromMeeting(row);
    if (found !== null) add({ ...found.at, kind: "pending", id: textOf(row, "pending_id"), basis: "unconfirmed", text: textOf(row, "reason") });
  }

  for (const row of rowsOf(
    sql,
    `SELECT evidence_id, draft_id, facet_key, status, point FROM evidence WHERE draft_id IN (${BRAND_DRAFTS}) ORDER BY rowid`,
    brandId,
  )) {
    const found = fromMeeting(row);
    if (found === null) continue;
    const status = Number(row["status"]) as FacetEvidenceStatus;
    const confirmed = status === FacetEvidenceStatus.CONFIRMED || status === FacetEvidenceStatus.USER;
    const key = textOf(row, "facet_key");
    const facetLabel = found.facets.get(key) ?? DEFAULT_FACET_LABELS[key] ?? "MEDDIC";
    add({
      ...found.at,
      kind: "meddic",
      id: textOf(row, "evidence_id"),
      // 他沒確認過的都是 Missy 的判斷。
      basis: confirmed ? "confirmed" : "unconfirmed",
      facetLabel,
      text: `${facetLabel}：${textOf(row, "point")}`,
    });
  }

  for (const row of rowsOf(
    sql,
    `SELECT brand_fact_id, draft_id, deal_id, text, state, COALESCE(updated_at, created_at) AS at FROM brand_fact
      WHERE state <> ? AND (deal_id IN ${inDeals} OR (COALESCE(deal_id, '') = '' AND brand_id = ?)) ORDER BY rowid`,
    BrandFactState.PAUSED,
    brandId,
    brandId,
  )) {
    const found = fromMeeting(row);
    add({
      kind: "fact",
      id: textOf(row, "brand_fact_id"),
      dealId: textOf(row, "deal_id"),
      draftId: found?.at.draftId ?? "",
      recordingId: found?.at.recordingId ?? "",
      date: dayOf(textOf(row, "at")),
      basis: Number(row["state"]) === BrandFactState.CUSTOMER_HOPE ? "hope" : "confirmed",
      text: textOf(row, "text"),
    });
  }

  for (const row of rowsOf(
    sql,
    `SELECT note_id, deal_id, text, occurred_on FROM deal_note WHERE deal_id IN ${inDeals} ORDER BY occurred_on DESC, created_at DESC, rowid DESC`,
    brandId,
  )) {
    add({ kind: "note", id: textOf(row, "note_id"), dealId: textOf(row, "deal_id"), date: textOf(row, "occurred_on"), text: textOf(row, "text") });
  }

  const todos = rowsOf(
    sql,
    `SELECT t.todo_id, t.draft_id, t.deal_id, t.text, t.due_date, t.due_at, t.state, deal.brand_id AS deal_brand
       FROM todo t LEFT JOIN draft ON draft.draft_id = t.draft_id LEFT JOIN deal ON deal.deal_id = t.deal_id
      WHERE COALESCE(deal.brand_id, draft.brand_id) = ? ORDER BY t.rowid`,
    brandId,
  );
  const todoText = new Map(todos.map((todo) => [textOf(todo, "todo_id"), textOf(todo, "text")]));
  for (const row of todos) {
    const state = Number(row["state"]) as TodoState;
    if (state === TodoState.DISMISSED) continue;
    const found = fromMeeting(row);
    const due = textOf(row, "due_date") || dayOf(textOf(row, "due_at"));
    const note = state === TodoState.DONE ? "（已完成）" : state === TodoState.SUGGESTED ? "（建議，還沒加入）" : "（還沒完成）";
    add({
      kind: "todo",
      id: textOf(row, "todo_id"),
      dealId: textOf(row, "deal_id"),
      draftId: found?.at.draftId ?? "",
      recordingId: found?.at.recordingId ?? "",
      date: due || (found?.at.date ?? ""),
      basis: state === TodoState.SUGGESTED ? "unconfirmed" : "plain",
      text: `${textOf(row, "text")}${due === "" ? "" : `，期限 ${due}`}${note}`,
    });
  }

  for (const row of rowsOf(
    sql,
    `SELECT suggestion_id, deal_id, items_json, apply_result_json, created_at FROM deal_update_suggestion
      WHERE status = ? AND deal_id IN ${inDeals} ORDER BY rowid`,
    DealUpdateStatus.APPLIED,
    brandId,
  )) {
    const outcomes = parseStoredApplyOutcomes(textOf(row, "apply_result_json") || null);
    const items = jsonArray(textOf(row, "items_json")) as unknown as DealUpdatePlanItem[];
    const lines = items.flatMap((item, index) => (outcomes?.[index]?.applied === true ? [updateLine(item, (id) => todoText.get(id) ?? "")] : []));
    add({
      kind: "update",
      id: textOf(row, "suggestion_id"),
      dealId: textOf(row, "deal_id"),
      date: dayOf(textOf(row, "created_at")),
      text: lines.filter((line) => line !== "").join("\n"),
    });
  }

  // 商機現況在最前，其他新的在前；沒有日期的排最後。
  return entries.sort((a, b) => {
    if ((a.kind === "deal") !== (b.kind === "deal")) return a.kind === "deal" ? -1 : 1;
    if (a.date === b.date) return 0;
    return a.date < b.date ? 1 : -1;
  });
}
