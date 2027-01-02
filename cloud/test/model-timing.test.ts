import { env, runInDurableObject } from "cloudflare:test";
import { afterEach, describe, expect, it, vi } from "vitest";

import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";

import { Ephemeral } from "../src/ephemeral";
import { BrandId, TraceId, WorkspaceId } from "../src/ids";
import { createFakeProviders } from "../src/providers/index";
import { createGeminiCallJudgementClient } from "../src/providers/callJudgement";
import { createOpenkodoLlmClient } from "../src/providers/openkodo";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import { echoed, fakeUpstream, TEST_CODE, type FakeReply } from "./fake-upstream";
import { BRAND_QINGHE, call, createDraft, makeApp, resetGlobalUsage, runWorkspaceAlarm, tokenFor, uniqueWorkspace, uploadSegments } from "./support";

const WORKSPACE = WorkspaceId.trust("ws_timing");
const TRACE = TraceId.trust("trace_timing_1");
const API_KEY = "test-openkodo-key-not-real";

function llmEndpoint(): ZdrEndpoint {
  const spec = whitelistedSpecs().find((candidate) => candidate.kind === "llm");
  if (spec === undefined) throw new Error("ZDR 白名單缺少 LLM endpoint");
  return ZdrEndpoint.approve(spec);
}

function openkodo(fetchImpl: typeof fetch, overrides: Record<string, unknown> = {}) {
  return createOpenkodoLlmClient(llmEndpoint(), {
    apiKey: API_KEY,
    fetch: fetchImpl,
    retryDelayMs: 1,
    random: () => TEST_CODE,
    ...overrides,
  });
}

function rewriteInput() {
  return {
    workspaceId: WORKSPACE,
    traceId: TRACE,
    letterId: "letter_1",
    field: "subject",
    paragraphIndex: 0,
    originalText: "原本的主旨",
    ask: 1,
  };
}

function delayedSse(parts: readonly { readonly atMs: number; readonly data: string }[]): typeof fetch {
  return (async () => {
    const encoder = new TextEncoder();
    const stream = new ReadableStream<Uint8Array>({
      start(controller) {
        for (const part of parts) {
          setTimeout(() => controller.enqueue(encoder.encode(part.data)), part.atMs);
        }
        const end = Math.max(0, ...parts.map((part) => part.atMs)) + 10;
        setTimeout(() => {
          try {
            controller.close();
          } catch {
            // 已取消
          }
        }, end);
      },
    });
    return new Response(stream, { status: 200, headers: { "content-type": "text/event-stream" } });
  }) as typeof fetch;
}

function eventsOf(logs: readonly string[], evt: string): Record<string, unknown>[] {
  return logs.flatMap((line) => {
    try {
      const value = JSON.parse(line) as Record<string, unknown>;
      return value["evt"] === evt ? [value] : [];
    } catch {
      return [];
    }
  });
}

async function capture<T>(run: () => Promise<T>): Promise<{ readonly result: T; readonly logs: string[] }> {
  const logs: string[] = [];
  const spy = vi.spyOn(console, "log").mockImplementation((line: unknown) => {
    logs.push(String(line));
  });
  try {
    const result = await run();
    return { result, logs };
  } finally {
    spy.mockRestore();
  }
}

afterEach(() => {
  vi.useRealTimers();
});

