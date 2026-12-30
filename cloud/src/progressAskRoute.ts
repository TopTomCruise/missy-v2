// 票 #543：推進提問的 HTTP 處理函式與自動觸發評估（查詢、回答、復原、草稿整理完/歸案後評估要不要問）。
// 修正：1. 預扣算進系統提示與完整輸入 JSON；2. 結算後（settled=true）若存題失敗不再走退款，避免重複退費。
import { create, toJson, type DescMessage } from "@bufbuild/protobuf";
import type { Context } from "hono";

import {
  AnswerProgressAskRequestSchema,
  ProgressAskIntent,
  ProgressAskMutationResultSchema,
  ProgressAskStatus,
  UndoProgressAskRequestSchema,
} from "../../contract/gen/ts/missy/v2/progress_ask_pb.js";
import { parseJson, parseObject, readText, type CheckedBody } from "./body";
import { estimateTextTokens } from "./draftProtocol";
import { ApiError } from "./errors";
import { isSafeIdPart, mintTraceId, type TraceId, type WorkspaceId } from "./ids";
import type { SqlExecutor } from "./migrations";
import {
  buildProgressAskDecisionUser,
  buildProgressAskInterpretUser,
  PROGRESS_ASK_DECISION_SYSTEM,
  PROGRESS_ASK_INTERPRET_SYSTEM,
} from "./progressAskPrompt";
import { hasProgressAskForDraftDeal, saveProgressAsk, type SaveProgressAskInput } from "./progressAsk";
import { loadProgressAskEvalContext } from "./progressAskSql";
import type { LlmClient } from "./providers/llm";

export interface ProgressAskDoHandle {
  listProgressAsks(ctx: WorkspaceCtx, filter: { dealId?: string; status?: ProgressAskStatus }): Promise<string>;
  getProgressAsk(ctx: WorkspaceCtx, questionId: string): Promise<string | null>;
  answerProgressAsk(
    ctx: WorkspaceCtx,
    questionId: string,
    raw: CheckedBody<typeof AnswerProgressAskRequestSchema>,
    interpreted?: { intent: ProgressAskIntent; note: string; todoDueDate: string; nowIso: string },
  ): Promise<string>;
  undoProgressAsk(ctx: WorkspaceCtx, questionId: string, raw: CheckedBody<typeof UndoProgressAskRequestSchema>): Promise<string>;
  progressAskEvalContext(ctx: WorkspaceCtx, draftId: string): Promise<ProgressAskEvalContext | null>;
  saveProgressAsk(ctx: WorkspaceCtx, input: SaveProgressAskInput): Promise<string>;
  progressAskReceipt(ctx: WorkspaceCtx, operation: "progress_ask_answer" | "draft_assign", entityId: string, clientMutationId: string): Promise<string | null>;
  hasProgressAskForDraft(ctx: WorkspaceCtx, draftId: string, dealId: string): Promise<boolean>;
}

export interface ProgressAskEvalContext {
  readonly dealId: string;
  readonly brandId: string;
  readonly brandName: string;
  readonly dealName: string;
  readonly stage: number;
  readonly stageLabel: string;
  readonly nextStage: number;
  readonly nextStageLabel: string;
  readonly draftId: string;
  readonly occurredAt: string;
  readonly summary: string;
  readonly highlights: readonly string[];
  readonly transcriptLines: readonly { readonly speaker: string; readonly text: string }[];
  readonly completedItems: readonly string[];
  readonly openTodos: readonly string[];
  readonly openWatches: readonly string[];
  readonly suppressedTopics: readonly string[];
  readonly priorMeetings?: readonly { readonly date: string; readonly summary: string; readonly highlights: readonly string[] }[];
  readonly priorMails?: readonly { readonly date: string; readonly sender: string; readonly excerpt: string }[];
  readonly priorChatAndNotes?: readonly { readonly source: "chat" | "note" | "fact"; readonly date: string; readonly text: string }[];
}

type WorkspaceCtx = { readonly workspaceId: WorkspaceId };
type AnyCtx = Context<never, string>;

