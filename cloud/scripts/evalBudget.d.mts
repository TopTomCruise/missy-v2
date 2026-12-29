export type EvalProviderName = "commandcode" | "openkodo";
export type EvalLimitProviderName = EvalProviderName | "gemini";
export type EvalStopReason =
  | "rate_limited_429"
  | "quota_exhausted_402"
  | "credit_quarter_limit"
  | "request_limit_reached";

export const DEFAULT_EVAL_PROVIDER: EvalProviderName;
export const OPENKODO_CREDITS_HEADER: string;
export const EVAL_STOP_REASONS: readonly EvalStopReason[];

export function isEvalStopReason(reason: unknown): reason is EvalStopReason;
export function evalStopReasonFromError(error: unknown): string | null;
export function resolveMaxRequests(argv?: readonly string[], env?: Readonly<Record<string, string | undefined>>): number;
export function resolveEvalProvider(argv?: readonly string[], env?: Readonly<Record<string, string | undefined>>): EvalProviderName;
export function evalApiKeyName(provider: EvalProviderName): "COMMANDCODE_API_KEY" | "OPENKODO_API_KEY";
export function evalApiKey(provider: EvalProviderName, env?: Readonly<Record<string, string | undefined>>): string;
export function evalCommandCodeSessionId(seed: string): Promise<string>;
export function evalRequestHeaders(provider: EvalProviderName, apiKey: string, sessionSeed: string): Promise<Record<string, string>>;
export interface EvalStopGuard {
  readonly fetch: typeof fetch;
  readonly observe: (response: Response) => void;
  readonly atLimit: () => boolean;
  readonly effectiveStopReason: () => string | null;
  readonly status: () => {
    readonly provider: EvalLimitProviderName;
    readonly initialMicros: string | null;
    readonly lastMicros: string | null;
    readonly spentMicros: string | null;
    readonly requestsSent: number;
    readonly maxRequests: number | null;
    readonly stopReason: string | null;
  };
}
export function makeStopOnLimitFetch(options?: {
  readonly baseFetch?: typeof fetch;
  readonly provider?: EvalLimitProviderName;
  readonly maxRequests?: number;
}): EvalStopGuard;
export function probeOpenkodoCredits(endpoint: string, apiKey: string, model: string, budget: EvalStopGuard): Promise<void>;
export function markUnrunCases<T extends { readonly id: string }>(
  cases: readonly { readonly id: string }[],
  results: readonly T[],
): (T | { readonly id: string; readonly status: "未測"; readonly failed: "未測" })[];
export function probeDraftCredits(
  draftEval: string,
  options?: { readonly provider?: EvalProviderName; readonly maxRequests?: number },
): Promise<{
  readonly ok: boolean;
  readonly status?: number;
  readonly failure: string | null;
  readonly creditsRemaining: string | null;
}>;
export function makeEvalBudget(
  initialMicrosRaw: string | number | bigint | null | undefined,
  options?: { readonly maxRequests?: number },
): {
  readonly tryConsume: (count?: number) => boolean;
  readonly observe: (result?: {
    readonly failure?: string | null;
    readonly status?: number | null;
    readonly credits_remaining_micros?: string | number | null;
  }) => string | null;
  readonly atLimit: () => boolean;
  readonly effectiveStopReason: () => string | null;
  readonly status: () => {
    readonly initialMicros: string | null;
    readonly lastMicros: string | null;
    readonly spentMicros: string | null;
    readonly requestsSent: number;
    readonly maxRequests: number | null;
    readonly stopReason: string | null;
  };
};
