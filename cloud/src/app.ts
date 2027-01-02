import { create, toJson, type DescMessage, type JsonValue, type MessageInitShape } from "@bufbuild/protobuf";
import { Hono } from "hono";
import type { Context } from "hono";

import {
  BrandImportRequestSchema,
  BrandImportResponseSchema,
  GenerateImportOpportunitiesRequestSchema,
  ImportOpportunityActionSchema,
} from "../../contract/gen/ts/missy/v2/brand_import_pb.js";
import { CallJudgementResponseSchema, CallJudgementResult } from "../../contract/gen/ts/missy/v2/call_judgement_pb.js";
import {
  CalendarEventJudgementRequestSchema,
  CalendarEventJudgementResponseSchema,
  CalendarEventVerdict as CalendarEventVerdictEnum,
  type CalendarEventJudgementRequest,
} from "../../contract/gen/ts/missy/v2/calendar_event_judgement_pb.js";
import { ChatRole, ChatTurnRequestSchema, ChatTurnResponseSchema, type ChatTurnRequest, type ChatTurnResponse } from "../../contract/gen/ts/missy/v2/chat_pb.js";
import { CreateDealUpdateRequestSchema, ApplyDealUpdateRequestSchema } from "../../contract/gen/ts/missy/v2/deal_update_pb.js";
import { CreateDraftRequestSchema, DraftSource, type CreateDraftRequest } from "../../contract/gen/ts/missy/v2/draft_request_pb.js";
import { AssignDraftTodoDealSchema, UndoDraftAutoActionsSchema } from "../../contract/gen/ts/missy/v2/draft_auto_pb.js";
import {
  ConnectGmailRequestSchema,
  GmailConnectionState,
  type ConnectGmailRequest,
} from "../../contract/gen/ts/missy/v2/gmail_pb.js";
import { LetterField, LetterEditSchema, LetterAttachmentEditSchema } from "../../contract/gen/ts/missy/v2/letter_pb.js";
import { SuggestionOrigin, RewriteAsk, SuggestionDecisionSchema } from "../../contract/gen/ts/missy/v2/suggestion_pb.js";
import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { RewriteLetterRequestSchema } from "../../contract/gen/ts/missy/v2/http_pb.js";
import { ConfirmTranscriptionRequestSchema, SegmentState, TranscriptionFailure } from "../../contract/gen/ts/missy/v2/transcription_pb.js";
import { CreateContactSchema, UpdateContactSchema, DeleteContactSchema } from "../../contract/gen/ts/missy/v2/contact_pb.js";
import { CreateBrandRequestSchema, RenameBrandSchema, SetBrandNoteSchema, AssignDraftBrandSchema } from "../../contract/gen/ts/missy/v2/brand_pb.js";
import { CreateDealSchema, RenameDealSchema, ChangeDealStageSchema, CreateDealNoteSchema, EditDealNoteSchema, DeleteDealNoteSchema, AssignDraftSchema } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { DecideDealProgressCandidateSchema, DismissDealStageSuggestionSchema, SetDealProgressSchema } from "../../contract/gen/ts/missy/v2/deal_progress_pb.js";
import { DecideExpectedCloseSuggestionSchema, SetExpectedCloseSchema, UndoExpectedCloseSchema } from "../../contract/gen/ts/missy/v2/expected_close_pb.js";
import { PendingAnswerSchema, BrandFactActionSchema } from "../../contract/gen/ts/missy/v2/pending_pb.js";
import { CreateTodoRequestSchema, TodoActionKind, TodoActionSchema, UndoCreateTodoRequestSchema } from "../../contract/gen/ts/missy/v2/todo_pb.js";

import { contextFrom, preSessionContextFrom, renewSessionToken, requireBearerToken, sessionNeedsRenewal, signSessionToken, verifySessionToken, workspaceObjectName } from "./auth";
import { buildImportUserMessage, checkImportRows, importBatches, importSystem, materializeImport } from "./brandImport";
import { buildOpportunityUserMessage, checkOpportunityRequest, OPPORTUNITY_SYSTEM, runOpportunitySelection } from "./importOpportunities";
import { ChangeCompanyInfoStateRequestSchema, SaveCompanyInfoBatchRequestSchema, SearchCompanyInfoRequestSchema, UndoCompanyInfoBatchRequestSchema, UpdateCompanyInfoRequestSchema } from "../../contract/gen/ts/missy/v2/company_info_pb.js"; import { companyInfoForDraft, MAX_COMPANY_INFO_TOTAL_ACTIVE } from "./companyInfo"; import { UpdateUserProfileRequestSchema } from "../../contract/gen/ts/missy/v2/profile_pb.js"; import { profileWire } from "./userProfile";
import { handleProfileAudio } from "./profileAudioRoute"; import { handleChatVoice } from "./chatVoiceRoute";
import { handleMeetingPrep } from "./meetingPrepRoute"; import { handleTermJudge } from "./termJudgeRoute"; import { handleOnboardingDemo } from "./onboardingRoute"; import { draftIdFromJson, handleListTodoAsks, runAssignAndAutoEvaluate, tryAutoEvaluateTodoAsk, type TodoAskRouteDeps } from "./todoAskRoute";
import { checkBody, openBody, parseMessage, parseObject, readText, type CheckedBody } from "./body";
import { estimateCallJudgementTokens, inspectWav, type CallJudgementOutcome } from "./callJudgement";
import { answerChat } from "./chatLoop";
import { trackChatTiming } from "./chatTiming";
import { chatLookupsOver } from "./chatDirectory";
import { chatEventStream, wantsEventStream, type ChatStreamOutcome } from "./chatStream";
import { chatSystemPrompt } from "./chatPrompt";
import { buildChatUserMessage, chatTurns, type ChatContext } from "./chatProtocol";
import { CreateWatchRequestSchema, TriggerMeetingWatchRequestSchema, UpdateWatchRequestSchema, WatchMutationRequestSchema } from "../../contract/gen/ts/missy/v2/watch_pb.js";
import { chatResponse, shownCard, shownCards } from "./chatWire";
import { chatFileContext, estimateFileTokens, FILE_LATER_REPLY, type ChatFileHooks } from "./chatFile";
import { checkedDeletionBody } from "./privateDeletion";
import {
  MAX_EVENT_JUDGEMENT_EVENTS,
  MAX_EVENT_JUDGEMENT_EXAMPLES,
  estimateEventJudgementTokens,
  type CalendarEventJudgementInputExample,
  type CalendarEventJudgementInputEvent,
  type CalendarEventVerdict,
} from "./calendarEventJudgement";
import { SESSION_HEADER, SESSION_TTL_SECONDS } from "./auth";
import type { WorkspaceContext } from "./auth";
import { DIRECTORY_OBJECT_NAME } from "./directory-do";
import { MailDoorbellRequestSchema } from "../../contract/gen/ts/missy/v2/mail_pb.js";
import { MorningBriefActionSchema, PendingMailActionSchema } from "../../contract/gen/ts/missy/v2/brief_pb.js";
import { DEAL_UPDATE_RETENTION_MS, MAX_UPDATE_INPUT_CHARS, estimateDealUpdateTokens, validateDealUpdateText } from "./dealUpdateProtocol";
import { compileDraftLines, estimateDraftTokens, estimateTextTokens } from "./draftProtocol";
import { draftRememberedTerms, draftSourceKind } from "./draftRouteInput";
import { cleanCounterpartLineName } from "./transcriptionRequest";
import { Ephemeral } from "./ephemeral";
import { DEFAULT_AUDIO_MINUTES_PER_DAY, DEFAULT_LLM_TOKENS_PER_DAY, positiveInt, type Env } from "./env";
import { ApiError, errorBody, toApiError, type ErrorClass } from "./errors";
import { assertGmailEncryptionSecret, gmailAccessToken, gmailStatusJson, openGmailSecret, sealGmailSecret } from "./gmail";
import {
  GMAIL_READONLY_SCOPE,
  googleEmailAllowed,
  googleJwksFromNetwork,
  googleOAuthClient,
  verifyGoogleIdToken,
  workspaceForGoogleAccount,
  type GoogleOAuthClient,
  type GoogleVerifier,
} from "./google";
import {
  BrandId,
  DealId,
  DeviceId,
  LetterId,
  RecordingId,
  WorkspaceId,
  brandIdFor,
  isSafeIdPart,
  mintTraceId,
  type TraceId,
} from "./ids";
import type { ClaimHandover } from "./workspace-do";
import { logDraft, logRequest, type EventJudgementLog, type RouteName } from "./log";
import { createProviders, llmApiKeyFor, setProviderOverride, type Providers } from "./providers/index";
import type { LlmFailure } from "./providers/llm";
import type { CleanupLedger } from "./providers/stt";
import { llmApiKeyName, resolveLlmProvider, whitelistedSpecs } from "./providers/zdr";
import { asyncDraftContextFromHeaders, termHintsFromHeader } from "./transcriptionRequest";
import { registerPushDeviceRoute, revokePushDeviceRoute } from "./pushRoute";
import { legacySegmentUpload } from "./legacySegmentUpload";
import { finishSegmentSubmission } from "./segmentSubmission";
import { skipSegmentJson } from "./segmentSkipRoute";

type AppEnv = {
  Bindings: Env;
  Variables: {
    ctx: WorkspaceContext;
    traceId: TraceId;
    /** 由 `registerRoute()` 一起寫入；未命中任何路由時是 undefined，日誌記成 unmatched。 */
    route?: RouteName;
    routePath?: string;
    errorClass: ErrorClass | "none";
    /** 通話判斷成功時才寫入，日誌只記結果類別，不記機率或音檔。 */
    judgement?: CallJudgementOutcome;
    /** 行程判斷成功時才寫入，日誌只記筆數與結果類別，不記標題。 */
    eventJudgements?: EventJudgementLog;
    /** 串流回應送完才知道結果；請求日誌等它再寫。 */
    streamOutcome?: Promise<ChatStreamOutcome>;
    /** 預設換發；「登出所有裝置」把自己也登出，所以不回 `x-missy-session`。 */
    renewal: "allow" | "suppress";
  };
};

export interface AppDeps {
  /** 測試注入假供應商；留空就用 `.dev.vars` 的正式供應商（Soniox／OpenKodo／Gemini）。 */
  readonly providers?: Providers;
  /** 時間來源；測試要固定時間或配額日就換掉它。 */
  readonly now: () => number;
  /** Google 驗簽來源；測試注入自建 JWKS 與 client ID，不連 Google。 */
  readonly google?: GoogleVerifier;
  /** Gmail 的外呼（token／userinfo／revoke）；測試注入假 fetch，不打真的 Google。 */
  readonly googleFetch?: typeof fetch;
}

/** 模組層 JWKS 快取：同一個 isolate 內的登入不必每次抓 Google 憑證。 */
const GOOGLE_JWKS = googleJwksFromNetwork();

/**
 * 路由的唯一註冊入口：方法、路徑與日誌名稱在同一個呼叫裡綁定（票 #150）。
 *
 * 日誌的 `route`／`routePath` 只從這裡寫入，所以每一條路由的標記都只屬於它自己：
 * 舊版讓 handler 自己 `c.set("route", ...)`，而 `scripts/checkRules.mjs` 是往後讀固定字元數
 * 找標記，於是 draft_get 這種短 handler 會借到 brand_list 的標記，稽核時 25 條有 14 條漏攔。
 * 名稱型別是 `RouteName`：漏寫、寫錯在 `tsc` 就紅，`scripts/checkRules.mjs` 再從原始碼逐條對一次。
 */
interface RouteRegistration<P extends string> {
  readonly method: "GET" | "POST" | "PUT" | "DELETE";
  readonly path: P;
  readonly name: RouteName;
}

function registerRoute<P extends string>(
  app: Hono<AppEnv>,
  route: RouteRegistration<P>,
  handler: (c: Context<AppEnv, P>) => Response | Promise<Response>,
): void {
  app.on(route.method, route.path, (c) => {
    c.set("route", route.name);
    c.set("routePath", route.path);
    return handler(c);
  });
}

const FIELD_BY_NAME: Record<string, LetterField> = {
  subject: LetterField.SUBJECT,
  body: LetterField.BODY,
  to: LetterField.TO,
  cc: LetterField.CC,
  bcc: LetterField.BCC,
  attachments: LetterField.ATTACHMENTS,
};

/** Google 的 server auth code 實務上不到 1 KB；超長的字串直接擋掉，不送進外呼。 */
const MAX_AUTH_CODE_LENGTH = 4096;
const MAX_AUDIO_BYTES = 25 * 1024 * 1024;
/** 單段名義上限；同時用來限制客戶端宣告的時間範圍與配額預留。 */
const MAX_SEGMENT_MS = 10 * 60_000;
/** m4a/AAC 可解碼音訊的保守最低位元率；bytes×8／4 kbps 是時長的證明上界。 */
const AUDIO_BITS_PER_SECOND_FLOOR = 4_000;
/** dev 登入只能簽自己的命名空間；Google 帳號固定是 ws_g（見 google.ts），兩者不能混用。 */
const DEV_WORKSPACE_PREFIX = "ws_dev_";

/**
 * 不用 Bearer session 的 `/v1` 路徑（其餘一律先驗登入才做任何事：不解析本文、不讀設定、
 * 不扣配額、不外呼）。`test/auth-first.test.ts` 用同一份清單做排除，而且每一條都要寫下理由；
 * 兩邊一起改，才可能讓一條新路徑變成免驗登入。
 */
export const PUBLIC_PATHS: readonly string[] = ["/v1/dev/session", "/v1/auth/google"];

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

async function checkedBody<Desc extends DescMessage>(c: Context<AppEnv>, schema: Desc): Promise<CheckedBody<Desc>> {
  return checkBody(schema, await readText(c.req));
}