export interface ProgressAskRouteDeps {
  readonly workspace: (c: AnyCtx) => WorkspaceCtx;
  readonly traceId: (c: AnyCtx) => TraceId;
  readonly durableObject: (c: AnyCtx) => ProgressAskDoHandle;
  readonly llm: (c: AnyCtx) => LlmClient;
  readonly now: () => number;
  readonly checkedBody: <Desc extends DescMessage>(c: AnyCtx, schema: Desc) => Promise<CheckedBody<Desc>>;
  readonly spendQuota: (c: AnyCtx, cost: { audioMs: number; tokens: number }) => Promise<string>;
  readonly settleTokenQuota: (c: AnyCtx, day: string, reserved: number, actual: number | null) => Promise<void>;
  readonly refundTokenQuota: (c: AnyCtx, day: string, reserved: number, actual: number | null) => Promise<void>;
  readonly jsonResponse: (payload: unknown, status: number) => Response;
}

const isoDateInTaipei = (now: Date): string => new Date(now.getTime() + 8 * 60 * 60 * 1000).toISOString().slice(0, 10);

export function draftIdFromJson(json: string): string {
  try {
    const parsed = parseJson(json) as { draftId?: unknown };
    return typeof parsed.draftId === "string" ? parsed.draftId : "";
  } catch {
    return "";
  }
}

export async function handleListProgressAsks(c: AnyCtx, deps: ProgressAskRouteDeps): Promise<Response> {
  const raw = await deps.durableObject(c).listProgressAsks(deps.workspace(c), {});
  return deps.jsonResponse(parseJson(raw), 200);
}

export async function handleAnswerProgressAsk(c: AnyCtx, deps: ProgressAskRouteDeps): Promise<Response> {
  const ctx = deps.workspace(c);
  const questionId = c.req.param("questionId") ?? "";
  if (!isSafeIdPart(questionId)) throw ApiError.badRequest("question_id 格式不正確");
  const raw = await deps.checkedBody(c, AnswerProgressAskRequestSchema);
  const parsed = parseObject(raw) as {
    chosenIntent?: string | number;
    answerText?: string;
    mutation?: { clientMutationId?: string; baseRevision?: string | number };
  };
  const mutId = typeof parsed.mutation?.clientMutationId === "string" ? parsed.mutation.clientMutationId : "";
  if (mutId !== "") {
    const replayed = await deps.durableObject(c).progressAskReceipt(ctx, "progress_ask_answer", questionId, mutId);
    if (replayed !== null) return deps.jsonResponse(parseJson(replayed), 200);
  }
  const chosen = parsed.chosenIntent;
  const isButtonTap =
    chosen === "PROGRESS_ASK_INTENT_DONE" ||
    chosen === "PROGRESS_ASK_INTENT_NOT_YET" ||
    chosen === "PROGRESS_ASK_INTENT_SKIP" ||
    chosen === ProgressAskIntent.DONE ||
    chosen === ProgressAskIntent.NOT_YET ||
    chosen === ProgressAskIntent.SKIP;
  const now = new Date(deps.now());
  let interpreted: { intent: ProgressAskIntent; note: string; todoDueDate: string; nowIso: string } | undefined;
  if (!isButtonTap) {
    const answerText = (parsed.answerText ?? "").trim();
    if (answerText === "") throw ApiError.badRequest("回答不可為空");
    const currentJson = await deps.durableObject(c).getProgressAsk(ctx, questionId);
    if (currentJson === null) throw ApiError.notFound("找不到這一題");
    const current = parseObject(currentJson) as {
      question?: string;
      reason?: string;
      status?: string;
      revision?: string | number;
      options?: { intent?: string; label?: string }[];
    };
    const stale =
      current.status !== "PROGRESS_ASK_STATUS_ASKED" ||
      (parsed.mutation?.baseRevision !== undefined && String(current.revision ?? "") !== String(parsed.mutation.baseRevision));
    if (stale) {
      const conflict = await deps.durableObject(c).answerProgressAsk(ctx, questionId, raw);
      return deps.jsonResponse(parseJson(conflict), 200);
    }
    const llm = deps.llm(c);
    if (!llm.interpretProgressAsk) {
      throw ApiError.badRequest("目前無法判讀自由文字回答，請點選選項按鈕");
    }
    const labelOf = (intentName: string, fallback: string) =>
      current.options?.find((opt) => opt.intent === intentName)?.label ?? fallback;
    const input = {
      workspaceId: ctx.workspaceId,
      traceId: deps.traceId(c),
      now,
      question: current.question ?? "",
      reason: current.reason ?? "",
      options: {
        done: labelOf("PROGRESS_ASK_INTENT_DONE", "完成了"),
        notYet: labelOf("PROGRESS_ASK_INTENT_NOT_YET", "還沒"),
        skip: labelOf("PROGRESS_ASK_INTENT_SKIP", "不用做"),
      },
      userText: answerText,
    };
    const reservedTokens = estimateTextTokens(PROGRESS_ASK_INTERPRET_SYSTEM + buildProgressAskInterpretUser(input));
    const reservedDay = await deps.spendQuota(c, { audioMs: 0, tokens: reservedTokens });
    let actualTokens: number | null = null;
    let settled = false;
    try {
      const result = await llm.interpretProgressAsk(input);
      actualTokens = result.usage?.totalTokens ?? null;
      if (!result.ok) throw new ApiError("upstream_unavailable", "暫時無法判讀回答，請稍後再試", { status: 502 });
      await deps.settleTokenQuota(c, reservedDay, reservedTokens, actualTokens);
      settled = true;
      if (result.value.intent === "unclear") {
        return deps.jsonResponse(
          toJson(
            ProgressAskMutationResultSchema,
            create(ProgressAskMutationResultSchema, {
              resultSummary: result.value.reply || "我不太確定你的意思，請點上面的選項或再說清楚一點。",
            }),
          ),
          200,
        );
      }
      interpreted = {
        intent: result.value.intent,
        note: result.value.note,
        todoDueDate: result.value.todoDueDate,
        nowIso: now.toISOString(),
      };
    } catch (error) {
      if (!settled) await deps.refundTokenQuota(c, reservedDay, reservedTokens, actualTokens);
      throw error;
    }
  }
  const result = await deps.durableObject(c).answerProgressAsk(ctx, questionId, raw, interpreted);
  return deps.jsonResponse(parseJson(result), 200);
}

