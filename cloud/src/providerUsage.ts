import type { TokenUsage } from "./draftProtocol";
import type { ModelCallFinishReason } from "./log";

export interface UsageDetails {
  readonly usage?: TokenUsage;
  readonly inputTokens: number | null;
  readonly outputTokens: number | null;
  readonly totalTokens: number | null;
  readonly reusedTokens: number | null;
  readonly thinkingTokens: number | null;
}

function asObject(value: unknown): Record<string, unknown> | null {
  return typeof value === "object" && value !== null && !Array.isArray(value) ? (value as Record<string, unknown>) : null;
}

function asTokenCount(value: unknown): number | null {
  return typeof value === "number" && Number.isFinite(value) && value >= 0 ? Math.trunc(value) : null;
}

/** 供應商回報的用量拆成「帳本用」與「量測用」：沒回報的欄位一律 null，不填 0。 */
export function usageDetailsOf(value: unknown): UsageDetails | null {
  const usage = asObject(value);
  if (usage === null) return null;
  const prompt = asTokenCount(usage["prompt_tokens"]);
  const completion = asTokenCount(usage["completion_tokens"]);
  const totalRaw = asTokenCount(usage["total_tokens"]);
  const total = totalRaw ?? (prompt === null || completion === null ? null : prompt + completion);
  const promptDetails = asObject(usage["prompt_tokens_details"]);
  const completionDetails = asObject(usage["completion_tokens_details"]);
  const reused =
    asTokenCount(promptDetails?.["cached_tokens"]) ??
    asTokenCount(usage["prompt_cache_hit_tokens"]) ??
    asTokenCount(usage["cache_read_input_tokens"]);
  const thinking = asTokenCount(completionDetails?.["reasoning_tokens"]) ?? asTokenCount(usage["reasoning_tokens"]);
  return {
    ...(total === null ? {} : { usage: { promptTokens: prompt ?? 0, completionTokens: completion ?? 0, totalTokens: total } }),
    inputTokens: prompt,
    outputTokens: completion,
    totalTokens: total,
    reusedTokens: reused,
    thinkingTokens: thinking,
  };
}

/** 供應商回報的 finish_reason 只留白名單；沒回報＝null（未知），不填 0 或空字串。 */
export function finishReasonOf(value: unknown): ModelCallFinishReason {
  const raw = typeof value === "string" ? value : null;
  if (raw === null || raw.length === 0) return null;
  switch (raw) {
    case "stop":
    case "length":
    case "tool_calls":
    case "content_filter":
    case "function_call":
      return raw;
    default:
      return "other";
  }
}
