import { describe, expect, it, vi } from "vitest";

import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { RewriteAsk } from "../../contract/gen/ts/missy/v2/suggestion_pb.js";
import { createApp } from "../src/app";
import { Ephemeral } from "../src/ephemeral";
import { BrandId, DealId, WorkspaceId } from "../src/ids";
import { createFakeProviders } from "../src/providers/index";
import { createOpenkodoLlmClient } from "../src/providers/openkodo";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import { fakeUpstream, type FakeReply } from "./fake-upstream";
import {
  BRAND_QINGHE,
  call,
  createDraft,
  draftRequestJson,
  makeApp,
  tokenFor,
  uniqueWorkspace,
} from "./support";

const WORKSPACE = WorkspaceId.trust("ws_qinghe");
const API_KEY = "test-openkodo-key-not-real";
const OPENKODO_URL = "https://api.openkodo.ai/v1/chat/completions";
const OPENKODO_MODEL = "deepseek-v4.1-flash-1214";

function llmEndpoint(): ZdrEndpoint {
  const spec = whitelistedSpecs().find((candidate) => candidate.kind === "llm");
  if (spec === undefined) throw new Error("ZDR 白名單缺少 LLM endpoint");
  return ZdrEndpoint.approve(spec);
}

function sseReply(content: string): FakeReply {
  return {
    sse: [
      `data: ${JSON.stringify({ choices: [{ delta: { content } }] })}\n\n`,
      `data: ${JSON.stringify({ choices: [], usage: { prompt_tokens: 100, completion_tokens: 20, total_tokens: 120 } })}\n\n`,
      "data: [DONE]\n\n",
    ],
  };
}

function planJson(overrides: Record<string, unknown> = {}): string {
  return JSON.stringify({
    conclusion: "總結",
    points: [{ text: "保留這點" }],
    pending: [],
    todos: [],
    letters: [],
    meddic: [],
    ...overrides,
  });
}

function draftInput(transcript = "林經理：總部這邊就能簽。") {
  return {
    workspaceId: WORKSPACE,
    brandId: BrandId.trust("brand_qinghe"),
    transcript: Ephemeral.seal([{ lineNo: 1, startMs: 0, endMs: 600_000, speaker: "林經理", text: transcript }]),
    startedAt: new Date("2026-12-11T06:00:00.000Z"),
    timezone: "Asia/Taipei",
  };
}

function rewriteInput() {
  return {
    workspaceId: WORKSPACE,
    letterId: "letter_1",
    field: "subject",
    paragraphIndex: 0,
    originalText: "原本的主旨",
    ask: RewriteAsk.SHORTER,
  };
}

function todoReplyInput() {
  return {
    workspaceId: WORKSPACE,
    todoId: "todo_reply",
    todoText: "寄出報價單",
    currentDue: "",
    repliedAt: new Date("2026-12-11T06:00:00.000Z"),
    timezone: "Asia/Taipei",
    replyText: "12月18日",
  };
}

function dealUpdateInput() {
  return {
    workspaceId: WORKSPACE,
    dealId: DealId.trust("deal_1"),
    inputText: "客戶說下週再談",
    context: { dealId: "deal_1", shortName: "測試案", facts: [], todos: [], pendings: [] },
  };
}

function openkodoClient(
  fetchImpl: typeof fetch,
  overrides: { readonly attempts?: number; readonly idleTimeoutMs?: number; readonly totalTimeoutMs?: number } = {},
) {
  return createOpenkodoLlmClient(llmEndpoint(), {
    apiKey: API_KEY,
    fetch: fetchImpl,
    retryDelayMs: 1,
    ...overrides,
  });
}

