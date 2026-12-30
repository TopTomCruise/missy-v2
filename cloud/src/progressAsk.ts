// 票 #543：推進提問的讀寫、三種回答、標成交先問與復原。
// 所有上限、去重、冪等與復原都在這裡確定性執行；模型只負責「該不該問／怎麼問／回答的意思」。
import { create, toJson } from "@bufbuild/protobuf";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";
import { parseJson, parseMessage } from "./body";
import { scrubReceiptQuotesForDrafts } from "./receiptQuotes";
import { receiptEntityId } from "./receiptEntity";

import catalog from "../../contract/deal-progress-catalog.json";
import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { ReceiptSchema, type MutationRef } from "../../contract/gen/ts/missy/v2/mutation_pb.js";
import {
  ProgressAskIntent,
  ProgressAskMutationResultSchema,
  ProgressAskOptionSchema,
  ProgressAskSchema,
  ProgressAskSourceSchema,
  ProgressAskStatus,
  ProgressAskTrigger,
  type ProgressAsk,
  type ProgressAskOption,
} from "../../contract/gen/ts/missy/v2/progress_ask_pb.js";
import { TodoDueSource, TodoState } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import { dealProgress, recordAskedProgressDone, undoAskedProgressDone } from "./dealProgress";
import { isCloseDate } from "./dealExpectedClose";
import { clampQuote } from "./dealProgressCandidates";
import { recordHumanStageChange, recomputeStage } from "./dealStageAuto";
import type { DealWriteHost } from "./dealWriteHost";
import { ApiError } from "./errors";
import { isSafeIdPart } from "./ids";
import type { SqlExecutor } from "./migrations";
import {
  canAskProgressQuestion,
  normalizeTopicKey,
  planStageAfterDone,
  type ProgressAskGateDecision,
  type ProgressAskGateState,
  type ProgressAskRecord,
  type ProgressAskStatusName,
  type ProgressAskTriggerName,
} from "./progressAskRules";
import { maybeNum, maybeText, num } from "./rows";
import { insertTodoRow } from "./workspaceTodos";

export type ProgressAskOperation = "progress_ask_answer" | "progress_ask_undo";

const QUOTE_TTL_MS = 30 * 24 * 60 * 60 * 1000;
const CATALOG_ITEMS = new Set(catalog.items.map((item) => item.id));
const ACTION_CATALOG_ITEMS = new Set(catalog.items.filter((item) => item.kind === "action").map((item) => item.id));

const STAGE_LABELS: Readonly<Record<number, string>> = {
  [DealStage.PROSPECT]: "潛在",
  [DealStage.PROPOSAL]: "提案／報價",
  [DealStage.NEGOTIATION]: "議價",
  [DealStage.WON]: "成交",
  [DealStage.LOST]: "未成交",
};

const statusName = (status: number): ProgressAskStatusName => {
  switch (status) {
    case ProgressAskStatus.ANSWERED:
      return "answered";
    case ProgressAskStatus.TODO_CREATED:
      return "todo_created";
    case ProgressAskStatus.SUPPRESSED:
      return "suppressed";
    case ProgressAskStatus.UNDONE:
      return "undone";
    default:
      return "asked";
  }
};

const triggerEnum = (trigger: ProgressAskTriggerName): ProgressAskTrigger => {
  switch (trigger) {
    case "post_meeting":
      return ProgressAskTrigger.POST_MEETING;
    case "stage_gate":
      return ProgressAskTrigger.STAGE_GATE;
    case "agreed_date":
      return ProgressAskTrigger.AGREED_DATE;
  }
};

const parseOptions = (json: string): ProgressAskOption[] => {
  try {
    const raw = parseJson(json) as { intent?: number; label?: string }[];
    if (!Array.isArray(raw)) return [];
    return raw
      .filter((item) => typeof item.label === "string" && item.label.trim() !== "")
      .map((item) =>
        create(ProgressAskOptionSchema, {
          intent: (item.intent ?? ProgressAskIntent.UNSPECIFIED) as ProgressAskIntent,
          label: item.label!.trim(),
        }),
      );
  } catch {
    return [];
  }
};