export async function handleUndoProgressAsk(c: AnyCtx, deps: ProgressAskRouteDeps): Promise<Response> {
  const questionId = c.req.param("questionId") ?? "";
  if (!isSafeIdPart(questionId)) throw ApiError.badRequest("question_id 格式不正確");
  const raw = await deps.checkedBody(c, UndoProgressAskRequestSchema);
  const result = await deps.durableObject(c).undoProgressAsk(deps.workspace(c), questionId, raw);
  return deps.jsonResponse(parseJson(result), 200);
}

function toJudgeInput(ctx: WorkspaceCtx, traceId: TraceId, now: Date, evalCtx: ProgressAskEvalContext) {
  return {
    workspaceId: ctx.workspaceId,
    traceId,
    now,
    deal: {
      brandName: evalCtx.brandName,
      dealName: evalCtx.dealName,
      stage: evalCtx.stage,
      stageLabel: evalCtx.stageLabel,
      nextStage: evalCtx.nextStage,
      nextStageLabel: evalCtx.nextStageLabel,
    },
    meeting: {
      summary: evalCtx.summary,
      highlights: evalCtx.highlights,
      transcriptLines: evalCtx.transcriptLines,
    },
    completedItems: evalCtx.completedItems,
    openTodos: evalCtx.openTodos,
    openWatches: evalCtx.openWatches,
    suppressedTopics: evalCtx.suppressedTopics,
    ...(evalCtx.priorMeetings === undefined ? {} : { priorMeetings: evalCtx.priorMeetings }),
    ...(evalCtx.priorMails === undefined ? {} : { priorMails: evalCtx.priorMails }),
    ...(evalCtx.priorChatAndNotes === undefined ? {} : { priorChatAndNotes: evalCtx.priorChatAndNotes }),
  };
}

function verifiedDraftQuote(excerpt: string, evalCtx: ProgressAskEvalContext): string {
  const compact = (text: string): string => text.replace(/\s+/g, "");
  const needle = compact(excerpt.trim());
  if (needle === "") return "";
  const haystack = compact([evalCtx.summary, ...evalCtx.highlights, ...evalCtx.transcriptLines.map((l) => l.text)].join(""));
  return haystack.includes(needle) ? excerpt.trim() : "";
}

