// 共用評測額度守門：開跑前讀 x-openkodo-credits-remaining-micros，用掉四分之一就停；
// 遇到 402／429 或達到請求次數上限立刻停、不重試。額度只放子行程環境變數，不寫進輸出。
import { execFile } from "node:child_process";
import process from "node:process";
import { promisify } from "node:util";

const run = promisify(execFile);

export const DEFAULT_EVAL_PROVIDER = "commandcode";
export const OPENKODO_CREDITS_HEADER = "x-openkodo-credits-remaining-micros";
export const EVAL_STOP_REASONS = Object.freeze([
  "rate_limited_429",
  "quota_exhausted_402",
  "credit_quarter_limit",
  "request_limit_reached",
]);

const STOP_REASON_SET = new Set(EVAL_STOP_REASONS);

export function isEvalStopReason(reason) {
  return typeof reason === "string" && STOP_REASON_SET.has(reason);
}

export function evalStopReasonFromError(error) {
  const message = error instanceof Error ? error.message : String(error ?? "");
  if (!message.startsWith("eval_stopped:")) return null;
  const reason = message.slice("eval_stopped:".length);
  return reason.length > 0 ? reason : null;
}

function parsePositiveInt(raw, label) {
  if (typeof raw === "number") {
    if (Number.isSafeInteger(raw) && raw >= 1) return raw;
    throw new Error(`無效的請求次數上限：${label} 必須是正整數。`);
  }
  const text = String(raw).trim();
  if (!/^\d+$/.test(text)) {
    throw new Error(`無效的請求次數上限：${label} 必須是正整數。`);
  }
  const value = Number(text);
  if (!Number.isSafeInteger(value) || value < 1) {
    throw new Error(`無效的請求次數上限：${label} 必須是正整數。`);
  }
  return value;
}

/**
 * 評測請求次數上限（必填）：優先讀 `--max-requests`，再讀 `EVAL_MAX_REQUESTS`。
 * 沒給或不是正整數就直接拋錯，不送出任何請求。
 */
export function resolveMaxRequests(argv = [], env = process.env) {
  let raw;
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === "--max-requests") {
      if (argv[i + 1] === undefined) {
        throw new Error("--max-requests 缺少值（必須是正整數）。");
      }
      raw = argv[i + 1];
      i += 1;
    } else if (arg.startsWith("--max-requests=")) {
      raw = arg.slice("--max-requests=".length);
    }
  }
  if (raw === undefined) raw = env?.EVAL_MAX_REQUESTS;
  if (raw === undefined || String(raw).trim() === "") {
    throw new Error("缺少請求次數上限：請給 --max-requests <正整數> 或環境變數 EVAL_MAX_REQUESTS。");
  }
  return parsePositiveInt(raw, "--max-requests / EVAL_MAX_REQUESTS");
}

/**
 * 票 #560：評測腳本共用供應商選擇。優先讀 `--provider`，再讀 `LLM_PROVIDER`，
 * 未設或空白預設 `commandcode`；無效值直接報錯，不會默默改用另一家。
 */
export function resolveEvalProvider(argv = [], env = process.env) {
  let raw;
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === "--provider") {
      if (argv[i + 1] === undefined) throw new Error("--provider 缺少值（只能是 commandcode 或 openkodo）");
      raw = argv[i + 1];
      i += 1;
    } else if (arg.startsWith("--provider=")) {
      raw = arg.slice("--provider=".length);
    }
  }
  if (raw === undefined) raw = env?.LLM_PROVIDER;
  if (raw === undefined || raw === "") return DEFAULT_EVAL_PROVIDER;
  if (raw === "commandcode" || raw === "openkodo") return raw;
  throw new Error("無效的供應商：--provider / LLM_PROVIDER 只能是 commandcode 或 openkodo");
}

export function evalApiKeyName(provider) {
  return provider === "commandcode" ? "COMMANDCODE_API_KEY" : "OPENKODO_API_KEY";
}

export function evalApiKey(provider, env = process.env) {
  const name = evalApiKeyName(provider);
  const value = env?.[name];
  if (typeof value !== "string" || value.trim().length === 0) {
    throw new Error(`缺少環境變數 ${name}（只從環境變數讀取，不讀金鑰檔）。`);
  }
  return value.trim();
}

export async function evalCommandCodeSessionId(seed) {
  const input = new TextEncoder().encode(`missy-cc-eval-v1\0${seed}`);
  const digest = new Uint8Array(await globalThis.crypto.subtle.digest("SHA-256", input));
  const hex = Array.from(digest.slice(0, 16), (byte) => byte.toString(16).padStart(2, "0")).join("");
  return `missy-${hex}`;
}

export async function evalRequestHeaders(provider, apiKey, sessionSeed) {
  return {
    authorization: `Bearer ${apiKey}`,
    "content-type": "application/json",
    ...(provider === "commandcode"
      ? { "x-cmd-zdr": "1", "CommandCode-Session-Id": await evalCommandCodeSessionId(sessionSeed) }
      : {}),
  };
}

/**
 * 額度用完（402）、限流（429）、OpenKodo 額度用掉四分之一，或已達請求次數上限時立刻停，
 * 之後任何請求都在送出前直接拋錯，不重試、不默默改用別家。
 */
