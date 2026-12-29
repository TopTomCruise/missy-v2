/**
 * 票 #495：自我介紹的錄音直接給 Gemini Helium 聽（Interactions API）。
 *
 * 白名單標成 `owner-accepted-risk`：Tom 2026-12-29 同意，只准付費層金鑰、只用於自我介紹錄音。
 * `store: false` 一定要帶：Interactions API 預設 `true`（付費層保留 55 天）。
 * 失敗就回失敗，手機留著錄音重送；不改用別的模型。
 */
import type { TokenUsage } from "../draftProtocol";
import type { Ephemeral } from "../ephemeral";
import type { TraceId, WorkspaceId } from "../ids";
import { logModelCall, type ModelCallEndReason } from "../log";
import { spliceBase64 } from "./callJudgement";
import { record, upstreamFetch, type AttemptObservation, type RetryPolicy } from "./http";
import type { ZdrEndpoint } from "./zdr";

export type ProfileAudioFailure = "upstream_unavailable" | "input_rejected" | "not_configured";

export type ProfileAudioResult =
  | { readonly ok: true; readonly value: unknown; readonly usage?: TokenUsage }
  | { readonly ok: false; readonly failure: ProfileAudioFailure; readonly usage?: TokenUsage };

export interface ProfileAudioRequest {
  readonly workspaceId: WorkspaceId;
  readonly traceId: TraceId;
  readonly system: string;
  /** 跟音檔一起送的資料（現在記得的內容、認得的名字）。 */
  readonly context: string;
  /** 模型回覆要符合的 JSON schema。 */
  readonly schema: unknown;
  /** 原始 WAV 只在這次請求內使用；不進任何儲存或日誌。 */
  readonly audio: Ephemeral<Uint8Array>;
}

export interface ProfileAudioClient {
  readonly configured: boolean;
  listen(input: ProfileAudioRequest): Promise<ProfileAudioResult>;
}

export interface FakeProfileAudioOptions {
  readonly listen?: (input: ProfileAudioRequest) => unknown;
}

export function createFakeProfileAudioClient(endpoint: ZdrEndpoint, options: FakeProfileAudioOptions = {}): ProfileAudioClient {
  if (endpoint.kind !== "profile_audio") throw new Error("自我介紹聽錄音只能用 kind=profile_audio 的 ZDR endpoint 建構");
  return {
    configured: true,
    listen: async (input) => ({ ok: true, value: options.listen === undefined ? { heard: false, changes: [] } : await options.listen(input) }),
  };
}

const TIMEOUT_MS = 90_000;

export interface GeminiProfileAudioOptions {
  /** 只放進 x-goog-api-key 標頭；空字串＝未設定。 */
  readonly apiKey: string;
  readonly fetch?: typeof fetch;
  readonly retryDelayMs?: number;
}

/** `steps[].content[].text` 裡模型的那段文字；沒有講完（status 不是 completed）就不收。 */
function outputText(body: Record<string, unknown> | null): string | null {
  if (body?.["status"] !== "completed" || !Array.isArray(body["steps"])) return null;
  const parts = body["steps"].flatMap((step) => {
    const item = record(step);
    return item?.["type"] === "model_output" && Array.isArray(item["content"]) ? item["content"] : [];
  });
  const text = parts.map((part) => record(part)?.["text"]).filter((value): value is string => typeof value === "string").join("");
  return text === "" ? null : text;
}

const count = (value: unknown): number => (typeof value === "number" && Number.isFinite(value) && value >= 0 ? Math.trunc(value) : 0);

function usageOf(body: Record<string, unknown> | null): TokenUsage | undefined {
  const usage = record(body?.["usage"]);
  if (usage === null || usage === undefined) return undefined;
  const promptTokens = count(usage["total_input_tokens"]);
  const completionTokens = count(usage["total_output_tokens"]) + count(usage["total_thought_tokens"]);
  const totalTokens = count(usage["total_tokens"]) || promptTokens + completionTokens;
  return totalTokens === 0 ? undefined : { promptTokens, completionTokens, totalTokens };
}

