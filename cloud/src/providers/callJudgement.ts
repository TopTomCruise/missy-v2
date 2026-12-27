import {
  decodeEventJudgementAnswers,
  encodeEventJudgementBody,
  type CalendarEventJudgementInputEvent,
  type CalendarEventJudgementInputExample,
  type CalendarEventJudgementItemResult,
} from "../calendarEventJudgement";
import {
  CALL_JUDGEMENT_QUESTIONS,
  decodeCallJudgement,
  usageTokensOf,
  type CallJudgementBasis,
  type CallJudgementOutcome,
} from "../callJudgement";
import type { TokenUsage } from "../draftProtocol";
import type { Ephemeral } from "../ephemeral";
import type { TraceId, WorkspaceId } from "../ids";
import { record, upstreamFetch, type RetryPolicy } from "./http";
import type { ZdrEndpoint } from "./zdr";

export type CallJudgementFailure = "upstream_unavailable" | "input_rejected" | "not_configured";

export type CallJudgementResult =
  | {
      readonly ok: true;
      readonly value: CallJudgementOutcome;
      /** 模型回傳的簡短依據分類；模型格式不完整時沒有這一欄。 */
      readonly basis?: CallJudgementBasis;
      readonly usage?: TokenUsage;
    }
  | { readonly ok: false; readonly failure: CallJudgementFailure; readonly usage?: TokenUsage };

export interface CallJudgementRequest {
  readonly workspaceId: WorkspaceId;
  readonly traceId: TraceId;
  /** 原始 WAV 位元組只在這次請求內使用；用完即釋放，不進任何儲存或日誌。 */
  readonly audio: Ephemeral<Uint8Array>;
}

export interface EventJudgementRequest {
  readonly workspaceId: WorkspaceId;
  readonly traceId: TraceId;
  readonly events: readonly CalendarEventJudgementInputEvent[];
  readonly examples: readonly CalendarEventJudgementInputExample[];
}

export type EventJudgementResult =
  | { readonly ok: true; readonly value: readonly CalendarEventJudgementItemResult[]; readonly usage?: TokenUsage }
  | { readonly ok: false; readonly failure: CallJudgementFailure; readonly usage?: TokenUsage };

export interface CallJudgementClient {
  readonly configured: boolean;
  judge(input: CallJudgementRequest): Promise<CallJudgementResult>;
  judgeEvents(input: EventJudgementRequest): Promise<EventJudgementResult>;
}

export interface FakeCallJudgementOptions {
  readonly result?: CallJudgementOutcome | CallJudgementFailure;
  readonly judge?: (
    input: CallJudgementRequest,
  ) => CallJudgementOutcome | CallJudgementFailure | Promise<CallJudgementOutcome | CallJudgementFailure>;
  readonly delayMs?: number;
  readonly usage?: TokenUsage;
  readonly configured?: boolean;
  readonly eventResults?: readonly CalendarEventJudgementItemResult[] | CallJudgementFailure;
  readonly judgeEvents?: (
    input: EventJudgementRequest,
  ) =>
    | readonly CalendarEventJudgementItemResult[]
    | CallJudgementFailure
    | Promise<readonly CalendarEventJudgementItemResult[] | CallJudgementFailure>;
}

const FAILURES: ReadonlySet<string> = new Set<CallJudgementFailure>([
  "upstream_unavailable",
  "input_rejected",
  "not_configured",
]);

function isFailure(value: CallJudgementOutcome | CallJudgementFailure): value is CallJudgementFailure {
  return FAILURES.has(value);
}

function isEventFailure(
  value: readonly CalendarEventJudgementItemResult[] | CallJudgementFailure,
): value is CallJudgementFailure {
  return typeof value === "string" && FAILURES.has(value);
}

async function sleep(ms: number): Promise<void> {
  if (ms <= 0) return;
  await new Promise<void>((resolve) => setTimeout(resolve, ms));
}

