// 共用評測額度守門：開跑前讀 x-openkodo-credits-remaining-micros，用掉四分之一就停；
// 遇到 429 立刻停、不重試。額度只放子行程環境變數，不寫進輸出。
import { execFile } from "node:child_process";
import process from "node:process";
import { promisify } from "node:util";

const run = promisify(execFile);

export const DEFAULT_EVAL_PROVIDER = "commandcode";
export const OPENKODO_CREDITS_HEADER = "x-openkodo-credits-remaining-micros";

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

/**
 * 額度用完（402）、限流（429）或 OpenKodo 額度用掉四分之一時立刻停，
 * 之後任何請求都在送出前直接拋錯，不重試、不默默改用別家。
 */
export function makeStopOnLimitFetch({ baseFetch = fetch, provider = DEFAULT_EVAL_PROVIDER } = {}) {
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
  const wrapped = async (url, init) => {
    if (stopReason !== null) throw new Error(`eval_stopped:${stopReason}`);
    const response = await baseFetch(url, init);
    observe(response);
    return response;
  };
  return {
    fetch: wrapped,
    observe,
    status: () => ({
      provider,
      initialMicros: initialMicros === null ? null : String(initialMicros),
      lastMicros: lastMicros === null ? null : String(lastMicros),
      spentMicros: initialMicros !== null && lastMicros !== null ? String(initialMicros - lastMicros) : null,
      stopReason,
    }),
  };
}

export function markUnrunCases(cases, results) {
  const seen = new Set(results.map((item) => item.id));
  const unrun = cases.filter((item) => !seen.has(item.id)).map((item) => ({ id: item.id, status: "未測", failed: "未測" }));
  return [...results, ...unrun];
}

export async function probeDraftCredits(draftEval) {
  const { stdout } = await run(process.execPath, [draftEval, "--probe"]).catch((error) => error);
  try {
    return JSON.parse(String(stdout).trim());
  } catch {
    return { ok: false, failure: "probe_failed", creditsRemaining: null };
  }
}

export function makeEvalBudget(initialMicrosRaw) {
  let initial = initialMicrosRaw === null || initialMicrosRaw === undefined ? null : BigInt(initialMicrosRaw);
  let last = initial;
  let stopReason = null;
  return {
    observe(result) {
      if (result?.failure === "rate_limited_429") stopReason = "rate_limited_429";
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
    status() {
      return {
        initialMicros: initial === null ? null : String(initial),
        lastMicros: last === null ? null : String(last),
        spentMicros: initial !== null && last !== null ? String(initial - last) : null,
        stopReason,
      };
    },
  };
}
