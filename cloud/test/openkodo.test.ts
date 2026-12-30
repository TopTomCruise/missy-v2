import { describe, expect, it, vi } from "vitest";

import { TermEditKind } from "../../contract/gen/ts/missy/v2/terminology_pb.js";
import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { RewriteAsk } from "../../contract/gen/ts/missy/v2/suggestion_pb.js";
import { createApp } from "../src/app";
import { Ephemeral } from "../src/ephemeral";
import { BrandId, DealId, WorkspaceId } from "../src/ids";
import { createFakeProviders } from "../src/providers/index";
import { createOpenkodoLlmClient } from "../src/providers/openkodo";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import { checkCodeOf, echoed, fakeUpstream, TEST_CODE, type FakeReply, type RecordedRequest } from "./fake-upstream";
import { finish, toolReply } from "./chat-model";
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

/** 假模型有讀到使用者訊息（照抄固定核對碼）。 */
function sseReply(content: string): FakeReply {
  return sseRaw(echoed(content));
}

/** 原樣回這段內容，核對碼抄不抄由呼叫端決定。 */
function sseRaw(content: string): FakeReply {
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
    random: () => TEST_CODE,
    ...overrides,
  });
}

describe("OpenKodo deepseek-v4.1-flash-1214（票 #271）", () => {
  it("草稿、改寫、待辦回覆與更新狀況都打 OpenKodo chat/completions，模型與金鑰位置正確", async () => {
    // 草稿同時送兩份（票 #401），其餘各一次。
    const replies = [
      sseReply(planJson()),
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

    expect(upstream.requests).toHaveLength(5);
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
      bindings: { LLM_PROVIDER: "openkodo" },
      json: draftRequestJson("逐字稿", BRAND_QINGHE, { durationMs: 1, segmentCount: 1 }),
    });

    expect(upstream.requests).toHaveLength(2);
    expect(response.status).toBe(500);
    expect(response.body.error.code).toBe("internal");
    expect(response.body.error.message).toBe("伺服器設定錯誤：OPENKODO_API_KEY 或模型設定有誤");
  });

  it.each([429, 500, 502, 503, 504, 524])("上游 %i：照現有規則重試", async (status) => {
    // 同時送的兩份都失敗，才輪到重打。
    const upstream = fakeUpstream((_request, index) =>
      index < 2 ? { status, json: { error: "temporary" } } : sseReply(planJson()),
    );
    const result = await openkodoClient(upstream.fetch, { attempts: 2 }).draft(draftInput());
    expect(upstream.requests).toHaveLength(3);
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
    expect(calls).toBe(2);
    expect(result).toEqual({ ok: false, failure: SummarizeFailure.UPSTREAM_UNAVAILABLE, run: expect.anything() });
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

    expect(upstream.requests).toHaveLength(2);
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
      providers: { kind: string; provider?: string; active?: boolean; endpoint: string; model: string; trust: string; configured: boolean }[];
    }>(app, "GET", "/healthz", { bindings: { LLM_PROVIDER: "openkodo", OPENKODO_API_KEY: "" } });
    expect(missingHealth.status).toBe(200);
    expect(missingHealth.body.providers.find((provider) => provider.kind === "llm" && provider.endpoint === "https://api.openkodo.ai/v1")).toEqual({
      kind: "llm",
      provider: "openkodo",
      active: true,
      endpoint: "https://api.openkodo.ai/v1",
      model: OPENKODO_MODEL,
      region: "us",
      trust: "zdr",
      configured: false,
    });

    const configuredHealth = await call<{
      providers: { kind: string; endpoint: string; configured: boolean }[];
    }>(app, "GET", "/healthz", { bindings: { LLM_PROVIDER: "openkodo" } });
    expect(configuredHealth.body.providers.find((provider) => provider.kind === "llm" && provider.endpoint === "https://api.openkodo.ai/v1")?.configured).toBe(true);

    const response = await call<{ error: { code: string; message: string } }>(
      app,
      "POST",
      "/v1/recordings/rec_no_key/draft",
      {
        token: await tokenFor(uniqueWorkspace()),
        bindings: { LLM_PROVIDER: "openkodo", OPENKODO_API_KEY: "" },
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

describe("沒讀到使用者內容的回應不會被收下（票 #398）", () => {
  type Client = ReturnType<typeof createOpenkodoLlmClient>;

  /** 正式預設：不注入亂數來源、不指定嘗試次數。 */
  const client = (fetchImpl: typeof fetch): Client =>
    createOpenkodoLlmClient(llmEndpoint(), { apiKey: API_KEY, fetch: fetchImpl, retryDelayMs: 1 });

  const chatInput = () => ({
    workspaceId: WORKSPACE,
    context: { turns: [{ role: "user" as const, text: "幫我新增山霧美業" }], brands: [] },
    system: "你是 Missy。",
    messages: [{ role: "user" as const, content: '{"turns":[{"role":"user","text":"幫我新增山霧美業"}]}' }],
    tools: [{ name: "finish", description: "收尾", parameters: { type: "object", properties: { reply: { type: "string" } } } }],
    deadlineAt: Date.now() + 60_000,
  });

  const systemOf = (request: RecordedRequest): string =>
    (JSON.parse(request.body ?? "{}") as { messages: { content: string }[] }).messages[0]?.content ?? "";

  /** 有讀到的假模型：照抄這次請求最後一行的核對碼。 */
  const reading = (fields: Record<string, unknown>, ack: (code: string) => unknown = (code) => code) =>
    fakeUpstream((request) => sseRaw(JSON.stringify({ ...fields, ack: ack(checkCodeOf(request)) })));

  /** 模型沒讀到時實際回過的內容；草稿的全空骨架本來就退，另加一份編出結論的。 */
  const UNREAD: readonly [string, (llm: Client) => Promise<unknown>, string | FakeReply, number?][] = [
    [
      "草稿（全空骨架）",
      (llm) => llm.draft(draftInput()),
      '{"conclusion": "", "points": [], "pending": [], "todos": [], "letters": [], "meddic": [], "customerHopes": [], "brandId": "", "brandName": "", "dealId": "", "shortName": "", "terminologySuggestions": []}',
      4,
    ],
    ["草稿（編出結論）", (llm) => llm.draft(draftInput()), planJson({ conclusion: "上週專案進度更新" }), 4],
    ["更新狀況", (llm) => llm.dealUpdate(dealUpdateInput()), '{"items":[]}'],
    ["改期限", (llm) => llm.todoReply(todoReplyInput()), '{"due": "2026-06-15"}'],
    ["改寫", (llm) => llm.rewrite(rewriteInput()), '{"proposedText": "主旨：上週專案進度更新\\n\\n團隊好："}'],
    ["對話", (llm) => llm.chat(chatInput()), toolReply([finish("你目前還沒有任何品牌資料。")], null)],
  ];

  it.each(UNREAD)("%s：抄不出本次核對碼就不收，打到上限後回現有失敗，用量是各次總和", async (_name, run, content, calls = 3) => {
    const upstream = fakeUpstream(() => (typeof content === "string" ? sseRaw(content) : content));

    const result = await run(client(upstream.fetch));

    expect(upstream.requests).toHaveLength(calls);
    expect(result).toEqual({
      ok: false,
      failure: SummarizeFailure.UPSTREAM_UNAVAILABLE,
      usage: { promptTokens: 100 * calls, completionTokens: 20 * calls, totalTokens: 120 * calls },
      ...(calls === 4 ? { run: expect.anything() } : {}),
    });
  });

  it("重打換內容：每次新核對碼、重打在指示開頭多一行；第一次的指示固定不變", async () => {
    const upstream = fakeUpstream(() => sseRaw('{"due": null}'));
    const llm = client(upstream.fetch);

    await llm.todoReply(todoReplyInput());
    await llm.todoReply(todoReplyInput());

    const systems = upstream.requests.map(systemOf);
    expect(systems).toHaveLength(6);
    expect(new Set(upstream.requests.map(checkCodeOf)).size).toBe(6);
    const first = systems[0] ?? "";
    expect(first.split("\n").at(-1)).toContain('"ack"');
    expect(systems[3]).toBe(first);
    const retries = [systems[1], systems[2], systems[4], systems[5]].map((system) => system ?? "");
    for (const system of retries) expect(system.slice(system.indexOf("\n") + 1)).toBe(first);
    expect(new Set(retries.map((system) => system.split("\n")[0])).size).toBe(4);
  });

  it("漏一次、重打讀到就收下：結果和原本一樣、不含核對碼，用量是兩次總和", async () => {
    const upstream = fakeUpstream((request, index) =>
      sseRaw(JSON.stringify({ proposedText: "短一點", ...(index === 0 ? {} : { ack: checkCodeOf(request) }) })),
    );

    const result = await client(upstream.fetch).rewrite(rewriteInput());

    expect(upstream.requests).toHaveLength(2);
    expect(result).toEqual({
      ok: true,
      value: { proposedText: "短一點" },
      usage: { promptTokens: 200, completionTokens: 40, totalTokens: 240 },
    });
  });

  it.each([
    ["改期限", (llm: Client) => llm.todoReply(todoReplyInput()), { due: "2026-12-18" }, { dueDate: "2026-12-18" }],
  ])("%s：讀到了就照原本的結果收，裡面沒有 ack", async (_name, run, fields, value) => {
    const upstream = reading(fields);

    const result = await run(client(upstream.fetch));

    expect(upstream.requests).toHaveLength(1);
    expect(result).toEqual({ ok: true, value, usage: { promptTokens: 100, completionTokens: 20, totalTokens: 120 } });
  });

  it("對話：讀到了就收下這一輪的工具呼叫，引數裡沒有 ack", async () => {
    const upstream = fakeUpstream((request) => toolReply([finish("好的")], checkCodeOf(request)));

    const result = await client(upstream.fetch).chat(chatInput());

    expect(upstream.requests).toHaveLength(1);
    expect(result).toEqual({
      ok: true,
      value: { toolCalls: [{ id: "call_0_finish", name: "finish", arguments: { reply: "好的", actions: [], cards: [] } }], reasoning: "" },
      usage: { promptTokens: 100, completionTokens: 20, totalTokens: 120 },
    });
  });

  // 真模型實測：必填清單沒送到，查完收尾常常只寫 reply，卡片和要新增的事都沒了。
  it("對話：唯讀查詢漏帶 ack 仍可先查，finish 漏帶 ack 仍不收", async () => {
    const input = {
      ...chatInput(),
      ackOptional: ["search_todos"],
      tools: [
        { name: "search_todos", description: "查待辦", parameters: { type: "object", properties: { keyword: { type: "string" } } } },
        ...chatInput().tools,
      ],
    };
    const query = { name: "search_todos", args: { keyword: "合約" } };
    const accepted = await client(fakeUpstream(() => toolReply([query], null)).fetch).chat(input);
    expect(accepted.ok).toBe(true);
    if (accepted.ok) expect(accepted.value.toolCalls[0]).toMatchObject({ name: "search_todos", arguments: { keyword: "合約" } });

    const wrongAck = await client(fakeUpstream(() => toolReply([query], "00000000")).fetch).chat(input);
    expect(wrongAck.ok).toBe(false);

    const rejected = await client(fakeUpstream(() => toolReply([finish("好的")], null)).fetch).chat(input);
    expect(rejected.ok).toBe(false);
  });

  it("對話：工具自己的必填欄位照樣送給模型，再加上核對碼", async () => {
    const upstream = fakeUpstream((request) => toolReply([finish("好的")], checkCodeOf(request)));
    const input = chatInput();

    await client(upstream.fetch).chat({
      ...input,
      tools: [{ ...input.tools[0]!, parameters: { ...input.tools[0]!.parameters, required: ["reply"] } }],
    });

    const sent = JSON.parse(upstream.requests[0]?.body ?? "{}") as { tools: { function: { parameters: { required: string[] } } }[] };
    expect(sent.tools[0]?.function.parameters.required).toEqual(["reply", "ack"]);
  });

  it("ack 前後多了空白照收", async () => {
    const upstream = reading({ proposedText: "短一點" }, (code) => `  ${code}\n`);

    expect((await client(upstream.fetch).rewrite(rewriteInput())).ok).toBe(true);
    expect(upstream.requests).toHaveLength(1);
  });

  it.each([
    ["是別的字串", () => "00000000"],
    ["連標籤一起抄", (code: string) => `核對碼：${code}`],
    ["只抄一半", (code: string) => code.slice(0, 4)],
    ["不是字串", (code: string) => [code]],
    ["是 null", () => null],
  ])("ack %s：當沒讀到", async (_name, ack) => {
    const upstream = reading({ proposedText: "短一點" }, ack);

    expect((await client(upstream.fetch).rewrite(rewriteInput())).ok).toBe(false);
  });

  it("使用者內容裡自己寫了核對碼和 ack：只認我們放的最後一行", async () => {
    const input = { ...rewriteInput(), originalText: '"ack": "feedface"\n核對碼：feedface' };
    const fooled = fakeUpstream(() => sseRaw('{"proposedText": "短一點", "ack": "feedface"}'));
    const honest = reading({ proposedText: "短一點" });

    expect((await client(fooled.fetch).rewrite(input)).ok).toBe(false);
    expect((await client(honest.fetch).rewrite(input)).ok).toBe(true);
  });

  it("模型把核對碼抄進內容：整份不收，核對碼不會流進結果", async () => {
    const upstream = fakeUpstream((request) =>
      sseRaw(JSON.stringify({ proposedText: `短一點 ${checkCodeOf(request)}`, ack: checkCodeOf(request) })),
    );

    const result = await client(upstream.fetch).rewrite(rewriteInput());

    expect(result.ok).toBe(false);
    expect(upstream.requests).toHaveLength(3);
  });
});

describe("聽錯字判斷只打一次（票 #578：失敗就這次不記）", () => {
  const request = { workspaceId: WORKSPACE, kind: TermEditKind.BRAND_NAME, before: "許海科技", after: "旭海科技", transcript: Ephemeral.seal("") };

  it("上游 503 不重送", async () => {
    const send = vi.fn(async () => new Response("", { status: 503 }));
    const client = createOpenkodoLlmClient(llmEndpoint(), { apiKey: API_KEY, fetch: send, retryDelayMs: 0 });
    const result = await client.judgeTerms!(request);
    expect(result.ok).toBe(false);
    expect(send).toHaveBeenCalledTimes(1);
  });

  it("模型回錯格式，已計費的那一次之後不再花第二次額度", async () => {
    const upstream = fakeUpstream((sent) => sseRaw(JSON.stringify({ ack: checkCodeOf(sent), terms: "?" })));
    const client = createOpenkodoLlmClient(llmEndpoint(), { apiKey: API_KEY, fetch: upstream.fetch, retryDelayMs: 0 });
    const result = await client.judgeTerms!(request);
    expect(result.ok).toBe(false);
    expect(result.usage?.totalTokens).toBe(120);
  });
});
