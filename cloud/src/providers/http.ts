/**
 * 上游 HTTP 的共同規則：一定有逾時，只重試「重送安全且可能自己好」的失敗。
 *
 * 為什麼集中在這裡：真供應商（Soniox／OpenKodo）與 Google JWKS 都是外呼，
 * 逾時與重試若不統一，某一個 client 就會沒有上限地卡住或無限重試。
 * `fetch` 只允許出現在這個目錄與 google.ts（見 scripts/checkRules.mjs）。
 */
export type FetchFailure = "timeout" | "network" | "upstream_redirect";

export type FetchOutcome =
  | { readonly ok: true; readonly response: Response; readonly attempts: number; readonly bodyText?: string }
  | { readonly ok: false; readonly failure: FetchFailure; readonly attempts: number };

export interface AttemptObservation {
  readonly attempt: number;
  readonly durationMs: number;
  readonly status: number | null;
  readonly failure: FetchFailure | null;
}

export interface RetryPolicy {
  /** 單次嘗試的逾時；逾時就 abort，不讓請求掛到平台極限。 */
  readonly timeoutMs: number;
  /** 總嘗試次數（1 = 不重試）；上限 3，避免一個 524 吃掉整個請求預算。 */
  readonly attempts: number;
  readonly retryDelayMs: number;
  /**
   * 新增選項，預設 false（Soniox、清理與 OpenKodo 維持只等到標頭）：
   * 為 true 時逾時計時涵蓋讀完整份回應內容，成功結果帶 bodyText。
   */
  readonly timeoutCoversBody?: boolean;
  /** 每次外呼嘗試結束時回報（量測用；丟錯不影響外呼）。 */
  readonly onAttempt?: (observation: AttemptObservation) => void;
}

/** 524 是 Cloudflare 對「上游想太久」的回應，跟 5xx 一樣屬於可重試。 */
const RETRYABLE_STATUS: ReadonlySet<number> = new Set([429, 500, 502, 503, 504, 524]);

export function isRetryableStatus(status: number): boolean {
  return RETRYABLE_STATUS.has(status);
}

function sleep(ms: number): Promise<void> {
  return ms <= 0 ? Promise.resolve() : new Promise((resolve) => setTimeout(resolve, ms));
}

/** 只有在 `timeoutCoversBody` 開啟時使用：把整份 body 讀完，abort 時主動取消 reader 立刻結束。 */
async function readBodyText(response: Response, signal: AbortSignal): Promise<string> {
  if (response.body === null) return "";
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  const abortError = (): DOMException => new DOMException("aborted", "AbortError");
  if (signal.aborted) {
    await reader.cancel().catch(() => undefined);
    throw abortError();
  }
  const cancel = (): void => {
    void reader.cancel().catch(() => undefined);
  };
  signal.addEventListener("abort", cancel, { once: true });
  let text = "";
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      if (signal.aborted) throw abortError();
      if (value !== undefined) text += decoder.decode(value, { stream: true });
    }
    if (signal.aborted) throw abortError();
    text += decoder.decode();
    return text;
  } finally {
    signal.removeEventListener("abort", cancel);
    try {
      reader.releaseLock();
    } catch {
      // reader 已隨 abort 結束
    }
  }
}

export async function upstreamFetch(
  fetchImpl: typeof fetch,
  url: string,
  init: RequestInit,
  policy: RetryPolicy,
): Promise<FetchOutcome> {
  const attempts = Math.max(1, Math.min(3, Math.trunc(policy.attempts)));
  let failure: FetchFailure = "network";
  for (let attempt = 1; attempt <= attempts; attempt++) {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), Math.max(1, policy.timeoutMs));
    const attemptStarted = Date.now();
    let observed = false;
    const note = (status: number | null, attemptFailure: FetchFailure | null): void => {
      if (observed) return;
      observed = true;
      try {
        policy.onAttempt?.({
          attempt,
          durationMs: Math.max(0, Date.now() - attemptStarted),
          status,
          failure: attemptFailure,
        });
      } catch {
        // 量測失敗不影響外呼。
      }
    };
    try {
      const response = await fetchImpl(url, { ...init, redirect: "manual", signal: controller.signal });
      // 3xx 不跟隨（不把金鑰或內容帶到下一站），而且重送只會再撞一次，所以不重試。
      if ((response.status >= 300 && response.status < 400)) {
        await response.body?.cancel();
        note(response.status, "upstream_redirect");
        return { ok: false, failure: "upstream_redirect", attempts: attempt };
      }
      if (isRetryableStatus(response.status) && attempt < attempts) {
        // 先釋放失敗回應的 body，否則 workerd 會保留整段上游內容。
        await response.body?.cancel();
        note(response.status, null);
        await sleep(policy.retryDelayMs * attempt);
        continue;
      }
      if (policy.timeoutCoversBody === true && response.status >= 200 && response.status < 300) {
        // timer 要等 body 讀完才在 finally 清除；abort 時主動取消 reader，不依賴上游是否理會 signal。
        const bodyText = await readBodyText(response, controller.signal);
        note(response.status, null);
        return { ok: true, response, attempts: attempt, bodyText };
      }
      note(response.status, null);
      return { ok: true, response, attempts: attempt };
    } catch {
      failure = controller.signal.aborted ? "timeout" : "network";
      note(null, failure);
      if (attempt < attempts) await sleep(policy.retryDelayMs * attempt);
    } finally {
      clearTimeout(timer);
    }
  }
  return { ok: false, failure, attempts };
}

/** 讀 JSON 但不信任形狀：呼叫端一律再驗一次（`unknown`，不用 any）。 */
export async function readJson(response: Response): Promise<unknown> {
  try {
    return (await response.json()) as unknown;
  } catch {
    return null;
  }
}

export function record(value: unknown): Record<string, unknown> | null {
  return typeof value === "object" && value !== null ? (value as Record<string, unknown>) : null;
}

export function stringField(value: Record<string, unknown>, key: string): string | null {
  const field = value[key];
  return typeof field === "string" && field.length > 0 ? field : null;
}
