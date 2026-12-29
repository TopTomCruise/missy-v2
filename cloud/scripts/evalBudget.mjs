// 共用評測額度守門：開跑前讀 x-openkodo-credits-remaining-micros，用掉四分之一就停；
// 遇到 429 立刻停、不重試。額度只放子行程環境變數，不寫進輸出。
import { execFile } from "node:child_process";
import process from "node:process";
import { promisify } from "node:util";

const run = promisify(execFile);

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