describe("每次模型呼叫記一筆（票 #511）", () => {
  it("成功：用途、模型、第一個字、總時間、用量、重用量、思考量、嘗試與結束原因", async () => {
    vi.useFakeTimers();
    const fetchImpl = delayedSse([
      {
        atMs: 100,
        data: `data: ${JSON.stringify({ choices: [{ delta: { content: '{"proposedText":"短",' } }] })}\n\n`,
      },
      {
        atMs: 200,
        data: `data: ${JSON.stringify({ choices: [{ delta: { content: `"ack":"${TEST_CODE}"}` }, finish_reason: "stop" }], usage: { prompt_tokens: 100, completion_tokens: 20, total_tokens: 120, prompt_cache_hit_tokens: 40, completion_tokens_details: { reasoning_tokens: 8 } } })}\n\n`,
      },
      { atMs: 210, data: "data: [DONE]\n\n" },
    ]);

    const promise = capture(() => openkodo(fetchImpl).rewrite(rewriteInput()));
    await vi.advanceTimersByTimeAsync(500);
    const { result, logs } = await promise;

    expect(result.ok).toBe(true);
    const calls = eventsOf(logs, "model_call");
    expect(calls).toHaveLength(1);
    expect(calls[0]).toEqual({
      evt: "model_call",
      traceId: "trace_timing_1",
      workspaceId: "ws_timing",
      purpose: "rewrite",
      model: "deepseek-v4.1-flash-1214",
      attempt: 1,
      firstTokenMs: 100,
      durationMs: expect.any(Number),
      inputTokens: 100,
      outputTokens: 20,
      totalTokens: 120,
      reusedTokens: 40,
      thinkingTokens: 8,
      endReason: "ok",
      finishReason: "stop",
    });
    expect(calls[0]?.["durationMs"]).toBeGreaterThanOrEqual(200);
    expect(calls[0]?.["durationMs"]).toBeLessThanOrEqual(250);
    expect(Object.keys(calls[0] ?? {}).sort()).toEqual(
      [
        "attempt",
        "durationMs",
        "endReason",
        "evt",
        "finishReason",
        "firstTokenMs",
        "inputTokens",
        "model",
        "outputTokens",
        "purpose",
        "reusedTokens",
        "thinkingTokens",
        "totalTokens",
        "traceId",
        "workspaceId",
      ].sort(),
    );
  });

  it("沒回報用量：用量欄位是 null，不是 0", async () => {
    const upstream = fakeUpstream((request) => ({
      sse: [
        `data: ${JSON.stringify({ choices: [{ delta: { content: echoed(JSON.stringify({ proposedText: "短" })) } }] })}\n\n`,
        "data: [DONE]\n\n",
      ],
    }));

    const { result, logs } = await capture(() => openkodo(upstream.fetch).rewrite(rewriteInput()));

    expect(result.ok).toBe(true);
    const calls = eventsOf(logs, "model_call");
    expect(calls).toHaveLength(1);
    expect(calls[0]).toMatchObject({
      attempt: 1,
      endReason: "ok",
      finishReason: null,
      inputTokens: null,
      outputTokens: null,
      totalTokens: null,
      reusedTokens: null,
      thinkingTokens: null,
    });
    expect(calls[0]?.["firstTokenMs"]).toEqual(expect.any(Number));
    expect(calls[0]?.["durationMs"]).toEqual(expect.any(Number));
  });

  it("供應商只回總量：輸入與輸出標未知，總量照實", async () => {
    const upstream = fakeUpstream((request) => ({
      sse: [
        `data: ${JSON.stringify({ choices: [{ delta: { content: echoed(JSON.stringify({ proposedText: "短" })) }, finish_reason: "stop" }], usage: { total_tokens: 77 } })}\n\n`,
        "data: [DONE]\n\n",
      ],
    }));

    const { logs } = await capture(() => openkodo(upstream.fetch).rewrite(rewriteInput()));

    expect(eventsOf(logs, "model_call")[0]).toMatchObject({
      inputTokens: null,
      outputTokens: null,
      totalTokens: 77,
      reusedTokens: null,
      thinkingTokens: null,
      finishReason: "stop",
    });
  });

  it("逾時：記 timeout，已收到的用量留著", async () => {
    vi.useFakeTimers();
    const upstream = fakeUpstream(() => ({
      sse: [
        `data: ${JSON.stringify({ choices: [{ delta: { content: '{"proposedText":"短"' } }], usage: { prompt_tokens: 10, completion_tokens: 4, total_tokens: 14, completion_tokens_details: { reasoning_tokens: 2 } } })}\n\n`,
      ],
      stall: true,
    }));

    const promise = capture(() => openkodo(upstream.fetch, { attempts: 1, idleTimeoutMs: 50 }).rewrite(rewriteInput()));
    await vi.advanceTimersByTimeAsync(500);
    const { result, logs } = await promise;

    expect(result.ok).toBe(false);
    const calls = eventsOf(logs, "model_call");
    expect(calls).toHaveLength(1);
    expect(calls[0]).toMatchObject({
      attempt: 1,
      endReason: "timeout",
      inputTokens: 10,
      outputTokens: 4,
      totalTokens: 14,
      thinkingTokens: 2,
    });
    expect(calls[0]?.["durationMs"]).toBeGreaterThanOrEqual(50);
    expect(calls[0]?.["durationMs"]).toBeLessThanOrEqual(60);
  });

  it("串流中途斷線：記 interrupted，一次嘗試一筆", async () => {
    vi.useFakeTimers();
    const encoder = new TextEncoder();
    const fetchImpl = (async () => {
      const stream = new ReadableStream<Uint8Array>({
        start(controller) {
          controller.enqueue(
            encoder.encode(
              `data: ${JSON.stringify({ choices: [{ delta: { content: '{"proposedText":"短"' } }] })}\n\n`,
            ),
          );
          setTimeout(() => controller.error(new Error("連線中斷")), 20);
        },
      });
      return new Response(stream, { status: 200, headers: { "content-type": "text/event-stream" } });
    }) as typeof fetch;

    const promise = capture(() => openkodo(fetchImpl, { attempts: 1 }).rewrite(rewriteInput()));
    await vi.advanceTimersByTimeAsync(100);
    const { result, logs } = await promise;

    expect(result.ok).toBe(false);
    const calls = eventsOf(logs, "model_call");
    expect(calls).toHaveLength(1);
    expect(calls[0]).toMatchObject({ attempt: 1, endReason: "interrupted" });
    expect(calls[0]?.["firstTokenMs"]).toEqual(0);
    expect(calls[0]?.["durationMs"]).toBeGreaterThanOrEqual(20);
  });

  it("重試：每次嘗試各記一筆，第一次失敗、第二次成功", async () => {
    const upstream = fakeUpstream((request, index): FakeReply => {
      if (index === 0) return { status: 500, json: { error: "temporary" } };
      return {
        sse: [
          `data: ${JSON.stringify({ choices: [{ delta: { content: echoed(JSON.stringify({ proposedText: "短" })) }, finish_reason: "stop" }], usage: { prompt_tokens: 30, completion_tokens: 6, total_tokens: 36 } })}\n\n`,
          "data: [DONE]\n\n",
        ],
      };
    });

    const { result, logs } = await capture(() =>
      openkodo(upstream.fetch, { attempts: 2 }).rewrite(rewriteInput()),
    );

    expect(result.ok).toBe(true);
    const calls = eventsOf(logs, "model_call");
    expect(calls).toHaveLength(2);
    expect(calls.map((event) => event["attempt"])).toEqual([1, 2]);
    expect(calls.map((event) => event["endReason"])).toEqual(["http_error", "ok"]);
    expect(calls[0]).toMatchObject({ inputTokens: null, outputTokens: null, firstTokenMs: null });
    expect(calls[1]).toMatchObject({ inputTokens: 30, outputTokens: 6, totalTokens: 36 });
    expect(upstream.requests).toHaveLength(2);
  });

  it("草稿同時送兩份：慢的那份被中止記 aborted，一次嘗試只記一筆", async () => {
    vi.useFakeTimers();
    const upstream = fakeUpstream((request, index) =>
      index === 0
        ? { trickleMs: 10_000 }
        : {
            sse: [
              `data: ${JSON.stringify({ choices: [{ delta: { content: echoed(JSON.stringify({ conclusion: "快的那份", points: [], pending: [], todos: [], letters: [], meddic: [] })) }, finish_reason: "stop" }], usage: { prompt_tokens: 100, completion_tokens: 20, total_tokens: 120 } })}\n\n`,
              "data: [DONE]\n\n",
            ],
            afterMs: 5_000,
          },
    );

    const promise = capture(() =>
      openkodo(upstream.fetch).draft({
        workspaceId: WORKSPACE,
        traceId: TRACE,
        brandId: BrandId.trust("brand_qinghe"),
        transcript: Ephemeral.seal([{ lineNo: 1, startMs: 0, endMs: 600_000, speaker: "林經理", text: "總部這邊就能簽。" }]),
        startedAt: new Date("2026-12-11T06:00:00.000Z"),
        timezone: "Asia/Taipei",
      }),
    );
    await vi.advanceTimersByTimeAsync(20_000);
    const { result, logs } = await promise;

    expect(result.ok).toBe(true);
    const calls = eventsOf(logs, "model_call");
    expect(calls).toHaveLength(2);
    expect(calls.map((event) => event["attempt"]).sort()).toEqual([1, 2]);
    expect(calls.map((event) => event["endReason"]).sort()).toEqual(["aborted", "ok"]);
    expect(calls.every((event) => event["purpose"] === "draft")).toBe(true);
  });

  it("聊天：使用者送出到第一個看得到的字與模型呼叫分開記", async () => {
    let clock = 10_000;
    const app = makeApp({
      now: () => clock,
      providers: createFakeProviders({
        llm: {
          chat: async () => {
            clock += 400;
            return { reply: "好的", actions: [] };
          },
        },
      }),
    });
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);

    const { result, logs } = await capture(() =>
      call(app, "POST", "/v1/chat/turns", {
        token,
        json: { request_id: "req_chat_timing", messages: [{ role: "CHAT_ROLE_USER", text: "你好" }] },
      }),
    );

    expect(result.status).toBe(200);
    const events = eventsOf(logs, "chat_timing");
    expect(events).toHaveLength(1);
    expect(events[0]).toEqual({
      evt: "chat_timing",
      traceId: result.headers.get("x-trace-id"),
      workspaceId: workspace,
      outcome: "ok",
      userSendToFirstVisibleMs: 400,
      totalMs: 400,
    });
    expect(logs.join("\n")).not.toContain("你好");
    expect(logs.join("\n")).not.toContain("好的");
  });

  it("聊天失敗：第一個看得到的字是 null，整次仍有記時間", async () => {
    let clock = 20_000;
    const app = makeApp({
      now: () => clock,
      providers: createFakeProviders({
        llm: {
          chat: async () => {
            clock += 250;
            return SummarizeFailure.UPSTREAM_UNAVAILABLE;
          },
        },
      }),
    });
    const token = await tokenFor(uniqueWorkspace());

    const { result, logs } = await capture(() =>
      call(app, "POST", "/v1/chat/turns", {
        token,
        json: { request_id: "req_chat_fail", messages: [{ role: "CHAT_ROLE_USER", text: "你好" }] },
      }),
    );

    expect(result.status).toBe(502);
    expect(eventsOf(logs, "chat_timing")[0]).toMatchObject({
      outcome: "failed",
      userSendToFirstVisibleMs: null,
      totalMs: 250,
    });
  });

  it("會後整理：音傳完到草稿好的各段時間，看得出卡在轉寫、排隊、模型還是寫入", async () => {
    await resetGlobalUsage();
    const workspace = uniqueWorkspace();
    const marker = "客戶說預算三百萬-不可外洩-511a";
    const app = makeApp({
      providers: createFakeProviders({
        stt: { transcript: marker },
        llm: { delayMs: 50 },
      }),
    });
    const token = await tokenFor(workspace);
    const recording = "rec_timing_meeting";
    const headers = {
      "x-recording-started-at": String(Date.parse("2026-12-11T06:00:00.000Z")),
      "x-timezone": "Asia/Taipei",
      "x-duration-ms": "1200000",
      "x-segment-count": "1",
      "x-brand-id": BRAND_QINGHE,
    };
    await uploadSegments(app, token, recording, 1, { headers });
    const uploadedAt = Date.now() - 5_000;
    await runInDurableObject(env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace)), (_instance, state) => {
      state.storage.sql.exec("UPDATE transcription_job SET audio_uploaded_at_ms = ? WHERE recording_id = ?", uploadedAt, recording);
    });

    const { logs } = await capture(() => runWorkspaceAlarm(workspace));

    const events = eventsOf(logs, "meeting_timing");
    expect(events).toHaveLength(1);
    const event = events[0] ?? {};
    expect(event).toMatchObject({
      evt: "meeting_timing",
      workspaceId: workspace,
      outcome: "ok",
      draftAttempt: 1,
    });
    expect(event["audioUploadedToTranscribedMs"]).toBeGreaterThanOrEqual(4_900);
    expect(event["transcribedToDraftStartMs"]).toBeGreaterThanOrEqual(0);
    expect(event["draftModelMs"]).toBeGreaterThanOrEqual(45);
    expect(event["draftWriteMs"]).toBeGreaterThanOrEqual(0);
    expect(event["audioUploadedToDraftReadyMs"]).toBeGreaterThanOrEqual(5_000);
    const written = logs.join("\n");
    expect(written).not.toContain(marker);
    expect(written).not.toContain(BRAND_QINGHE);
  });

  it("記錄失敗不影響原本功能：日誌丟錯時模型呼叫與聊天照常成功", async () => {
    const upstream = fakeUpstream((request) => ({
      sse: [
        `data: ${JSON.stringify({ choices: [{ delta: { content: echoed(JSON.stringify({ proposedText: "短" })) } }] })}\n\n`,
        "data: [DONE]\n\n",
      ],
    }));
    const spy = vi.spyOn(console, "log").mockImplementation(() => {
      throw new Error("log down");
    });
    try {
      const rewritten = await openkodo(upstream.fetch).rewrite(rewriteInput());
      expect(rewritten.ok).toBe(true);
      const app = makeApp({
        providers: createFakeProviders({ llm: { chat: () => ({ reply: "照常回覆", replyKind: "chat", actions: [] }) } }),
      });
      const response = await call(app, "POST", "/v1/chat/turns", {
        token: await tokenFor(uniqueWorkspace()),
        json: { request_id: "req_log_down", messages: [{ role: "CHAT_ROLE_USER", text: "你好" }] },
      });
      expect(response.status).toBe(200);
      expect((response.body as { reply?: string }).reply).toBe("照常回覆");
    } finally {
      spy.mockRestore();
    }
  });

  it("模型呼叫與會後整理紀錄不含內容、姓名、品牌、Email、電話或金鑰", async () => {
    await resetGlobalUsage();
    const secret = "sk-timing-secret-key-511";
    const content = "林經理說 lin@qinghe.example 電話 0912-345-678 品牌晴禾選品 結論不可外洩";
    const upstream = fakeUpstream((request) => ({
      sse: [
        `data: ${JSON.stringify({ choices: [{ delta: { content: echoed(JSON.stringify({ conclusion: content, points: [], pending: [], todos: [], letters: [], meddic: [] })) }, finish_reason: "stop" }], usage: { prompt_tokens: 10, completion_tokens: 5, total_tokens: 15 } })}\n\n`,
        "data: [DONE]\n\n",
      ],
    }));
    const app = makeApp({ providers: { ...createFakeProviders(), llm: openkodo(upstream.fetch, { apiKey: secret }) } });

    const token = await tokenFor(uniqueWorkspace());
    const { logs } = await capture(() => createDraft(app, token, "rec_timing_pii", BRAND_QINGHE, content));

    expect(eventsOf(logs, "model_call")).toHaveLength(2);
    const written = logs.join("\n");
    for (const forbidden of ["林經理", "lin@qinghe.example", "0912-345-678", "晴禾選品", "不可外洩", secret, "rec_timing_pii"]) {
      expect(written).not.toContain(forbidden);
    }
  });

  it("行程判斷（Gemini）重試：每次嘗試各記一筆，沒串流所以第一個字標未知", async () => {
    const spec = whitelistedSpecs().find((candidate) => candidate.kind === "call_judgement");
    if (spec === undefined) throw new Error("ZDR 白名單缺少判斷 endpoint");
    const upstream = fakeUpstream((_request, index): FakeReply =>
      index === 0
        ? { status: 500, json: { error: "temporary" } }
        : {
            json: {
              answers: { event_0: { type: "noul", noul: 0.9 } },
              usage: { total_tokens: 321, total_input_tokens: 321, total_output_tokens: 0 },
            },
          },
    );
    const client = createGeminiCallJudgementClient(ZdrEndpoint.approve(spec), {
      apiKey: "test-gemini-key-not-real",
      fetch: upstream.fetch,
      retryDelayMs: 1,
      attempts: 2,
    });

    const { result, logs } = await capture(() =>
      client.judgeEvents({
        workspaceId: WORKSPACE,
        traceId: TRACE,
        events: [{ occurrenceKey: "k", title: "虛構會議", startMs: 1, endMs: 2 }],
        examples: [],
      }),
    );

    expect(result.ok).toBe(true);
    const calls = eventsOf(logs, "model_call");
    expect(calls).toHaveLength(2);
    expect(calls.map((event) => event["attempt"])).toEqual([1, 2]);
    expect(calls.map((event) => event["endReason"])).toEqual(["http_error", "ok"]);
    expect(calls[0]).toMatchObject({
      purpose: "event_judgement",
      model: "gemini-decision-2",
      firstTokenMs: null,
      reusedTokens: null,
      thinkingTokens: null,
      inputTokens: null,
    });
    expect(calls[1]).toMatchObject({ inputTokens: 321, outputTokens: 0, totalTokens: 321 });
  });

  it.each([
    ["壞掉的 JSON", "{bad", "invalid_json"],
    ["沒抄核對碼", JSON.stringify({ proposedText: "短" }), "no_ack"],
  ] as const)("模型給了怪格式（%s）：記固定結束原因，一次嘗試一筆", async (_label, content, endReason) => {
    const upstream = fakeUpstream(() => ({
      sse: [
        `data: ${JSON.stringify({ choices: [{ delta: { content }, finish_reason: "stop" }] })}\n\n`,
        "data: [DONE]\n\n",
      ],
    }));

    const { result, logs } = await capture(() =>
      openkodo(upstream.fetch, { attempts: 1 }).rewrite(rewriteInput()),
    );

    expect(result.ok).toBe(false);
    const calls = eventsOf(logs, "model_call");
    expect(calls).toHaveLength(1);
    expect(calls[0]).toMatchObject({ attempt: 1, endReason, finishReason: "stop" });
    expect(calls[0]?.["firstTokenMs"]).toEqual(expect.any(Number));
  });

  it("轉寫階段包括等待最後一次輪詢結果", async () => {
    await resetGlobalUsage();
    const workspace = uniqueWorkspace();
    const app = makeApp({ providers: createFakeProviders({
      stt: { transcript: "明天開會", delayMs: 300 },
    }) });
    await uploadSegments(app, await tokenFor(workspace), "rec_poll_time", 1, {
      headers: { "x-segment-count": "1", "x-brand-id": BRAND_QINGHE },
    });
    const { logs } = await capture(() => runWorkspaceAlarm(workspace));
    const [event] = eventsOf(logs, "meeting_timing");
    expect(event?.["outcome"]).toBe("ok");
    expect(event?.["audioUploadedToTranscribedMs"]).toBeGreaterThanOrEqual(290);
  });

  it("第一個可送出的聊天回覆包括用量結算", async () => {
    let clock = 10_000;
    const app = makeApp({ now: () => clock, providers: createFakeProviders({ llm: {
      usage: { promptTokens: 2, completionTokens: 1, totalTokens: 3 },
      chat: () => { clock += 400; return { reply: "好的", actions: [] }; },
    } }) });
    const directory = {
      idFromName: () => "directory",
      get: () => ({
        spend: async () => ({ ok: true, day: "2026-12-28" }),
        settle: async () => { clock += 250; },
      }),
    } as unknown as typeof env.DIRECTORY;
    const token = await tokenFor(uniqueWorkspace());
    const { result, logs } = await capture(() => call(app, "POST", "/v1/chat/turns", {
      token, bindings: { DIRECTORY: directory },
      json: { request_id: "req_settle", messages: [{ role: "CHAT_ROLE_USER", text: "你好" }] },
    }));
    expect(result.status).toBe(200);
    expect(clock).toBe(10_650);
    expect(eventsOf(logs, "chat_timing")[0]).toMatchObject({
      userSendToFirstVisibleMs: 650, totalMs: 650,
    });
  });

  it("Gemini 只回輸入量時總量仍未知", async () => {
    const spec = whitelistedSpecs().find((candidate) => candidate.kind === "call_judgement");
    if (spec === undefined) throw new Error("ZDR 白名單缺少判斷 endpoint");
    const upstream = fakeUpstream(() => ({ json: {
      answers: { event_0: { type: "noul", noul: 0.9 } },
      usage: { total_input_tokens: 77 },
    } }));
    const client = createGeminiCallJudgementClient(ZdrEndpoint.approve(spec), {
      apiKey: "local-test", fetch: upstream.fetch,
    });
    const { logs } = await capture(() => client.judgeEvents({
      workspaceId: WORKSPACE, traceId: TRACE, examples: [],
      events: [{ occurrenceKey: "k", title: "會議", startMs: 1, endMs: 2 }],
    }));
    expect(eventsOf(logs, "model_call")[0]).toMatchObject({
      inputTokens: 77, outputTokens: null, totalTokens: null,
    });
  });
});