/** 不信任客戶端的 start／end：先依位元組數預留可證上界，取回後再用實際長度結算。 */
function audioReservationMs(bytes: number): number {
  return Math.max(1, Math.min(MAX_SEGMENT_MS, Math.ceil((bytes * 8 * 1000) / AUDIO_BITS_PER_SECOND_FLOOR)));
}

/** 回應 JSON 用的列舉名稱；狀態在 DO 仍保留 TRANSCRIBED，只有這次回應標成失敗。 */
function transcriptionFailureName(failure: TranscriptionFailure): string {
  return failure === TranscriptionFailure.AUDIO_UNREADABLE
    ? "TRANSCRIPTION_FAILURE_AUDIO_UNREADABLE"
    : "TRANSCRIPTION_FAILURE_UPSTREAM_UNAVAILABLE";
}

function activeLlmKeyName(env: Env): string {
  try {
    return llmApiKeyName(resolveLlmProvider(env.LLM_PROVIDER));
  } catch {
    return "LLM_PROVIDER";
  }
}

function mapSummarizeFailure(failure: LlmFailure, env: Env): ApiError {
  if (failure === "reader_exhausted") return new ApiError("reader_unavailable", FILE_LATER_REPLY);
  if (failure === "model_config") {
    return new ApiError("internal", `伺服器設定錯誤：${activeLlmKeyName(env)} 或模型設定有誤`, { status: 500 });
  }
  return failure === SummarizeFailure.INPUT_REJECTED ? new ApiError("bad_request", "上游拒絕了這份輸入") : new ApiError("upstream_unavailable", "摘要服務暫時不可用");
}

function callJudgementEnum(outcome: CallJudgementOutcome): CallJudgementResult {
  switch (outcome) {
    case "business":
      return CallJudgementResult.BUSINESS;
    case "personal":
      return CallJudgementResult.PERSONAL;
    case "uncertain":
      return CallJudgementResult.UNCERTAIN;
  }
}

/** 回應只由契約訊息產生：只有 result 一個列舉欄位，不帶機率、理由或錄音。 */
function callJudgementResponseJson(outcome: CallJudgementOutcome): unknown {
  return toJson(
    CallJudgementResponseSchema,
    create(CallJudgementResponseSchema, { result: callJudgementEnum(outcome) }),
  );
}

function mapCallJudgementFailure(failure: "upstream_unavailable" | "input_rejected" | "not_configured"): ApiError {
  if (failure === "input_rejected") return new ApiError("bad_request", "上游拒絕了這份音訊");
  if (failure === "not_configured") {
    return new ApiError("internal", "伺服器設定錯誤：GEMINI_API_KEY 未設定", { status: 500 });
  }
  return new ApiError("upstream_unavailable", "通話判斷服務暫時不可用，請稍後再送");
}

function eventVerdictEnum(verdict: CalendarEventVerdict): CalendarEventVerdictEnum {
  switch (verdict) {
    case "business":
      return CalendarEventVerdictEnum.BUSINESS;
    case "not_business":
      return CalendarEventVerdictEnum.NOT_BUSINESS;
    case "uncertain":
      return CalendarEventVerdictEnum.UNCERTAIN;
  }
}

function mapEventJudgementFailure(failure: "upstream_unavailable" | "input_rejected" | "not_configured"): ApiError {
  if (failure === "input_rejected") return new ApiError("bad_request", "上游拒絕了這份行程資料");
  if (failure === "not_configured") {
    return new ApiError("internal", "伺服器設定錯誤：GEMINI_API_KEY 未設定", { status: 500 });
  }
  return new ApiError("upstream_unavailable", "行程判斷服務暫時不可用，請稍後再送");
}

