import { beforeEach, describe, expect, it } from "vitest";

import type { Env } from "../src/env";
import { Ephemeral } from "../src/ephemeral";
import { FIXED_DRAFT_PLAN } from "../src/providers/llm";
import { createFakeProviders } from "../src/providers/index";
import { createSonioxSttClient, NO_CLEANUP, type SttClient } from "../src/providers/stt";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import { fakeUpstream, type FakeReply, type RecordedRequest } from "./fake-upstream";

import {
  BRAND_QINGHE,
  call,
  createDraft,
  DEVICE_A,
  draftRequestJson,
  letterOfChannel,
  makeApp,
  quotaDays,
  quotaUsage,
  resetGlobalUsage,
  runWorkspaceAlarm,
  tokenFor,
  uniqueWorkspace,
  wavBytes,
  type DraftJson,
} from "./support";

const RECORDING = "rec_qinghe_20261211";
const MINUTE = 60_000;

function sonioxEndpoint(): ZdrEndpoint {
  const spec = whitelistedSpecs().find((candidate) => candidate.kind === "stt");
  if (!spec) throw new Error("白名單缺少 STT");
  return ZdrEndpoint.approve(spec);
}

function sonioxReplies(request: RecordedRequest): FakeReply {
  if (request.method === "POST" && request.path === "/v1/files") return { json: { id: "file_quota" } };
  if (request.method === "POST" && request.path === "/v1/transcriptions") return { json: { id: "tr_quota" } };
  if (request.method === "GET" && request.path === "/v1/transcriptions/tr_quota") {
    return { json: { status: "completed", audio_duration_ms: 300_000 } };
  }
  if (request.method === "GET" && request.path === "/v1/transcriptions/tr_quota/transcript") {
    return { json: { text: "配額測試逐字稿" } };
  }
  if (request.method === "DELETE") return { status: 204 };
  return { status: 404, json: {} };
}

function appWithSoniox(fetchImpl: typeof fetch) {
  return makeApp({
    providers: {
      stt: createSonioxSttClient(sonioxEndpoint(), {
        apiKey: "test-soniox-key-not-real",
        fetch: fetchImpl,
        pollIntervalMs: 1,
        retryDelayMs: 1,
      }),
      llm: createFakeProviders().llm,
      judgement: createFakeProviders().judgement,
    },
  });
}

function segment(
  app: ReturnType<typeof makeApp>,
  token: string,
  recording: string,
  index: number,
  startMs: number,
  endMs: number,
  bindings: Partial<Env>,
) {
  return call<{ error: { code: string; details: { kind: string; limit: number; used: number; resetsAt: string } } }>(
    app,
    "PUT",
    `/v1/recordings/${recording}/segments/${index}`,
    {
      token,
      bindings,
      raw: new Uint8Array([index + 1, 2, 3]),
      headers: {
        "x-recording-started-at": "1797000000000",
        "x-local-digest": `sha256_quota_${index}`,
        "x-segment-start-ms": String(startMs),
        "x-segment-end-ms": String(endMs),
      },
    },
  );
}