const quoteAlive = (quote: string, expiresAt: string | null, nowIso: string): string =>
  expiresAt !== null && expiresAt !== "" && expiresAt <= nowIso ? "" : quote;

const rowToProgressAsk = (sql: SqlExecutor, row: unknown, nowIso: string): ProgressAsk => {
  const dealId = maybeText(row, "deal_id") ?? "";
  const brandId = maybeText(row, "brand_id") ?? "";
  const draftId = maybeText(row, "draft_id") ?? "";
  const dealRow = sql.exec("SELECT short_name, stage FROM deal WHERE deal_id = ?", dealId).toArray()[0];
  const dealStage = dealRow === undefined ? 0 : num(dealRow, "stage");
  const brandRow = sql.exec("SELECT display_name FROM brand WHERE brand_id = ?", brandId).toArray()[0];
  const rawSummary = maybeText(row, "result_summary") ?? "";
  const wonAlready = num(row, "needs_won_confirm") === 1 && dealStage === DealStage.WON;
  const resultSummary = wonAlready ? (rawSummary.replace("要標成成交嗎？", "").trim() || "已記下完成，已標成成交。") : rawSummary;
  const quote = quoteAlive(maybeText(row, "source_quote") ?? "", maybeText(row, "source_expires_at"), nowIso);
  const occurredAt = maybeText(row, "source_occurred_at");
  const askedAt = maybeText(row, "asked_at") ?? nowIso;
  const answeredAt = maybeText(row, "answered_at");
  const status = num(row, "status") as ProgressAskStatus;
  const canUndo =
    status === ProgressAskStatus.ANSWERED ||
    status === ProgressAskStatus.TODO_CREATED ||
    status === ProgressAskStatus.SUPPRESSED;
  return create(ProgressAskSchema, {
    questionId: maybeText(row, "question_id") ?? "",
    dealId,
    brandId,
    draftId,
    itemId: maybeText(row, "item_id") ?? "",
    topicKey: maybeText(row, "topic_key") ?? "",
    trigger: num(row, "trigger_kind") as ProgressAskTrigger,
    question: maybeText(row, "question") ?? "",
    reason: maybeText(row, "reason") ?? "",
    options: parseOptions(maybeText(row, "options_json") ?? "[]"),
    ...(draftId !== "" || quote !== "" || occurredAt !== null
      ? {
          source: create(ProgressAskSourceSchema, {
            draftId,
            quote,
            ...(occurredAt !== null && occurredAt !== "" ? { occurredAt: timestampFromDate(new Date(occurredAt)) } : {}),
          }),
        }
      : {}),
    targetStage: num(row, "target_stage"),
    status,
    answerIntent: num(row, "answer_intent") as ProgressAskIntent,
    answerText: maybeText(row, "answer_text") ?? "",
    todoId: maybeText(row, "todo_id") ?? "",
    needsWonConfirm: num(row, "needs_won_confirm") === 1 && dealStage !== DealStage.WON,
    previousStage: num(row, "previous_stage"),
    appliedStage: num(row, "applied_stage"),
    askedDate: maybeText(row, "asked_date") ?? "",
    askedAt: timestampFromDate(new Date(askedAt)),
    ...(answeredAt !== null && answeredAt !== "" ? { answeredAt: timestampFromDate(new Date(answeredAt)) } : {}),
    revision: BigInt(num(row, "revision")),
    canUndo,
    dealName: dealRow === undefined ? "" : (maybeText(dealRow, "short_name") ?? ""),
    brandName: brandRow === undefined ? "" : (maybeText(brandRow, "display_name") ?? ""),
    suggestedTodoText: maybeText(row, "suggested_todo_text") ?? "",
    suggestedTodoDue: maybeText(row, "suggested_todo_due") ?? "",
    resultSummary,
  });
};