export function createGeminiProfileAudioClient(endpoint: ZdrEndpoint, options: GeminiProfileAudioOptions): ProfileAudioClient {
  if (endpoint.kind !== "profile_audio") throw new Error("自我介紹聽錄音只能用 kind=profile_audio 的 ZDR endpoint 建構");
  const fetchImpl = options.fetch ?? fetch;
  const url = `${endpoint.endpoint.replace(/\/$/, "")}/v1beta/interactions`;
  const headers = { "content-type": "application/json", "x-goog-api-key": options.apiKey };
  const policy: RetryPolicy = { timeoutMs: TIMEOUT_MS, attempts: 2, retryDelayMs: options.retryDelayMs ?? 250, timeoutCoversBody: true };
  const configured = options.apiKey.length > 0;
  return {
    configured,
    async listen(input) {
      if (!configured) return { ok: false, failure: "not_configured" };
      const attempts: AttemptObservation[] = [];
      let finalReason: ModelCallEndReason = "http_error";
      let usage: TokenUsage | undefined;
      try {
        const head = JSON.stringify({
          model: endpoint.model,
          store: false,
          system_instruction: input.system,
          generation_config: { thinking_level: "medium" },
          response_format: { type: "text", mime_type: "application/json", schema: input.schema },
        });
        const body = input.audio.use((bytes) =>
          spliceBase64(
            `${head.slice(0, -1)},"input":[{"type":"text","text":${JSON.stringify(input.context)}},{"type":"audio","mime_type":"audio/wav","data":"`,
            bytes,
            `"}]}`,
          ),
        );
        const outcome = await upstreamFetch(fetchImpl, url, { method: "POST", headers, body }, { ...policy, onAttempt: (seen) => attempts.push(seen) });
        if (!outcome.ok) {
          finalReason = outcome.failure === "timeout" ? "timeout" : outcome.failure === "upstream_redirect" ? "redirect" : "network";
          return { ok: false, failure: "upstream_unavailable" };
        }
        if (outcome.response.status !== 200) {
          await outcome.response.body?.cancel().catch(() => undefined);
          const rejected = [400, 413, 415, 422].includes(outcome.response.status);
          finalReason = rejected ? "input_rejected" : "http_error";
          return { ok: false, failure: rejected ? "input_rejected" : "upstream_unavailable" };
        }
        let parsed: unknown;
        let value: unknown;
        try {
          parsed = JSON.parse(outcome.bodyText ?? "");
          usage = usageOf(record(parsed) ?? null);
          const text = outputText(record(parsed) ?? null);
          if (text === null) {
            finalReason = "empty_content";
            return { ok: false, failure: "upstream_unavailable", ...(usage === undefined ? {} : { usage }) };
          }
          value = JSON.parse(text);
        } catch {
          finalReason = "invalid_json";
          return { ok: false, failure: "upstream_unavailable", ...(usage === undefined ? {} : { usage }) };
        }
        finalReason = "ok";
        return { ok: true, value, ...(usage === undefined ? {} : { usage }) };
      } finally {
        for (const seen of attempts) {
          const okResponse = seen.status !== null && seen.status >= 200 && seen.status < 300;
          logModelCall({
            evt: "model_call",
            traceId: input.traceId,
            workspaceId: input.workspaceId,
            purpose: "profile_audio",
            model: endpoint.model,
            attempt: seen.attempt,
            firstTokenMs: null,
            durationMs: seen.durationMs,
            inputTokens: okResponse ? (usage?.promptTokens ?? null) : null,
            outputTokens: okResponse ? (usage?.completionTokens ?? null) : null,
            totalTokens: okResponse ? (usage?.totalTokens ?? null) : null,
            reusedTokens: null,
            thinkingTokens: null,
            endReason: seen.failure === "timeout" ? "timeout" : seen.failure === "network" ? "network" : finalReason,
            finishReason: null,
          });
        }
      }
    },
  };
}
