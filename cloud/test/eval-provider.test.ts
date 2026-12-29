import { describe, expect, it } from "vitest";

import {
  evalApiKey,
  evalCommandCodeSessionId,
  makeStopOnLimitFetch,
  markUnrunCases,
  resolveEvalProvider,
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
    await expect(guard.fetch("https://api.commandcode.ai/provider/v1/chat/completions", { method: "POST" })).rejects.toThrow(
      new RegExp(reason),
    );
    expect(calls).toBe(1);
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
