// 票 #543：組出「剛整理完會議/通話要不要拿出一件待辦」需要的結構化背景（只讀，不碰 LLM）。
// 包含同一商機先前的會議/通話、往來信件、對話回答、筆記與已確認案情，避免「別處講過卻還問」。
import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { TodoState } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import type { SqlExecutor } from "./migrations";
import { maybeText, num } from "./rows";
import { suppressedAskTopics } from "./todoAsk";
import type { TodoAskDecisionInput } from "./todoAskPrompt";

const STAGE_LABELS: Readonly<Record<number, string>> = {
  [DealStage.PROSPECT]: "潛在",
  [DealStage.PROPOSAL]: "提案／報價",
  [DealStage.NEGOTIATION]: "議價",
  [DealStage.WON]: "成交",
  [DealStage.LOST]: "未成交",
};

const shortDate = (iso: string): string => (iso.length >= 10 ? iso.slice(0, 10) : iso);

export interface TodoAskEvalContext {
  readonly dealId: string;
  readonly brandId: string;
  readonly draftId: string;
  readonly occurredAt: string;
  readonly input: Omit<TodoAskDecisionInput, "now">;
}

export function loadTodoAskEvalContext(sql: SqlExecutor, draftId: string): TodoAskEvalContext | null {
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
    .exec("SELECT todo_id, text, due_date FROM todo WHERE deal_id = ? AND state IN (?, ?) ORDER BY rowid", dealId, TodoState.SUGGESTED, TodoState.ADDED)
    .toArray()
    .map((row) => ({ todoId: maybeText(row, "todo_id") ?? "", text: maybeText(row, "text") ?? "", dueDate: maybeText(row, "due_date") ?? "" }));
  const openWatches = sql
    .exec("SELECT reminder_text, contact_label FROM watch_rule WHERE deal_id = ? AND state = 1", dealId)
    .toArray()
    .map((row) => (maybeText(row, "reminder_text") || maybeText(row, "contact_label") || "").trim())
    .filter((text) => text !== "");
  const suppressedTopics = suppressedAskTopics(sql, dealId);

  // 1. 同一商機先前的會議或通話（最多 5 場）
  const priorMeetings = sql
    .exec(
      "SELECT draft_id, created_at FROM draft WHERE deal_id = ? AND draft_id <> ? ORDER BY created_at DESC LIMIT 5",
      dealId,
      draftId,
    )
    .toArray()
    .map((row) => {
      const otherId = maybeText(row, "draft_id") ?? "";
      const otherSummary = sql.exec("SELECT conclusion FROM summary WHERE draft_id = ?", otherId).toArray()[0];
      const otherPoints = sql
        .exec("SELECT text FROM summary_point WHERE draft_id = ? ORDER BY idx LIMIT 4", otherId)
        .toArray()
        .map((p) => maybeText(p, "text") ?? "")
        .filter((text) => text !== "");
      return {
        date: shortDate(maybeText(row, "created_at") ?? ""),
        summary: otherSummary === undefined ? "" : (maybeText(otherSummary, "conclusion") ?? ""),
        highlights: otherPoints,
      };
    })
    .filter((m) => m.summary !== "" || m.highlights.length > 0);

  // 2. 同一商機的往來信件摘要（最多 10 封）
  const priorMails = sql
    .exec(
      "SELECT day, sender_name, excerpt FROM mail_record WHERE deal_id = ? ORDER BY received_ms DESC LIMIT 10",
      dealId,
    )
    .toArray()
    .map((row) => ({
      date: maybeText(row, "day") ?? "",
      sender: maybeText(row, "sender_name") ?? "",
      excerpt: maybeText(row, "excerpt") ?? "",
    }))
    .filter((m) => m.excerpt !== "");

  // 3. 同一商機先前的對話回答、往來筆記與已確認案情
  const priorChatAndNotes: { source: "chat" | "note" | "fact"; date: string; text: string }[] = [];
  for (const row of sql
    .exec(
      "SELECT text, state, done_ms, removed_at FROM todo WHERE deal_id = ? AND state IN (?, ?) ORDER BY rowid DESC LIMIT 8",
      dealId,
      TodoState.DONE,
      TodoState.DISMISSED,
    )
    .toArray()) {
    const done = num(row, "state") === TodoState.DONE;
    const at = done ? new Date(num(row, "done_ms")).toISOString() : (maybeText(row, "removed_at") ?? "");
    const line = `${maybeText(row, "text") ?? ""}（${done ? "已完成" : "使用者移除，不用做"}）`;
    priorChatAndNotes.push({ source: "chat", date: shortDate(at), text: line });
  }
  for (const row of sql
    .exec("SELECT occurred_on, text FROM deal_note WHERE deal_id = ? ORDER BY occurred_on DESC LIMIT 8", dealId)
    .toArray()) {
    const text = (maybeText(row, "text") ?? "").trim();
    if (text !== "") priorChatAndNotes.push({ source: "note", date: maybeText(row, "occurred_on") ?? "", text });
  }
  for (const row of sql
    .exec("SELECT created_at, text FROM brand_fact WHERE deal_id = ? ORDER BY created_at DESC LIMIT 10", dealId)
    .toArray()) {
    const text = (maybeText(row, "text") ?? "").trim();
    if (text !== "") priorChatAndNotes.push({ source: "fact", date: shortDate(maybeText(row, "created_at") ?? ""), text });
  }

  return {
    dealId,
    brandId,
    draftId,
    occurredAt: maybeText(draft, "created_at") ?? new Date().toISOString(),
    input: {
      deal: {
        brandName: brand === undefined ? "" : (maybeText(brand, "display_name") ?? ""),
        dealName: maybeText(deal, "short_name") ?? "",
        stage,
        stageLabel: STAGE_LABELS[stage] ?? "",
        nextStage,
        nextStageLabel: STAGE_LABELS[nextStage] ?? "",
      },
      meeting: {
        summary: summaryRow === undefined ? "" : (maybeText(summaryRow, "conclusion") ?? ""),
        highlights,
        transcriptLines: [],
      },
      completedItems,
      openTodos,
      openWatches,
      suppressedTopics,
      priorMeetings,
      priorMails,
      priorChatAndNotes,
    },
  };
}
