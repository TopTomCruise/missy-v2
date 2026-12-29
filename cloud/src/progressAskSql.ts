// 票 #543：組出「剛整理完會議/通話要不要問一題」需要的結構化背景（只讀，不碰 LLM）。
import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { TodoState } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import type { SqlExecutor } from "./migrations";
import type { ProgressAskEvalContext } from "./progressAskRoute";
import { maybeText, num } from "./rows";

const STAGE_LABELS: Readonly<Record<number, string>> = {
  [DealStage.PROSPECT]: "潛在",
  [DealStage.PROPOSAL]: "提案／報價",
  [DealStage.NEGOTIATION]: "議價",
  [DealStage.WON]: "成交",
  [DealStage.LOST]: "未成交",
};

export function loadProgressAskEvalContext(sql: SqlExecutor, draftId: string): ProgressAskEvalContext | null {
  const draft = sql
    .exec("SELECT draft_id, brand_id, deal_id, created_at FROM draft WHERE draft_id = ?", draftId)
    .toArray()[0];
  if (draft === undefined) return null;
  const dealId = maybeText(draft, "deal_id");
  const brandId = maybeText(draft, "brand_id") ?? "";
  if (dealId === null || dealId === "") return null;
  const deal = sql.exec("SELECT short_name, stage FROM deal WHERE deal_id = ?", dealId).toArray()[0];
  if (deal === undefined) return null;
  const stage = num(deal, "stage");
  if (stage === DealStage.WON || stage === DealStage.LOST) return null;
  const nextStage = stage < DealStage.WON ? stage + 1 : DealStage.WON;
  const brand = sql.exec("SELECT display_name FROM brand WHERE brand_id = ?", brandId).toArray()[0];
  const summaryRow = sql.exec("SELECT conclusion FROM summary WHERE draft_id = ?", draftId).toArray()[0];
  const highlights = sql
    .exec("SELECT text FROM summary_point WHERE draft_id = ? ORDER BY idx", draftId)
    .toArray()
    .map((row) => maybeText(row, "text") ?? "")
    .filter((text) => text !== "");
  const completedItems = sql
    .exec("SELECT item_id FROM deal_progress WHERE deal_id = ? AND (done = 1 OR value_json IS NOT NULL)", dealId)
    .toArray()
    .map((row) => maybeText(row, "item_id") ?? "")
    .filter((id) => id !== "");
  const openTodos = sql
    .exec("SELECT text FROM todo WHERE deal_id = ? AND state IN (?, ?)", dealId, TodoState.SUGGESTED, TodoState.ADDED)
    .toArray()
    .map((row) => maybeText(row, "text") ?? "")
    .filter((text) => text !== "");
  const openWatches = sql
    .exec("SELECT reminder_text, contact_label FROM watch WHERE deal_id = ? AND active = 1", dealId)
    .toArray()
    .map((row) => (maybeText(row, "reminder_text") || maybeText(row, "contact_label") || "").trim())
    .filter((text) => text !== "");
  const suppressedTopics = sql
    .exec("SELECT topic_key FROM progress_ask_suppression WHERE deal_id = ?", dealId)
    .toArray()
    .map((row) => maybeText(row, "topic_key") ?? "")
    .filter((topic) => topic !== "");
  return {
    dealId,
    brandId,
    brandName: brand === undefined ? "" : (maybeText(brand, "display_name") ?? ""),
    dealName: maybeText(deal, "short_name") ?? "",
    stage,
    stageLabel: STAGE_LABELS[stage] ?? "",
    nextStage,
    nextStageLabel: STAGE_LABELS[nextStage] ?? "",
    draftId,
    occurredAt: maybeText(draft, "created_at") ?? new Date().toISOString(),
    summary: summaryRow === undefined ? "" : (maybeText(summaryRow, "conclusion") ?? ""),
    highlights,
    transcriptLines: [],
    completedItems,
    openTodos,
    openWatches,
    suppressedTopics,
  };
}
