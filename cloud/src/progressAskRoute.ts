// 票 #543：推進提問的 HTTP 處理函式（查詢、回答、復原、草稿整理完評估要不要問）。
// 路由註冊在 app.ts 保持 RouteName 一一對應與靜態規則檢查；這裡不含 URL 查詢參數讀取。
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
import { isSafeIdPart, type TraceId, type WorkspaceId } from "./ids";
import { buildProgressAskInterpretUser, PROGRESS_ASK_INTERPRET_SYSTEM } from "./progressAskPrompt";
import type { SaveProgressAskInput } from "./progressAsk";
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

export async function handleListProgressAsks(c: AnyCtx, deps: ProgressAskRouteDeps): Promise<Response> {
  const raw = await deps.durableObject(c).listProgressAsks(deps.workspace(c), {});
  return deps.jsonResponse(parseJson(raw), 200);
}

export async function handleAnswerProgressAsk(c: AnyCtx, deps: ProgressAskRouteDeps): Promise<Response> {
  const ctx = deps.workspace(c);
  const questionId = c.req.param("questionId") ?? "";
  if (!isSafeIdPart(questionId)) throw ApiError.badRequest("question_id 格式不正確");
  const raw = await deps.checkedBody(c, AnswerProgressAskRequestSchema);
  const parsed = parseObject(raw) as { chosenIntent?: string | number; answerText?: string };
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
      options?: { intent?: string; label?: string }[];
    };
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
    try {
      const result = await llm.interpretProgressAsk(input);
      actualTokens = result.usage?.totalTokens ?? null;
      if (!result.ok) throw new ApiError("upstream_unavailable", "暫時無法判讀回答，請稍後再試", { status: 502 });
      await deps.settleTokenQuota(c, reservedDay, reservedTokens, actualTokens);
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
      await deps.refundTokenQuota(c, reservedDay, reservedTokens, actualTokens);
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

export async function handleEvaluateDraftProgressAsk(c: AnyCtx, deps: ProgressAskRouteDeps): Promise<Response> {
  const ctx = deps.workspace(c);
  const body = parseObject(await readText(c.req));
  const draftId =
    typeof body["draftId"] === "string" ? body["draftId"] : typeof body["draft_id"] === "string" ? body["draft_id"] : "";
  if (!isSafeIdPart(draftId)) throw ApiError.badRequest("draft_id 格式不正確");
  const todayRaw = typeof body["today"] === "string" ? body["today"] : "";
  const now = new Date(deps.now());
  const today = /^\d{4}-\d{2}-\d{2}$/.test(todayRaw) ? todayRaw : isoDateInTaipei(now);
  const evalCtx = await deps.durableObject(c).progressAskEvalContext(ctx, draftId);
  if (evalCtx === null) return deps.jsonResponse({ saved: false, reason: "no_deal_or_draft" }, 200);
  const llm = deps.llm(c);
  if (!llm.judgeProgressAsk) return deps.jsonResponse({ saved: false, reason: "llm_unavailable" }, 200);
  const reservedTokens = estimateTextTokens(evalCtx.summary + evalCtx.highlights.join("\n"));
  const reservedDay = await deps.spendQuota(c, { audioMs: 0, tokens: reservedTokens });
  let actualTokens: number | null = null;
  try {
    const judged = await llm.judgeProgressAsk({
      workspaceId: ctx.workspaceId,
      traceId: deps.traceId(c),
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
    });
    actualTokens = judged.usage?.totalTokens ?? null;
    if (!judged.ok) {
      await deps.refundTokenQuota(c, reservedDay, reservedTokens, actualTokens);
      return deps.jsonResponse({ saved: false, reason: "judge_failed" }, 200);
    }
    await deps.settleTokenQuota(c, reservedDay, reservedTokens, actualTokens);
    if (!judged.value.ask) return deps.jsonResponse({ saved: false, reason: judged.value.reasonCode }, 200);
    const saved = await deps.durableObject(c).saveProgressAsk(ctx, {
      questionId: `ask_${draftId}`,
      dealId: evalCtx.dealId,
      brandId: evalCtx.brandId,
      draftId,
      itemId: judged.value.itemId,
      topicKey: judged.value.topicKey,
      trigger: judged.value.trigger,
      question: judged.value.question,
      reason: judged.value.reason,
      options: judged.value.options,
      sourceQuote: judged.value.sourceExcerpt,
      sourceOccurredAt: evalCtx.occurredAt,
      targetStage: judged.value.targetStage,
      suggestedTodoText: judged.value.todoText,
      suggestedTodoDue: judged.value.todoDueDate,
      askedDate: today,
      askedAt: now.toISOString(),
    });
    return deps.jsonResponse(parseJson(saved), 200);
  } catch (error) {
    await deps.refundTokenQuota(c, reservedDay, reservedTokens, actualTokens);
    throw error;
  }
}