export function createFakeCallJudgementClient(
  endpoint: ZdrEndpoint,
  options: FakeCallJudgementOptions = {},
): CallJudgementClient {
  if (endpoint.kind !== "call_judgement") {
    throw new Error("通話判斷 client 只能用 kind=call_judgement 的 ZDR endpoint 建構");
  }
  return {
    configured: options.configured ?? true,
    async judge(input) {
      await sleep(options.delayMs ?? 0);
      const result = options.judge === undefined ? (options.result ?? "business") : await options.judge(input);
      if (isFailure(result)) {
        return {
          ok: false,
          failure: result,
          ...(options.usage === undefined ? {} : { usage: options.usage }),
        };
      }
      return {
        ok: true,
        value: result,
        ...(options.usage === undefined ? {} : { usage: options.usage }),
      };
    },
    async judgeEvents(input) {
      await sleep(options.delayMs ?? 0);
      const outcome =
        options.judgeEvents === undefined
          ? (options.eventResults ??
            input.events.map((event) => ({ occurrenceKey: event.occurrenceKey, verdict: "uncertain" as const })))
          : await options.judgeEvents(input);
      if (isEventFailure(outcome)) {
        return {
          ok: false,
          failure: outcome,
          ...(options.usage === undefined ? {} : { usage: options.usage }),
        };
      }
      return {
        ok: true,
        value: outcome,
        ...(options.usage === undefined ? {} : { usage: options.usage }),
      };
    },
  };
}

/** 單次上游嘗試上限；預設最多 2 次、重試前等 250ms（票 #483）。 */
export const CALL_JUDGEMENT_TIMEOUT_MS = 60_000;
export const CALL_JUDGEMENT_DEFAULT_ATTEMPTS = 2;
export const CALL_JUDGEMENT_RETRY_DELAY_MS = 250;

export interface GeminiCallJudgementOptions {
  /** 只放進 x-goog-api-key 標頭，不進網址、日誌或回應；空字串＝未設定。 */
  readonly apiKey: string;
  /** 測試注入固定回應的假伺服器；正式路徑就是全域 fetch。 */
  readonly fetch?: typeof fetch;
  readonly requestTimeoutMs?: number;
  readonly attempts?: number;
  readonly retryDelayMs?: number;
}

const QUESTIONS_JSON = JSON.stringify(CALL_JUDGEMENT_QUESTIONS);
const BASE64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
const BASE64_CODES = new Uint8Array([...BASE64_ALPHABET].map((char) => char.charCodeAt(0)));
const UTF8 = new TextEncoder();

/**
 * 直接把音檔 base64 內嵌進 JSON 請求。刻意用單一預先配置的 Uint8Array 逐位元組寫入：
 * 不用 btoa／Buffer／JSON.stringify，避免 25 MB 音檔在記憶體內同時留下多份 base64 字串。
 * 25 MiB 音檔 → payload 約 33.4 MiB；連同輸入音檔與 fetch 的送出緩衝，峰值估計 < 100 MiB。
 */
export function encodeGeminiDecisionBody(model: string, audio: Uint8Array): Uint8Array {
  const prefix = UTF8.encode(`{"model":${JSON.stringify(model)},"input":[{"type":"audio","data":"`);
  const suffix = UTF8.encode(`","mime_type":"audio/wav"}],"questions":${QUESTIONS_JSON}}`);
  const encodedLength = 4 * Math.ceil(audio.byteLength / 3);
  const out = new Uint8Array(prefix.byteLength + encodedLength + suffix.byteLength);
  out.set(prefix, 0);
  let target = prefix.byteLength;
  const length = audio.byteLength;
  let index = 0;
  while (index + 2 < length) {
    const b0 = audio[index] ?? 0;
    const b1 = audio[index + 1] ?? 0;
    const b2 = audio[index + 2] ?? 0;
    out[target++] = BASE64_CODES[b0 >> 2] ?? 0;
    out[target++] = BASE64_CODES[((b0 & 0x03) << 4) | (b1 >> 4)] ?? 0;
    out[target++] = BASE64_CODES[((b1 & 0x0f) << 2) | (b2 >> 6)] ?? 0;
    out[target++] = BASE64_CODES[b2 & 0x3f] ?? 0;
    index += 3;
  }
  if (index < length) {
    const b0 = audio[index] ?? 0;
    const b1 = index + 1 < length ? (audio[index + 1] ?? 0) : 0;
    out[target++] = BASE64_CODES[b0 >> 2] ?? 0;
    out[target++] = BASE64_CODES[((b0 & 0x03) << 4) | (b1 >> 4)] ?? 0;
    if (index + 1 < length) {
      out[target++] = BASE64_CODES[(b1 & 0x0f) << 2] ?? 0;
      out[target++] = 61;
    } else {
      out[target++] = 61;
      out[target++] = 61;
    }
  }
  out.set(suffix, target);
  return out;
}

/**
 * Gemini Decision 2（generativelanguage.googleapis.com，`gemini-decision-2`）。
 * 白名單標成 `owner-accepted-risk`：Tom 2026-12-20 同意，只准付費層金鑰；
 * 付費層不拿資料改善產品，但 Google 會短期保留供濫用稽核。音檔直接內嵌，不用上傳服務。
 */