export function makeStopOnLimitFetch({ baseFetch = fetch, provider = DEFAULT_EVAL_PROVIDER, maxRequests } = {}) {
  const limit = maxRequests === undefined ? null : parsePositiveInt(maxRequests, "maxRequests");
  let requestsSent = 0;
  let initialMicros = null;
  let lastMicros = null;
  let stopReason = null;
  const observe = (response) => {
    if (provider === "openkodo") {
      const header = response.headers.get(OPENKODO_CREDITS_HEADER);
      if (header !== null && /^\d+$/.test(header.trim())) {
        const value = BigInt(header.trim());
        if (initialMicros === null) initialMicros = value;
        lastMicros = value;
        if (initialMicros > 0n && initialMicros - lastMicros >= initialMicros / 4n) {
          stopReason = stopReason ?? "credit_quarter_limit";
        }
      }
    }
    if (response.status === 429) stopReason = "rate_limited_429";
    if (response.status === 402) stopReason = "quota_exhausted_402";
  };
  const atLimit = () => stopReason !== null || (limit !== null && requestsSent >= limit);
  const effectiveStopReason = () => stopReason ?? (limit !== null && requestsSent >= limit ? "request_limit_reached" : null);
  const wrapped = async (url, init) => {
    if (stopReason !== null) throw new Error(`eval_stopped:${stopReason}`);
    if (limit !== null && requestsSent >= limit) {
      stopReason = "request_limit_reached";
      throw new Error(`eval_stopped:${stopReason}`);
    }
    requestsSent += 1;
    const response = await baseFetch(url, init);
    observe(response);
    return response;
  };
  return {
    fetch: wrapped,
    observe,
    atLimit,
    effectiveStopReason,
    status: () => ({
      provider,
      initialMicros: initialMicros === null ? null : String(initialMicros),
      lastMicros: lastMicros === null ? null : String(lastMicros),
      spentMicros: initialMicros !== null && lastMicros !== null ? String(initialMicros - lastMicros) : null,
      requestsSent,
      maxRequests: limit,
      stopReason,
    }),
  };
}

/** 串流回應不帶額度標頭：先送一個 max_tokens=1 的非串流探測讀目前剩餘額度。一律經 budget.fetch。 */
export async function probeOpenkodoCredits(endpoint, apiKey, model, budget) {
  if (budget.atLimit()) return;
  try {
    const response = await budget.fetch(`${endpoint.replace(/\/$/, "")}/chat/completions`, {
      method: "POST",
      headers: { authorization: `Bearer ${apiKey}`, "content-type": "application/json" },
      redirect: "manual",
      body: JSON.stringify({
        model,
        messages: [{ role: "user", content: "只回 OK" }],
        max_tokens: 1,
        temperature: 0,
        reasoning_effort: "low",
        stream: false,
      }),
    });
    await response.body?.cancel().catch(() => undefined);
  } catch (error) {
    if (evalStopReasonFromError(error) !== null) return;
    throw error;
  }
}

export function markUnrunCases(cases, results) {
  const seen = new Set(results.map((item) => item.id));
  const unrun = cases.filter((item) => !seen.has(item.id)).map((item) => ({ id: item.id, status: "未測", failed: "未測" }));
  return [...results, ...unrun];
}

export async function probeDraftCredits(draftEval, { provider = DEFAULT_EVAL_PROVIDER, maxRequests = 1 } = {}) {
  const args = [draftEval, "--probe", "--provider", provider, "--max-requests", String(maxRequests)];
  const { stdout } = await run(process.execPath, args).catch((error) => error);
  try {
    return JSON.parse(String(stdout).trim());
  } catch {
    return { ok: false, failure: "probe_failed", creditsRemaining: null };
  }
}

export function makeEvalBudget(initialMicrosRaw, { maxRequests } = {}) {
  const limit = maxRequests === undefined ? null : parsePositiveInt(maxRequests, "maxRequests");
  let initial = initialMicrosRaw === null || initialMicrosRaw === undefined ? null : BigInt(initialMicrosRaw);
  let last = initial;
  let requestsSent = 0;
  let stopReason = null;
  const atLimit = () => stopReason !== null || (limit !== null && requestsSent >= limit);
  const effectiveStopReason = () => stopReason ?? (limit !== null && requestsSent >= limit ? "request_limit_reached" : null);
  return {
    tryConsume(count = 1) {
      if (stopReason !== null) return false;
      if (limit !== null && requestsSent + count > limit) {
        stopReason = "request_limit_reached";
        return false;
      }
      requestsSent += count;
      return true;
    },
    observe(result) {
      if (result?.failure === "rate_limited_429" || result?.status === 429) stopReason = "rate_limited_429";
      if (result?.failure === "quota_exhausted_402" || result?.status === 402) stopReason = "quota_exhausted_402";
      if (result?.failure === "request_limit_reached") stopReason = stopReason ?? "request_limit_reached";
      if (result?.failure === "credit_quarter_limit") stopReason = stopReason ?? "credit_quarter_limit";
      const raw = result?.credits_remaining_micros;
      if (raw !== null && raw !== undefined && /^\d+$/.test(String(raw))) {
        const value = BigInt(String(raw));
        if (initial === null) {
          // 第一次看到額度就當起點（僅在探測沒讀到時後備）。
          initial = value;
          last = value;
          return stopReason;
        }
        last = value;
        if (initial > 0n && initial - value >= initial / 4n) stopReason = stopReason ?? "credit_quarter_limit";
      }
      return stopReason;
    },
    atLimit,
    effectiveStopReason,
    status() {
      return {
        initialMicros: initial === null ? null : String(initial),
        lastMicros: last === null ? null : String(last),
        spentMicros: initial !== null && last !== null ? String(initial - last) : null,
        requestsSent,
        maxRequests: limit,
        stopReason,
      };
    },
  };
}
