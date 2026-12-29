export type EvalProviderName = "commandcode" | "openkodo";

export const DEFAULT_EVAL_PROVIDER: EvalProviderName;
export const OPENKODO_CREDITS_HEADER: string;

export function resolveEvalProvider(argv?: readonly string[], env?: Readonly<Record<string, string | undefined>>): EvalProviderName;
export function evalApiKeyName(provider: EvalProviderName): "COMMANDCODE_API_KEY" | "OPENKODO_API_KEY";
export function evalApiKey(provider: EvalProviderName, env?: Readonly<Record<string, string | undefined>>): string;
export function evalCommandCodeSessionId(seed: string): Promise<string>;
export function makeStopOnLimitFetch(options?: {
  readonly baseFetch?: typeof fetch;
  readonly provider?: EvalProviderName;
}): {
  readonly fetch: typeof fetch;
  readonly observe: (response: Response) => void;
  readonly status: () => {
    readonly provider: EvalProviderName;
    readonly initialMicros: string | null;
    readonly lastMicros: string | null;
    readonly spentMicros: string | null;
    readonly stopReason: string | null;
  };
};
export function markUnrunCases<T extends { readonly id: string }>(
  cases: readonly { readonly id: string }[],
  results: readonly T[],
): (T | { readonly id: string; readonly status: "未測"; readonly failed: "未測" })[];