describe("全域每日上限（不是每 workspace）", () => {
  beforeEach(resetGlobalUsage);

  it("音訊分鐘跨 workspace 累計：A 用完之後，B 也被擋", async () => {
    const app = makeApp();
    const workspaceA = uniqueWorkspace();
    const tokenA = await tokenFor(workspaceA);
    const tokenB = await tokenFor(uniqueWorkspace());
    const bindings = { AUDIO_MINUTES_PER_DAY: "10" };

    const first = await segment(app, tokenA, "rec_quota_a", 0, 0, 10 * MINUTE, bindings);
    expect(first.status).toBe(202);
    await runWorkspaceAlarm(workspaceA);
    expect((await quotaUsage()).audioMs).toBe(10 * MINUTE);

    const blocked = await segment(app, tokenB, "rec_quota_b", 0, 0, 10 * MINUTE, bindings);
    expect(blocked.status).toBe(429);
    expect(blocked.body.error.code).toBe("quota_exceeded");
    expect(blocked.body.error.details).toMatchObject({ kind: "audio_minutes", limit: 10 * MINUTE, used: 10 * MINUTE });
    expect(blocked.body.error.details.resetsAt).toMatch(/T00:00:00\.000Z$/);
    // 被擋下的請求不扣額度。
    expect((await quotaUsage()).audioMs).toBe(10 * MINUTE);
  });

  it("LLM token 跨 workspace 累計：A 用過的額度 B 也算", async () => {
    const app = makeApp();
    const tokenA = await tokenFor(uniqueWorkspace());
    const tokenB = await tokenFor(uniqueWorkspace());
    const bindings = { LLM_TOKENS_PER_DAY: "15000" };
    const transcript = (count: number) => "字".repeat(count);
    const draft = (token: string, recording: string) =>
      call<DraftJson & { error: { code: string; details: { kind: string; used: number } } }>(
        app,
        "POST",
        `/v1/recordings/${recording}/draft`,
        {
          token,
          bindings,
          json: draftRequestJson(transcript(4000), BRAND_QINGHE, { durationMs: 1, segmentCount: 1 }),
        },
      );

    // 新制預留約 0.7 token／字＋10k 輸出；4000 字兩人各一次就超過 15000。
    const first = await draft(tokenA, "rec_token_a");
    expect(first.status).toBe(201);
    const used = (await quotaUsage()).tokens;
    expect(used).toBeGreaterThan(10_000);
    const blocked = await draft(tokenB, "rec_token_b");
    expect(blocked.status).toBe(429);
    expect(blocked.body.error.details).toMatchObject({ kind: "llm_tokens", used });
    expect((await quotaUsage()).tokens).toBe(used);
  });

  it("上游回報 usage 後以實際 token 結算，跨午夜仍記回預留當天", async () => {
    await resetGlobalUsage();
    let nowMs = Date.parse("2026-12-11T23:59:59Z");
    const providers = createFakeProviders();
    const app = makeApp({
      now: () => nowMs,
      providers: {
        stt: providers.stt,
        llm: {
          async draft() {
            nowMs = Date.parse("2026-12-12T00:00:01Z");
            return { ok: true, value: FIXED_DRAFT_PLAN, usage: { promptTokens: 1, completionTokens: 2, totalTokens: 3 } };
          },
          rewrite: providers.llm.rewrite,
          todoReply: providers.llm.todoReply,
          dealUpdate: providers.llm.dealUpdate,
          brandImport: providers.llm.brandImport,
          importOpportunities: providers.llm.importOpportunities,
          chat: providers.llm.chat,
        },
        judgement: providers.judgement,
      },
    });
    const ttlSeconds = Math.max(3600, Math.floor(Date.parse("2027-01-01") / 1000) - Math.floor(Date.now() / 1000));
    const token = await tokenFor(uniqueWorkspace(), DEVICE_A, ttlSeconds);
    const response = await call<DraftJson>(app, "POST", "/v1/recordings/rec_token_midnight/draft", {
      token,
      bindings: { LLM_TOKENS_PER_DAY: "1000000" },
      json: draftRequestJson("逐字稿", BRAND_QINGHE, { durationMs: 1, segmentCount: 1 }),
    });

    expect(response.status).toBe(201);
    const days = await quotaDays();
    expect(days).toHaveLength(1);
    expect(days[0]?.day).toBe("2026-12-11");
    expect(days[0]?.tokens).toBe(3);
  });

  it("rewrite 也用上游 usage 結算，不再固定只留舊估算", async () => {
    await resetGlobalUsage();
    const app = makeApp({
      providers: createFakeProviders({
        llm: { usage: { promptTokens: 1, completionTokens: 2, totalTokens: 3 } },
      }),
    });
    const token = await tokenFor(uniqueWorkspace());
    const draft = await createDraft(app, token, "rec_rewrite_usage");
    await resetGlobalUsage();
    const letter = letterOfChannel(draft, "EMAIL");

    const response = await call(app, "POST", `/v1/letters/${letter.letterId}/rewrite`, {
      token,
      json: { field: "subject", ask: "shorter" },
    });

    expect(response.status).toBe(201);
    expect((await quotaUsage()).tokens).toBe(3);
  });

  it("rewrite 用 0.7 token／字＋10k 預留，超過上限先回 429", async () => {
    const app = makeApp();
    const token = await tokenFor(uniqueWorkspace());
    const draft = await createDraft(app, token, "rec_rewrite_reserve");
    await resetGlobalUsage();
    const letter = letterOfChannel(draft, "EMAIL");

    const blocked = await call<{ error: { code: string; details: { kind: string } } }>(
      app,
      "POST",
      `/v1/letters/${letter.letterId}/rewrite`,
      { token, bindings: { LLM_TOKENS_PER_DAY: "10000" }, json: { field: "subject", ask: "shorter" } },
    );

    expect(blocked.status).toBe(429);
    expect(blocked.body.error.code).toBe("quota_exceeded");
    expect(blocked.body.error.details.kind).toBe("llm_tokens");
  });

  it("待辦回覆也預留與結算，重放不再花額度", async () => {
    await resetGlobalUsage();
    const app = makeApp({
      providers: createFakeProviders({
        llm: { usage: { promptTokens: 1, completionTokens: 2, totalTokens: 3 } },
      }),
    });
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const draft = await createDraft(app, token, "rec_todo_reply_quota");
    const todo = draft.todos[0];
    if (!todo) throw new Error("草稿沒有待辦");
    await resetGlobalUsage();
    const body = {
      mutation: {
        workspace_id: workspace,
        client_mutation_id: "cm_todo_reply_quota",
        entity_id: todo.todoId,
        base_revision: todo.revision,
      },
      kind: "TODO_ACTION_KIND_REPLY",
      reply_text: "2026-12-14",
    };

    const first = await call(app, "POST", `/v1/todos/${todo.todoId}/actions`, { token, json: body });
    expect(first.status).toBe(200);
    expect((await quotaUsage()).tokens).toBe(3);
    const replay = await call(app, "POST", `/v1/todos/${todo.todoId}/actions`, { token, json: body });
    expect(replay.status).toBe(200);
    // 重放先查到回執，不再呼叫模型，也就不能再預留或結算一次。
    expect((await quotaUsage()).tokens).toBe(3);
  });

  it("待辦回覆的預留也擋得住：上限不夠就先回 429，不呼叫模型", async () => {
    await resetGlobalUsage();
    let calls = 0;
    const app = makeApp({
      providers: createFakeProviders({
        llm: {
          todoReply: () => {
            calls += 1;
            return { dueDate: "2026-12-14" };
          },
        },
      }),
    });
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const draft = await createDraft(app, token, "rec_todo_reply_quota_block");
    const todo = draft.todos[0];
    if (!todo) throw new Error("草稿沒有待辦");

    const blocked = await call<{ error: { code: string; details: { kind: string } } }>(
      app,
      "POST",
      `/v1/todos/${todo.todoId}/actions`,
      {
        token,
        bindings: { LLM_TOKENS_PER_DAY: "10000" },
        json: {
          mutation: {
            workspace_id: workspace,
            client_mutation_id: "cm_todo_reply_quota_block",
            entity_id: todo.todoId,
            base_revision: todo.revision,
          },
          kind: "TODO_ACTION_KIND_REPLY",
          reply_text: "2026-12-14",
        },
      },
    );

    expect(blocked.status).toBe(429);
    expect(blocked.body.error.code).toBe("quota_exceeded");
    expect(blocked.body.error.details.kind).toBe("llm_tokens");
    expect(calls).toBe(0);
  });

  it("跨日重新計算：同一個測試裡換日就換一份額度", async () => {
    const dayOne = makeApp({ now: () => Date.parse("2026-12-11T23:00:00Z") });
    const dayTwo = makeApp({ now: () => Date.parse("2026-12-12T01:00:00Z") });
    // app 的 now 固定在 2026-12，token 的有效期要涵蓋它（不是執行測試當下的時鐘）。
    const ttlSeconds = Math.max(3600, Math.floor(Date.parse("2027-01-01") / 1000) - Math.floor(Date.now() / 1000));
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace, DEVICE_A, ttlSeconds);
    const bindings = { AUDIO_MINUTES_PER_DAY: "10" };

    expect((await segment(dayOne, token, "rec_day_1", 0, 0, 10 * MINUTE, bindings)).status).toBe(202);
    await runWorkspaceAlarm(workspace);
    expect((await segment(dayOne, token, "rec_day_1", 1, 10 * MINUTE, 20 * MINUTE, bindings)).status).toBe(429);
    // UTC 跨日後是新的那一天，額度重新開始。
    expect((await segment(dayTwo, token, "rec_day_2", 0, 0, 10 * MINUTE, bindings)).status).toBe(202);
  });

  it("跨午夜結算仍記在預留當天的日桶", async () => {
    await resetGlobalUsage();
    let nowMs = Date.parse("2026-12-11T23:59:59Z");
    const stt: SttClient = {
      async transcribe() {
        return { ok: false, failure: 2, audioMs: null, cleanup: NO_CLEANUP };
      },
      async submit() {
        return { ok: true, transcriptionId: "tr_midnight", fileId: "file_midnight", cleanup: NO_CLEANUP };
      },
      async poll() {
        // 預留發生在 23:59:59；上游回報時已跨到隔天 00:00:01。
        nowMs = Date.parse("2026-12-12T00:00:01Z");
        return {
          kind: "completed",
          text: Ephemeral.seal("跨午夜測試逐字稿"),
          segments: Ephemeral.seal([]),
          audioMs: 120_000,
          cleanup: { transcription: "deleted", file: "deleted", attempts: 2, pendingTranscriptionId: null, pendingFileId: null },
        };
      },
      async discard() {
        return NO_CLEANUP;
      },
    };
    const app = makeApp({ now: () => nowMs, providers: { stt, llm: createFakeProviders().llm, judgement: createFakeProviders().judgement } });
    const ttlSeconds = Math.max(3600, Math.floor(Date.parse("2027-01-01") / 1000) - Math.floor(Date.now() / 1000));
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace, DEVICE_A, ttlSeconds);

    const response = await call(app, "PUT", "/v1/recordings/rec_quota_midnight/segments/0", {
      token,
      bindings: { AUDIO_MINUTES_PER_DAY: "10" },
      raw: new Uint8Array([1, 2, 3]),
      headers: {
        "x-recording-started-at": "1797000000000",
        "x-local-digest": "sha256_quota_midnight",
        "x-segment-start-ms": "0",
        "x-segment-end-ms": "120000",
        // 宣告 2 段但只送 1 段：保持 ACTIVE 不出稿，這條只驗音訊配額跨午夜結算。
        "x-segment-count": "2",
      },
    });

    expect(response.status).toBe(202);
    await runWorkspaceAlarm(workspace);
    // 舊日由 6 ms 預留結算成 120 秒；新日不因結算而多出一筆。
    expect(await quotaDays()).toEqual([{ day: "2026-12-11", audioMs: 120_000, tokens: 0 }]);
  });

  it("配額不信任客戶端時間：先依位元組上界擋，取回後用實際長度結算", async () => {
    await resetGlobalUsage();
    const upstream = fakeUpstream(sonioxReplies);
    const app = appWithSoniox(upstream.fetch);
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const headers = {
      "x-recording-started-at": "1797000000000",
      "x-local-digest": "sha256_quota_untrusted",
      "x-segment-start-ms": "0",
      // 客戶端聲稱只有 1 ms；實際位元組數與上游回報都不是這個數字。
      "x-segment-end-ms": "1",
    };

    const blocked = await call<{ error: { code: string } }>(app, "PUT", "/v1/recordings/rec_quota_reserve/segments/0", {
      token,
      bindings: { AUDIO_MINUTES_PER_DAY: "1" },
      raw: new Uint8Array(300_000),
      headers,
    });
    expect(blocked.status).toBe(429);
    expect(upstream.requests.length).toBe(0);

    await resetGlobalUsage();
    const settled = await call(app, "PUT", "/v1/recordings/rec_quota_settle/segments/0", {
      token,
      bindings: { AUDIO_MINUTES_PER_DAY: "10" },
      raw: new Uint8Array([1, 2, 3]),
      headers: { ...headers, "x-local-digest": "sha256_quota_settle" },
    });
    expect(settled.status).toBe(202);
    await runWorkspaceAlarm(workspace);
    // Soniox 回報 5 分鐘，不是客戶端說的 1 ms。
    expect((await quotaUsage()).audioMs).toBe(300_000);
  });

  it("分段索引在外呼前就擋下", async () => {
    const upstream = fakeUpstream(sonioxReplies);
    const app = appWithSoniox(upstream.fetch);
    const token = await tokenFor(uniqueWorkspace());

    const result = await call<{ error: { code: string } }>(app, "PUT", "/v1/recordings/rec_quota_index/segments/49", {
      token,
      raw: new Uint8Array([1, 2, 3]),
      headers: {
        "x-recording-started-at": "1797000000000",
        "x-local-digest": "sha256_quota_index",
        "x-segment-start-ms": "0",
        "x-segment-end-ms": "1000",
      },
    });

    expect(result.status).toBe(400);
    expect(upstream.requests.length).toBe(0);
  });

  it("/healthz 只公布白名單與信任等級，不含金鑰", async () => {
    const app = makeApp();
    const health = await call<{ ok: boolean; providers: { kind: string; trust: string; model: string }[] }>(
      app,
      "GET",
      "/healthz",
    );
    expect(health.status).toBe(200);
    expect(health.body.ok).toBe(true);
    expect(health.body.providers).toEqual(
      expect.arrayContaining([
        expect.objectContaining({ kind: "stt", trust: "zdr", model: "stt-async-v6" }),
        expect.objectContaining({ kind: "llm", trust: "zdr", model: "deepseek-v4.1-flash-1214" }),
        expect.objectContaining({ kind: "call_judgement", trust: "owner-accepted-risk", model: "gemini-decision-2" }),
      ]),
    );
    const raw = JSON.stringify(health.body);
    expect(raw).not.toContain("SONIOX_API_KEY");
    expect(raw).not.toContain("OPENKODO_API_KEY");
    expect(raw).not.toContain("COMMANDCODE_API_KEY");
    expect(raw).not.toContain("GEMINI_API_KEY");
  });

  it("通話判斷額度用完：回現有 quota_exceeded 429，不叫模型也不扣額度", async () => {
    let calls = 0;
    const app = makeApp({
      providers: createFakeProviders({
        judgement: {
          judge: () => {
            calls += 1;
            return "business";
          },
          usage: { promptTokens: 100, completionTokens: 0, totalTokens: 100 },
        },
      }),
    });
    const token = await tokenFor(uniqueWorkspace());
    const blocked = await call<{ error: { code: string; details: { kind: string; limit: number; used: number } } }>(
      app,
      "POST",
      "/v1/recordings/rec_call_quota_exhausted/call-judgement",
      { token, bindings: { LLM_TOKENS_PER_DAY: "10" }, raw: wavBytes() },
    );
    expect(blocked.status).toBe(429);
    expect(blocked.body.error.code).toBe("quota_exceeded");
    expect(blocked.body.error.details).toMatchObject({ kind: "llm_tokens", limit: 10, used: 0 });
    expect(calls).toBe(0);
    expect(await quotaUsage()).toEqual({ audioMs: 0, tokens: 0 });
  });

  it("通話判斷先預扣 token（1 秒估 992），上游回實際用量 100 後退還多扣的 892", async () => {
    let reservedSeen = 0;
    let calls = 0;
    const app = makeApp({
      providers: createFakeProviders({
        judgement: {
          judge: async (): Promise<"business"> => {
            calls += 1;
            reservedSeen = (await quotaUsage()).tokens;
            return "business";
          },
          usage: { promptTokens: 100, completionTokens: 0, totalTokens: 100 },
        },
      }),
    });
    const token = await tokenFor(uniqueWorkspace());
    const response = await call(app, "POST", "/v1/recordings/rec_call_quota_settle/call-judgement", {
      token,
      bindings: { LLM_TOKENS_PER_DAY: "2000" },
      raw: wavBytes({ durationMs: 1_000 }),
    });
    expect(response.status).toBe(200);
    expect(calls).toBe(1);
    // 模型被叫到的當下，帳上已經先扣了 32×1＋960＝992。
    expect(reservedSeen).toBe(992);
    // 上游回報實際 100，多預扣的 892 退回。
    expect(await quotaUsage()).toEqual({ audioMs: 0, tokens: 100 });
  });

  it("通話判斷上游失敗或中途丟錯：退回預扣額度，不殘留任何扣款", async () => {
    const failing = makeApp({
      providers: createFakeProviders({ judgement: { result: "upstream_unavailable" } }),
    });
    const token = await tokenFor(uniqueWorkspace());
    const failed = await call<{ error: { code: string } }>(failing, "POST", "/v1/recordings/rec_call_quota_fail/call-judgement", {
      token,
      raw: wavBytes(),
    });
    expect(failed.status).toBe(502);
    expect(failed.body.error.code).toBe("upstream_unavailable");
    expect(await quotaUsage()).toEqual({ audioMs: 0, tokens: 0 });

    await resetGlobalUsage();
    const throwing = makeApp({
      providers: createFakeProviders({
        judgement: {
          judge: () => {
            throw new Error("socket reset");
          },
        },
      }),
    });
    const thrown = await call(throwing, "POST", "/v1/recordings/rec_call_quota_throw/call-judgement", {
      token,
      raw: wavBytes(),
    });
    expect(thrown.status).toBeGreaterThanOrEqual(500);
    expect(await quotaUsage()).toEqual({ audioMs: 0, tokens: 0 });
  });

  it("通話判斷 200 不完整回不確定，仍依上游實際用量扣額度", async () => {
    const app = makeApp({
      providers: createFakeProviders({
        judgement: {
          result: "uncertain",
          usage: { promptTokens: 777, completionTokens: 0, totalTokens: 777 },
        },
      }),
    });
    const token = await tokenFor(uniqueWorkspace());
    const response = await call(app, "POST", "/v1/recordings/rec_call_quota_uncertain/call-judgement", {
      token,
      raw: wavBytes(),
    });
    expect(response.status).toBe(200);
    expect(response.body).toEqual({ result: "CALL_JUDGEMENT_RESULT_UNCERTAIN" });
    expect(await quotaUsage()).toEqual({ audioMs: 0, tokens: 777 });
  });
});