export function loadProgressAskGateState(sql: SqlExecutor): ProgressAskGateState {
  const questions: ProgressAskRecord[] = sql
    .exec("SELECT question_id, deal_id, draft_id, item_id, topic_key, status, asked_date, asked_at FROM progress_ask")
    .toArray()
    .map((row) => ({
      questionId: maybeText(row, "question_id") ?? "",
      dealId: maybeText(row, "deal_id") ?? "",
      draftId: maybeText(row, "draft_id") ?? "",
      itemId: maybeText(row, "item_id") ?? "",
      topicKey: maybeText(row, "topic_key") ?? "",
      status: statusName(num(row, "status")),
      askedDate: maybeText(row, "asked_date") ?? "",
      askedAt: maybeText(row, "asked_at") ?? "",
    }));
  const suppressed = sql
    .exec("SELECT deal_id, topic_key FROM progress_ask_suppression")
    .toArray()
    .map((row) => ({
      dealId: maybeText(row, "deal_id") ?? "",
      topicKey: maybeText(row, "topic_key") ?? "",
    }));
  const completedItemIds = new Map<string, Set<string>>();
  for (const row of sql.exec("SELECT deal_id, item_id, done, value_json FROM deal_progress").toArray()) {
    const done = num(row, "done") === 1 || maybeText(row, "value_json") !== null;
    if (!done) continue;
    const dealId = maybeText(row, "deal_id") ?? "";
    const set = completedItemIds.get(dealId) ?? new Set<string>();
    set.add(maybeText(row, "item_id") ?? "");
    completedItemIds.set(dealId, set);
  }
  return {
    questions,
    suppressed,
    completedItemIds,
    openTodoItemIds: new Map(),
    openWatchItemIds: new Map(),
  };
}

export interface SaveProgressAskInput {
  readonly questionId: string;
  readonly dealId: string;
  readonly brandId: string;
  readonly draftId: string;
  readonly itemId: string;
  readonly topicKey: string;
  readonly trigger: ProgressAskTriggerName;
  readonly question: string;
  readonly reason: string;
  readonly options: { readonly done: string; readonly notYet: string; readonly skip: string };
  readonly sourceQuote: string;
  readonly sourceOccurredAt: string;
  readonly targetStage: number;
  readonly suggestedTodoText: string;
  readonly suggestedTodoDue: string;
  readonly askedDate: string; // YYYY-MM-DD（當地日）
  readonly askedAt: string; // ISO
  readonly hasExistingTodoOrWatch?: boolean;
}

export type SaveProgressAskResult =
  | { readonly saved: true; readonly question: ProgressAsk }
  | { readonly saved: false; readonly reason: Exclude<ProgressAskGateDecision["reason"], "ok"> | "duplicate_question" | "already_covered" | "draft_moved" };

/** 寫入一題前再過一次確定性上限與不重複；沒過就安靜不存。 */
export function saveProgressAsk(sql: SqlExecutor, input: SaveProgressAskInput): SaveProgressAskResult {
  if (input.hasExistingTodoOrWatch) return { saved: false, reason: "already_covered" };
  const existing = sql
    .exec("SELECT question_id FROM progress_ask WHERE question_id = ?", input.questionId)
    .toArray()[0];
  if (existing !== undefined) return { saved: false, reason: "duplicate_question" };
  // 模型判斷期間草稿可能已改歸：晚到的結果不能在舊商機留下一題永遠答不了的。
  const draftNow = sql.exec("SELECT deal_id FROM draft WHERE draft_id = ?", input.draftId).toArray()[0];
  if (draftNow !== undefined && maybeText(draftNow, "deal_id") !== input.dealId) return { saved: false, reason: "draft_moved" };
  const itemId = CATALOG_ITEMS.has(input.itemId) ? input.itemId : "";
  const topicKey = normalizeTopicKey(itemId, input.topicKey);
  if (topicKey === "") return { saved: false, reason: "invalid_trigger" };
  const gate = canAskProgressQuestion(
    loadProgressAskGateState(sql),
    {
      dealId: input.dealId,
      draftId: input.draftId,
      itemId,
      topicKey,
      trigger: input.trigger,
      occurredAt: input.sourceOccurredAt || input.askedAt,
    },
    input.askedDate,
  );
  if (!gate.ok) return { saved: false, reason: gate.reason };
  const options = [
    { intent: ProgressAskIntent.DONE, label: input.options.done.trim() || "完成了" },
    { intent: ProgressAskIntent.NOT_YET, label: input.options.notYet.trim() || "還沒" },
    { intent: ProgressAskIntent.SKIP, label: input.options.skip.trim() || "不用做" },
  ];
  const expiresAt = new Date(Date.parse(input.askedAt) + QUOTE_TTL_MS).toISOString();
  const due = isCloseDate(input.suggestedTodoDue) ? input.suggestedTodoDue : "";
  sql.exec(
    `INSERT INTO progress_ask (
       question_id, deal_id, brand_id, draft_id, item_id, topic_key, trigger_kind,
       question, reason, options_json, source_quote, source_occurred_at, source_expires_at,
       target_stage, status, asked_date, asked_at, suggested_todo_text, suggested_todo_due, revision
     ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1)`,
    input.questionId,
    input.dealId,
    input.brandId,
    input.draftId,
    itemId,
    topicKey,
    triggerEnum(input.trigger),
    input.question.trim(),
    input.reason.trim(),
    JSON.stringify(options),
    clampQuote(input.sourceQuote),
    input.sourceOccurredAt || input.askedAt,
    expiresAt,
    input.targetStage,
    ProgressAskStatus.ASKED,
    input.askedDate,
    input.askedAt,
    input.suggestedTodoText.trim(),
    due,
  );
  const row = sql.exec("SELECT * FROM progress_ask WHERE question_id = ?", input.questionId).one();
  return { saved: true, question: rowToProgressAsk(sql, row, input.askedAt) };
}