function toSaveProgressAskInput(
  draftId: string,
  evalCtx: ProgressAskEvalContext,
  ask: {
    readonly itemId: string;
    readonly topicKey: string;
    readonly trigger: SaveProgressAskInput["trigger"];
    readonly question: string;
    readonly reason: string;
    readonly options: SaveProgressAskInput["options"];
    readonly sourceExcerpt: string;
    readonly targetStage: number;
    readonly todoText: string;
    readonly todoDueDate: string;
  },
  askedDate: string,
  askedAt: string,
): SaveProgressAskInput {
  return {
    questionId: `ask_${crypto.randomUUID().replaceAll("-", "").slice(0, 16)}`,
    dealId: evalCtx.dealId,
    brandId: evalCtx.brandId,
    draftId,
    itemId: ask.itemId,
    topicKey: ask.topicKey,
    trigger: ask.trigger,
    question: ask.question,
    reason: ask.reason,
    options: ask.options,
    sourceQuote: verifiedDraftQuote(ask.sourceExcerpt, evalCtx),
    sourceOccurredAt: evalCtx.occurredAt,
    targetStage: ask.targetStage,
    suggestedTodoText: ask.todoText,
    suggestedTodoDue: ask.todoDueDate,
    askedDate,
    askedAt,
  };
}

/** 評估一份草稿要不要問一題並存下；預扣涵蓋系統提示與完整輸入，結算後拋錯不重複退款。 */
export async function evaluateDraftProgressAsk(
  c: AnyCtx,
  draftId: string,
  todayRaw: string,
  deps: ProgressAskRouteDeps,
): Promise<unknown> {
  const ctx = deps.workspace(c);
  if (!isSafeIdPart(draftId)) throw ApiError.badRequest("draft_id 格式不正確");
  const now = new Date(deps.now());
  const today = /^\d{4}-\d{2}-\d{2}$/.test(todayRaw) ? todayRaw : isoDateInTaipei(now);
  const evalCtx = await deps.durableObject(c).progressAskEvalContext(ctx, draftId);
  if (evalCtx === null) return { saved: false, reason: "no_deal_or_draft" };
  if (await deps.durableObject(c).hasProgressAskForDraft(ctx, draftId, evalCtx.dealId)) {
    return { saved: false, reason: "already_evaluated" };
  }
  const llm = deps.llm(c);
  if (!llm.judgeProgressAsk) return { saved: false, reason: "llm_unavailable" };
  const judgeInput = toJudgeInput(ctx, deps.traceId(c), now, evalCtx);
  const reservedTokens = estimateTextTokens(PROGRESS_ASK_DECISION_SYSTEM + buildProgressAskDecisionUser(judgeInput));
  const reservedDay = await deps.spendQuota(c, { audioMs: 0, tokens: reservedTokens });
  let actualTokens: number | null = null;
  let settled = false;
  try {
    const judged = await llm.judgeProgressAsk(judgeInput);
    actualTokens = judged.usage?.totalTokens ?? null;
    if (!judged.ok) {
      await deps.refundTokenQuota(c, reservedDay, reservedTokens, actualTokens);
      settled = true;
      return { saved: false, reason: "judge_failed" };
    }
    await deps.settleTokenQuota(c, reservedDay, reservedTokens, actualTokens);
    settled = true;
    if (!judged.value.ask) return { saved: false, reason: judged.value.reasonCode };
    const saved = await deps.durableObject(c).saveProgressAsk(
      ctx,
      toSaveProgressAskInput(draftId, evalCtx, judged.value, today, now.toISOString()),
    );
    return parseJson(saved);
  } catch (error) {
    if (!settled) await deps.refundTokenQuota(c, reservedDay, reservedTokens, actualTokens);
    throw error;
  }
}

