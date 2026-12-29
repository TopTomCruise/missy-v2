import { env } from "cloudflare:test";
import { afterEach, describe, expect, it, vi } from "vitest";

import { createApp } from "../src/app";
import { Ephemeral } from "../src/ephemeral";
import { BrandId, WorkspaceId } from "../src/ids";
import { createFollowUpJudge, createMailJudge } from "../src/mailJudgeRun";
import { createProviders } from "../src/providers/index";
import { llmSpecOf, resolveLlmProvider, whitelistedSpecs } from "../src/providers/zdr";
import { finish, toolReply } from "./chat-model";
import { checkCodeOf, fakeUpstream, type FakeReply, type RecordedRequest } from "./fake-upstream";
import { at, overnight, setup } from "./morning-brief-support";
import { BRAND_QINGHE, call, draftRequestJson, tokenFor, uniqueWorkspace } from "./support";

const WORKSPACE = WorkspaceId.trust("ws_commandcode");
const COMMANDCODE_URL = "https://api.commandcode.ai/provider/v1/chat/completions";
const COMMANDCODE_MODEL = "deepseek/deepseek-v4.1-flash";
const OPENKODO_URL = "https://api.openkodo.ai/v1/chat/completions";
const OPENKODO_MODEL = "deepseek-v4.1-flash-1214";
const COMMANDCODE_KEY = "test-commandcode-key-not-real";
const OPENKODO_KEY = "test-openkodo-key-not-real";

function sseReply(request: RecordedRequest, content: string): FakeReply {
  const value = JSON.parse(content) as Record<string, unknown>;
  return {
    sse: [
      `data: ${JSON.stringify({ choices: [{ delta: { content: JSON.stringify({ ...value, ack: checkCodeOf(request) }) } }] })}\n\n`,
      `data: ${JSON.stringify({ choices: [], usage: { prompt_tokens: 100, completion_tokens: 20, total_tokens: 120 } })}\n\n`,
      "data: [DONE]\n\n",
    ],
  };
}

function planJson(): string {
  return JSON.stringify({
    conclusion: "總結",
    points: [{ text: "保留這點" }],
    pending: [],
    todos: [],
    letters: [],
    meddic: [],
  });
}

function draftInput() {
  return {
    workspaceId: WORKSPACE,
    brandId: BrandId.trust("brand_qinghe"),
    transcript: Ephemeral.seal([{ lineNo: 1, startMs: 0, endMs: 600_000, speaker: "林經理", text: "林經理：總部這邊就能簽。" }]),
    startedAt: new Date("2026-12-11T06:00:00.000Z"),
    timezone: "Asia/Taipei",
  };
}