export function listProgressAsks(
  sql: SqlExecutor,
  filter: { readonly dealId?: string; readonly status?: ProgressAskStatus } = {},
  nowIso = new Date().toISOString(),
): ProgressAsk[] {
  const clauses: string[] = [];
  const params: (string | number)[] = [];
  if (filter.dealId !== undefined && filter.dealId !== "") {
    clauses.push("deal_id = ?");
    params.push(filter.dealId);
  }
  if (filter.status !== undefined && filter.status !== ProgressAskStatus.UNSPECIFIED) {
    clauses.push("status = ?");
    params.push(filter.status);
  }
  const where = clauses.length === 0 ? "" : `WHERE ${clauses.join(" AND ")}`;
  return sql
    .exec(`SELECT * FROM progress_ask ${where} ORDER BY asked_at ASC, question_id ASC`, ...params)
    .toArray()
    .map((row) => rowToProgressAsk(sql, row, nowIso));
}

export function getProgressAsk(sql: SqlExecutor, questionId: string, nowIso = new Date().toISOString()): ProgressAsk | null {
  const row = sql.exec("SELECT * FROM progress_ask WHERE question_id = ?", questionId).toArray()[0];
  return row === undefined ? null : rowToProgressAsk(sql, row, nowIso);
}

function resultJson(
  receiptJson: string,
  question: ProgressAsk,
  resultSummary: string,
  needsWonConfirm: boolean,
  sql: SqlExecutor,
): string {
  const progress = question.dealId !== "" ? dealProgress(sql, question.dealId) : undefined;
  const result = create(ProgressAskMutationResultSchema, {
    receipt: parseMessage(ReceiptSchema, receiptJson),
    question,
    resultSummary,
    needsWonConfirm,
    ...(progress === undefined ? {} : { progress }),
  });
  return JSON.stringify(toJson(ProgressAskMutationResultSchema, result));
}

function recordDoneFact(
  sql: SqlExecutor,
  dealId: string,
  itemId: string,
  note: string,
  nowIso: string,
): number {
  return recordAskedProgressDone(sql, dealId, itemId, note, nowIso);
}

export interface AnswerProgressAskResolved {
  readonly intent: ProgressAskIntent;
  readonly answerText: string;
  readonly note?: string;
  readonly todoDueDate?: string;
  readonly nowIso: string;
}

