import { Hono } from "hono";
import type { Context } from "hono";

import { LetterField } from "../../contract/gen/ts/missy/v2/letter_pb.js";
import { SuggestionOrigin, RewriteAsk } from "../../contract/gen/ts/missy/v2/suggestion_pb.js";
import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { SegmentState } from "../../contract/gen/ts/missy/v2/transcription_pb.js";

import { contextFrom, requireBearerToken, signSessionToken, verifySessionToken } from "./auth";
import type { WorkspaceContext } from "./auth";
import { Ephemeral } from "./ephemeral";
import type { Env } from "./env";
import { ApiError, errorBody, toApiError, type ErrorClass } from "./errors";
import {
  BrandId,
  DeviceId,
  LetterId,
  RecordingId,
  WorkspaceId,
  isSafeIdPart,
  mintTraceId,
  type TraceId,
} from "./ids";
import { logRequest, type RouteName } from "./log";
import { createFakeProviders, type Providers } from "./providers/index";

type AppEnv = {
  Bindings: Env;
  Variables: {
    ctx: WorkspaceContext;
    traceId: TraceId;
    route: RouteName;
    errorClass: ErrorClass | "none";
  };
};

export interface AppDeps {
  /** 供應商只有假的；測試可以注入失敗／延遲／腳本化輸出。 */
  readonly providers: Providers;
  /** 時間來源；測試要固定時間或配額日就換掉它。 */
  readonly now: () => number;
}

const FIELD_BY_NAME: Record<string, LetterField> = {
  subject: LetterField.SUBJECT,
  body: LetterField.BODY,
  to: LetterField.TO,
  cc: LetterField.CC,
  bcc: LetterField.BCC,
  attachments: LetterField.ATTACHMENTS,
};

const MAX_AUDIO_BYTES = 25 * 1024 * 1024;

function jsonResponse(body: unknown, status: number): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json; charset=utf-8" },
  });
}

function intHeader(c: Context<AppEnv>, name: string): number {
  const raw = c.req.header(name);
  const value = raw === undefined ? Number.NaN : Number.parseInt(raw, 10);
  if (!Number.isFinite(value) || value < 0) throw ApiError.badRequest(`缺少或錯誤的 ${name}`);
  return value;
}

async function bodyText(c: Context<AppEnv>): Promise<string> {
  const raw = await c.req.text();
  if (raw.trim().length === 0) throw ApiError.badRequest("請求本文是空的");
  return raw;
}

/** 粗略 token 估算：假 LLM 不需要精準，配額熔斷只需要穩定、非負的數字。 */
function estimateTokens(text: string): number {
  return Math.ceil(text.length / 4) + 800;
}

function mapSummarizeFailure(failure: SummarizeFailure): ApiError {
  return failure === SummarizeFailure.INPUT_REJECTED
    ? new ApiError("bad_request", "上游拒絕了這份輸入")
    : new ApiError("upstream_unavailable", "摘要服務暫時不可用");
}

