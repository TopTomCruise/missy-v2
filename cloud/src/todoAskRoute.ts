// 票 #543：草稿整理完或歸到商機後判斷要不要拿出一件待辦，以及手機讀這些待辦的路由。
import { create, toJson } from "@bufbuild/protobuf";
import type { Context } from "hono";

import { TodoAskListSchema } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import { parseJson, parseObject } from "./body";
import { estimateTextTokens } from "./draftProtocol";
import { isSafeIdPart, mintTraceId, type TraceId, type WorkspaceId } from "./ids";
import type { SqlExecutor } from "./migrations";
import type { LlmClient } from "./providers/llm";
import { maybeText } from "./rows";
import { completeTodoByMissy, createTodoAsk, hasTodoAskForDraft, listedTodoAskRows } from "./todoAsk";
import { loadTodoAskEvalContext, type TodoAskEvalContext } from "./todoAskContext";
import { buildTodoAskDecisionUser, TODO_ASK_DECISION_SYSTEM, type TodoAskDecisionOutput } from "./todoAskPrompt";
import { todoCardMessage } from "./workspaceTodos";

type WorkspaceCtx = { readonly workspaceId: WorkspaceId };
type AnyCtx = Context<never, string>;

export interface TodoAskDoHandle {
  listTodoAsks(ctx: WorkspaceCtx, nowMs: number): Promise<string>;
  todoAskEvalContext(ctx: WorkspaceCtx, draftId: string): Promise<TodoAskEvalContext | null>;
  applyTodoAskDecision(ctx: WorkspaceCtx, evalCtx: TodoAskEvalContext, decision: TodoAskDecisionOutput, nowMs: number): Promise<void>;
  hasTodoAskForDraft(ctx: WorkspaceCtx, draftId: string, dealId: string): Promise<boolean>;
  hasReceipt(ctx: WorkspaceCtx, operation: "draft_assign", clientMutationId: string): Promise<boolean>;
}

export interface TodoAskRouteDeps {
  readonly workspace: (c: AnyCtx) => WorkspaceCtx;
  readonly traceId: (c: AnyCtx) => TraceId;
  readonly durableObject: (c: AnyCtx) => TodoAskDoHandle;
  readonly llm: (c: AnyCtx) => LlmClient;
  readonly now: () => number;
  readonly spendQuota: (c: AnyCtx, cost: { audioMs: number; tokens: number }) => Promise<string>;
  readonly settleTokenQuota: (c: AnyCtx, day: string, reserved: number, actual: number | null) => Promise<void>;
  readonly refundTokenQuota: (c: AnyCtx, day: string, reserved: number, actual: number | null) => Promise<void>;
  readonly jsonResponse: (payload: unknown, status: number) => Response;
}

export function draftIdFromJson(json: string): string {
  try {
    const parsed = parseJson(json) as { draftId?: unknown };
    return typeof parsed.draftId === "string" ? parsed.draftId : "";
  } catch {
    return "";
  }
}

/** 手機要拿出來問的待辦（含還沒到期的，手機存起來才排得了到期提醒）。 */
export function todoAskListJson(sql: SqlExecutor, workspaceId: string, nowMs: number): string {
  const todos = listedTodoAskRows(sql, nowMs).map((row) =>
    todoCardMessage(workspaceId, sql, row, maybeText(row, "draft_id") ?? "", nowMs),
  );
  return JSON.stringify(toJson(TodoAskListSchema, create(TodoAskListSchema, { todos })));
}

export async function handleListTodoAsks(c: AnyCtx, deps: TodoAskRouteDeps): Promise<Response> {
  const raw = await deps.durableObject(c).listTodoAsks(deps.workspace(c), deps.now());
  return deps.jsonResponse(parseJson(raw), 200);
}

/** 原句要在這一場的內容裡逐字找得到（忽略空白），找不到就當沒有依據。 */
function verifiedExcerpt(excerpt: string, evalCtx: TodoAskEvalContext): string {
  const compact = (value: string): string => value.replace(/\s+/g, "");
  const needle = compact(excerpt.trim());
  if (needle === "") return "";
  const { summary, highlights, transcriptLines } = evalCtx.input.meeting;
  const haystack = compact([summary, ...highlights, ...transcriptLines.map((line) => line.text)].join(""));
  return haystack.includes(needle) ? excerpt.trim() : "";
}

/** 模型判斷寫回資料庫；DO 端在交易內呼叫。 */
export function writeTodoAskDecision(
  sql: SqlExecutor,
  evalCtx: TodoAskEvalContext,
  decision: TodoAskDecisionOutput,
  nowMs: number,
): void {
  const quote = verifiedExcerpt(decision.sourceExcerpt, evalCtx);
  if (!decision.ask) {
    if (decision.completeTodoId !== "") {
      completeTodoByMissy(sql, {
        todoId: decision.completeTodoId,
        dealId: evalCtx.dealId,
        draftId: evalCtx.draftId,
        quote,
        nowMs,
      });
    }
    return;
  }
  createTodoAsk(sql, {
    dealId: evalCtx.dealId,
    brandId: evalCtx.brandId,
    draftId: evalCtx.draftId,
    decision,
    quote,
    occurredAt: evalCtx.occurredAt,
    nowMs,
  });
}