/** 執行一次回答（按鈕或模型判完的意圖）；同一個 clientMutationId 重送直接回同一份回執。 */
export function answerProgressAsk(
  host: DealWriteHost<ProgressAskOperation>,
  questionIdRaw: string,
  mutation: MutationRef,
  resolved: AnswerProgressAskResolved,
): string {
  if (!isSafeIdPart(questionIdRaw)) throw ApiError.badRequest("question_id 格式不正確");
  if (mutation.entityId !== questionIdRaw) throw ApiError.badRequest("mutation.entity_id 必須等於 question_id");
  const replayed = host.replay("progress_ask_answer", mutation);
  if (replayed !== null) return replayed;
  return host.transaction(() => {
    const { sql } = host;
    const row = sql.exec("SELECT * FROM progress_ask WHERE question_id = ?", questionIdRaw).toArray()[0];
    if (row === undefined) throw ApiError.notFound("找不到這一題");
    const currentRevision = num(row, "revision");
    const status = num(row, "status") as ProgressAskStatus;
    const dealId = maybeText(row, "deal_id") ?? "";
    const draftId = maybeText(row, "draft_id") ?? "";
    const draftRow = draftId === "" ? undefined : sql.exec("SELECT deal_id FROM draft WHERE draft_id = ?", draftId).toArray()[0];
    const draftMovedAway = draftId !== "" && (draftRow === undefined || maybeText(draftRow, "deal_id") !== dealId);
    if (mutation.baseRevision !== BigInt(currentRevision) || status !== ProgressAskStatus.ASKED || draftMovedAway) {
      const current = rowToProgressAsk(sql, row, resolved.nowIso);
      return host.save(
        "progress_ask_answer",
        mutation,
        resultJson(host.receipt(mutation, false, currentRevision), current, "", current.needsWonConfirm, sql),
      );
    }
    const itemId = maybeText(row, "item_id") ?? "";
    const topicKey = maybeText(row, "topic_key") ?? "";
    const targetStage = num(row, "target_stage");
    const dealRow = sql.exec("SELECT stage FROM deal WHERE deal_id = ?", dealId).toArray()[0];
    const currentStage = dealRow === undefined ? DealStage.PROSPECT : num(dealRow, "stage");

    let nextStatus = ProgressAskStatus.ANSWERED;
    let todoId = "";
    let needsWonConfirm = false;
    let appliedStage = 0;
    let stageHumanSeq: number | null = null;
    let progressHumanSeq: number | null = null;
    let suppressionAdded = 0;
    let summary = "";

    if (resolved.intent === ProgressAskIntent.DONE) {
      if (itemId !== "" && ACTION_CATALOG_ITEMS.has(itemId)) {
        const note = (resolved.note ?? resolved.answerText).trim().slice(0, 100);
        progressHumanSeq = recordDoneFact(sql, dealId, itemId, note, resolved.nowIso);
      }
      const stagePlan = planStageAfterDone(currentStage, targetStage);
      if (stagePlan.needsWonConfirm) {
        needsWonConfirm = true;
        summary = "已記下完成。要標成成交嗎？";
      } else if (stagePlan.autoAdvance) {
        sql.exec("INSERT OR IGNORE INTO deal_stage_base (deal_id, stage) VALUES (?, ?)", dealId, currentStage);
        recordHumanStageChange(sql, dealId, currentStage, stagePlan.nextStage, resolved.nowIso);
        appliedStage = stagePlan.nextStage;
        const latestStage = sql
          .exec("SELECT seq FROM deal_stage_human_change WHERE deal_id = ? ORDER BY seq DESC LIMIT 1", dealId)
          .toArray()[0];
        if (latestStage !== undefined) stageHumanSeq = num(latestStage, "seq");
        const fromLabel = STAGE_LABELS[currentStage] ?? "";
        const toLabel = STAGE_LABELS[appliedStage] ?? "";
        summary = `已記下完成，階段從「${fromLabel}」改為「${toLabel}」。`;
      } else {
        summary = "已記下完成。";
      }
      nextStatus = ProgressAskStatus.ANSWERED;
    } else if (resolved.intent === ProgressAskIntent.NOT_YET) {
      todoId = `todo_ask_${questionIdRaw}`;
      const existingTodo = sql.exec("SELECT todo_id FROM todo WHERE todo_id = ?", todoId).toArray()[0];
      const todoText = (maybeText(row, "suggested_todo_text") ?? "").trim() || (maybeText(row, "question") ?? "");
      const candidateDue = resolved.todoDueDate ?? (maybeText(row, "suggested_todo_due") ?? "");
      const dueDate = isCloseDate(candidateDue) ? candidateDue : undefined;
      if (existingTodo === undefined) {
        insertTodoRow(sql, {
          todoId,
          draftId: "",
          text: todoText,
          dueDate,
          dueAt: undefined,
          dueSource: TodoDueSource.HUMAN,
          state: TodoState.ADDED,
          acceptsInput: true,
          quickReplies: [],
          sourceRefJson: null,
          reminderTitle: "",
          dealId: dealId === "" ? null : dealId,
          dealFollowsDraft: false,
        });
      }
      nextStatus = ProgressAskStatus.TODO_CREATED;
      summary = "已排成待辦。";
    } else if (resolved.intent === ProgressAskIntent.SKIP) {
      const existingSup = sql
        .exec("SELECT question_id FROM progress_ask_suppression WHERE deal_id = ? AND topic_key = ?", dealId, topicKey)
        .toArray()[0];
      if (existingSup === undefined) {
        sql.exec(
          "INSERT INTO progress_ask_suppression (deal_id, topic_key, question_id, created_at) VALUES (?, ?, ?, ?)",
          dealId,
          topicKey,
          questionIdRaw,
          resolved.nowIso,
        );
        suppressionAdded = 1;
      }
      nextStatus = ProgressAskStatus.SUPPRESSED;
      summary = "好，以後不再問這件事。";
    } else {
      throw ApiError.badRequest("無法判讀這個回答的意圖");
    }

    sql.exec(
      `INSERT OR REPLACE INTO progress_ask_undo (
         question_id, previous_status, previous_stage, applied_stage, stage_human_seq,
         progress_human_seq, progress_item_id, todo_id, suppression_added,
         previous_answer_intent, previous_answer_text, previous_result_summary
       ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      questionIdRaw,
      status,
      currentStage,
      appliedStage,
      stageHumanSeq,
      progressHumanSeq,
      itemId,
      todoId,
      suppressionAdded,
      num(row, "answer_intent"),
      maybeText(row, "answer_text") ?? "",
      maybeText(row, "result_summary") ?? "",
    );
    const nextRevision = currentRevision + 1;
    sql.exec(
      `UPDATE progress_ask
          SET status = ?, answer_intent = ?, answer_text = ?, todo_id = ?,
              needs_won_confirm = ?, previous_stage = ?, applied_stage = ?,
              answered_at = ?, result_summary = ?, revision = ?
        WHERE question_id = ?`,
      nextStatus,
      resolved.intent,
      resolved.answerText.trim().slice(0, 200),
      todoId,
      needsWonConfirm ? 1 : 0,
      currentStage,
      appliedStage,
      resolved.nowIso,
      summary,
      nextRevision,
      questionIdRaw,
    );
    const updated = rowToProgressAsk(sql, sql.exec("SELECT * FROM progress_ask WHERE question_id = ?", questionIdRaw).one(), resolved.nowIso);
    return host.save(
      "progress_ask_answer",
      mutation,
      resultJson(host.receipt(mutation, true, nextRevision), updated, summary, needsWonConfirm, sql),
    );
  });
}

/** 復原剛剛那一次回答：只退回它動到的東西，不蓋掉後面使用者自己改的；重送冪等。 */
export function undoProgressAsk(
  host: DealWriteHost<ProgressAskOperation>,
  questionIdRaw: string,
  mutation: MutationRef,
  nowIso = new Date().toISOString(),
): string {
  if (!isSafeIdPart(questionIdRaw)) throw ApiError.badRequest("question_id 格式不正確");
  if (mutation.entityId !== questionIdRaw) throw ApiError.badRequest("mutation.entity_id 必須等於 question_id");
  const replayed = host.replay("progress_ask_undo", mutation);
  if (replayed !== null) return replayed;
  return host.transaction(() => {
    const { sql } = host;
    const row = sql.exec("SELECT * FROM progress_ask WHERE question_id = ?", questionIdRaw).toArray()[0];
    if (row === undefined) throw ApiError.notFound("找不到這一題");
    const currentRevision = num(row, "revision");
    const status = num(row, "status") as ProgressAskStatus;
    const undoRow = sql.exec("SELECT * FROM progress_ask_undo WHERE question_id = ?", questionIdRaw).toArray()[0];
    if (
      status === ProgressAskStatus.ASKED ||
      undoRow === undefined ||
      mutation.baseRevision !== BigInt(currentRevision)
    ) {
      const current = rowToProgressAsk(sql, row, nowIso);
      return host.save(
        "progress_ask_undo",
        mutation,
        resultJson(host.receipt(mutation, false, currentRevision), current, "", current.needsWonConfirm, sql),
      );
    }
    const dealId = maybeText(row, "deal_id") ?? "";
    const topicKey = maybeText(row, "topic_key") ?? "";
    const progressItemId = maybeText(undoRow, "progress_item_id") ?? "";
    const progressHumanSeq = maybeNum(undoRow, "progress_human_seq");
    const stageHumanSeq = maybeNum(undoRow, "stage_human_seq");
    const todoId = maybeText(undoRow, "todo_id") ?? "";
    const suppressionAdded = num(undoRow, "suppression_added") === 1;
    const previousStage = num(undoRow, "previous_stage");
    let stageReverted = false;

    if (progressHumanSeq !== null && progressItemId !== "") {
      // 只在後面沒有更新的人工修改時才退回，避免蓋掉使用者剛改的。
      undoAskedProgressDone(sql, dealId, progressItemId, progressHumanSeq, nowIso);
    }
    if (stageHumanSeq !== null) {
      const latestStage = sql
        .exec("SELECT seq FROM deal_stage_human_change WHERE deal_id = ? ORDER BY seq DESC LIMIT 1", dealId)
        .toArray()[0];
      if (latestStage !== undefined && num(latestStage, "seq") === stageHumanSeq) {
        sql.exec("DELETE FROM deal_stage_human_change WHERE seq = ?", stageHumanSeq);
        recomputeStage(sql, dealId, nowIso);
        stageReverted = true;
      }
    }
    if (todoId !== "") {
      sql.exec("DELETE FROM todo WHERE todo_id = ? AND state = ? AND revision = 1", todoId, TodoState.ADDED);
    }
    if (suppressionAdded) {
      sql.exec(
        "DELETE FROM progress_ask_suppression WHERE deal_id = ? AND topic_key = ? AND question_id = ?",
        dealId,
        topicKey,
        questionIdRaw,
      );
    }
    sql.exec("DELETE FROM progress_ask_undo WHERE question_id = ?", questionIdRaw);
    const draftId = maybeText(row, "draft_id") ?? "";
    const draftRow = draftId === "" ? undefined : sql.exec("SELECT deal_id FROM draft WHERE draft_id = ?", draftId).toArray()[0];
    const draftMovedAway = draftId !== "" && (draftRow === undefined || maybeText(draftRow, "deal_id") !== dealId);
    const nextRevision = currentRevision + 1;
    const nextStatus = draftMovedAway ? ProgressAskStatus.UNDONE : (num(undoRow, "previous_status") as ProgressAskStatus);
    const summary = draftMovedAway
      ? (stageReverted
          ? `已復原。階段回到「${STAGE_LABELS[previousStage] ?? ""}」。這場會議已改歸別的商機，不會再重新提問。`
          : "已復原。這場會議已改歸別的商機，不會再重新提問。")
      : (stageReverted
          ? `已復原，可以重新回答。階段回到「${STAGE_LABELS[previousStage] ?? ""}」，剛剛記下的也移除了。`
          : "已復原，可以重新回答。");
    sql.exec(
      `UPDATE progress_ask
          SET status = ?, answer_intent = ?, answer_text = '', todo_id = '',
              needs_won_confirm = 0, applied_stage = 0, answered_at = NULL,
              result_summary = ?, revision = ?
        WHERE question_id = ?`,
      nextStatus,
      draftMovedAway ? ProgressAskIntent.UNSPECIFIED : num(undoRow, "previous_answer_intent"),
      summary,
      nextRevision,
      questionIdRaw,
    );
    const updated = rowToProgressAsk(sql, sql.exec("SELECT * FROM progress_ask WHERE question_id = ?", questionIdRaw).one(), nowIso);
    return host.save(
      "progress_ask_undo",
      mutation,
      resultJson(host.receipt(mutation, true, nextRevision), updated, summary, false, sql),
    );
  });
}

/** 逐字稿到期：主表與回執內的原句一起清，題目與回答照留。 */
export function purgeExpiredProgressAskQuotes(sql: SqlExecutor, nowIso: string): void {
  const expired = sql
    .exec(
      "SELECT draft_id FROM progress_ask WHERE source_expires_at IS NOT NULL AND source_expires_at <= ?",
      nowIso,
    )
    .toArray();
  sql.exec(
    "UPDATE progress_ask SET source_quote = '' WHERE source_quote <> '' AND source_expires_at IS NOT NULL AND source_expires_at <= ?",
    nowIso,
  );
  const draftIds = new Set(expired.map((r) => maybeText(r, "draft_id") ?? "").filter((id) => id !== ""));
  if (draftIds.size > 0) scrubReceiptQuotesForDrafts(sql, draftIds);
}

/** 改歸商機時清掉原商機尚未回答的舊題；已回答的歷史紀錄保留。 */
export function retireDraftProgressAsksForMove(sql: SqlExecutor, draftId: string, newDealId: string): void {
  sql.exec(
    "DELETE FROM progress_ask WHERE draft_id = ? AND status = ? AND deal_id <> ?",
    draftId,
    ProgressAskStatus.ASKED,
    newDealId,
  );
}

/** 查同一個 clientMutationId 的既有回執並核對操作與實體（對齊 replayReceipt），避免錯配回執或重送重複呼叫模型。 */
export function lookupProgressAskReceipt(
  sql: SqlExecutor,
  operation: ProgressAskOperation | "draft_assign",
  entityId: string,
  clientMutationId: string,
): string | null {
  if (clientMutationId === "") return null;
  const row = sql
    .exec("SELECT operation, receipt_json FROM receipt WHERE client_mutation_id = ?", clientMutationId)
    .toArray()[0];
  if (row === undefined) return null;
  const receiptJson = maybeText(row, "receipt_json") ?? "";
  const bound = maybeText(row, "operation");
  if (bound === null || bound !== operation) {
    throw ApiError.conflict("這個 client_mutation_id 已用於其他操作，請換一個新的");
  }
  if (entityId !== "" && receiptEntityId(receiptJson) !== entityId) {
    throw ApiError.conflict("這個 client_mutation_id 已用於其他實體，請換一個新的");
  }
  return receiptJson;
}

/** 這場草稿在這個商機是否已經建過提問（避免重複評估耗額度）。 */
export function hasProgressAskForDraftDeal(sql: SqlExecutor, draftId: string, dealId: string): boolean {
  const row = sql
    .exec("SELECT 1 AS hit FROM progress_ask WHERE draft_id = ? AND deal_id = ? LIMIT 1", draftId, dealId)
    .toArray()[0];
  return row !== undefined;
}

export function nextProgressAskQuoteExpiryMs(sql: SqlExecutor): number | null {
  const row = sql
    .exec("SELECT MIN(source_expires_at) AS next FROM progress_ask WHERE source_quote <> '' AND source_expires_at IS NOT NULL")
    .toArray()[0];
  const next = row === undefined ? null : maybeText(row, "next");
  return next === null ? null : Date.parse(next);
}

/** 這場草稿標成私人或刪除：還沒回答的整題刪掉，已回答的只清原句。 */
export function forgetDraftProgressAsks(sql: SqlExecutor, draftId: string): void {
  sql.exec("DELETE FROM progress_ask WHERE draft_id = ? AND status = ?", draftId, ProgressAskStatus.ASKED);
  sql.exec("UPDATE progress_ask SET source_quote = '' WHERE draft_id = ?", draftId);
}