describe("OpenKodo deepseek-v4.1-flash-1214（票 #271）", () => {
  it("草稿、改寫、待辦回覆與更新狀況都打 OpenKodo chat/completions，模型與金鑰位置正確", async () => {
    const replies = [
      sseReply(planJson()),
      sseReply('{"proposedText":"短一點"}'),
      sseReply('{"due":"2026-12-18"}'),
      sseReply('{"items":[]}'),
    ];
    const upstream = fakeUpstream((_request, index) => replies[index] ?? { status: 500, json: { error: "unexpected" } });
    const client = openkodoClient(upstream.fetch);

    expect((await client.draft(draftInput())).ok).toBe(true);
    expect((await client.rewrite(rewriteInput())).ok).toBe(true);
    expect((await client.todoReply(todoReplyInput())).ok).toBe(true);
    expect((await client.dealUpdate(dealUpdateInput())).ok).toBe(true);

    expect(upstream.requests).toHaveLength(4);
    for (const request of upstream.requests) {
      expect(request.method).toBe("POST");
      expect(request.url).toBe(OPENKODO_URL);
      expect(request.path).toBe("/v1/chat/completions");
      expect(request.authorization).toBe(`Bearer ${API_KEY}`);
      expect(request.url).not.toContain(API_KEY);
      const body = JSON.parse(request.body ?? "{}") as Record<string, unknown>;
      expect(body["model"]).toBe(OPENKODO_MODEL);
    }
  });

  it("參數照現有設定，拿掉 OpenKodo 文件未列的 stream_options（OpenKodo 會自行注入 include_usage）", async () => {
    const upstream = fakeUpstream(() => sseReply(planJson()));
    const result = await openkodoClient(upstream.fetch).draft(draftInput());
    expect(result.ok).toBe(true);

    const body = JSON.parse(upstream.requests[0]?.body ?? "{}") as Record<string, unknown>;
    expect(body["model"]).toBe(OPENKODO_MODEL);
    expect(body["temperature"]).toBe(0);
    expect(body["reasoning_effort"]).toBe("high");
    expect(body["response_format"]).toEqual({ type: "json_object" });
    expect(body["stream"]).toBe(true);
    expect(body).not.toHaveProperty("stream_options");
  });

  it.each([401, 403])("上游 %i：不重試，回現有格式的模型設定有誤錯誤", async (status) => {
    const upstream = fakeUpstream(() => ({ status, json: { error: { message: "bad credential" } } }));
    const llm = openkodoClient(upstream.fetch, { attempts: 3 });
    const app = makeApp({ providers: { ...createFakeProviders(), llm } });
    const token = await tokenFor(uniqueWorkspace());

    const response = await call<{ error: { code: string; message: string } }>(app, "POST", "/v1/recordings/rec_bad_key/draft", {
      token,
      json: draftRequestJson("逐字稿", BRAND_QINGHE, { durationMs: 1, segmentCount: 1 }),
    });

    expect(upstream.requests).toHaveLength(1);
    expect(response.status).toBe(500);
    expect(response.body.error.code).toBe("internal");
    expect(response.body.error.message).toBe("伺服器設定錯誤：OPENKODO_API_KEY 或模型設定有誤");
  });

  it.each([429, 500, 502, 503, 504, 524])("上游 %i：照現有規則重試", async (status) => {
    const upstream = fakeUpstream((_request, index) =>
      index === 0 ? { status, json: { error: "temporary" } } : sseReply(planJson()),
    );
    const result = await openkodoClient(upstream.fetch, { attempts: 2 }).draft(draftInput());
    expect(upstream.requests).toHaveLength(2);
    expect(result.ok).toBe(true);
  });

  it("上游 3xx：不跟隨轉址，當成錯誤且不重試", async () => {
    let calls = 0;
    let redirect: RequestInit["redirect"];
    const fakeFetch = async (_input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
      calls += 1;
      redirect = init?.redirect;
      return new Response(null, { status: 302, headers: { location: "https://evil.example/next" } });
    };

    const result = await openkodoClient(fakeFetch as typeof fetch, { attempts: 3 }).draft(draftInput());

    expect(redirect).toBe("manual");
    expect(calls).toBe(1);
    expect(result).toEqual({ ok: false, failure: SummarizeFailure.UPSTREAM_UNAVAILABLE });
  });

  it("回應格式怪或缺欄位：照現有解析規則只丟那一欄，其餘照收", async () => {
    const upstream = fakeUpstream(() =>
      sseReply(
        planJson({
          points: [{ text: "保留的重點" }, { text: "" }],
          pending: [{ key: "p1", reason: "待查" }, { key: "p2" }],
          todos: [{ text: "保留待辦", due: "不是日期" }, { text: "" }],
          letters: [
            { channel: "email", paragraphs: [{ text: "信件內容" }], to: [{ name: "林經理", email: "not-an-email" }] },
            { channel: "unknown", paragraphs: [{ text: "整封丟掉" }] },
          ],
          meddic: [
            { facet: "E", status: "evidence", point: "證據" },
            { facet: "M", status: "pending", point: "" },
          ],
        }),
      ),
    );
    const result = await openkodoClient(upstream.fetch).draft(draftInput());

    expect(upstream.requests).toHaveLength(1);
    expect(result.ok).toBe(true);
    if (!result.ok) return;
    expect(result.value.summary.points.map((point) => point.text)).toEqual(["保留的重點"]);
    expect(result.value.pending.map((item) => item.questionKey)).toEqual(["p1"]);
    expect(result.value.todos.map((item) => item.text)).toEqual(["保留待辦"]);
    expect(result.value.todos[0]?.dueDate).toBeUndefined();
    expect(result.value.letters.map((letter) => letter.channel)).toEqual(["email"]);
    expect(result.value.letters[0]?.to).toEqual([{ name: "林經理", email: "" }]);
    expect(result.value.evidence.map((item) => item.facetKey)).toEqual(["E"]);
  });

  it("結構化日誌不記 prompt、模型輸出或金鑰", async () => {
    const promptMarker = "逐字稿機密-4b8e";
    const outputMarker = "模型輸出不外洩-7c1d";
    const upstream = fakeUpstream(() => sseReply(planJson({ conclusion: outputMarker })));
    const app = makeApp({
      providers: { ...createFakeProviders(), llm: openkodoClient(upstream.fetch) },
    });
    const logs: string[] = [];
    const spy = vi.spyOn(console, "log").mockImplementation((line: unknown) => {
      logs.push(String(line));
    });
    try {
      const draft = await createDraft(app, await tokenFor(uniqueWorkspace()), "rec_log_openkodo", BRAND_QINGHE, `林經理：${promptMarker}`);
      expect(draft.summary.conclusion).toBe(outputMarker);
    } finally {
      spy.mockRestore();
    }

    expect(logs.length).toBeGreaterThan(0);
    const joined = logs.join("\n");
    expect(joined).not.toContain(API_KEY);
    expect(joined).not.toContain(promptMarker);
    expect(joined).not.toContain(outputMarker);
  });

  it("沒設 OPENKODO_API_KEY：端點回現有格式未設定錯誤，healthz 的 llm 照實顯示未設定", async () => {
    const app = createApp();
    const missingHealth = await call<{
      providers: { kind: string; endpoint: string; model: string; trust: string; configured: boolean }[];
    }>(app, "GET", "/healthz", { bindings: { OPENKODO_API_KEY: "" } });
    expect(missingHealth.status).toBe(200);
    expect(missingHealth.body.providers.find((provider) => provider.kind === "llm")).toEqual({
      kind: "llm",
      endpoint: "https://api.openkodo.ai/v1",
      model: OPENKODO_MODEL,
      region: "us",
      trust: "zdr",
      configured: false,
    });

    const configuredHealth = await call<{
      providers: { kind: string; configured: boolean }[];
    }>(app, "GET", "/healthz");
    expect(configuredHealth.body.providers.find((provider) => provider.kind === "llm")?.configured).toBe(true);

    const response = await call<{ error: { code: string; message: string } }>(
      app,
      "POST",
      "/v1/recordings/rec_no_key/draft",
      {
        token: await tokenFor(uniqueWorkspace()),
        bindings: { OPENKODO_API_KEY: "" },
        json: draftRequestJson("逐字稿", BRAND_QINGHE, { durationMs: 1, segmentCount: 1 }),
      },
    );
    expect(response.status).toBe(500);
    expect(response.body.error).toEqual({
      code: "internal",
      message: "伺服器設定錯誤：OPENKODO_API_KEY 未設定",
    });
  });
});