describe("DeepSeek 供應商切換（票 #560）", () => {
  it("兩家都在 ZDR 白名單，預設切到 Command Code，改 LLM_PROVIDER 可切回 OpenKodo", () => {
    const llmSpecs = whitelistedSpecs().filter((spec) => spec.kind === "llm");
    expect(llmSpecs).toHaveLength(2);
    expect(llmSpecs.map((spec) => [spec.provider, spec.endpoint, spec.model, spec.trust])).toEqual([
      ["openkodo", "https://api.openkodo.ai/v1", OPENKODO_MODEL, "zdr"],
      ["commandcode", "https://api.commandcode.ai/provider/v1", COMMANDCODE_MODEL, "zdr"],
    ]);
    expect(resolveLlmProvider(undefined)).toBe("commandcode");
    expect(resolveLlmProvider("")).toBe("commandcode");
    expect(resolveLlmProvider("commandcode")).toBe("commandcode");
    expect(resolveLlmProvider("openkodo")).toBe("openkodo");
    expect(llmSpecOf("commandcode").endpoint).toBe("https://api.commandcode.ai/provider/v1");
    expect(llmSpecOf("openkodo").endpoint).toBe("https://api.openkodo.ai/v1");
  });

  it("createProviders 依 LLM_PROVIDER 選供應商與金鑰（未設時預設 Command Code）", async () => {
    const upstream = fakeUpstream((request) => sseReply(request, planJson()));
    const { LLM_PROVIDER: _ignored, ...envWithoutProvider } = env;
    const ccProviders = createProviders(
      { ...envWithoutProvider, COMMANDCODE_API_KEY: COMMANDCODE_KEY, OPENKODO_API_KEY: OPENKODO_KEY },
      upstream.fetch,
    );
    await ccProviders.llm.draft(draftInput());
    expect(upstream.requests.length).toBeGreaterThan(0);
    for (const req of upstream.requests) {
      expect(req.url).toBe(COMMANDCODE_URL);
      expect(req.authorization).toBe(`Bearer ${COMMANDCODE_KEY}`);
      expect((JSON.parse(req.body ?? "{}") as { model?: string }).model).toBe(COMMANDCODE_MODEL);
    }

    const okUpstream = fakeUpstream((request) => sseReply(request, planJson()));
    const okProviders = createProviders(
      { ...env, LLM_PROVIDER: "openkodo", COMMANDCODE_API_KEY: COMMANDCODE_KEY, OPENKODO_API_KEY: OPENKODO_KEY },
      okUpstream.fetch,
    );
    await okProviders.llm.draft(draftInput());
    expect(okUpstream.requests.length).toBeGreaterThan(0);
    for (const req of okUpstream.requests) {
      expect(req.url).toBe(OPENKODO_URL);
      expect(req.authorization).toBe(`Bearer ${OPENKODO_KEY}`);
      expect((JSON.parse(req.body ?? "{}") as { model?: string }).model).toBe(OPENKODO_MODEL);
      expect(req.headers["x-cmd-zdr"]).toBeUndefined();
      expect(req.headers["commandcode-session-id"]).toBeUndefined();
    }
  });

  it("LLM_PROVIDER 設定錯誤或缺金鑰時明確報錯，不會默默改用另一家", () => {
    const upstream = fakeUpstream((request) => sseReply(request, planJson()));
    expect(() =>
      createProviders(
        { ...env, LLM_PROVIDER: "openai", COMMANDCODE_API_KEY: COMMANDCODE_KEY, OPENKODO_API_KEY: OPENKODO_KEY },
        upstream.fetch,
      ),
    ).toThrow(/LLM_PROVIDER/);
    expect(() =>
      createProviders(
        { ...env, LLM_PROVIDER: " ", COMMANDCODE_API_KEY: COMMANDCODE_KEY, OPENKODO_API_KEY: OPENKODO_KEY },
        upstream.fetch,
      ),
    ).toThrow(/LLM_PROVIDER/);
    expect(() =>
      createProviders(
        { ...env, LLM_PROVIDER: "commandcode", COMMANDCODE_API_KEY: "", OPENKODO_API_KEY: OPENKODO_KEY },
        upstream.fetch,
      ),
    ).toThrow(/COMMANDCODE_API_KEY/);
    expect(() =>
      createProviders(
        { ...env, LLM_PROVIDER: "openkodo", COMMANDCODE_API_KEY: COMMANDCODE_KEY, OPENKODO_API_KEY: "" },
        upstream.fetch,
      ),
    ).toThrow(/OPENKODO_API_KEY/);
    expect(upstream.requests).toHaveLength(0);
  });

  it("送到 Command Code 的每個請求都帶 x-cmd-zdr: 1，拿掉就應該紅", async () => {
    const upstream = fakeUpstream((request) => {
      const body = JSON.parse(request.body ?? "{}") as { tools?: unknown };
      if (body.tools !== undefined) return toolReply([finish("好的")], checkCodeOf(request));
      if (request.body?.includes("信稿改寫器")) return sseReply(request, '{"proposedText":"短一點"}');
      if (request.body?.includes("待辦期限解析器")) return sseReply(request, '{"due":"2026-12-18"}');
      return sseReply(request, planJson());
    });
    const providers = createProviders(
      { ...env, LLM_PROVIDER: "commandcode", COMMANDCODE_API_KEY: COMMANDCODE_KEY, OPENKODO_API_KEY: "" },
      upstream.fetch,
    );

    await providers.llm.draft(draftInput());
    await providers.llm.chat({
      workspaceId: WORKSPACE,
      context: { turns: [{ role: "user", text: "你好" }], brands: [] },
      system: "你是 Missy。",
      messages: [{ role: "user", content: "你好" }],
      tools: [{ name: "finish", description: "收尾", parameters: { type: "object", properties: { reply: { type: "string" } } } }],
      deadlineAt: Date.now() + 60_000,
    });
    await providers.llm.todoReply({
      workspaceId: WORKSPACE,
      todoId: "todo_1",
      todoText: "寄出報價單",
      currentDue: "",
      repliedAt: new Date("2026-12-11T06:00:00.000Z"),
      timezone: "Asia/Taipei",
      replyText: "12月18日",
    });

    expect(upstream.requests.length).toBeGreaterThanOrEqual(4);
    for (const req of upstream.requests) {
      expect(req.url).toBe(COMMANDCODE_URL);
      expect(req.headers["x-cmd-zdr"]).toBe("1");
      expect(req.headers["commandcode-session-id"]).toBeTruthy();
    }
  });

  it("CommandCode-Session-Id 同一段對話固定、不同對話或工作區不同，且不含真實編號", async () => {
    const upstream = fakeUpstream((request) => toolReply([finish("好的")], checkCodeOf(request)));
    const providers = createProviders(
      { ...env, LLM_PROVIDER: "commandcode", COMMANDCODE_API_KEY: COMMANDCODE_KEY, OPENKODO_API_KEY: "" },
      upstream.fetch,
    );
    const callChat = (
      workspaceId: WorkspaceId,
      deadlineAt: number,
      messages: readonly ({ readonly role: "user"; readonly content: string } | { readonly role: "assistant"; readonly reasoning: string; readonly toolCalls: readonly [] } | { readonly role: "tool"; readonly toolCallId: string; readonly content: string })[],
    ) =>
      providers.llm.chat({
        workspaceId,
        context: { turns: [{ role: "user", text: "第一句" }], brands: [] },
        system: "你是 Missy。",
        messages,
        tools: [{ name: "finish", description: "收尾", parameters: { type: "object", properties: { reply: { type: "string" } } } }],
        deadlineAt,
      });

    const wsA = WorkspaceId.trust("ws_secret_tenant_a");
    const wsB = WorkspaceId.trust("ws_secret_tenant_b");
    const deadline1 = Date.now() + 60_000;
    const deadline2 = deadline1 + 1_000;

    await callChat(wsA, deadline1, [{ role: "user", content: "第一句" }]);
    await callChat(wsA, deadline1, [
      { role: "user", content: "第一句" },
      { role: "assistant", reasoning: "", toolCalls: [] },
      { role: "tool", toolCallId: "t1", content: "結果" },
    ]);
    await callChat(wsA, deadline2, [{ role: "user", content: "另一段對話" }]);
    await callChat(wsA, deadline1, [{ role: "user", content: "同毫秒另一句" }]);
    await callChat(wsB, deadline1, [{ role: "user", content: "第一句" }]);

    const ids = upstream.requests.map((req) => req.headers["commandcode-session-id"] ?? "");
    expect(ids).toHaveLength(5);
    expect(ids[0]).not.toBe("");
    expect(ids[0]).toBe(ids[1]);
    expect(ids[2]).not.toBe(ids[0]);
    expect(ids[3]).not.toBe(ids[0]);
    expect(ids[4]).not.toBe(ids[0]);
    for (const id of ids) {
      expect(id).not.toContain("ws_secret_tenant_a");
      expect(id).not.toContain("ws_secret_tenant_b");
      expect(id).not.toContain("第一句");
      expect(id).not.toContain("另一段對話");
    }
  });
});