export function createApp(overrides: Partial<AppDeps> = {}): Hono<AppEnv> {
  const deps: AppDeps = {
    providers: overrides.providers ?? createFakeProviders(),
    now: overrides.now ?? (() => Date.now()),
  };
  const app = new Hono<AppEnv>();

  app.use("*", async (c, next) => {
    c.set("traceId", mintTraceId());
    c.set("errorClass", "none");
    const started = deps.now();
    await next();
    c.header("x-trace-id", c.get("traceId"));
    logRequest({
      evt: "request",
      traceId: c.get("traceId"),
      workspaceId: (c.get("ctx") as WorkspaceContext | undefined)?.workspaceId ?? null,
      route: (c.get("route") as RouteName | undefined) ?? "health",
      method: c.req.method,
      path: new URL(c.req.url).pathname,
      status: c.res.status,
      latencyMs: Math.max(0, deps.now() - started),
      errorClass: c.get("errorClass"),
      audioMs: null,
      tokens: null,
    });
  });

  app.onError((error, c) => {
    const apiError = toApiError(error);
    // 只記分類與狀態碼；錯誤訊息本身可能夾帶使用者內容，不進日誌。
    c.set("errorClass", apiError.errorClass);
    return jsonResponse(errorBody(apiError), apiError.status);
  });

  /** 驗簽後才建 `WorkspaceContext`：路由拿不到裸 workspaceId。 */
  const authenticate = async (c: Context<AppEnv>, next: () => Promise<void>): Promise<void> => {
    const path = new URL(c.req.url).pathname;
    if (path.startsWith("/v1/dev/")) {
      await next();
      return;
    }
    const token = requireBearerToken(c.req.header("authorization") ?? null);
    const verified = await verifySessionToken(c.env.DEV_TOKEN_SECRET, token, Math.floor(deps.now() / 1000));
    c.set("ctx", contextFrom(verified));
    await next();
  };
  app.use("/v1/*", authenticate);

  const workspace = (c: Context<AppEnv>): WorkspaceContext => c.get("ctx") as WorkspaceContext;
  const durableObject = (c: Context<AppEnv>) => {
    const ctx = workspace(c);
    return c.env.WORKSPACE.get(c.env.WORKSPACE.idFromName(ctx.workspaceId));
  };

  app.get("/healthz", (c) => jsonResponse({ ok: true }, 200));

  /**
   * 本機開發用登入：只發 HMAC dev token，`ENV !== "local"` 一律 404。
   * TODO(Tom)：正式登入還沒定案（Google OAuth／Apple／信箱連結？），
   * 這裡不自行發明流程；定案後換掉這條路由與 `authenticate()` 的 token 解析即可。
   */
  app.post("/v1/dev/session", async (c) => {
    c.set("route", "dev_session");
    if (c.env.ENV !== "local") throw ApiError.notFound("找不到這個端點");
    const body = (await c.req.json()) as Record<string, unknown>;
    const workspaceId = WorkspaceId.parse(body["workspaceId"] ?? body["workspace_id"]);
    if (!workspaceId) throw ApiError.badRequest("workspaceId 格式不正確（例：ws_qinghe）");
    const deviceIdRaw = body["deviceId"] ?? body["device_id"];
    const deviceId = deviceIdRaw === undefined ? null : DeviceId.parse(deviceIdRaw);
    if (deviceIdRaw !== undefined && !deviceId) throw ApiError.badRequest("deviceId 格式不正確（例：device_record_phone）");
    const ttl = typeof body["ttlSeconds"] === "number" ? body["ttlSeconds"] : undefined;
    const token = await signSessionToken(c.env.DEV_TOKEN_SECRET, {
      workspaceId,
      deviceId,
      ...(ttl === undefined ? {} : { ttlSeconds: ttl }),
    });
    return jsonResponse({ token }, 200);
  });

  // ---------------------------------------------------------------- 分段上傳轉逐字稿

  app.put("/v1/recordings/:recordingId/segments/:index", async (c) => {
    c.set("route", "segment_put");
    const ctx = workspace(c);
    const recordingId = RecordingId.parse(c.req.param("recordingId"));
    if (!recordingId) throw ApiError.badRequest("recording_id 格式不正確");
    const index = Number.parseInt(c.req.param("index"), 10);
    if (!Number.isInteger(index) || index < 0) throw ApiError.badRequest("segment index 格式不正確");
    const digest = c.req.header("x-local-digest");
    if (!digest || !isSafeIdPart(digest)) throw ApiError.badRequest("缺少 x-local-digest（手機本地檔案摘要）");
    const startMs = intHeader(c, "x-segment-start-ms");
    const endMs = intHeader(c, "x-segment-end-ms");
    if (endMs <= startMs) throw ApiError.badRequest("segment 時間範圍不合法");

    const stub = durableObject(c);
    // 已經轉好的段落重送時不再呼叫 STT、也不重複扣音訊分鐘（離線重送冪等）。
    const existing = await stub.peekSegment(ctx, recordingId, index);
    if (existing?.state === SegmentState.TRANSCRIBED) {
      const segment = await stub.ingestSegment(ctx, {
        recordingId,
        index,
        deviceId: ctx.deviceId,
        startMs,
        endMs,
        localDigest: digest,
        state: SegmentState.TRANSCRIBED,
        failure: null,
        transcribedAt: null,
      });
      return jsonResponse({ segment: JSON.parse(segment), text: null }, 200);
    }

    const declared = Number.parseInt(c.req.header("content-length") ?? "0", 10);
    if (declared > MAX_AUDIO_BYTES) throw new ApiError("bad_request", "單段音訊過大", { status: 413 });
    const bytes = new Uint8Array(await c.req.arrayBuffer());
    if (bytes.byteLength === 0) throw ApiError.badRequest("音訊片段是空的");
    if (bytes.byteLength > MAX_AUDIO_BYTES) throw new ApiError("bad_request", "單段音訊過大", { status: 413 });

    const quota = await stub.spendQuota(ctx, { audioMs: endMs - startMs, tokens: 0 });
    if (!quota.ok) throw ApiError.quota(quota.details);

    const result = await deps.providers.stt.transcribe({
      workspaceId: ctx.workspaceId,
      audio: Ephemeral.seal(bytes),
      index,
      startMs,
      endMs,
    });
    if (!result.ok) {
      const segment = await stub.ingestSegment(ctx, {
        recordingId,
        index,
        deviceId: ctx.deviceId,
        startMs,
        endMs,
        localDigest: digest,
        state: SegmentState.FAILED,
        failure: result.failure,
        transcribedAt: null,
      });
      return jsonResponse({ segment: JSON.parse(segment), text: null }, 200);
    }
    const segment = await stub.ingestSegment(ctx, {
      recordingId,
      index,
      deviceId: ctx.deviceId,
      startMs,
      endMs,
      localDigest: digest,
      state: SegmentState.TRANSCRIBED,
      failure: null,
      transcribedAt: new Date(deps.now()).toISOString(),
    });
    // 逐字稿正文只在這次回應裡出現，不寫進 DO。
    return jsonResponse({ segment: JSON.parse(segment), text: result.text.use((value) => value) }, 200);
  });

  app.get("/v1/recordings/:recordingId/transcription", async (c) => {
    c.set("route", "transcription_get");
    const job = await durableObject(c).getTranscription(workspace(c), c.req.param("recordingId"));
    return jsonResponse(JSON.parse(job), 200);
  });

  // ---------------------------------------------------------------- 會後草稿

  app.post("/v1/recordings/:recordingId/draft", async (c) => {
    c.set("route", "draft_create");
    const ctx = workspace(c);
    const recordingId = RecordingId.parse(c.req.param("recordingId"));
    if (!recordingId) throw ApiError.badRequest("recording_id 格式不正確");
    if (!ctx.deviceId) throw ApiError.badRequest("session token 少了裝置 id（原錄音手機）");
    const body = (await c.req.json()) as Record<string, unknown>;
    const brandId = BrandId.parse(body["brandId"] ?? body["brand_id"]);
    if (!brandId) throw ApiError.badRequest("brandId 格式不正確");
    const transcript = body["transcript"];
    if (typeof transcript !== "string" || transcript.trim().length === 0) throw ApiError.badRequest("缺少逐字稿");
    const durationMs = typeof body["durationMs"] === "number" ? body["durationMs"] : 0;
    const segmentCount = typeof body["segmentCount"] === "number" ? body["segmentCount"] : 0;
    const missingRanges = Array.isArray(body["missingRanges"])
      ? (body["missingRanges"] as { startMs?: unknown; endMs?: unknown }[]).map((range) => ({
          startMs: typeof range.startMs === "number" ? range.startMs : 0,
          endMs: typeof range.endMs === "number" ? range.endMs : 0,
        }))
      : [];

    const stub = durableObject(c);
    // 超時重試：同一場錄音已有草稿就直接回，不再花一次 LLM 額度。
    const existing = await stub.peekDraft(ctx, recordingId);
    if (existing !== null) return jsonResponse(JSON.parse(existing), 200);

    const quota = await stub.spendQuota(ctx, { audioMs: 0, tokens: estimateTokens(transcript) });
    if (!quota.ok) throw ApiError.quota(quota.details);

    const drafted = await deps.providers.llm.draft({
      workspaceId: ctx.workspaceId,
      brandId,
      transcript: Ephemeral.seal(transcript),
    });
    if (!drafted.ok) throw mapSummarizeFailure(drafted.failure);

    const result = await stub.createDraft(ctx, {
      recordingId,
      brandId,
      deviceId: ctx.deviceId,
      plan: drafted.value,
      durationMs,
      segmentCount,
      missingRanges,
      completedAt: new Date(deps.now()).toISOString(),
    });
    return jsonResponse(JSON.parse(result.draftJson), result.created ? 201 : 200);
  });

  app.get("/v1/drafts/:draftId", async (c) => {
    c.set("route", "draft_get");
    const draft = await durableObject(c).getDraft(workspace(c), c.req.param("draftId"));
    return jsonResponse(JSON.parse(draft), 200);
  });

  // ---------------------------------------------------------------- 變更（版本鎖＋冪等）

  app.post("/v1/letters/:letterId/edits", async (c) => {
    c.set("route", "letter_edit");
    const raw = await bodyText(c);
    const receipt = await durableObject(c).applyLetterEdit(workspace(c), c.req.param("letterId"), raw);
    return jsonResponse(JSON.parse(receipt), 200);
  });

  app.post("/v1/letters/:letterId/attachments", async (c) => {
    c.set("route", "letter_attachment_edit");
    const raw = await bodyText(c);
    const receipt = await durableObject(c).applyLetterAttachmentEdit(workspace(c), c.req.param("letterId"), raw);
    return jsonResponse(JSON.parse(receipt), 200);
  });

  /** 「請 Missy 改」：AI 只產生 Suggestion，永遠不直接寫信稿。 */
  app.post("/v1/letters/:letterId/rewrite", async (c) => {
    c.set("route", "letter_rewrite");
    const ctx = workspace(c);
    const letterId = LetterId.parse(c.req.param("letterId"));
    if (!letterId) throw ApiError.badRequest("letter_id 格式不正確");
    const body = (await c.req.json()) as Record<string, unknown>;
    const fieldName = typeof body["field"] === "string" ? body["field"] : "subject";
    const field = FIELD_BY_NAME[fieldName];
    if (field === undefined) throw ApiError.badRequest("未知的信稿欄位");
    const paragraphIndex = typeof body["paragraphIndex"] === "number" ? body["paragraphIndex"] : 0;
    const askRaw = typeof body["ask"] === "string" ? body["ask"] : "";
    const ask = askRaw === "shorter" ? RewriteAsk.SHORTER : askRaw === "more_formal" ? RewriteAsk.MORE_FORMAL : RewriteAsk.UNSPECIFIED;

    const stub = durableObject(c);
    const snapshot = await stub.readLetterField(ctx, letterId, field, paragraphIndex);
    const quota = await stub.spendQuota(ctx, { audioMs: 0, tokens: estimateTokens(snapshot.originalText) });
    if (!quota.ok) throw ApiError.quota(quota.details);

    const rewritten = await deps.providers.llm.rewrite({
      workspaceId: ctx.workspaceId,
      letterId,
      field: fieldName,
      paragraphIndex,
      originalText: snapshot.originalText,
      ask,
    });
    if (!rewritten.ok) throw mapSummarizeFailure(rewritten.failure);

    const suggestion = await stub.createSuggestion(ctx, {
      letterId,
      field,
      paragraphIndex,
      baseRevision: snapshot.revision,
      origin: SuggestionOrigin.HUMAN_REQUESTED_REWRITE,
      ask,
      proposedText: rewritten.value.proposedText,
      proposedAttachments: rewritten.value.proposedAttachments ?? [],
      proposedRecipients: rewritten.value.proposedRecipients ?? [],
    });
    return jsonResponse(JSON.parse(suggestion), 201);
  });

  app.post("/v1/pending/:pendingId/answers", async (c) => {
    c.set("route", "pending_answer");
    const raw = await bodyText(c);
    const receipt = await durableObject(c).answerPending(workspace(c), c.req.param("pendingId"), raw);
    return jsonResponse(JSON.parse(receipt), 200);
  });

  app.post("/v1/todos/:todoId/actions", async (c) => {
    c.set("route", "todo_action");
    const raw = await bodyText(c);
    const receipt = await durableObject(c).applyTodoAction(workspace(c), c.req.param("todoId"), raw);
    return jsonResponse(JSON.parse(receipt), 200);
  });

  app.post("/v1/suggestions/:suggestionId/decisions", async (c) => {
    c.set("route", "suggestion_decision");
    const raw = await bodyText(c);
    const receipt = await durableObject(c).decideSuggestion(workspace(c), c.req.param("suggestionId"), raw);
    return jsonResponse(JSON.parse(receipt), 200);
  });

  return app;
}