export function createGeminiCallJudgementClient(
  endpoint: ZdrEndpoint,
  options: GeminiCallJudgementOptions,
): CallJudgementClient {
  if (endpoint.kind !== "call_judgement") {
    throw new Error("通話判斷 client 只能用 kind=call_judgement 的 ZDR endpoint 建構");
  }
  const configured = options.apiKey.length > 0;
  const fetchImpl = options.fetch ?? fetch;
  const base = endpoint.endpoint.replace(/\/$/, "");
  const url = `${base}/v1beta/decisions`;
  const headers: Record<string, string> = {
    "content-type": "application/json",
    "x-goog-api-key": options.apiKey,
  };
  const policy: RetryPolicy = {
    timeoutMs: Math.max(1, options.requestTimeoutMs ?? CALL_JUDGEMENT_TIMEOUT_MS),
    attempts: Math.max(1, Math.min(3, Math.trunc(options.attempts ?? CALL_JUDGEMENT_DEFAULT_ATTEMPTS))),
    retryDelayMs: Math.max(0, options.retryDelayMs ?? CALL_JUDGEMENT_RETRY_DELAY_MS),
    // 這個 client 的時限要涵蓋讀完整份內容，不能收到標頭就放掉計時器。
    timeoutCoversBody: true,
  };
  const usageOf = (tokens: number | null): { readonly usage?: TokenUsage } =>
    tokens === null ? {} : { usage: { promptTokens: tokens, completionTokens: 0, totalTokens: tokens } };

  return {
    configured,
    async judge(input) {
      if (!configured) return { ok: false, failure: "not_configured" };
      const body = input.audio.use((bytes) => encodeGeminiDecisionBody(endpoint.model, bytes));
      const outcome = await upstreamFetch(
        fetchImpl,
        url,
        { method: "POST", headers, body },
        policy,
      );
      if (!outcome.ok) return { ok: false, failure: "upstream_unavailable" };
      const response = outcome.response;
      if (response.status === 200) {
        if (outcome.bodyText === undefined) return { ok: false, failure: "upstream_unavailable" };
        let parsed: unknown = null;
        try {
          parsed = JSON.parse(outcome.bodyText) as unknown;
        } catch {
          // 200 但內容截斷／不是 JSON：不確定，沒有可解析的用量就交給呼叫端保留預估。
          return { ok: true, value: "uncertain" };
        }
        const tokens = usageTokensOf(parsed);
        const decoded = decodeCallJudgement(record(parsed)?.["answers"]);
        return {
          ok: true,
          value: decoded.outcome,
          ...(decoded.basis === null ? {} : { basis: decoded.basis }),
          ...usageOf(tokens),
        };
      }
      await response.body?.cancel().catch(() => undefined);
      if (
        response.status === 400 ||
        response.status === 413 ||
        response.status === 415 ||
        response.status === 422
      ) {
        return { ok: false, failure: "input_rejected" };
      }
      return { ok: false, failure: "upstream_unavailable" };
    },
    async judgeEvents(input) {
      if (!configured) return { ok: false, failure: "not_configured" };
      const body = encodeEventJudgementBody(endpoint.model, input.events, input.examples);
      const outcome = await upstreamFetch(fetchImpl, url, { method: "POST", headers, body }, policy);
      if (!outcome.ok) return { ok: false, failure: "upstream_unavailable" };
      const response = outcome.response;
      if (response.status === 200) {
        if (outcome.bodyText === undefined) return { ok: false, failure: "upstream_unavailable" };
        let parsed: unknown;
        try {
          parsed = JSON.parse(outcome.bodyText) as unknown;
        } catch {
          return { ok: false, failure: "upstream_unavailable" };
        }
        const tokens = usageTokensOf(parsed);
        const results = decodeEventJudgementAnswers(input.events, record(parsed)?.["answers"]);
        if (results === null) return { ok: false, failure: "upstream_unavailable", ...usageOf(tokens) };
        return { ok: true, value: results, ...usageOf(tokens) };
      }
      await response.body?.cancel().catch(() => undefined);
      if (
        response.status === 400 ||
        response.status === 413 ||
        response.status === 415 ||
        response.status === 422
      ) {
        return { ok: false, failure: "input_rejected" };
      }
      return { ok: false, failure: "upstream_unavailable" };
    },
  };
}