/** 歸案後才觸發評估：若為回執重播或衝突則不重複呼叫模型。 */
export async function runAssignAndAutoEvaluate(
  c: unknown,
  draftId: string,
  raw: unknown,
  assign: () => Promise<string>,
  deps: ProgressAskRouteDeps,
): Promise<string> {
  const ctx = deps.workspace(c as AnyCtx);
  const parsed = parseObject(raw as string) as { mutation?: { clientMutationId?: string } };
  const mutId = typeof parsed.mutation?.clientMutationId === "string" ? parsed.mutation.clientMutationId : "";
  const isNew = mutId === "" || (await deps.durableObject(c as AnyCtx).progressAskReceipt(ctx, "draft_assign", draftId, mutId)) === null;
  const result = await assign();
  if (isNew) {
    const body = parseJson(result) as { receipt?: { status?: string } };
    if (body.receipt?.status === "RECEIPT_STATUS_APPLIED") await tryAutoEvaluateProgressAsk(c, draftId, deps);
  }
  return result;
}

/** 會議/通話整理完或後來才歸到商機時呼叫：失敗絕不影響主流程。 */
export async function tryAutoEvaluateProgressAsk(c: unknown, draftId: string, deps: ProgressAskRouteDeps): Promise<void> {
  if (draftId === "" || !isSafeIdPart(draftId)) return;
  try {
    await evaluateDraftProgressAsk(c as AnyCtx, draftId, "", deps);
  } catch {
    // 失敗不影響草稿建立或歸案；重跑歸案或評估仍可補問（idempotent）。
  }
}

/** DO 內部非同步轉錄完成草稿後的自動評估：不碰主交易，失敗不影響草稿與門鈴。 */
export async function tryAutoEvaluateDraftInDo(input: {
  readonly sql: SqlExecutor;
  readonly workspaceId: WorkspaceId;
  readonly draftId: string;
  readonly llm: LlmClient;
  readonly nowMs: number;
  readonly transaction: <T>(work: () => T) => T;
  readonly quota?: {
    readonly spend: (tokens: number, nowMs: number) => Promise<string | null>;
    readonly settle: (day: string, reserved: number, actual: number | null) => Promise<void>;
  };
}): Promise<void> {
  if (input.draftId === "" || !isSafeIdPart(input.draftId) || !input.llm.judgeProgressAsk) return;
  try {
    const evalCtx = loadProgressAskEvalContext(input.sql, input.draftId);
    if (evalCtx === null || hasProgressAskForDraftDeal(input.sql, input.draftId, evalCtx.dealId)) return;
    const now = new Date(input.nowMs);
    const judgeInput = toJudgeInput({ workspaceId: input.workspaceId }, mintTraceId(), now, evalCtx);
    const reservedTokens = estimateTextTokens(PROGRESS_ASK_DECISION_SYSTEM + buildProgressAskDecisionUser(judgeInput));
    const quotaDay = input.quota === undefined ? null : await input.quota.spend(reservedTokens, input.nowMs);
    if (input.quota !== undefined && quotaDay === null) return;
    let actualTokens: number | null = null;
    let settled = false;
    try {
      const judged = await input.llm.judgeProgressAsk(judgeInput);
      actualTokens = judged.usage?.totalTokens ?? null;
      if (input.quota !== undefined && quotaDay !== null) {
        await input.quota.settle(quotaDay, reservedTokens, judged.ok ? actualTokens : 0);
        settled = true;
      }
      if (!judged.ok || !judged.value.ask) return;
      const saveInput = toSaveProgressAskInput(input.draftId, evalCtx, judged.value, isoDateInTaipei(now), now.toISOString());
      input.transaction(() => {
        saveProgressAsk(input.sql, saveInput);
      });
    } catch {
      if (!settled && input.quota !== undefined && quotaDay !== null) {
        await input.quota.settle(quotaDay, reservedTokens, actualTokens ?? 0);
      }
    }
  } catch {
    // 失敗不影響非同步草稿與推播門鈴。
  }
}

export async function handleEvaluateDraftProgressAsk(c: AnyCtx, deps: ProgressAskRouteDeps): Promise<Response> {
  const body = parseObject(await readText(c.req));
  const draftId =
    typeof body["draftId"] === "string" ? body["draftId"] : typeof body["draft_id"] === "string" ? body["draft_id"] : "";
  const todayRaw = typeof body["today"] === "string" ? body["today"] : "";
  const result = await evaluateDraftProgressAsk(c, draftId, todayRaw, deps);
  return deps.jsonResponse(result, 200);
}
