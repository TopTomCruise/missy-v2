import { describe, expect, it } from "vitest";

import {
  evalApiKey,
  evalCommandCodeSessionId,
  evalRequestHeaders,
  makeEvalBudget,
  makeStopOnLimitFetch,
  markUnrunCases,
  probeOpenkodoCredits,
  resolveEvalProvider,
  resolveMaxRequests,
} from "../scripts/evalBudget.mjs";

describe("評測腳本供應商切換與停機守門（票 #560）", () => {
  it("resolveEvalProvider 支援 --provider 與 LLM_PROVIDER，預設 Command Code，無效值直接報錯", () => {
    expect(resolveEvalProvider([], {})).toBe("commandcode");
    expect(resolveEvalProvider([], { LLM_PROVIDER: "" })).toBe("commandcode");
    expect(resolveEvalProvider([], { LLM_PROVIDER: "openkodo" })).toBe("openkodo");
    expect(resolveEvalProvider(["--provider", "openkodo"], { LLM_PROVIDER: "commandcode" })).toBe("openkodo");
    expect(resolveEvalProvider(["--provider=commandcode"], { LLM_PROVIDER: "openkodo" })).toBe("commandcode");
    expect(() => resolveEvalProvider(["--provider", "openai"], {})).toThrow(/commandcode|openkodo/);
    expect(() => resolveEvalProvider(["--provider"], {})).toThrow(/--provider/);
    expect(() => resolveEvalProvider([], { LLM_PROVIDER: "bad" })).toThrow(/commandcode|openkodo/);
  });

  it("resolveMaxRequests 必填且只收正整數，支援 --max-requests 與 EVAL_MAX_REQUESTS", () => {
    expect(resolveMaxRequests(["--max-requests", "3"], {})).toBe(3);
    expect(resolveMaxRequests(["--max-requests=5"], {})).toBe(5);
    expect(resolveMaxRequests([], { EVAL_MAX_REQUESTS: "7" })).toBe(7);
    expect(resolveMaxRequests(["--max-requests", "2"], { EVAL_MAX_REQUESTS: "9" })).toBe(2);
    expect(() => resolveMaxRequests([], {})).toThrow(/--max-requests/);
    expect(() => resolveMaxRequests([], { EVAL_MAX_REQUESTS: "" })).toThrow(/--max-requests/);
    expect(() => resolveMaxRequests(["--max-requests"], {})).toThrow(/--max-requests/);
    expect(() => resolveMaxRequests(["--max-requests", "0"], {})).toThrow(/正整數/);
    expect(() => resolveMaxRequests(["--max-requests", "-1"], {})).toThrow(/正整數/);
    expect(() => resolveMaxRequests(["--max-requests", "1.5"], {})).toThrow(/正整數/);
    expect(() => resolveMaxRequests(["--max-requests", "abc"], {})).toThrow(/正整數/);
  });

  it("evalApiKey 只讀指定供應商的金鑰，缺了不會改用另一家", () => {
    expect(evalApiKey("commandcode", { COMMANDCODE_API_KEY: " cc-key ", OPENKODO_API_KEY: "ok-key" })).toBe("cc-key");
    expect(evalApiKey("openkodo", { COMMANDCODE_API_KEY: "cc-key", OPENKODO_API_KEY: " ok-key " })).toBe("ok-key");
    expect(() => evalApiKey("commandcode", { OPENKODO_API_KEY: "ok-key" })).toThrow(/COMMANDCODE_API_KEY/);
    expect(() => evalApiKey("openkodo", { COMMANDCODE_API_KEY: "cc-key" })).toThrow(/OPENKODO_API_KEY/);
  });

  it("evalCommandCodeSessionId 同一段固定、不同段不同，且不含原始編號", async () => {
    const a1 = await evalCommandCodeSessionId("ws_secret:case_1");
    const a2 = await evalCommandCodeSessionId("ws_secret:case_1");
    const b = await evalCommandCodeSessionId("ws_secret:case_2");
    expect(a1).toBe(a2);
    expect(a1).not.toBe(b);
    expect(a1).not.toContain("ws_secret");
    expect(a1).not.toContain("case_1");
  });

  it("evalRequestHeaders 只在 commandcode 帶 ZDR 與 Session-Id 標頭", async () => {
    const cc = await evalRequestHeaders("commandcode", "cc-key", "seed");
    expect(cc["authorization"]).toBe("Bearer cc-key");
    expect(cc["x-cmd-zdr"]).toBe("1");
    expect(cc["CommandCode-Session-Id"]).toMatch(/^missy-[0-9a-f]{32}$/);
    const ok = await evalRequestHeaders("openkodo", "ok-key", "seed");
    expect(ok["authorization"]).toBe("Bearer ok-key");
    expect(ok["x-cmd-zdr"]).toBeUndefined();
    expect(ok["CommandCode-Session-Id"]).toBeUndefined();
  });

  it.each([
    [429, "rate_limited_429"],
    [402, "quota_exhausted_402"],
  ])("遇到 HTTP %i 立刻停止，不再送出下一個請求", async (status, reason) => {
    let calls = 0;
    const baseFetch = (async () => {
      calls += 1;
      return new Response("limited", { status });
    }) as typeof fetch;
    const guard = makeStopOnLimitFetch({ baseFetch, provider: "commandcode" });
    const first = await guard.fetch("https://api.commandcode.ai/provider/v1/chat/completions", { method: "POST" });
    expect(first.status).toBe(status);
    expect(guard.status().stopReason).toBe(reason);
    expect(guard.atLimit()).toBe(true);
    await expect(guard.fetch("https://api.commandcode.ai/provider/v1/chat/completions", { method: "POST" })).rejects.toThrow(
      new RegExp(reason),
    );
    expect(calls).toBe(1);
  });

  it("達到請求次數上限時，不再送出下一個請求", async () => {
    let calls = 0;
    const baseFetch = (async () => {
      calls += 1;
      return new Response("ok", { status: 200 });
    }) as typeof fetch;
    const guard = makeStopOnLimitFetch({ baseFetch, provider: "commandcode", maxRequests: 2 });
    await guard.fetch("https://api.commandcode.ai/provider/v1/chat/completions", { method: "POST" });
    expect(guard.atLimit()).toBe(false);
    expect(guard.effectiveStopReason()).toBeNull();
    await guard.fetch("https://api.commandcode.ai/provider/v1/chat/completions", { method: "POST" });
    expect(guard.status().stopReason).toBeNull();
    expect(guard.atLimit()).toBe(true);
    expect(guard.effectiveStopReason()).toBe("request_limit_reached");
    await expect(guard.fetch("https://api.commandcode.ai/provider/v1/chat/completions", { method: "POST" })).rejects.toThrow(
      /request_limit_reached/,
    );
    expect(guard.status().stopReason).toBe("request_limit_reached");
    expect(calls).toBe(2);
  });

  it("OpenKodo 額度用掉四分之一立刻停", async () => {
    const responses = [
      new Response("ok", { status: 200, headers: { "x-openkodo-credits-remaining-micros": "1000" } }),
      new Response("ok", { status: 200, headers: { "x-openkodo-credits-remaining-micros": "750" } }),
    ];
    let calls = 0;
    const baseFetch = (async () => responses[calls++] ?? new Response("ok", { status: 200 })) as typeof fetch;
    const guard = makeStopOnLimitFetch({ baseFetch, provider: "openkodo" });
    await guard.fetch("https://api.openkodo.ai/v1/chat/completions", { method: "POST" });
    expect(guard.status().stopReason).toBeNull();
    await guard.fetch("https://api.openkodo.ai/v1/chat/completions", { method: "POST" });
    expect(guard.status().stopReason).toBe("credit_quarter_limit");
    await expect(guard.fetch("https://api.openkodo.ai/v1/chat/completions", { method: "POST" })).rejects.toThrow(
      /credit_quarter_limit/,
    );
    expect(calls).toBe(2);
  });

  it("gemini 守門忽略 OpenKodo 額度標頭，但仍會擋 402／429 與請求上限", async () => {
    let calls = 0;
    const baseFetch = (async () => {
      calls += 1;
      return new Response("ok", {
        status: calls === 2 ? 402 : 200,
        headers: { "x-openkodo-credits-remaining-micros": "100" },
      });
    }) as typeof fetch;
    const guard = makeStopOnLimitFetch({ baseFetch, provider: "gemini", maxRequests: 5 });
    await guard.fetch("https://generativelanguage.googleapis.com/v1beta/decisions", { method: "POST" });
    expect(guard.status().stopReason).toBeNull();
    await guard.fetch("https://generativelanguage.googleapis.com/v1beta/decisions", { method: "POST" });
    expect(guard.status().stopReason).toBe("quota_exhausted_402");
    await expect(guard.fetch("https://generativelanguage.googleapis.com/v1beta/decisions", { method: "POST" })).rejects.toThrow(
      /quota_exhausted_402/,
    );
    expect(calls).toBe(2);
  });

  it("probeOpenkodoCredits 經由 budget.fetch，遇 402／429 或到上限就停且不再送", async () => {
    let calls = 0;
    const baseFetch = (async () => {
      calls += 1;
      return new Response("exhausted", { status: 402 });
    }) as typeof fetch;
    const guard = makeStopOnLimitFetch({ baseFetch, provider: "openkodo", maxRequests: 5 });
    await probeOpenkodoCredits("https://api.openkodo.ai/v1", "ok-key", "deepseek-v4.1-flash-1214", guard);
    await probeOpenkodoCredits("https://api.openkodo.ai/v1", "ok-key", "deepseek-v4.1-flash-1214", guard);
    expect(guard.status().stopReason).toBe("quota_exhausted_402");
    expect(calls).toBe(1);
  });

  it("makeEvalBudget 認得 402、429 與請求次數上限", () => {
    const b402 = makeEvalBudget("1000", { maxRequests: 5 });
    expect(b402.tryConsume(1)).toBe(true);
    expect(b402.observe({ failure: "quota_exhausted_402" })).toBe("quota_exhausted_402");
    expect(b402.atLimit()).toBe(true);
    expect(b402.tryConsume(1)).toBe(false);

    const b429 = makeEvalBudget("1000", { maxRequests: 5 });
    expect(b429.observe({ status: 429 })).toBe("rate_limited_429");
    expect(b429.atLimit()).toBe(true);

    const bLimit = makeEvalBudget("1000", { maxRequests: 2 });
    expect(bLimit.tryConsume(1)).toBe(true);
    expect(bLimit.tryConsume(1)).toBe(true);
    expect(bLimit.atLimit()).toBe(true);
    expect(bLimit.effectiveStopReason()).toBe("request_limit_reached");
    expect(bLimit.tryConsume(1)).toBe(false);
    expect(bLimit.status().stopReason).toBe("request_limit_reached");
    expect(bLimit.status().requestsSent).toBe(2);
    expect(bLimit.status().maxRequests).toBe(2);
  });

  it("markUnrunCases 把沒跑的題目寫成「未測」", () => {
    const cases = [{ id: "c1" }, { id: "c2" }, { id: "c3" }];
    const ran = [{ id: "c1", ordered: true }, { id: "c2", failed: "rate_limited_429" }];
    expect(markUnrunCases(cases, ran)).toEqual([
      { id: "c1", ordered: true },
      { id: "c2", failed: "rate_limited_429" },
      { id: "c3", status: "未測", failed: "未測" },
    ]);
  });
});