export function createApp(overrides: Partial<AppDeps> = {}): Hono<AppEnv> {
  const deps: AppDeps = {
    ...(overrides.providers === undefined ? {} : { providers: overrides.providers }),
    now: overrides.now ?? (() => Date.now()),
    ...(overrides.google === undefined ? {} : { google: overrides.google }),
    ...(overrides.googleFetch === undefined ? {} : { googleFetch: overrides.googleFetch }),
  };
  const providersFor = (env: Env): Providers => deps.providers ?? createProviders(env);
  const app = new Hono<AppEnv>();

  app.use("*", async (c, next) => {
    c.set("traceId", mintTraceId());
    c.set("errorClass", "none");
    c.set("renewal", "allow");
    const started = deps.now();
    await next();
    c.header("x-trace-id", c.get("traceId"));
    // 只記註冊時的模板，不記原始 pathname（避免把 id、token 或客戶資料寫進日誌）。
    const route = c.get("route") ?? "unmatched";
    const routePath = c.get("routePath") ?? "unmatched";
    const judgement = c.get("judgement");
    const eventJudgements = c.get("eventJudgements");
    const log = (status: number, errorClass: ErrorClass | "none"): void =>
      logRequest({
        evt: "request",
        traceId: c.get("traceId"),
        workspaceId: (c.get("ctx") as WorkspaceContext | undefined)?.workspaceId ?? null,
        route,
        method: c.req.method,
        path: routePath,
        status,
        latencyMs: Math.max(0, deps.now() - started),
        errorClass,
        audioMs: null,
        tokens: null,
        ...(judgement === undefined ? {} : { judgement }),
        ...(eventJudgements === undefined ? {} : { eventJudgements }),
      });
    const streaming = c.get("streamOutcome");
    if (streaming === undefined) log(c.res.status, c.get("errorClass"));
    // 手機斷線也要跑完：用量要結清，日誌要寫得出來。
    else c.executionCtx.waitUntil(streaming.then((outcome) => log(outcome.status, outcome.errorClass)));
  });

  app.onError((error, c) => {
    const apiError = toApiError(error);
    // 只記分類與狀態碼；錯誤訊息本身可能夾帶使用者內容，不進日誌。
    c.set("errorClass", apiError.errorClass);
    return jsonResponse(errorBody(apiError), apiError.status);
  });

  /** 以 workspace id 拿 DO 殼；登入端點還沒驗完就有 id，其他路徑一律走已驗簽的 ctx。 */
  const workspaceObject = (c: Context<AppEnv>, workspaceId: WorkspaceId) =>
    c.env.WORKSPACE.get(c.env.WORKSPACE.idFromName(workspaceObjectName(workspaceId)));

  /** 驗簽後才建 `WorkspaceContext`：路由拿不到裸 workspaceId。 */
  const authenticate = async (c: Context<AppEnv>, next: () => Promise<void>): Promise<void> => {
    const path = new URL(c.req.url).pathname;
    // 登入端點自己驗證憑證（Google ID token／本機 dev token），不吃 Bearer session。
    if (PUBLIC_PATHS.includes(path)) {
      await next();
      return;
    }
    const token = requireBearerToken(c.req.header("authorization") ?? null);
    const nowSeconds = Math.floor(deps.now() / 1000);
    const verified = await verifySessionToken(c.env.DEV_TOKEN_SECRET, token, nowSeconds);
    const ctx = contextFrom(verified);
    c.set("ctx", ctx);
    if (deps.providers !== undefined) setProviderOverride(ctx.workspaceId, deps.providers);
    // 授權先於一切副作用：登入世代只存在 `WorkspaceDO`，所以在這裡（路由跑起來之前）先驗一次。
    // 放在路由裡就會漏：解析本文、讀設定、扣全域配額、叫上游都在 `authorize()` 之前，
    // 已撤銷的登入因此換得到 400／500、燒得掉別人的額度（PR #52、#64 兩次退修的成因）。
    // 每條已認證請求多一跳 DO RPC，換到的是「新端點自動先驗登入」，不用每條路由各自記得。
    await workspaceObject(c, ctx.workspaceId).assertSession(ctx);
    const renewAfterResponse = sessionNeedsRenewal(verified, nowSeconds);
    await next();
    // 登入本身沒問題就順著回應換新；4xx／5xx 也換（登入有效，錯的是這次請求）。
    // 兩類例外：401 代表這支登入已經不能用（過期、簽章不符、世代已被撤銷），不能再換一支新的；
    // 登出所有裝置的成功回應也不換（呼叫端自己要一起登出）。
    if (renewAfterResponse && c.res.status !== 401 && c.get("renewal") === "allow") {
      c.header(SESSION_HEADER, await renewSessionToken(c.env.DEV_TOKEN_SECRET, verified, nowSeconds));
    }
  };
  app.use("/v1/*", authenticate);

  const workspace = (c: Context<AppEnv>): WorkspaceContext => c.get("ctx") as WorkspaceContext;
  const durableObject = (c: Context<AppEnv>) => workspaceObject(c, workspace(c).workspaceId);
  /**
   * 發登入前讀目前的世代：登出所有裝置之後再登入，拿到的 token 才帶得到新世代。
   * 登入端點還沒驗完（驗 Google ID token／本機 dev 參數），所以用 PreSessionContext，
   * 不是把裸 workspaceId 傳進 DO。
   */
  const sessionGenerationFor = (c: Context<AppEnv>, workspaceId: WorkspaceId): Promise<number> =>
    workspaceObject(c, workspaceId).sessionGenerationForLogin(preSessionContextFrom(workspaceId));
  const directoryObject = (c: Context<AppEnv>) =>
    c.env.DIRECTORY.get(c.env.DIRECTORY.idFromName(DIRECTORY_OBJECT_NAME));

  /** 全域每日上限（不是每 workspace）：跨租戶累計，超過回現有 429 信封。回傳預留日桶收據。 */
  const spendQuota = async (c: Context<AppEnv>, spend: { audioMs: number; tokens: number }): Promise<string> => {
    const result = await directoryObject(c).spend({
      audioMs: spend.audioMs,
      tokens: spend.tokens,
      audioLimitMs: positiveInt(c.env.AUDIO_MINUTES_PER_DAY, DEFAULT_AUDIO_MINUTES_PER_DAY) * 60_000,
      tokenLimit: positiveInt(c.env.LLM_TOKENS_PER_DAY, DEFAULT_LLM_TOKENS_PER_DAY),
      nowMs: deps.now(),
    });
    if (!result.ok) throw ApiError.quota(result.details);
    return result.day;
  };

  /** 上游回報實際音訊長度後結算：多退少補，但不因事後補扣而把已完成的轉寫丟掉。 */
  const settleAudioQuota = async (
    c: Context<AppEnv>,
    reservedDay: string,
    reservedMs: number,
    actualMs: number | null,
  ): Promise<void> => {
    if (actualMs === null || actualMs === reservedMs) return;
    // 結算綁預留當時的日桶；跨午夜也不把退款／補扣記到新的一天。
    await directoryObject(c).settle({ day: reservedDay, audioMsDelta: actualMs - reservedMs });
  };

  /** LLM 上游有回報 usage 才結算；失敗或沒回報就保留原本的保守預留。 */
  const settleTokenQuota = async (
    c: Context<AppEnv>,
    reservedDay: string,
    reservedTokens: number,
    actualTokens: number | null,
  ): Promise<void> => {
    if (actualTokens === null || actualTokens === reservedTokens) return;
    await directoryObject(c).settle({ day: reservedDay, audioMsDelta: 0, tokensDelta: actualTokens - reservedTokens });
  };

  /**
   * 這次沒有寫入成功時把預扣的額度結算掉：沒有結果就不收整筆（票 #164）。
   *
   * 只退「沒有用掉的那一段」：上游已經回報的用量照實記帳（`actualTokens`），
   * 完全沒回報用量才整筆退回 0。否則「模型跑了、錢花了、帳本卻是 0」，
   * 同一天可以無限再借一輪額度，日限形同虛設（PR #174 退修）。
   */
  const refundTokenQuota = async (
    c: Context<AppEnv>,
    reservedDay: string | null,
    reservedTokens: number,
    actualTokens: number | null,
  ): Promise<void> => {
    if (reservedDay === null || reservedTokens === 0) return;
    await settleTokenQuota(c, reservedDay, reservedTokens, actualTokens ?? 0);
  };

  // 只回白名單與信任等級（zdr／owner-accepted-risk）；沒有任何金鑰或客戶內容。
  registerRoute(app, { method: "GET", path: "/healthz", name: "health" }, (c) => {
    let activeLlm: ReturnType<typeof resolveLlmProvider> | null = null;
    try {
      activeLlm = resolveLlmProvider(c.env.LLM_PROVIDER);
    } catch {
      activeLlm = null;
    }
    return jsonResponse(
      {
        ok: true,
        providers: whitelistedSpecs().map((spec) => ({
          kind: spec.kind,
          ...(spec.provider === undefined ? {} : { provider: spec.provider, active: spec.provider === activeLlm }),
          endpoint: spec.endpoint,
          model: spec.model,
          region: spec.region,
          trust: spec.trust,
          configured:
            spec.kind === "stt"
              ? (c.env.SONIOX_API_KEY ?? "").length > 0
              : spec.kind === "llm" || spec.kind === "web_reader"
                ? (spec.provider !== undefined ? (llmApiKeyFor(c.env, spec.provider) ?? "").length > 0 : false)
                : (c.env.GEMINI_API_KEY ?? "").length > 0,
        })),
      },
      200,
    );
  });

  /**
   * 本機開發用登入：只發 HMAC dev token，`ENV !== "local"` 一律 404。
   * 正式登入在 `/v1/auth/google`（Tom 2026-12-11 定案）；這條只在 local 保留，兩者簽的是同一種 token。
   */
  registerRoute(app, { method: "POST", path: "/v1/dev/session", name: "dev_session" }, async (c) => {
    if (c.env.ENV !== "local") throw ApiError.notFound("找不到這個端點");
    const body = parseObject(await readText(c.req));
    const workspaceId = WorkspaceId.parse(body["workspaceId"] ?? body["workspace_id"]);
    if (!workspaceId) throw ApiError.badRequest("workspaceId 格式不正確（例：ws_dev_qinghe）");
    if (!workspaceId.startsWith(DEV_WORKSPACE_PREFIX)) {
      throw ApiError.badRequest(`dev 登入只能使用 ${DEV_WORKSPACE_PREFIX} 開頭的 workspace`);
    }
    const deviceIdRaw = body["deviceId"] ?? body["device_id"];
    const deviceId = deviceIdRaw === undefined ? null : DeviceId.parse(deviceIdRaw);
    if (deviceIdRaw !== undefined && !deviceId) throw ApiError.badRequest("deviceId 格式不正確（例：device_record_phone）");
    const ttl = typeof body["ttlSeconds"] === "number" ? body["ttlSeconds"] : undefined;
    const token = await signSessionToken(c.env.DEV_TOKEN_SECRET, {
      workspaceId,
      deviceId,
      generation: await sessionGenerationFor(c, workspaceId),
      ...(ttl === undefined ? {} : { ttlSeconds: ttl }),
    });
    return jsonResponse({ token }, 200);
  });

  /**
   * Google 登入：手機送 Google ID token → 驗簽（JWKS、aud、iss、exp、email_verified）
   * → 對應到 workspace → 發 Missy 自己的 session token（沿用同一組 HMAC）。
   * 一個 Google 帳號＝一個 workspace，首次登入就建立；sub 決定 workspace，重登入必得同一個。
   */
  registerRoute(app, { method: "POST", path: "/v1/auth/google", name: "google_session" }, async (c) => {
    const body = parseObject(await readText(c.req));
    const rawToken = body["idToken"] ?? body["id_token"];
    if (typeof rawToken !== "string" || rawToken.length === 0) throw ApiError.badRequest("缺少 Google ID token");
    const deviceIdRaw = body["deviceId"] ?? body["device_id"];
    const deviceId = deviceIdRaw === undefined ? null : DeviceId.parse(deviceIdRaw);
    if (deviceIdRaw !== undefined && !deviceId) throw ApiError.badRequest("deviceId 格式不正確（例：device_record_phone）");
    const verifier: GoogleVerifier = deps.google ?? {
      clientId: c.env.GOOGLE_OAUTH_CLIENT_ID ?? "",
      jwks: GOOGLE_JWKS,
    };
    const identity = await verifyGoogleIdToken(verifier, rawToken, Math.floor(deps.now() / 1000));
    // 名單檢查在推導 workspace 之前：被擋下的帳號不會建 workspace、不會拿到登入。
    if (!googleEmailAllowed(c.env.ALLOWED_GOOGLE_EMAILS, identity.email)) {
      throw ApiError.forbidden("這個 Google 帳號沒有使用授權");
    }
    const workspaceId = await workspaceForGoogleAccount(identity.subject);
    const token = await signSessionToken(
      c.env.DEV_TOKEN_SECRET,
      {
        workspaceId,
        deviceId,
        generation: await sessionGenerationFor(c, workspaceId),
        ttlSeconds: SESSION_TTL_SECONDS,
      },
      Math.floor(deps.now() / 1000),
    );
    return jsonResponse({ token, workspaceId }, 200);
  });

  /**
   * 登出所有裝置：把這個帳號的登入世代 +1，先前發出的 token（包含呼叫的這台）全部失效。
   * 204 沒有本文，也不回 `x-missy-session`：呼叫端自己要一起登出。
   * 重送會拿到 401（它手上的登入已在上一步失效），跟過期走同一條路，不會再多撤一次。
   */
  registerRoute(app, { method: "POST", path: "/v1/session/logout-all", name: "logout_all" }, async (c) => {
    c.set("renewal", "suppress");
    await durableObject(c).revokeAllSessions(workspace(c));
    return new Response(null, { status: 204 });
  });

  registerRoute(app, { method: "PUT", path: "/v1/push/devices", name: "push_device_register" }, (c) => registerPushDeviceRoute(c, durableObject(c), workspace(c)));
  registerRoute(app, { method: "DELETE", path: "/v1/push/devices", name: "push_device_revoke" }, (c) => revokePushDeviceRoute(durableObject(c), workspace(c)));

  // ---------------------------------------------------------------- 連接 Gmail

  /**
   * Gmail 的 Web client 憑證只在這裡組一次；缺任何一個就是設定錯誤（500），
   * 不退回任何較弱的流程（fail closed）。
   */
  const gmailClientOrThrow = (c: Context<AppEnv>): GoogleOAuthClient => {
    const clientId = c.env.GOOGLE_OAUTH_CLIENT_ID ?? "";
    const clientSecret = c.env.GOOGLE_OAUTH_CLIENT_SECRET ?? "";
    if (clientId.length === 0 || clientSecret.length === 0) {
      throw new ApiError("internal", "伺服器設定錯誤：GOOGLE_OAUTH_CLIENT_ID／GOOGLE_OAUTH_CLIENT_SECRET 未設定", {
        status: 500,
      });
    }
    return googleOAuthClient({ clientId, clientSecret, ...(deps.googleFetch === undefined ? {} : { fetchImpl: deps.googleFetch }) });
  };

  /**
   * 狀態端點：三態共用 `gmailStatusJson`。已連接時順便確認授權還活著（access token 還在
   * 快取效期內就不打 Google）；Google 說 invalid_grant 才會變成已過期，暫時連不上維持已連接。
   */
  registerRoute(app, { method: "GET", path: "/v1/gmail/connection", name: "gmail_status" }, async (c) => {
    const ctx = workspace(c);
    const stub = durableObject(c);
    const record = await stub.gmailConnection(ctx);
    if (record === null || record.state !== GmailConnectionState.CONNECTED) return jsonResponse(gmailStatusJson(record), 200);
    const result = await gmailAccessToken({
      store: {
        connection: () => stub.gmailConnection(ctx),
        saveAccessToken: (input) => stub.saveGmailAccessToken(ctx, input),
        markExpired: (clientMutationId) => stub.markGmailExpired(ctx, clientMutationId),
      },
      workspaceId: ctx.workspaceId,
      client: gmailClientOrThrow(c),
      encryptionSecret: c.env.GMAIL_TOKEN_ENCRYPTION_KEY,
      nowMs: deps.now(),
    });
    // 換不到就照最新狀態回（過期已由內部函式標記；純連線失敗則維持已連接）。
    return jsonResponse(gmailStatusJson(result.ok ? record : await stub.gmailConnection(ctx)), 200);
  });

  /**
   * 連接：手機送一次性授權碼，雲端用 Web client 換 refresh token。
   * 帳號必須是同一個（以 sub 推導的 workspace 比對）：不同就拒絕、什麼都不存。
   * 拒絕時刻意不呼叫 Google `/revoke`：那是 grant 級的撤銷，會連別人在 Google 的既有授權（或自己還有效的連接）一起撤掉。
   */
  registerRoute(app, { method: "POST", path: "/v1/gmail/connection", name: "gmail_connect" }, async (c) => {
    const ctx = workspace(c);
    const stub = durableObject(c);
    // 登入世代先驗（authorize 在 DO 裡）：已撤銷的登入一律 401，不解析本文、不讀設定、不打 Google。
    const existing = await stub.gmailConnection(ctx);
    let request: ConnectGmailRequest;
    try {
      request = parseMessage(ConnectGmailRequestSchema, await readText(c.req));
    } catch {
      throw ApiError.badRequest("連接 Gmail 的請求格式不正確");
    }
    if (!isSafeIdPart(request.clientMutationId)) throw ApiError.badRequest("client_mutation_id 格式不正確");
    if (request.serverAuthCode.length === 0) throw ApiError.badRequest("缺少 Google 授權碼");
    if (request.serverAuthCode.length > MAX_AUTH_CODE_LENGTH) throw ApiError.badRequest("Google 授權碼格式不正確");

    // 本文收完才驗：這份本文由客戶端決定何時送完，這期間「登出所有裝置」可能已經把這個登入
    // 撤銷了，而上面的 `gmailConnection` 是在本文之前驗的。向 Google 換權杖之前再驗一次（#69 退修）。
    await stub.assertSession(ctx);

    // 授權碼只能用一次：同一個 client_mutation_id 已經接上就直接回同一個結果，不再打 Google。
    if (existing !== null && existing.clientMutationId === request.clientMutationId) {
      return jsonResponse(gmailStatusJson(existing), 200);
    }
    // 加密金鑰先檢查：不能先向 Google 換到權杖才發現存不下來。
    assertGmailEncryptionSecret(c.env.GMAIL_TOKEN_ENCRYPTION_KEY);

    const client = gmailClientOrThrow(c);
    const exchanged = await client.exchangeServerAuthCode(request.serverAuthCode);
    if (!exchanged.ok) {
      if (exchanged.failure === "invalid_grant") throw ApiError.badRequest("Google 授權碼無效或已用過，請重新連接");
      throw new ApiError("upstream_unavailable", "連不到 Google 的授權端點，請稍後再試");
    }
    const identity = await client.userInfo(exchanged.value.accessToken);
    if (!identity.ok) throw new ApiError("upstream_unavailable", "讀不到 Google 帳號資料，請稍後再試");

    // 不存任何東西的拒絕路徑：只丟掉記憶體裡剛換到的權杖（不撤銷──見上面的 grant 語意）。
    if ((await workspaceForGoogleAccount(identity.value.subject)) !== ctx.workspaceId) {
      throw ApiError.forbidden("連接的 Google 帳號必須和登入 Missy 的是同一個");
    }
    if (!googleEmailAllowed(c.env.ALLOWED_GOOGLE_EMAILS, identity.value.email)) {
      throw ApiError.forbidden("這個 Google 帳號沒有使用授權");
    }
    // 使用者取消勾選讀信權限：不算連接（舊的連接也一併清掉，不留下比使用者同意的更多存取）。
    if (!exchanged.value.scopes.includes(GMAIL_READONLY_SCOPE)) {
      const revoked = await client.revoke(exchanged.value.accessToken);
      // 撤銷失敗又有舊連接：保留舊連接回 502 讓使用者重試，不能刪掉一個還撤銷不掉的授權。
      if (!revoked.ok && existing !== null) {
        throw new ApiError("upstream_unavailable", "還連不到 Google，原本的連接先保留，請稍後再試");
      }
      await stub.clearGmailConnection(ctx);
      return jsonResponse(gmailStatusJson(null), 200);
    }
    // 沒有 refresh token 就撐不過一天；要求手機重走一次授權，而不是假裝接上了。
    // 這裡也不撤銷：撤銷會連自己原本還有效的連接一起作廢。
    const refreshToken = exchanged.value.refreshToken;
    if (refreshToken === null) {
      throw ApiError.badRequest("Google 沒有回長期授權，請重新連接");
    }
    const connectedAt = new Date(deps.now()).toISOString();
    const saved = await stub.saveGmailConnection(ctx, {
      state: GmailConnectionState.CONNECTED,
      googleAccountEmail: identity.value.email,
      scopes: [...exchanged.value.scopes],
      connectedAt,
      refreshTokenSealed: await sealGmailSecret({
        secret: c.env.GMAIL_TOKEN_ENCRYPTION_KEY,
        workspaceId: ctx.workspaceId,
        purpose: "refresh",
        plaintext: refreshToken,
      }),
      accessTokenSealed: await sealGmailSecret({
        secret: c.env.GMAIL_TOKEN_ENCRYPTION_KEY,
        workspaceId: ctx.workspaceId,
        purpose: "access",
        plaintext: exchanged.value.accessToken,
      }),
      accessTokenExpiresAt: new Date(deps.now() + exchanged.value.expiresInSeconds * 1000).toISOString(),
      clientMutationId: request.clientMutationId,
    });
    return jsonResponse(gmailStatusJson(saved), 200);
  });

  /**
   * 中斷連接：先向 Google 撤銷，再刪掉存的憑證。重送結果一致（已經沒有憑證就回未連接，
   * 不會再撤一次）。撤銷連不上時保留憑證並回 502，使用者可以再試一次。
   */
  registerRoute(app, { method: "DELETE", path: "/v1/gmail/connection", name: "gmail_disconnect" }, async (c) => {
    const ctx = workspace(c);
    const stub = durableObject(c);
    const record = await stub.gmailConnection(ctx);
    if (record === null) return jsonResponse(gmailStatusJson(null), 200);
    if (record.state === GmailConnectionState.CONNECTED && record.refreshTokenSealed !== null) {
      // 解不開（金鑰換過）就沒有東西可撤，直接刪掉；能解就一定要先撤銷成功才刪。
      // 金鑰缺失／過短是設定錯誤：`assertGmailEncryptionSecret` 的 500 必須往外丟（fail closed），
      // 不能吞掉變成「跳過撤銷、直接刪掉憑證」；真正金鑰輪替造成的解密失敗由 openGmailSecret 回 null。
      const refreshToken = await openGmailSecret({
        secret: c.env.GMAIL_TOKEN_ENCRYPTION_KEY,
        workspaceId: ctx.workspaceId,
        purpose: "refresh",
        sealed: record.refreshTokenSealed,
      });
      if (refreshToken !== null) {
        const revoked = await gmailClientOrThrow(c).revoke(refreshToken);
        if (!revoked.ok) {
          throw new ApiError("upstream_unavailable", "還連不到 Google，憑證先保留，請再試一次中斷連接");
        }
      }
    }
    await stub.clearGmailConnection(ctx);
    return jsonResponse(gmailStatusJson(null), 200);
  });

  // ---------------------------------------------------------------- 分段上傳轉逐字稿

  registerRoute(app, { method: "PUT", path: "/v1/recordings/:recordingId/segments/:index", name: "segment_put" }, async (c) => {
    const ctx = workspace(c);
    const recordingId = RecordingId.parse(c.req.param("recordingId"));
    if (!recordingId) throw ApiError.badRequest("recording_id 格式不正確");
    const index = Number.parseInt(c.req.param("index"), 10);
    if (!Number.isInteger(index) || index < 0 || index > 48) throw ApiError.badRequest("segment index 超出範圍");
    const digest = c.req.header("x-local-digest");
    if (!digest || !isSafeIdPart(digest)) throw ApiError.badRequest("缺少 x-local-digest（手機本地檔案摘要）");
    const startMs = intHeader(c, "x-segment-start-ms");
    const endMs = intHeader(c, "x-segment-end-ms");
    if (endMs <= startMs) throw ApiError.badRequest("segment 時間範圍不合法");
    if (endMs - startMs > MAX_SEGMENT_MS) throw ApiError.badRequest("單段音訊超過 10 分鐘");

    const stub = durableObject(c);
    const hints = termHintsFromHeader(c.req.header("x-remembered-terms"));
    const asyncHeader = c.req.header("x-recording-started-at");
    const legacy = asyncHeader === undefined || asyncHeader.length === 0;
    const draftContext = legacy ? null : asyncDraftContextFromHeaders(c.req, recordingId, index, endMs, deps.now());
    const declared = Number.parseInt(c.req.header("content-length") ?? "0", 10);
    if (declared > MAX_AUDIO_BYTES) throw new ApiError("bad_request", "單段音訊過大", { status: 413 });
    const bytes = new Uint8Array(await c.req.arrayBuffer());
    if (bytes.byteLength === 0) throw ApiError.badRequest("音訊片段是空的");
    if (bytes.byteLength > MAX_AUDIO_BYTES) throw new ApiError("bad_request", "單段音訊過大", { status: 413 });

    // 本文收完才驗：音訊可能傳很久（上限 25 MB），這期間「登出所有裝置」可能已經把這個登入
    // 撤銷了，而中介層是在本文之前驗的。扣全域額度與送上游之前再驗一次（#69 退修）。
    await stub.assertSession(ctx);
    if (legacy) await stub.assertTranscriptionWritable(ctx, recordingId, index, digest);

    // 同 digest 重送是同一件事：回 202 與既有狀態，不重複送上游、不重複扣額度。
    let claim: Awaited<ReturnType<typeof stub.claimSegmentUpload>> | null = null;
    if (!legacy) {
      claim = await stub.claimSegmentUpload(ctx, { recordingId, index, startMs, endMs, localDigest: digest, draftContextJson: JSON.stringify(draftContext) });
      if (claim.kind === "existing") {
        return jsonResponse({ segment: JSON.parse(claim.segmentJson), text: "", segments: [] }, 202);
      }
    }

    // 先把供應商建起來（缺金鑰會是設定錯誤），再扣額度：不讓設定壞掉也吃掉當日分鐘數。
    let providers;
    let reservedDay: string;
    const reservedMs = audioReservationMs(bytes.byteLength);
    try {
      providers = providersFor(c.env);
      reservedDay = await spendQuota(c, { audioMs: reservedMs, tokens: 0 });
    } catch (error) {
      if (!legacy) await stub.releaseSegmentClaim(ctx, recordingId, index).catch(() => undefined);
      throw error;
    }
    if (legacy) {
      const result = await legacySegmentUpload({
        ctx, stub, providers, traceId: c.get("traceId"), recordingId, index, startMs, endMs, digest, hints, bytes,
        reservedDay, reservedMs, nowMs: deps.now(),
        settleAudioQuota: (day, reserved, actual) => settleAudioQuota(c, day, reserved, actual),
      });
      return jsonResponse(result.body, result.status);
    }
    const cleanup: CleanupLedger = {
      track: (resource, externalId) => stub.trackPendingCleanup(ctx, resource, externalId),
      clear: (resource, externalId) => stub.clearPendingCleanup(ctx, resource, externalId),
    };
    let submitted;
    try {
      submitted = await providers.stt.submit({
        workspaceId: ctx.workspaceId,
        traceId: c.get("traceId"),
        audio: Ephemeral.seal(bytes),
        index,
        startMs,
        endMs,
        hints,
        cleanup,
      });
    } catch (error) {
      // 請求中途壞掉：不留下 accepted 假象，交給手機重送；已建立的上游資源由 alarm 清。
      await stub.failSegmentClaim(ctx, recordingId, index, TranscriptionFailure.UPSTREAM_UNAVAILABLE).catch(() => undefined);
      await settleAudioQuota(c, reservedDay, reservedMs, 0).catch(() => undefined);
      throw error;
    }
    const result = await finishSegmentSubmission({
      stub, ctx, providers, traceId: c.get("traceId"), recordingId, index, startMs, endMs, submitted,
      reservedDay, reservedMs, cleanup, settleAudioQuota: (day, reserved, actual) => settleAudioQuota(c, day, reserved, actual),
    });
    // 非同步受理：正文與講者分段等手機稍後拉回；這裡只回 202 與狀態。
    return jsonResponse(result.body, result.status);
  });

  registerRoute(app, { method: "POST", path: "/v1/recordings/:recordingId/segments/:index/skip", name: "segment_skip" }, async (c) =>
    jsonResponse(JSON.parse(await skipSegmentJson(c, workspace(c), durableObject(c))), 200));
  registerRoute(app, { method: "GET", path: "/v1/recordings/:recordingId/transcription/pull", name: "transcription_pull" }, async (c) => {
    const ctx = workspace(c);
    const recordingId = RecordingId.parse(c.req.param("recordingId"));
    if (!recordingId) throw ApiError.badRequest("recording_id 格式不正確");
    const retry = c.req.header("x-retry-transcription") === "1";
    const pulled = await durableObject(c).pullTranscription(ctx, recordingId, retry);
    return jsonResponse(JSON.parse(pulled), 200);
  });

  registerRoute(app, { method: "POST", path: "/v1/recordings/:recordingId/transcription/confirm", name: "transcription_confirm" }, async (c) => {
    const ctx = workspace(c);
    const recordingId = RecordingId.parse(c.req.param("recordingId"));
    if (!recordingId) throw ApiError.badRequest("recording_id 格式不正確");
    const raw = await readText(c.req);
    const request = parseMessage(ConfirmTranscriptionRequestSchema, raw);
    const confirmed = await durableObject(c).confirmTranscription(ctx, recordingId, {
      draftId: request.draftId,
      segmentIndices: request.segmentIndices,
    });
    return jsonResponse(JSON.parse(confirmed), 200);
  });

  /**
   * 行程判斷（票 #258）：手機把今天勾選行事曆裡尚未開始的行程標題與起訖時間送上來，
   * 加上最近自己改過的選擇當例子；雲端只送這些給 Gemini Decision 2（同一個付費金鑰與 client），
   * 回每場業務／不是／不確定。不存請求、不存結果、不記標題。
   */
  registerRoute(
    app,
    { method: "POST", path: "/v1/calendar/event-judgements", name: "calendar_event_judgements" },
    async (c) => {
      let rawBody: string;
      try {
        rawBody = await readText(c.req);
      } catch {
        throw ApiError.badRequest("行程判斷請求讀取中斷");
      }
      // 本文收完才驗：傳本文期間可能已「登出所有裝置」，不可再扣額度或叫模型。
      await durableObject(c).assertSession(workspace(c));
      let request: CalendarEventJudgementRequest;
      try {
        request = parseMessage(CalendarEventJudgementRequestSchema, rawBody, { strict: true });
      } catch {
        throw ApiError.badRequest("行程判斷請求格式不正確");
      }
      if (request.events.length === 0 || request.events.length > MAX_EVENT_JUDGEMENT_EVENTS) {
        throw ApiError.badRequest(`行程筆數必須是 1–${MAX_EVENT_JUDGEMENT_EVENTS} 筆`);
      }
      if (request.examples.length > MAX_EVENT_JUDGEMENT_EXAMPLES) {
        throw ApiError.badRequest(`例子最多 ${MAX_EVENT_JUDGEMENT_EXAMPLES} 筆`);
      }
      for (const item of request.examples) {
        if (item.title.trim().length === 0) throw ApiError.badRequest("例子標題格式不正確");
      }
      const seen = new Set<string>();
      const events: CalendarEventJudgementInputEvent[] = [];
      for (const item of request.events) {
        const startMs = Number(item.startMs);
        const endMs = Number(item.endMs);
        if (item.occurrenceKey.trim().length === 0 || seen.has(item.occurrenceKey)) {
          throw ApiError.badRequest("行程識別格式不正確");
        }
        if (item.title.trim().length === 0) throw ApiError.badRequest("行程標題格式不正確");
        if (
          !Number.isSafeInteger(startMs) ||
          startMs <= 0 ||
          !Number.isSafeInteger(endMs) ||
          endMs <= startMs
        ) {
          throw ApiError.badRequest("行程時間格式不正確");
        }
        seen.add(item.occurrenceKey);
        events.push({ occurrenceKey: item.occurrenceKey, title: item.title, startMs, endMs });
      }
      const examples: CalendarEventJudgementInputExample[] = request.examples.map((item) => ({
        title: item.title,
        record: item.record,
      }));

      const providers = providersFor(c.env);
      if (!providers.judgement.configured) {
        throw new ApiError("internal", "伺服器設定錯誤：GEMINI_API_KEY 未設定", { status: 500 });
      }

      let reservedDay: string | null = null;
      let reservedTokens = 0;
      let actualTokens: number | null = null;
      let finished = false;
      try {
        reservedTokens = estimateEventJudgementTokens(events, examples);
        reservedDay = await spendQuota(c, { audioMs: 0, tokens: reservedTokens });
        const result = await providers.judgement.judgeEvents({
          workspaceId: workspace(c).workspaceId,
          traceId: c.get("traceId"),
          events,
          examples,
        });
        actualTokens = result.usage?.totalTokens ?? null;
        if (!result.ok) throw mapEventJudgementFailure(result.failure);
        finished = true;
        await settleTokenQuota(c, reservedDay, reservedTokens, actualTokens);
        const known = new Set(events.map((event) => event.occurrenceKey));
        const visible = result.value.filter((item) => known.has(item.occurrenceKey));
        const counts: EventJudgementLog = {
          events: events.length,
          business: visible.filter((item) => item.verdict === "business").length,
          notBusiness: visible.filter((item) => item.verdict === "not_business").length,
          uncertain: visible.filter((item) => item.verdict === "uncertain").length,
        };
        c.set("eventJudgements", counts);
        const response = toJson(
          CalendarEventJudgementResponseSchema,
          create(CalendarEventJudgementResponseSchema, {
            results: visible.map((item) => ({
              occurrenceKey: item.occurrenceKey,
              verdict: eventVerdictEnum(item.verdict),
            })),
          }),
        );
        return jsonResponse(response, 200);
      } catch (error) {
        if (!finished) await refundTokenQuota(c, reservedDay, reservedTokens, actualTokens);
        throw error;
      }
    }
  );

  /**
   * 通話判斷（票 #239）：手機把第一段 WAV（最多 10 分鐘）直接送上來，雲端交給
   * Gemini Decision 2 直接聽，回業務／私人／不確定三種結果之一；不轉逐字稿、不建任何資料列。
   * 音檔、機率與上游回應原文都只留在這次請求記憶體裡，不進日誌或儲存。
   */
  registerRoute(
    app,
    { method: "POST", path: "/v1/recordings/:recordingId/call-judgement", name: "call_judgement" },
    async (c) => {
      const ctx = workspace(c);
      const recordingId = RecordingId.parse(c.req.param("recordingId"));
      if (!recordingId) throw ApiError.badRequest("recording_id 格式不正確");
      const declared = Number.parseInt(c.req.header("content-length") ?? "0", 10);
      if (declared > MAX_AUDIO_BYTES) throw new ApiError("bad_request", "單段音訊過大", { status: 413 });

      let bytes: Uint8Array;
      try {
        bytes = new Uint8Array(await c.req.arrayBuffer());
      } catch {
        // 手機送到一半斷線：還沒扣任何額度，也不會叫模型。
        throw ApiError.badRequest("音訊上傳中斷");
      }
      if (bytes.byteLength === 0) throw ApiError.badRequest("音訊片段是空的");
      if (bytes.byteLength > MAX_AUDIO_BYTES) throw new ApiError("bad_request", "單段音訊過大", { status: 413 });

      // 本文收完才驗：音訊可能傳很久，這期間「登出所有裝置」可能已撤銷這個登入。
      // 在扣額度、讀設定或叫上游之前再驗一次（沿用 #69 退修）。
      const stub = durableObject(c);
      await stub.assertSession(ctx);

      // 時間範圍標頭與 segment_put 相同：有帶就照同一個上限驗，沒帶以 WAV 實際長度為準。
      const startHeader = c.req.header("x-segment-start-ms");
      const endHeader = c.req.header("x-segment-end-ms");
      if (startHeader !== undefined || endHeader !== undefined) {
        if (startHeader === undefined) throw ApiError.badRequest("缺少或錯誤的 x-segment-start-ms");
        if (endHeader === undefined) throw ApiError.badRequest("缺少或錯誤的 x-segment-end-ms");
        const startMs = Number.parseInt(startHeader, 10);
        const endMs = Number.parseInt(endHeader, 10);
        if (!Number.isFinite(startMs) || startMs < 0) throw ApiError.badRequest("缺少或錯誤的 x-segment-start-ms");
        if (!Number.isFinite(endMs) || endMs < 0) throw ApiError.badRequest("缺少或錯誤的 x-segment-end-ms");
        if (endMs <= startMs) throw ApiError.badRequest("segment 時間範圍不合法");
        if (endMs - startMs > MAX_SEGMENT_MS) throw ApiError.badRequest("單段音訊超過 10 分鐘");
      }

      const wav = inspectWav(bytes);
      if (wav === null) throw ApiError.badRequest("音訊格式不正確（需要 WAV）");
      if (wav.durationMs > MAX_SEGMENT_MS) throw ApiError.badRequest("單段音訊超過 10 分鐘");

      const providers = providersFor(c.env);
      if (!providers.judgement.configured) {
        throw new ApiError("internal", "伺服器設定錯誤：GEMINI_API_KEY 未設定", { status: 500 });
      }

      let reservedDay: string | null = null;
      let reservedTokens = 0;
      let actualTokens: number | null = null;
      let finished = false;
      try {
        reservedTokens = estimateCallJudgementTokens(wav.durationMs);
        reservedDay = await spendQuota(c, { audioMs: 0, tokens: reservedTokens });
        const result = await providers.judgement.judge({
          workspaceId: ctx.workspaceId,
          traceId: c.get("traceId"),
          audio: Ephemeral.seal(bytes),
        });
        actualTokens = result.usage?.totalTokens ?? null;
        if (!result.ok) throw mapCallJudgementFailure(result.failure);
        finished = true;
        await settleTokenQuota(c, reservedDay, reservedTokens, actualTokens);
        c.set("judgement", result.value);
        return jsonResponse(callJudgementResponseJson(result.value), 200);
      } catch (error) {
        if (!finished) await refundTokenQuota(c, reservedDay, reservedTokens, actualTokens);
        throw error;
      }
    }
  );

  registerRoute(app, { method: "GET", path: "/v1/recordings/:recordingId/transcription", name: "transcription_get" }, async (c) => {
    const job = await durableObject(c).getTranscription(workspace(c), c.req.param("recordingId"));
    return jsonResponse(JSON.parse(job), 200);
  });

  // ---------------------------------------------------------------- 會後草稿
  const askDeps: TodoAskRouteDeps = { workspace: (c) => workspace(c as unknown as Context<AppEnv>), traceId: (c) => (c as unknown as Context<AppEnv>).get("traceId"), durableObject: (c) => durableObject(c as unknown as Context<AppEnv>), llm: (c) => providersFor((c as unknown as Context<AppEnv>).env).llm, now: deps.now, spendQuota: (c, k) => spendQuota(c as unknown as Context<AppEnv>, k), settleTokenQuota: (c, d, r, a) => settleTokenQuota(c as unknown as Context<AppEnv>, d, r, a), refundTokenQuota: (c, d, r, a) => refundTokenQuota(c as unknown as Context<AppEnv>, d, r, a), jsonResponse };
  registerRoute(app, { method: "POST", path: "/v1/recordings/:recordingId/draft", name: "draft_create" }, async (c) => {
    const ctx = workspace(c);
    const recordingId = RecordingId.parse(c.req.param("recordingId"));
    if (!recordingId) throw ApiError.badRequest("recording_id 格式不正確");
    if (!ctx.deviceId) throw ApiError.badRequest("session token 少了裝置 id（原錄音手機）");

    let request: CreateDraftRequest;
    try {
      request = parseMessage(CreateDraftRequestSchema, await readText(c.req), { strict: true });
    } catch {
      throw ApiError.badRequest("草稿請求格式不正確");
    }
    // 品牌可以還沒指定（例如沒有行事曆也沒有品牌清單）：空字串算未指定，
    // 由模型從這個帳號的既有品牌挑一個或提案；未歸時用錄音派生的穩定鍵（每場各自一個，重試同一個值）。
    const requestedBrandId = request.brandId === "" ? null : BrandId.parse(request.brandId);
    if (request.brandId !== "" && requestedBrandId === null) throw ApiError.badRequest("brandId 格式不正確");
    const requestedDealId = request.dealId === "" ? null : DealId.parse(request.dealId); if (request.dealId !== "" && requestedDealId === null) throw ApiError.badRequest("dealId 格式不正確");
    const fallbackBrandId = brandIdFor(recordingId);
    if (request.transcript.length === 0 || request.transcript.every((segment) => segment.text.trim().length === 0)) {
      throw ApiError.badRequest("缺少逐字稿");
    }
    if (request.startedAt === undefined || request.timezone.trim().length === 0) {
      throw ApiError.badRequest("缺少會議時間或時區");
    }
    const startedAt = new Date(Number(request.startedAt.seconds) * 1000 + Math.floor(request.startedAt.nanos / 1_000_000));
    if (!Number.isFinite(startedAt.getTime())) throw ApiError.badRequest("會議時間格式不正確");
    const durationMs = Number(request.durationMs);
    if (!Number.isSafeInteger(durationMs) || durationMs < 0) throw ApiError.badRequest("durationMs 格式不正確");
    const missingRanges = request.missingRanges.map((range) => ({
      startMs: Number(range.startMs),
      endMs: Number(range.endMs),
    }));
    // 來源只影響 prompt 的用詞，不進草稿、不進任何鍵（重送與冪等仍只看錄音）。
    const source = draftSourceKind(request.source);
    if (source === null) throw ApiError.badRequest("草稿來源不認得");
    const rememberedTerms = draftRememberedTerms(request.rememberedTerms);
    // 票 #541：LINE 顯示名稱只在 line_call 送給模型判斷一次；不存 DB、不進日誌或錯誤訊息。
    const counterpartLineName = source === "line_call" ? cleanCounterpartLineName(request.counterpartLineName) : undefined;
    const lines = compileDraftLines(
      request.transcript.map((segment) => ({
        speakerLabel: segment.speakerLabel,
        startMs: Number(segment.startMs),
        endMs: Number(segment.endMs),
        text: segment.text,
      })),
    );
    if (lines.some((line) => !Number.isSafeInteger(line.startMs) || !Number.isSafeInteger(line.endMs))) {
      throw ApiError.badRequest("逐字稿時間碼格式不正確");
    }

    const stub = durableObject(c);
    // 超時重試：同一場錄音已有草稿就直接回，不再花一次 LLM 額度。
    const existing = await stub.peekDraft(ctx, recordingId, request.revokePrivateDeletionId);
    if (existing !== null) return jsonResponse(JSON.parse(existing), 200);

    // 票 #164：同樣的請求同時抵達（例如手機等不及又送一次）時只有一個叫得到模型。
    // 這條路徑本來就有唯一鍵（錄音），用它的重放身分。
    const claimed = await stub.claimMutation(ctx, {
      key: `recording:${recordingId}`,
      operation: "draft_create",
      entityId: recordingId,
    });
    if (claimed.kind === "replayed") return jsonResponse(JSON.parse(claimed.resultJson), 200);
    if (claimed.kind === "busy") throw ApiError.inProgress(claimed.retryAfterMs);

    let reservedDay: string | null = null;
    let reservedTokens = 0;
    let actualTokens: number | null = null;
    let finished = false;
    try {
      const providers = providersFor(c.env);
      // 品牌清單是這個帳號的全部品牌；案子清單在已指定品牌時只給那個品牌，
      // 未指定時附上品牌 id 讓模型先挑品牌再挑該品牌的案子（寫入前再由 DO 驗）。
      const [brands, deals, contacts, profile, allCompanyInfo] = await Promise.all([stub.brandCandidates(ctx), stub.dealCandidates(ctx, requestedBrandId), stub.contactCandidates(ctx, requestedBrandId), stub.getProfile(ctx), stub.activeCompanyInfo(ctx, MAX_COMPANY_INFO_TOTAL_ACTIVE)]);
      const companyInfo = companyInfoForDraft(allCompanyInfo, lines.map((line) => line.text).join("\n"));
      const meeting = { startedAt, timezone: request.timezone };
      // 配額預留要和實際送出的 prompt 同一份（含品牌、案子、聯絡人、自我介紹與公司資料清單），不然會少扣。
      reservedTokens = estimateDraftTokens(lines, meeting, deals, brands, source, rememberedTerms, contacts, profile, counterpartLineName, companyInfo);
      reservedDay = await spendQuota(c, { audioMs: 0, tokens: reservedTokens });

      const draftingAt = deps.now();
      const drafted = await providers.llm.draft({
        workspaceId: ctx.workspaceId,
        traceId: c.get("traceId"),
        brandId: requestedBrandId ?? fallbackBrandId,
        source,
        transcript: Ephemeral.seal(lines),
        startedAt,
        timezone: request.timezone,
        brands,
        deals,
        contacts,
        rememberedTerms,
        profile,
        companyInfo,
        ...(counterpartLineName === undefined ? {} : { counterpartLineName }),
      });
      if (drafted.run !== undefined) {
        logDraft({
          evt: "draft",
          traceId: c.get("traceId"),
          workspaceId: ctx.workspaceId,
          durationMs: Math.max(0, deps.now() - draftingAt),
          ...drafted.run,
        });
      }
      // 成功與失敗都可能有用量：失敗但上游回報了用量時，那筆錢已經花了（下面結算不退它）。
      actualTokens = drafted.usage?.totalTokens ?? null;
      if (!drafted.ok) throw mapSummarizeFailure(drafted.failure, c.env);

      const result = await stub.createDraft(ctx, {
        recordingId, requestedBrandId, requestedDealId, fallbackBrandId,
        deviceId: ctx.deviceId,
        plan: drafted.value,
        startedAt: startedAt.toISOString(),
        durationMs,
        segmentCount: request.segmentCount,
        missingRanges,
        completedAt: new Date(deps.now()).toISOString(),
      });
      await stub.completeMutation(ctx, claimed.claim, result.draftJson);
      finished = true;
      await settleTokenQuota(c, reservedDay, reservedTokens, actualTokens);
      if (result.created) await tryAutoEvaluateTodoAsk(c, draftIdFromJson(result.draftJson), askDeps);
      return jsonResponse(JSON.parse((result.created ? await stub.peekDraft(ctx, recordingId, request.revokePrivateDeletionId).catch(() => null) : null) ?? result.draftJson), result.created ? 201 : 200); // 判斷後重讀，帶上剛開的待辦
    } catch (error) {
      // 這次沒有草稿：記號與預扣的額度一起退回，同一個 recording 重送可以重做。
      await stub.releaseMutation(ctx, claimed.claim);
      if (!finished) await refundTokenQuota(c, reservedDay, reservedTokens, actualTokens);
      throw error;
    }
  });

  registerRoute(app, { method: "POST", path: "/v1/recordings/:recordingId/private-deletion", name: "private_deletion" }, async (c) => {
    const raw = await checkedDeletionBody(c.req, false);
    const receipt = await durableObject(c).deletePrivateDraft(workspace(c), c.req.param("recordingId"), raw);
    return jsonResponse(JSON.parse(receipt), 200);
  });

  registerRoute(app, { method: "POST", path: "/v1/recordings/:recordingId/draft-deletion", name: "draft_deletion" }, async (c) => {
    const raw = await checkedDeletionBody(c.req, true);
    const receipt = await durableObject(c).deletePrivateDraft(workspace(c), c.req.param("recordingId"), raw, true);
    return jsonResponse(JSON.parse(receipt), 200);
  });

  registerRoute(app, { method: "GET", path: "/v1/drafts/:draftId", name: "draft_get" }, async (c) => {
    const draft = await durableObject(c).getDraft(workspace(c), c.req.param("draftId"));
    return jsonResponse(JSON.parse(draft), 200);
  });

  // ---------------------------------------------------------------- 聯絡人（票 #291）

  registerRoute(app, { method: "GET", path: "/v1/contacts", name: "contact_list" }, async (c) => {
    const contacts = await durableObject(c).listContacts(workspace(c));
    return jsonResponse(JSON.parse(contacts), 200);
  });

  /** 新增可上雲聯絡人：201 新建、200 重放（同 client_mutation_id）或 Email 重複衝突。 */
  registerRoute(app, { method: "POST", path: "/v1/contacts", name: "contact_create" }, async (c) => {
    const raw = await checkedBody(c, CreateContactSchema);
    const outcome = await durableObject(c).createContact(workspace(c), raw);
    return jsonResponse(JSON.parse(outcome.resultJson), outcome.created ? 201 : 200);
  });

  /** 修改聯絡人（票 #292）：版本衝突、已刪除、Email 重複都回 200＋CONFLICT 回執。 */
  registerRoute(app, { method: "POST", path: "/v1/contacts/:contactId/edits", name: "contact_edit" }, async (c) => {
    const raw = await checkedBody(c, UpdateContactSchema);
    const result = await durableObject(c).updateContact(workspace(c), c.req.param("contactId"), raw);
    return jsonResponse(JSON.parse(result), 200);
  });

  /** 軟刪除聯絡人（票 #292）：帶 MutationRef 本文，所以用 POST。 */
  registerRoute(app, { method: "POST", path: "/v1/contacts/:contactId/delete", name: "contact_delete" }, async (c) => {
    const raw = await checkedBody(c, DeleteContactSchema);
    const result = await durableObject(c).deleteContact(workspace(c), c.req.param("contactId"), raw);
    return jsonResponse(JSON.parse(result), 200);
  });

  // ---------------------------------------------------------------- 對話（票 #374）

  /** 只讀：可以查這個帳號的資料，不寫業務資料、不存對話內容；要做什麼交給手機用畫面上同一個動作去做。 */
  registerRoute(app, { method: "POST", path: "/v1/chat/turns", name: "chat_turn" }, async (c) => {
    const ctx = workspace(c);
    const sentAt = deps.now();
    const chatTiming = trackChatTiming({ sentAt, now: deps.now, traceId: c.get("traceId"), workspaceId: ctx.workspaceId });
    let request: ChatTurnRequest;
    try {
      request = parseMessage(ChatTurnRequestSchema, await readText(c.req));
    } catch {
      throw ApiError.badRequest("對話的請求格式不正確");
    }
    if (!isSafeIdPart(request.requestId)) throw ApiError.badRequest("request_id 格式不正確");
    const checked = chatTurns(await durableObject(c).withoutRetiredCompanyInfo(ctx,
      request.messages.map((message) => ({ role: message.role === ChatRole.MISSY ? "missy" as const : "user" as const, text: message.text, companyInfoIds: message.companyInfoIds, fromFile: message.fromFile })),
    ));
    if (!checked.ok) throw ApiError.badRequest(checked.reason);
    // 品牌清單雲端自己讀：不收手機傳來的清單。
    const [brands, gmail, profile, companyItems, askedTodos] = await Promise.all([durableObject(c).brandCandidates(ctx), durableObject(c).gmailConnection(ctx), durableObject(c).getProfile(ctx), durableObject(c).activeCompanyInfo(ctx, 20), durableObject(c).askedTodos(ctx)]);
    const context: ChatContext = {
      profile, acceptsProfile: request.acceptsProfile, ...chatFileContext(request),
      acceptsCompanyInfo: request.acceptsCompanyInfo, companyInfoCount: companyItems.length,
      turns: checked.turns, brands, currentBrandId: request.currentBrandId,
      recentCards: shownCards(request.recentCards), acceptsPoints: request.acceptsPoints,
      gmailConnected: gmail?.state === GmailConnectionState.CONNECTED, acceptsDraftBrand: request.acceptsDraftBrand, draftAsks: request.draftAsks, askedTodos, acceptsTodoAnswers: request.acceptsTodoAnswers,
      ...(request.picked === undefined ? {} : (() => { const p = shownCard(request.picked); return p === null ? {} : { picked: p }; })()),
    };
    const providers = providersFor(c.env);
    const reservedTokens = estimateTextTokens(chatSystemPrompt() + buildChatUserMessage(context)) + estimateFileTokens(context.file);
    // 額度在開串流之前扣：用完仍是 HTTP 429。
    const reservedDay = await spendQuota(c, { audioMs: 0, tokens: reservedTokens });
    const answer = async (onProgress?: (label: string) => void, hooks?: ChatFileHooks): Promise<ChatTurnResponse> => {
      let actualTokens: number | null = null;
      let outcome: "ok" | "failed" = "failed";
      try {
        const understood = await answerChat({
          llm: providers.llm,
          workspaceId: ctx.workspaceId,
          traceId: c.get("traceId"),
          context, web: providers.web, files: providers.files, ...hooks,
          lookups: chatLookupsOver((lookup) => durableObject(c).chatLookup(ctx, lookup), deps.now),
          ...(onProgress === undefined ? {} : { onProgress }),
        });
        actualTokens = understood.usage?.totalTokens ?? null;
        if (!understood.ok) throw mapSummarizeFailure(understood.failure, c.env);
        await settleTokenQuota(c, reservedDay, reservedTokens, actualTokens);
        const response = chatResponse(request.requestId, understood.value);
        chatTiming.markVisible();
        outcome = "ok";
        return response;
      } catch (error) {
        await refundTokenQuota(c, reservedDay, reservedTokens, actualTokens);
        throw error;
      } finally {
        chatTiming.finish(outcome);
      }
    };
    if (!wantsEventStream(c.req.header("accept"))) return jsonResponse(toJson(ChatTurnResponseSchema, await answer()), 200);
    const stream = chatEventStream(answer);
    c.set("streamOutcome", stream.outcome);
    return stream.response;
  });

  // ---------------------------------------------------------------- 品牌

  registerRoute(app, { method: "GET", path: "/v1/brands", name: "brand_list" }, async (c) => {
    const brands = await durableObject(c).listBrands(workspace(c));
    return jsonResponse(JSON.parse(brands), 200);
  });

  /** 票 #442：只看懂名單，不寫資料、不存原檔；寫入由手機走品牌、聯絡人、備註各自的路由。 */
  registerRoute(app, { method: "POST", path: "/v1/brand-imports/analyze", name: "brand_import_analyze" }, async (c) => {
    const ctx = workspace(c);
    const request = parseMessage(BrandImportRequestSchema, await readText(c.req));
    const rows = checkImportRows(request.rows);
    // 本文收完才驗（#69 退修）：上傳途中被登出的登入不能燒額度、叫模型。
    await durableObject(c).assertSession(ctx);
    const providers = providersFor(c.env);
    const batches = importBatches(rows, request.withDeals);
    const system = importSystem(request.withDeals);
    const reservedTokens = batches.reduce((sum, batch) => sum + estimateTextTokens(system + buildImportUserMessage(batch)), 0);
    const reservedDay = await spendQuota(c, { audioMs: 0, tokens: reservedTokens });
    const answers = await Promise.all(
      batches.map(async (batch) => ({ batch, answer: await providers.llm.brandImport({ workspaceId: ctx.workspaceId, traceId: c.get("traceId"), ...batch }) })),
    );
    const actualTokens = answers.some(({ answer }) => answer.usage === undefined)
      ? null
      : answers.reduce((sum, { answer }) => sum + (answer.usage?.totalTokens ?? 0), 0);
    const plans = answers.map(({ batch, answer }) => (answer.ok ? { batch, plan: answer.value } : answer.failure));
    const failure = plans.find((plan) => typeof plan !== "object");
    if (failure !== undefined) {
      await refundTokenQuota(c, reservedDay, reservedTokens, actualTokens);
      throw mapSummarizeFailure(failure, c.env);
    }
    await settleTokenQuota(c, reservedDay, reservedTokens, actualTokens);
    const analysis = materializeImport(plans.filter((plan) => typeof plan === "object"));
    return jsonResponse(toJson(BrandImportResponseSchema, create(BrandImportResponseSchema, analysis as unknown as MessageInitShape<typeof BrandImportResponseSchema>)), 200);
  });

  /** 票 #444：匯入名單完成後，從遮蔽原文挑最多 5 家近期有機會的建議。同一個 batch_id 重送不重打模型。 */
  registerRoute(app, { method: "POST", path: "/v1/brand-imports/opportunities", name: "import_opportunities_generate" }, async (c) => {
    const ctx = workspace(c);
    const request = parseMessage(GenerateImportOpportunitiesRequestSchema, await readText(c.req));
    const { batchId, today, linesByDeal } = checkOpportunityRequest(request.batchId, request.today, request.candidates);
    const entries = [...linesByDeal.entries()];
    const prepared = await durableObject(c).prepareImportOpportunities(ctx, batchId, entries, deps.now());
    if (prepared.alreadyStored) return jsonResponse(JSON.parse(prepared.listJson), 200);
    if (prepared.candidates.length === 0) {
      const listJson = await durableObject(c).finishImportOpportunities(ctx, batchId, entries, [], today, deps.now());
      return jsonResponse(JSON.parse(listJson), 200);
    }
    const providers = providersFor(c.env);
    const picks = await runOpportunitySelection(prepared.candidates, today, async (batches) => {
      const reserved = batches.reduce((sum, batch) => sum + estimateTextTokens(OPPORTUNITY_SYSTEM + buildOpportunityUserMessage(today, batch)), 0);
      const day = await spendQuota(c, { audioMs: 0, tokens: reserved });
      const answers = await Promise.all(batches.map((candidates) => providers.llm.importOpportunities({ workspaceId: ctx.workspaceId, traceId: c.get("traceId"), today, candidates })));
      const actual = answers.some((answer) => answer.usage === undefined) ? null : answers.reduce((sum, answer) => sum + (answer.usage?.totalTokens ?? 0), 0);
      const failed = answers.find((answer) => !answer.ok);
      if (failed !== undefined) {
        await refundTokenQuota(c, day, reserved, actual);
        throw mapSummarizeFailure(failed.failure, c.env);
      }
      await settleTokenQuota(c, day, reserved, actual);
      return answers.map((answer) => (answer.ok ? answer.value : []));
    });
    const listJson = await durableObject(c).finishImportOpportunities(ctx, batchId, entries, picks, today, deps.now());
    return jsonResponse(JSON.parse(listJson), 200);
  });

  registerRoute(app, { method: "GET", path: "/v1/brand-imports/opportunities", name: "import_opportunities_list" }, async (c) => {
    const listJson = await durableObject(c).listImportOpportunities(workspace(c), deps.now());
    return jsonResponse(JSON.parse(listJson), 200);
  });

  registerRoute(app, { method: "POST", path: "/v1/brand-imports/opportunities/:opportunityId/actions", name: "import_opportunity_action" }, async (c) => {
    const raw = await checkedBody(c, ImportOpportunityActionSchema);
    const receipt = await durableObject(c).applyImportOpportunityAction(workspace(c), c.req.param("opportunityId"), raw, deps.now());
    return jsonResponse(JSON.parse(receipt), 200);
  });

  /** 單獨建立品牌（票 #246）：同一個 request_id 重送回同一個品牌；回應是既有的 Brand。 */
  registerRoute(app, { method: "POST", path: "/v1/brands", name: "brand_create" }, async (c) => {
    const raw = await checkedBody(c, CreateBrandRequestSchema);
    const result = await durableObject(c).createBrand(workspace(c), raw);
    return jsonResponse(JSON.parse(result), 201);
  });

  /** 票 #374：只反轉一次建立（沒被用過才收掉），不是一般的刪除品牌。 */
  registerRoute(app, { method: "POST", path: "/v1/brands/:brandId/undo-create", name: "brand_undo_create" }, async (c) => {
    const result = await durableObject(c).undoCreateBrand(workspace(c), c.req.param("brandId"));
    return jsonResponse(JSON.parse(result), 200);
  });

  registerRoute(app, { method: "POST", path: "/v1/brands/:brandId/renames", name: "brand_rename" }, async (c) => {
    const raw = await checkedBody(c, RenameBrandSchema);
    const result = await durableObject(c).renameBrand(workspace(c), c.req.param("brandId"), raw);
    return jsonResponse(JSON.parse(result), 200);
  });

  registerRoute(app, { method: "POST", path: "/v1/brands/:brandId/note", name: "brand_note" }, async (c) => {
    const raw = await checkedBody(c, SetBrandNoteSchema);
    const result = await durableObject(c).setBrandNote(workspace(c), c.req.param("brandId"), raw);
    return jsonResponse(JSON.parse(result), 200);
  });

  /** 草稿改選品牌：確認、改選、建新品牌都是同一個指令；失敗（含版本被別人推進）就全部不動。 */
  registerRoute(app, { method: "POST", path: "/v1/drafts/:draftId/brand-assignments", name: "draft_brand_assign" }, async (c) => {
    const raw = await checkedBody(c, AssignDraftBrandSchema);
    const result = await durableObject(c).assignDraftBrand(workspace(c), c.req.param("draftId"), raw);
    return jsonResponse(JSON.parse(result), 200);
  });

  /** 票 #433：給手機通知用的「正在等回覆的客戶來信」；寄件備份還沒處理完時回空清單。 */
  registerRoute(app, { method: "GET", path: "/v1/mails/waiting", name: "mails_waiting" }, async (c) => jsonResponse(JSON.parse(await durableObject(c).waitingMails(workspace(c))), 200));
  /** 票 #453：給手機送進小 app 門鈴名單的「寄過信的人」。 */
  registerRoute(app, { method: "GET", path: "/v1/mails/circle", name: "mail_circle" }, async (c) => jsonResponse(JSON.parse(await durableObject(c).mailCircle(workspace(c))), 200));
  /** 票 #453：門鈴觸發查一次圈內信（不動固定排程）。 */
  registerRoute(app, { method: "POST", path: "/v1/mails/doorbell", name: "mail_doorbell" }, async (c) => {
    const body = openBody(MailDoorbellRequestSchema, await checkedBody(c, MailDoorbellRequestSchema));
    return jsonResponse(await durableObject(c).checkMailFromSender(workspace(c), { email: body.email, name: body.name, stacked: body.stacked }, deps.now()), 200);
  });
  /** 票 #433：處理早報裡的待確認來信（歸到品牌／新增品牌／不是客戶，並記住選擇）。 */
  registerRoute(app, { method: "POST", path: "/v1/mails/pending/:mailId/actions", name: "mail_pending_action" }, async (c) => jsonResponse(await durableObject(c).applyPendingMailAction(workspace(c), c.req.param("mailId"), await checkedBody(c, PendingMailActionSchema), deps.now()), 200));
  /** 票 #466：使用者真的看到授權過期刪前提醒後才標成已提醒。 */
  registerRoute(app, { method: "POST", path: "/v1/gmail/expiry-notice/ack", name: "gmail_expiry_ack" }, async (c) => jsonResponse(await durableObject(c).ackGmailExpiryNotice(workspace(c), deps.now()), 200));

  // ---------------------------------------------------------------- 今天先追（票 #431）

  registerRoute(app, { method: "GET", path: "/v1/brief", name: "brief_get" }, async (c) => jsonResponse(JSON.parse(await durableObject(c).getMorningBrief(workspace(c), deps.now())), 200));

  registerRoute(app, { method: "POST", path: "/v1/brief/items/:itemId/actions", name: "brief_action" }, async (c) => {
    const raw = await checkedBody(c, MorningBriefActionSchema);
    const receipt = await durableObject(c).applyBriefAction(workspace(c), c.req.param("itemId"), raw, deps.now());
    return jsonResponse(JSON.parse(receipt), 200);
  });
  registerRoute(app, { method: "POST", path: "/v1/meeting-prep", name: "meeting_prep" }, (c) => handleMeetingPrep({ env: c.env, ctx: workspace(c), stub: durableObject(c), req: c.req.raw, deps: { ...(deps.providers === undefined ? {} : { providers: deps.providers }), providersFor, now: deps.now } }));; registerRoute(app, { method: "POST", path: "/v1/terms/judge", name: "term_judge" }, (c) => handleTermJudge({ env: c.env, ctx: workspace(c), traceId: c.get("traceId"), stub: durableObject(c), req: c.req.raw, llm: () => providersFor(c.env).llm, now: deps.now })); registerRoute(app, { method: "GET", path: "/v1/first-run", name: "first_run" }, async (c) => jsonResponse({ hasData: await durableObject(c).hasUserData(workspace(c)) }, 200)); registerRoute(app, { method: "POST", path: "/v1/onboarding/demo", name: "onboarding_demo" }, (c) => handleOnboardingDemo({ env: c.env, ctx: workspace(c), traceId: c.get("traceId"), stub: durableObject(c), req: c.req.raw, llm: () => providersFor(c.env).llm, now: deps.now }));

  // ---------------------------------------------------------------- 案子

  /** 這個帳號所有品牌的案子：歸案清單要能挑別的品牌的案子（依品牌、案子的建立順序）。 */
  registerRoute(app, { method: "GET", path: "/v1/deals", name: "deal_list_all" }, async (c) => {
    const deals = await durableObject(c).listAllDeals(workspace(c));
    return jsonResponse(JSON.parse(deals), 200);
  });

  registerRoute(app, { method: "GET", path: "/v1/brands/:brandId/deals", name: "deal_list" }, async (c) => {
    const deals = await durableObject(c).listDeals(workspace(c), c.req.param("brandId"));
    return jsonResponse(JSON.parse(deals), 200);
  });

  registerRoute(app, { method: "POST", path: "/v1/brands/:brandId/deals", name: "deal_create" }, async (c) => {
    const raw = await checkedBody(c, CreateDealSchema);
    const result = await durableObject(c).createDeal(workspace(c), c.req.param("brandId"), raw);
    return jsonResponse(JSON.parse(result), 201);
  });

  registerRoute(app, { method: "POST", path: "/v1/deals/:dealId/undo-create", name: "deal_undo_create" }, async (c) => {
    const result = await durableObject(c).undoCreateDeal(workspace(c), c.req.param("dealId"));
    return jsonResponse(JSON.parse(result), 200);
  });

  registerRoute(app, { method: "POST", path: "/v1/deals/:dealId/todos", name: "todo_create" }, async (c) => {
    const raw = await checkedBody(c, CreateTodoRequestSchema);
    const result = await durableObject(c).createDealTodo(workspace(c), c.req.param("dealId"), raw);
    return jsonResponse(JSON.parse(result), 200);
  });

  registerRoute(app, { method: "POST", path: "/v1/todos/:todoId/undo-create", name: "todo_undo_create" }, async (c) => {
    const raw = await checkedBody(c, UndoCreateTodoRequestSchema);
    const result = await durableObject(c).undoCreateTodo(workspace(c), c.req.param("todoId"), raw);
    return jsonResponse(JSON.parse(result), 200);
  });

  registerRoute(app, { method: "GET", path: "/v1/deals/:dealId", name: "deal_get" }, async (c) => {
    const snapshot = await durableObject(c).dealSnapshot(workspace(c), c.req.param("dealId"));
    return jsonResponse(JSON.parse(snapshot), 200);
  });

  registerRoute(app, { method: "POST", path: "/v1/deals/:dealId/renames", name: "deal_rename" }, async (c) => {
    const raw = await checkedBody(c, RenameDealSchema);
    const result = await durableObject(c).renameDeal(workspace(c), c.req.param("dealId"), raw);
    return jsonResponse(JSON.parse(result), 200);
  });

  registerRoute(app, { method: "POST", path: "/v1/deals/:dealId/stage", name: "deal_stage" }, async (c) => {
    const raw = await checkedBody(c, ChangeDealStageSchema);
    const result = await durableObject(c).changeDealStage(workspace(c), c.req.param("dealId"), raw);
    return jsonResponse(JSON.parse(result), 200);
  });

  /** 預期成交日（票 #412）：自己填或清除，以及 4 秒內復原；只走連網。 */
  registerRoute(app, { method: "POST", path: "/v1/deals/:dealId/expected-close", name: "deal_close_set" }, async (c) => {
    const raw = await checkedBody(c, SetExpectedCloseSchema);
    const result = await durableObject(c).setExpectedClose(workspace(c), c.req.param("dealId"), raw);
    return jsonResponse(JSON.parse(result), 200);
  });

  registerRoute(app, { method: "POST", path: "/v1/deals/:dealId/expected-close/undo", name: "deal_close_undo" }, async (c) => {
    const raw = await checkedBody(c, UndoExpectedCloseSchema);
    const result = await durableObject(c).undoExpectedClose(workspace(c), c.req.param("dealId"), raw);
    return jsonResponse(JSON.parse(result), 200);
  });

  registerRoute(app, { method: "POST", path: "/v1/deals/:dealId/expected-close/suggestion", name: "deal_close_decide" }, async (c) => {
    const raw = await checkedBody(c, DecideExpectedCloseSuggestionSchema);
    const result = await durableObject(c).decideExpectedClose(workspace(c), c.req.param("dealId"), raw);
    return jsonResponse(JSON.parse(result), 200);
  });

  /** 推進清單（票 #413）：勾選、填值，與忽略階段建議；只走連網。 */
  registerRoute(app, { method: "POST", path: "/v1/deals/:dealId/progress", name: "deal_progress_set" }, async (c) => {
    const raw = await checkedBody(c, SetDealProgressSchema);
    const result = await durableObject(c).setDealProgress(workspace(c), c.req.param("dealId"), raw);
    return jsonResponse(JSON.parse(result), 200);
  });

  registerRoute(app, { method: "POST", path: "/v1/deals/:dealId/progress/candidates", name: "deal_progress_decide" }, async (c) => {
    const raw = await checkedBody(c, DecideDealProgressCandidateSchema);
    const result = await durableObject(c).decideProgressCandidate(workspace(c), c.req.param("dealId"), raw);
    return jsonResponse(JSON.parse(result), 200);
  });

  registerRoute(app, { method: "POST", path: "/v1/deals/:dealId/progress/dismiss-suggestion", name: "deal_progress_dismiss" }, async (c) => {
    const raw = await checkedBody(c, DismissDealStageSuggestionSchema);
    const result = await durableObject(c).dismissStageSuggestion(workspace(c), c.req.param("dealId"), raw);
    return jsonResponse(JSON.parse(result), 200);
  });
  registerRoute(app, { method: "GET", path: "/v1/todos/asks", name: "todo_ask_list" }, (c) => handleListTodoAsks(c as unknown as Context<never, string>, askDeps));
  /** 往來紀錄（票 #396）：新增、修改、刪除都只走連網。 */
  registerRoute(app, { method: "POST", path: "/v1/deals/:dealId/notes", name: "deal_note_create" }, async (c) => {
    const raw = await checkedBody(c, CreateDealNoteSchema);
    const result = await durableObject(c).createDealNote(workspace(c), c.req.param("dealId"), raw);
    return jsonResponse(JSON.parse(result), 200);
  });

  registerRoute(app, { method: "POST", path: "/v1/notes/:noteId/edits", name: "deal_note_edit" }, async (c) => {
    const raw = await checkedBody(c, EditDealNoteSchema);
    const result = await durableObject(c).editDealNote(workspace(c), c.req.param("noteId"), raw);
    return jsonResponse(JSON.parse(result), 200);
  });

  /** 票 #443：匯入整批復原收回剛建的那一筆；沒有請求本文。 */
  registerRoute(app, { method: "POST", path: "/v1/notes/:noteId/undo-create", name: "deal_note_undo_create" }, async (c) => {
    const result = await durableObject(c).undoCreateDealNote(workspace(c), c.req.param("noteId"));
    return jsonResponse(JSON.parse(result), 200);
  });

  registerRoute(app, { method: "POST", path: "/v1/notes/:noteId/delete", name: "deal_note_delete" }, async (c) => {
    const raw = await checkedBody(c, DeleteDealNoteSchema);
    const result = await durableObject(c).deleteDealNote(workspace(c), c.req.param("noteId"), raw);
    return jsonResponse(JSON.parse(result), 200);
  });

  /** 更新狀況：一段文字產生案情更新建議（票 #222）；只寫建議，不動案情與待辦。 */
  registerRoute(app, { method: "POST", path: "/v1/deals/:dealId/update-suggestions", name: "deal_update_create" }, async (c) => {
    const ctx = workspace(c);
    const dealIdRaw = c.req.param("dealId");
    const dealId = DealId.parse(dealIdRaw);
    if (!dealId) throw ApiError.badRequest("deal_id 格式不正確");
    let request;
    try {
      request = parseMessage(CreateDealUpdateRequestSchema, await readText(c.req));
    } catch {
      throw ApiError.badRequest("更新狀況的請求格式不正確");
    }
    if (!isSafeIdPart(request.clientMutationId)) throw ApiError.badRequest("client_mutation_id 格式不正確");
    const checked = validateDealUpdateText(request.text);
    if (!checked.ok) {
      throw ApiError.badRequest(
        checked.reason === "blank" ? "輸入內容不可空白" : `輸入內容最多 ${MAX_UPDATE_INPUT_CHARS} 字，請縮短後再送`,
      );
    }

    const stub = durableObject(c);
    const outcome = await stub.beginDealUpdate(ctx, dealIdRaw, request.clientMutationId, deps.now());
    if (outcome.kind === "replayed") return jsonResponse(JSON.parse(outcome.suggestionJson), 201);
    if (outcome.kind === "busy") throw ApiError.inProgress(outcome.retryAfterMs);

    let reservedDay: string | null = null;
    let reservedTokens = 0;
    let actualTokens: number | null = null;
    let finished = false;
    try {
      const providers = providersFor(c.env);
      reservedTokens = estimateDealUpdateTokens(outcome.context, checked.text);
      reservedDay = await spendQuota(c, { audioMs: 0, tokens: reservedTokens });
      const generated = await providers.llm.dealUpdate({
        workspaceId: ctx.workspaceId,
        traceId: c.get("traceId"),
        dealId,
        inputText: checked.text,
        context: outcome.context,
      });
      actualTokens = generated.usage?.totalTokens ?? null;
      if (!generated.ok) throw mapSummarizeFailure(generated.failure, c.env);
      const createdAtMs = deps.now();
      const suggestionJson = await stub.finishDealUpdate(
        ctx,
        {
          dealId,
          clientMutationId: request.clientMutationId,
          items: generated.value.items,
          createdAt: new Date(createdAtMs).toISOString(),
          expiresAt: new Date(createdAtMs + DEAL_UPDATE_RETENTION_MS).toISOString(),
        },
        outcome.claim,
      );
      finished = true;
      await settleTokenQuota(c, reservedDay, reservedTokens, actualTokens);
      return jsonResponse(JSON.parse(suggestionJson), 201);
    } catch (error) {
      await stub.releaseMutation(ctx, outcome.claim);
      if (!finished) await refundTokenQuota(c, reservedDay, reservedTokens, actualTokens);
      throw error;
    }
  });

  registerRoute(app, { method: "GET", path: "/v1/deals/:dealId/update-suggestions", name: "deal_update_list" }, async (c) => {
    const result = await durableObject(c).listDealUpdateSuggestions(workspace(c), c.req.param("dealId"), deps.now());
    return jsonResponse(JSON.parse(result), 200);
  });

  /** 按完成套用更新建議（票 #223）：內容一律用雲端存的建議，整份套用或全部不動。 */
  registerRoute(app, { method: "POST", path: "/v1/deals/:dealId/update-suggestions/:suggestionId/apply", name: "deal_update_apply" }, async (c) => {
    const raw = await checkedBody(c, ApplyDealUpdateRequestSchema);
    const result = await durableObject(c).applyDealUpdateSuggestion(
      workspace(c),
      c.req.param("dealId"),
      c.req.param("suggestionId"),
      raw,
      deps.now(),
    );
    return jsonResponse(JSON.parse(result), 200);
  });

  /** 歸案：確認、改選、開新案都是同一個指令；改選失敗（含版本被別人推進）就全部不動。 */
  registerRoute(app, { method: "POST", path: "/v1/drafts/:draftId/assignments", name: "draft_assign" }, async (c) => {
    const raw = await checkedBody(c, AssignDraftSchema);
    const result = await runAssignAndAutoEvaluate(c, c.req.param("draftId"), raw, () => durableObject(c).assignDraft(workspace(c), c.req.param("draftId"), raw), askDeps);
    return jsonResponse(JSON.parse(result), 200);
  });
  registerRoute(app, { method: "POST", path: "/v1/drafts/:draftId/auto-actions/undo", name: "draft_auto_undo" }, async (c) => jsonResponse(JSON.parse(await durableObject(c).undoDraftAutoActions(workspace(c), c.req.param("draftId"), await checkedBody(c, UndoDraftAutoActionsSchema))), 200));
  registerRoute(app, { method: "POST", path: "/v1/drafts/:draftId/auto-actions/assign", name: "draft_todo_assign" }, async (c) => jsonResponse(JSON.parse(await durableObject(c).assignDraftTodoDeal(workspace(c), c.req.param("draftId"), await checkedBody(c, AssignDraftTodoDealSchema))), 200));

  // ---------------------------------------------------------------- 變更（版本鎖＋冪等）

  registerRoute(app, { method: "POST", path: "/v1/letters/:letterId/edits", name: "letter_edit" }, async (c) => {
    const raw = await checkedBody(c, LetterEditSchema);
    const receipt = await durableObject(c).applyLetterEdit(workspace(c), c.req.param("letterId"), raw);
    return jsonResponse(JSON.parse(receipt), 200);
  });

  registerRoute(app, { method: "POST", path: "/v1/letters/:letterId/attachments", name: "letter_attachment_edit" }, async (c) => {
    const raw = await checkedBody(c, LetterAttachmentEditSchema);
    const receipt = await durableObject(c).applyLetterAttachmentEdit(workspace(c), c.req.param("letterId"), raw);
    return jsonResponse(JSON.parse(receipt), 200);
  });

  /** 「請 Missy 改」：AI 只產生 Suggestion，永遠不直接寫信稿。 */
  registerRoute(app, { method: "POST", path: "/v1/letters/:letterId/rewrite", name: "letter_rewrite" }, async (c) => {
    const ctx = workspace(c);
    const letterId = LetterId.parse(c.req.param("letterId"));
    if (!letterId) throw ApiError.badRequest("letter_id 格式不正確");
        // 請求本文是契約的（contract/proto/missy/v2/http.proto RewriteLetterRequest）：
    // 舊版手機沒帶的欄位就是 proto 的預設值（沒有 client_mutation_id＝照舊不搶記號）。
    const request = parseMessage(RewriteLetterRequestSchema, await readText(c.req));
    const fieldName = request.field.length === 0 ? "subject" : request.field;
    const field = FIELD_BY_NAME[fieldName];
    if (field === undefined) throw ApiError.badRequest("未知的信稿欄位");
    const paragraphIndex = request.paragraphIndex;
    const askRaw = request.ask;
    const ask = askRaw === "shorter" ? RewriteAsk.SHORTER : askRaw === "more_formal" ? RewriteAsk.MORE_FORMAL : RewriteAsk.UNSPECIFIED;
    // 票 #164：同一按的自動重試帶同一個 id 才不會叫兩次模型。
    // 舊版手機沒這個欄位（空字串）就照舊不搶記號，行為與以前一樣。
    const clientMutationId = request.clientMutationId;
    if (clientMutationId !== "" && !isSafeIdPart(clientMutationId)) {
      throw ApiError.badRequest("clientMutationId 格式不正確");
    }

    const stub = durableObject(c);
    let handover: ClaimHandover | null = null;
    if (clientMutationId !== "") {
      const claimed = await stub.claimMutation(ctx, {
        key: clientMutationId,
        operation: "letter_rewrite",
        entityId: letterId,
      });
      if (claimed.kind === "replayed") return jsonResponse(JSON.parse(claimed.resultJson), 201);
      if (claimed.kind === "busy") throw ApiError.inProgress(claimed.retryAfterMs);
      handover = claimed.claim;
    }

    let reservedDay: string | null = null;
    let reservedTokens = 0;
    let actualTokens: number | null = null;
    let finished = false;
    try {
      const snapshot = await stub.readLetterField(ctx, letterId, field, paragraphIndex);
      const providers = providersFor(c.env);
      reservedTokens = estimateTextTokens(snapshot.originalText);
      reservedDay = await spendQuota(c, { audioMs: 0, tokens: reservedTokens });

      const rewritten = await providers.llm.rewrite({
        workspaceId: ctx.workspaceId,
        traceId: c.get("traceId"),
        letterId,
        field: fieldName,
        paragraphIndex,
        originalText: snapshot.originalText,
        ask,
      });
      actualTokens = rewritten.usage?.totalTokens ?? null;
      if (!rewritten.ok) throw mapSummarizeFailure(rewritten.failure, c.env);

      const input = {
        letterId,
        field,
        paragraphIndex,
        baseRevision: snapshot.revision,
        origin: SuggestionOrigin.HUMAN_REQUESTED_REWRITE,
        ask,
        proposedText: rewritten.value.proposedText,
        proposedAttachments: rewritten.value.proposedAttachments ?? [],
        proposedRecipients: rewritten.value.proposedRecipients ?? [],
      };
      // 建議與「這一筆做完了」同一個交易（票 #164 退修）：中斷不會留下孤兒建議、重送不會多一則。
      const suggestion = handover === null ? await stub.createSuggestion(ctx, input) : await stub.createSuggestionForClaim(ctx, input, handover);
      finished = handover !== null;
      await settleTokenQuota(c, reservedDay, reservedTokens, actualTokens);
      return jsonResponse(JSON.parse(suggestion), 201);
    } catch (error) {
      if (handover !== null) await stub.releaseMutation(ctx, handover);
      if (!finished) await refundTokenQuota(c, reservedDay, reservedTokens, actualTokens);
      throw error;
    }
  });

  registerRoute(app, { method: "POST", path: "/v1/pending/:pendingId/answers", name: "pending_answer" }, async (c) => {
    const raw = await checkedBody(c, PendingAnswerSchema);
    const receipt = await durableObject(c).answerPending(workspace(c), c.req.param("pendingId"), raw);
    return jsonResponse(JSON.parse(receipt), 200);
  });

  registerRoute(app, { method: "POST", path: "/v1/todos/:todoId/actions", name: "todo_action" }, async (c) => {
    const ctx = workspace(c);
    const todoId = c.req.param("todoId");
    const raw = await checkedBody(c, TodoActionSchema);
    const stub = durableObject(c);
    const action = openBody(TodoActionSchema, raw);
    // 票 #521：對話已讀懂的新期限帶 due_date／due_at／clear_due 直接寫，不再叫期限解析模型；
    // 舊手機只帶 reply_text 的照舊走下面的模型解析。
    const resolvedDue = action.kind === TodoActionKind.REPLY && (action.dueDate !== "" || action.dueAt !== undefined || action.clearDue);
    if (action.kind !== TodoActionKind.REPLY || resolvedDue) {
      const receipt = await stub.applyTodoAction(ctx, todoId, raw, deps.now());
      return jsonResponse(JSON.parse(receipt), 200);
    }

    // D5Q：回覆要聽懂人話。先搶「處理中」的記號（同一個交易裡查回執與版本），再叫模型，
    // 寫入前重查一次；模型呼叫中重送的同一筆看到記號就什麼都不做（票 #164）。
    const replyText = action.replyText.trim();
    if (replyText.length === 0) throw ApiError.badRequest("回覆內容不可為空");
    const claimed = await stub.claimTodoReply(ctx, todoId, raw);
    if (claimed.kind === "replayed") return jsonResponse(JSON.parse(claimed.receipt), 200);
    if (claimed.kind === "busy") throw ApiError.inProgress(claimed.retryAfterMs);

    let reservedDay: string | null = null;
    let reservedTokens = 0;
    let actualTokens: number | null = null;
    let finished = false;
    try {
      const providers = providersFor(c.env);
      reservedTokens = estimateTextTokens(claimed.todoText) + estimateTextTokens(replyText);
      reservedDay = await spendQuota(c, { audioMs: 0, tokens: reservedTokens });
      // 離線時週五回「這週五前」、週一才送達：期限依按下的時間與裝置時區算。
      const repliedAtMs = action.repliedAt === undefined ? deps.now() : Number(action.repliedAt.seconds) * 1000;
      const timezone = action.timezone.length === 0 ? "Asia/Taipei" : action.timezone;
      const parsed = await providers.llm.todoReply({
        workspaceId: ctx.workspaceId,
        traceId: c.get("traceId"),
        todoId,
        todoText: claimed.todoText,
        currentDue: claimed.currentDue,
        repliedAt: new Date(repliedAtMs),
        timezone,
        replyText,
      });
      actualTokens = parsed.usage?.totalTokens ?? null;
      if (!parsed.ok) {
        if (parsed.failure === "model_config") throw mapSummarizeFailure(parsed.failure, c.env);
        throw new ApiError("upstream_unavailable", "期限解析暫時不可用，請稍後再送");
      }
      if (parsed.value.dueDate === undefined && parsed.value.dueAt === undefined) {
        // 看不出期限是使用者要處理的（改個說法），不是伺服器壞了：4xx、不改任何狀態。
        throw ApiError.badRequest("看不出回覆裡的期限，換句話說再送一次");
      }
      const receipt = await stub.finishTodoReply(ctx, todoId, raw, parsed.value, claimed.claim, deps.now());
      finished = true;
      await settleTokenQuota(c, reservedDay, reservedTokens, actualTokens);
      return jsonResponse(JSON.parse(receipt), 200);
    } catch (error) {
      // 這次沒有寫入：記號與預扣的額度一起退回，同一個 id 重送可以重做。
      await stub.releaseMutation(ctx, claimed.claim);
      if (!finished) await refundTokenQuota(c, reservedDay, reservedTokens, actualTokens);
      throw error;
    }
  });

  registerRoute(app, { method: "POST", path: "/v1/facts/:brandFactId/actions", name: "fact_action" }, async (c) => {
    const raw = await checkedBody(c, BrandFactActionSchema);
    const result = await durableObject(c).applyBrandFactAction(workspace(c), c.req.param("brandFactId"), raw);
    return jsonResponse(JSON.parse(result), 200);
  });

  registerRoute(app, { method: "POST", path: "/v1/suggestions/:suggestionId/decisions", name: "suggestion_decision" }, async (c) => {
    const raw = await checkedBody(c, SuggestionDecisionSchema);
    const receipt = await durableObject(c).decideSuggestion(workspace(c), c.req.param("suggestionId"), raw);
    return jsonResponse(JSON.parse(receipt), 200);
  });

  registerRoute(app, { method: "GET", path: "/v1/profile", name: "profile_get" }, async (c) => jsonResponse(profileWire(await durableObject(c).getProfile(workspace(c))), 200));
  registerRoute(app, { method: "POST", path: "/v1/profile", name: "profile_update" }, async (c) => jsonResponse(JSON.parse(await durableObject(c).setProfile(workspace(c), await checkedBody(c, UpdateUserProfileRequestSchema))), 200));
  registerRoute(app, { method: "POST", path: "/v1/profile/audio", name: "profile_audio" }, (c) => handleProfileAudio({ env: c.env, ctx: workspace(c), traceId: c.get("traceId"), stub: durableObject(c), req: c.req.raw, providers: () => providersFor(c.env), now: deps.now })); registerRoute(app, { method: "POST", path: "/v1/chat/voice", name: "chat_voice" }, (c) => handleChatVoice({ env: c.env, ctx: workspace(c), traceId: c.get("traceId"), stub: durableObject(c), req: c.req.raw, providers: () => providersFor(c.env), now: deps.now }));
  registerRoute(app, { method: "GET", path: "/v1/company-info", name: "company_info_list" }, async (c) => jsonResponse(JSON.parse(await durableObject(c).listCompanyInfo(workspace(c))), 200));
  registerRoute(app, { method: "GET", path: "/v1/company-info/library", name: "company_info_library" }, async (c) => jsonResponse(JSON.parse(await durableObject(c).companyInfoLibrary(workspace(c), deps.now())), 200)); registerRoute(app, { method: "POST", path: "/v1/company-info/state", name: "company_info_state" }, async (c) => jsonResponse(JSON.parse(await durableObject(c).changeCompanyInfoState(workspace(c), await checkedBody(c, ChangeCompanyInfoStateRequestSchema), new Date(deps.now()).toISOString())), 200)); registerRoute(app, { method: "POST", path: "/v1/company-info/search", name: "company_info_search" }, async (c) => jsonResponse(JSON.parse(await durableObject(c).searchCompanyInfoWire(workspace(c), await checkedBody(c, SearchCompanyInfoRequestSchema))), 200));
  registerRoute(app, { method: "POST", path: "/v1/company-info/batch", name: "company_info_batch" }, async (c) => jsonResponse(JSON.parse(await durableObject(c).saveCompanyInfoBatch(workspace(c), await checkedBody(c, SaveCompanyInfoBatchRequestSchema), new Date(deps.now()).toISOString())), 200));
  registerRoute(app, { method: "POST", path: "/v1/company-info/update", name: "company_info_update" }, async (c) => jsonResponse(JSON.parse(await durableObject(c).updateCompanyInfo(workspace(c), await checkedBody(c, UpdateCompanyInfoRequestSchema), new Date(deps.now()).toISOString())), 200));
  registerRoute(app, { method: "POST", path: "/v1/company-info/undo", name: "company_info_undo" }, async (c) => jsonResponse(JSON.parse(await durableObject(c).undoCompanyInfoBatch(workspace(c), await checkedBody(c, UndoCompanyInfoBatchRequestSchema), new Date(deps.now()).toISOString())), 200));
  registerRoute(app, { method: "GET", path: "/v1/watches", name: "watches_list" }, async (c) => jsonResponse(JSON.parse(await durableObject(c).listWatches(workspace(c), deps.now())), 200));
  registerRoute(app, { method: "POST", path: "/v1/watches", name: "watch_create" }, async (c) => jsonResponse(JSON.parse(await durableObject(c).watchOp(workspace(c), "create", "", await checkedBody(c, CreateWatchRequestSchema), deps.now())), 200));
  registerRoute(app, { method: "POST", path: "/v1/watches/:watchId/update", name: "watch_update" }, async (c) => jsonResponse(JSON.parse(await durableObject(c).watchOp(workspace(c), "update", c.req.param("watchId"), await checkedBody(c, UpdateWatchRequestSchema), deps.now())), 200));
  registerRoute(app, { method: "POST", path: "/v1/watches/:watchId/stop", name: "watch_stop" }, async (c) => jsonResponse(JSON.parse(await durableObject(c).watchOp(workspace(c), "stop", c.req.param("watchId"), await checkedBody(c, WatchMutationRequestSchema), deps.now())), 200));
  registerRoute(app, { method: "POST", path: "/v1/watches/:watchId/resume", name: "watch_resume" }, async (c) => jsonResponse(JSON.parse(await durableObject(c).watchOp(workspace(c), "resume", c.req.param("watchId"), await checkedBody(c, WatchMutationRequestSchema), deps.now())), 200));
  registerRoute(app, { method: "POST", path: "/v1/watches/:watchId/undo-create", name: "watch_undo_create" }, async (c) => jsonResponse(JSON.parse(await durableObject(c).watchOp(workspace(c), "undo", c.req.param("watchId"), await checkedBody(c, WatchMutationRequestSchema), deps.now())), 200));
  registerRoute(app, { method: "POST", path: "/v1/watches/:watchId/trigger-meeting", name: "watch_trigger_meeting" }, async (c) => jsonResponse(JSON.parse(await durableObject(c).watchOp(workspace(c), "meeting", c.req.param("watchId"), await checkedBody(c, TriggerMeetingWatchRequestSchema), deps.now())), 200));
  return app;
}