describe("對話、草稿、讀信、早報都走同一個切換（票 #560）", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("對話（含工具）、草稿、讀信、早報全走 LLM_PROVIDER 指定的供應商並帶齊 Command Code 標頭", async () => {
    const upstream = fakeUpstream((request) => {
      const body = JSON.parse(request.body ?? "{}") as { messages?: { content?: string }[]; tools?: unknown };
      const system = body.messages?.[0]?.content ?? "";
      if (body.tools !== undefined) {
        const hasToolResult = (body.messages ?? []).some((m) => (m as { role?: string }).role === "tool");
        if (!hasToolResult) {
          return toolReply([{ name: "search_todos", args: { keyword: "合約" } }], checkCodeOf(request));
        }
        return toolReply([finish("找到 0 件合約待辦。")], checkCodeOf(request));
      }
      if (system.includes("跟進狀態判斷器")) {
        return sseReply(request, JSON.stringify({ decision: "keep", dueDate: "", nextStep: "", basis: "", sources: [] }));
      }
      if (system.includes("信件判斷") || system.includes("isCustomer")) {
        return sseReply(request, JSON.stringify({ isCustomer: false, brandId: null, waitingForReply: false, summary: "" }));
      }
      if (system.includes("今天先追")) {
        return sseReply(request, JSON.stringify({ items: [] }));
      }
      return sseReply(request, planJson());
    });
    vi.stubGlobal("fetch", upstream.fetch);
    const app = createApp();
    const ws = WorkspaceId.trust(uniqueWorkspace("ws_switch"));
    const token = await tokenFor(ws);
    const bindings = { LLM_PROVIDER: "commandcode", COMMANDCODE_API_KEY: COMMANDCODE_KEY, OPENKODO_API_KEY: OPENKODO_KEY };

    // 1. 對話（含工具呼叫與收尾兩輪）
    const chatRes = await call(app, "POST", "/v1/chat/turns", {
      token,
      bindings,
      json: { requestId: "req_chat_cc", messages: [{ role: "CHAT_ROLE_USER", text: "查合約待辦" }] },
    });
    expect(chatRes.status).toBe(200);
    const chatReqs = upstream.requests.filter((req) => (JSON.parse(req.body ?? "{}") as { tools?: unknown }).tools !== undefined);
    expect(chatReqs.length).toBeGreaterThanOrEqual(2);
    expect(chatReqs[0]?.headers["commandcode-session-id"]).toBe(chatReqs[1]?.headers["commandcode-session-id"]);

    // 2. 草稿
    const draftRes = await call(app, "POST", "/v1/recordings/rec_cc_switch/draft", {
      token,
      bindings,
      json: draftRequestJson("林經理：總部這邊就能簽。", BRAND_QINGHE, { durationMs: 1, segmentCount: 1 }),
    });
    expect(draftRes.status).toBe(201);

    // 3. 讀信 & 跟進判斷
    const testEnv = { ...env, ...bindings };
    const mailOutcome = await createMailJudge(testEnv)(
      { senderEmail: "a@b.example", senderName: "Amy", subject: "問候", body: "你好", brands: [], contactBrandCount: 0, mailDate: "2026-12-29", mailId: "m1", followUpContext: "" },
      Date.now(),
    );
    expect(mailOutcome.ok).toBe(true);
    const followOutcome = await createFollowUpJudge(testEnv)(
      { today: "2026-12-29", brandId: "brand_1", dealId: "deal_1", sources: [] },
      Date.now(),
    );
    expect(followOutcome.ok).toBe(true);

    // 4. 早報（走真實 Durable Object alarm → runMorningBrief）
    vi.useFakeTimers({ toFake: ["Date"] });
    vi.setSystemTime(at("2030-03-09T12:00:00"));
    try {
      const briefContext = await setup();
      await briefContext.deal("山霧美業", "會員系統");
      const beforeBriefCount = upstream.requests.length;
      await overnight(briefContext);
      expect(upstream.requests.length).toBeGreaterThan(beforeBriefCount);
    } finally {
      vi.useRealTimers();
    }

    // 所有請求都打到 Command Code 且都帶不留存與對話識別標頭
    expect(upstream.requests.length).toBeGreaterThanOrEqual(6);
    for (const req of upstream.requests) {
      expect(req.url).toBe(COMMANDCODE_URL);
      expect(req.headers["x-cmd-zdr"]).toBe("1");
      expect(req.headers["commandcode-session-id"]).toBeTruthy();
    }
  });

  it("Command Code 缺金鑰或回 401/422/429：回現有失敗畫面、不改用 OpenKodo、資料不遺失", async () => {
    const app = createApp();
    const ws = uniqueWorkspace("ws_cc_err");
    const token = await tokenFor(ws);

    // 缺 COMMANDCODE_API_KEY（即使有 OPENKODO_API_KEY）→ 500 明確報錯、不打上游
    const noKeyUpstream = fakeUpstream(() => ({ status: 200, json: {} }));
    vi.stubGlobal("fetch", noKeyUpstream.fetch);
    const noKey = await call<{ error: { code: string; message: string } }>(app, "POST", "/v1/recordings/rec_cc_nokey/draft", {
      token,
      bindings: { LLM_PROVIDER: "commandcode", COMMANDCODE_API_KEY: "", OPENKODO_API_KEY: OPENKODO_KEY },
      json: draftRequestJson("重要逐字稿", BRAND_QINGHE, { durationMs: 1, segmentCount: 1 }),
    });
    expect(noKey.status).toBe(500);
    expect(noKey.body.error.message).toBe("伺服器設定錯誤：COMMANDCODE_API_KEY 未設定");
    expect(noKeyUpstream.requests).toHaveLength(0);

    // 401 → 500 明確報錯 COMMANDCODE_API_KEY、不轉送
    const badKeyUpstream = fakeUpstream(() => ({ status: 401, json: { error: "unauthorized" } }));
    vi.stubGlobal("fetch", badKeyUpstream.fetch);
    const badKey = await call<{ error: { code: string; message: string } }>(app, "POST", "/v1/recordings/rec_cc_401/draft", {
      token,
      bindings: { LLM_PROVIDER: "commandcode", COMMANDCODE_API_KEY: COMMANDCODE_KEY, OPENKODO_API_KEY: OPENKODO_KEY },
      json: draftRequestJson("重要逐字稿", BRAND_QINGHE, { durationMs: 1, segmentCount: 1 }),
    });
    expect(badKey.status).toBe(500);
    expect(badKey.body.error.message).toBe("伺服器設定錯誤：COMMANDCODE_API_KEY 或模型設定有誤");
    for (const req of badKeyUpstream.requests) expect(req.url).toBe(COMMANDCODE_URL);

    // 422（無法保證 ZDR）→ 400、不重試、不轉送 OpenKodo
    const zdrFailUpstream = fakeUpstream(() => ({ status: 422, json: { error: "zdr unavailable" } }));
    vi.stubGlobal("fetch", zdrFailUpstream.fetch);
    const zdrFail = await call<{ error: { code: string; message: string } }>(app, "POST", "/v1/recordings/rec_cc_422/draft", {
      token,
      bindings: { LLM_PROVIDER: "commandcode", COMMANDCODE_API_KEY: COMMANDCODE_KEY, OPENKODO_API_KEY: OPENKODO_KEY },
      json: draftRequestJson("重要逐字稿", BRAND_QINGHE, { durationMs: 1, segmentCount: 1 }),
    });
    expect(zdrFail.status).toBe(400);
    expect(zdrFail.body.error.code).toBe("bad_request");
    for (const req of zdrFailUpstream.requests) expect(req.url).toBe(COMMANDCODE_URL);

    // 429（額度用完）→ 現有 upstream_unavailable 502，不改用 OpenKodo
    const quotaUpstream = fakeUpstream(() => ({ status: 429, json: { error: "rate limit" } }));
    vi.stubGlobal("fetch", quotaUpstream.fetch);
    const quotaFail = await call<{ error: { code: string; message: string } }>(app, "POST", "/v1/recordings/rec_cc_429/draft", {
      token,
      bindings: { LLM_PROVIDER: "commandcode", COMMANDCODE_API_KEY: COMMANDCODE_KEY, OPENKODO_API_KEY: OPENKODO_KEY },
      json: draftRequestJson("重要逐字稿", BRAND_QINGHE, { durationMs: 1, segmentCount: 1 }),
    });
    expect(quotaFail.status).toBe(502);
    expect(quotaFail.body.error).toEqual({
      code: "upstream_unavailable",
      message: "摘要服務暫時不可用",
    });
    for (const req of quotaUpstream.requests) expect(req.url).toBe(COMMANDCODE_URL);

    // 讀信遇 429 回 unavailable，不丟錯、不改用 OpenKodo
    const mail429 = await createMailJudge(
      { ...env, LLM_PROVIDER: "commandcode", COMMANDCODE_API_KEY: COMMANDCODE_KEY, OPENKODO_API_KEY: OPENKODO_KEY },
    )(
      { senderEmail: "a@b.example", senderName: "Amy", subject: "問候", body: "你好", brands: [], contactBrandCount: 0, mailDate: "2026-12-29", mailId: "m429", followUpContext: "" },
      Date.now(),
    );
    expect(mail429).toEqual({ ok: false, failure: "unavailable" });

    // /healthz 顯示兩家 LLM 與各自 configured／active 狀態，且不含金鑰
    const health = await call<{
      providers: { kind: string; endpoint: string; provider?: string; active?: boolean; configured: boolean }[];
    }>(app, "GET", "/healthz", {
      bindings: { LLM_PROVIDER: "commandcode", COMMANDCODE_API_KEY: "", OPENKODO_API_KEY: OPENKODO_KEY },
    });
    expect(health.body.providers.find((p) => p.kind === "llm" && p.endpoint === "https://api.commandcode.ai/provider/v1")).toMatchObject({
      configured: false,
      active: true,
    });
    expect(health.body.providers.find((p) => p.kind === "llm" && p.endpoint === "https://api.openkodo.ai/v1")).toMatchObject({
      configured: true,
      active: false,
    });
    expect(JSON.stringify(health.body)).not.toContain(OPENKODO_KEY);
  });
});