/** 預扣涵蓋系統提示與完整輸入，結算後拋錯不重複退款。 */
export async function evaluateDraftTodoAsk(c: AnyCtx, draftId: string, deps: TodoAskRouteDeps): Promise<void> {
  if (draftId === "" || !isSafeIdPart(draftId)) return;
  const ctx = deps.workspace(c);
  const evalCtx = await deps.durableObject(c).todoAskEvalContext(ctx, draftId);
  if (evalCtx === null || (await deps.durableObject(c).hasTodoAskForDraft(ctx, draftId, evalCtx.dealId))) return;
  const llm = deps.llm(c);
  if (!llm.judgeTodoAsk) return;
  const now = new Date(deps.now());
  const input = { workspaceId: ctx.workspaceId, traceId: deps.traceId(c), now, ...evalCtx.input };
  const reservedTokens = estimateTextTokens(TODO_ASK_DECISION_SYSTEM + buildTodoAskDecisionUser(input));
  const reservedDay = await deps.spendQuota(c, { audioMs: 0, tokens: reservedTokens });
  let actualTokens: number | null = null;
  let settled = false;
  try {
    const judged = await llm.judgeTodoAsk(input);
    actualTokens = judged.usage?.totalTokens ?? null;
    if (!judged.ok) {
      await deps.refundTokenQuota(c, reservedDay, reservedTokens, actualTokens);
      settled = true;
      return;
    }
    await deps.settleTokenQuota(c, reservedDay, reservedTokens, actualTokens);
    settled = true;
    await deps.durableObject(c).applyTodoAskDecision(ctx, evalCtx, judged.value, now.getTime());
  } catch (error) {
    if (!settled) await deps.refundTokenQuota(c, reservedDay, reservedTokens, actualTokens);
    throw error;
  }
}

/** 會議/通話整理完或後來才歸到商機時呼叫：失敗絕不影響主流程。 */
export async function tryAutoEvaluateTodoAsk(c: unknown, draftId: string, deps: TodoAskRouteDeps): Promise<void> {
  try {
    await evaluateDraftTodoAsk(c as AnyCtx, draftId, deps);
  } catch {
    // 失敗不影響草稿建立或歸案。
  }
}

/** 歸案後才觸發評估：回執重播或衝突不重複呼叫模型。 */
export async function runAssignAndAutoEvaluate(
  c: unknown,
  draftId: string,
  raw: unknown,
  assign: () => Promise<string>,
  deps: TodoAskRouteDeps,
): Promise<string> {
  const ctx = deps.workspace(c as AnyCtx);
  const parsed = parseObject(raw as string) as { mutation?: { clientMutationId?: string } };
  const mutId = typeof parsed.mutation?.clientMutationId === "string" ? parsed.mutation.clientMutationId : "";
  const isNew = mutId === "" || !(await deps.durableObject(c as AnyCtx).hasReceipt(ctx, "draft_assign", mutId));
  const result = await assign();
  if (isNew) {
    const body = parseJson(result) as { receipt?: { status?: string } };
    if (body.receipt?.status === "RECEIPT_STATUS_APPLIED") await tryAutoEvaluateTodoAsk(c, draftId, deps);
  }
  return result;
}

/** DO 內部非同步轉錄完成草稿後的自動評估：失敗不影響草稿與門鈴。 */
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
  if (input.draftId === "" || !isSafeIdPart(input.draftId) || !input.llm.judgeTodoAsk) return;
  try {
    const evalCtx = loadTodoAskEvalContext(input.sql, input.draftId);
    if (evalCtx === null || hasTodoAskForDraft(input.sql, input.draftId, evalCtx.dealId)) return;
    const judgeInput = { workspaceId: input.workspaceId, traceId: mintTraceId(), now: new Date(input.nowMs), ...evalCtx.input };
    const reservedTokens = estimateTextTokens(TODO_ASK_DECISION_SYSTEM + buildTodoAskDecisionUser(judgeInput));
    const quotaDay = input.quota === undefined ? null : await input.quota.spend(reservedTokens, input.nowMs);
    if (input.quota !== undefined && quotaDay === null) return;
    let actualTokens: number | null = null;
    let settled = false;
    try {
      const judged = await input.llm.judgeTodoAsk(judgeInput);
      actualTokens = judged.usage?.totalTokens ?? null;
      if (input.quota !== undefined && quotaDay !== null) {
        await input.quota.settle(quotaDay, reservedTokens, judged.ok ? actualTokens : 0);
        settled = true;
      }
      if (!judged.ok) return;
      input.transaction(() => writeTodoAskDecision(input.sql, evalCtx, judged.value, input.nowMs));
    } catch {
      if (!settled && input.quota !== undefined && quotaDay !== null) {
        await input.quota.settle(quotaDay, reservedTokens, actualTokens ?? 0);
      }
    }
  } catch {
    // 失敗不影響非同步草稿與推播門鈴。
  }
}
