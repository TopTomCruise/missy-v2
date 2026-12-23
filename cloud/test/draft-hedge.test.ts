/**
 * 票 #401：會後草稿同時送兩份，用先通過正式檢查的那一份。
 *
 * 時間全用假時鐘；上游是假 fetch，請求怎麼組、怎麼收串流、怎麼中止都是正式程式。
 */
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { Ephemeral } from "../src/ephemeral";
import { createFakeProviders } from "../src/providers/index";
import { BrandId, WorkspaceId } from "../src/ids";
import { createOpenkodoLlmClient } from "../src/providers/openkodo";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import { checkCodeOf, fakeUpstream, type FakeReply, type RecordedRequest } from "./fake-upstream";
import {
  BRAND_QINGHE,
  call,
  draftRequestJson,
  makeApp,
  quotaUsage,
  resetGlobalUsage,
  tokenFor,
  uniqueWorkspace,
} from "./support";

function llmEndpoint(): ZdrEndpoint {
  const spec = whitelistedSpecs().find((candidate) => candidate.kind === "llm");
  if (spec === undefined) throw new Error("ZDR 白名單缺少 LLM endpoint");
  return ZdrEndpoint.approve(spec);
}

/** 正式預設：不指定嘗試次數與時限，只換假 fetch。 */
const client = (fetchImpl: typeof fetch) =>
  createOpenkodoLlmClient(llmEndpoint(), { apiKey: "test-openkodo-key-not-real", fetch: fetchImpl });

const draftInput = () => ({
  workspaceId: WorkspaceId.trust("ws_qinghe"),
  brandId: BrandId.trust("brand_qinghe"),
  transcript: Ephemeral.seal([{ lineNo: 1, startMs: 0, endMs: 600_000, speaker: "林經理", text: "總部這邊就能簽。" }]),
  startedAt: new Date("2026-12-11T06:00:00.000Z"),
  timezone: "Asia/Taipei",
});

const plan = (conclusion: string) => ({ conclusion, points: [], pending: [], todos: [], letters: [], meddic: [] });

/** 一次回完的 SSE；用量固定 100＋20（思考 8）。 */
function reply(content: string, extra: Partial<FakeReply> = {}): FakeReply {
  const usage = { prompt_tokens: 100, completion_tokens: 20, total_tokens: 120, completion_tokens_details: { reasoning_tokens: 8 } };
  return {
    sse: [
      `data: ${JSON.stringify({ choices: [{ delta: { content } }] })}\n\n`,
      `data: ${JSON.stringify({ choices: [], usage })}\n\n`,
      "data: [DONE]\n\n",
    ],
    ...extra,
  };
}

/** 有讀到使用者訊息的合格回應：照抄這次請求自己的核對碼。 */
const good = (request: RecordedRequest, conclusion: string, extra: Partial<FakeReply> = {}): FakeReply =>
  reply(JSON.stringify({ ...plan(conclusion), ack: checkCodeOf(request) }), extra);

const systemOf = (request: RecordedRequest): string =>
  (JSON.parse(request.body ?? "{}") as { messages: { content: string }[] }).messages[0]?.content ?? "";

/** 推假時鐘直到結果出來或超過上限；回傳結果與花掉的假時間。 */
async function settleWithin<T>(promise: Promise<T>, limitMs: number): Promise<{ result: T; elapsedMs: number }> {
  const started = Date.now();
  let settled: { result: T; elapsedMs: number } | undefined;
  void promise.then((result) => {
    settled = { result, elapsedMs: Date.now() - started };
  });
  for (let at = 0; settled === undefined && at <= limitMs; at += 500) await vi.advanceTimersByTimeAsync(500);
  if (settled === undefined) throw new Error(`假時間 ${limitMs} 毫秒內沒有結果`);
  return settled;
}

beforeEach(() => {
  vi.useFakeTimers();
});
afterEach(() => {
  vi.useRealTimers();
});

describe("會後草稿同時送兩份（票 #401）", () => {
  it("一份慢、一份快：兩份同時送出，用快的那份，慢的立刻中止", async () => {
    const upstream = fakeUpstream((request, index) =>
      index === 0 ? { trickleMs: 10_000 } : good(request, "快的那份", { afterMs: 5_000 }),
    );

    const { result, elapsedMs } = await settleWithin(client(upstream.fetch).draft(draftInput()), 240_000);

    expect(result).toMatchObject({ ok: true, value: { summary: { conclusion: "快的那份" } } });
    expect(elapsedMs).toBeLessThan(10_000);
    expect(upstream.requests).toHaveLength(2);
    expect(upstream.requests[0]?.signal?.aborted).toBe(true);
  });

  it("兩份內容不同：各自的核對碼，第二份指示開頭多一行隨機字串", async () => {
    const upstream = fakeUpstream((request) => good(request, "總結"));

    await settleWithin(client(upstream.fetch).draft(draftInput()), 10_000);

    const [first, second] = upstream.requests;
    if (first === undefined || second === undefined) throw new Error("應該同時送兩份");
    expect(checkCodeOf(first)).not.toBe(checkCodeOf(second));
    const [extraLine = "", ...rest] = systemOf(second).split("\n");
    expect(extraLine).toMatch(/^（批次 [0-9a-f]{8}）$/);
    expect(rest.join("\n")).toBe(systemOf(first));
  });

  const UNUSABLE: readonly [string, (request: RecordedRequest) => FakeReply][] = [
    ["抄錯核對碼", () => reply(JSON.stringify({ ...plan("沒讀到"), ack: "錯的" }))],
    ["不是 JSON", () => reply('{"conclusion": "斷在一半')],
    ["串流中途斷線", () => ({ sse: ['data: {"choices":[{"delta":{"content":"{\\"conc"}}]}\n\n'], errorAfterChunks: true })],
    ["過不了正式檢查", (request) => good(request, "")],
    ["上游 500", () => ({ status: 500, json: {} })],
    ["上游拒絕輸入", () => ({ status: 400, json: {} })],
  ];

  it.each(UNUSABLE)("先回來的那份%s：不收，等另一份", async (_name, bad) => {
    const upstream = fakeUpstream((request, index) => (index === 0 ? bad(request) : good(request, "好的那份", { afterMs: 20_000 })));

    const { result } = await settleWithin(client(upstream.fetch).draft(draftInput()), 240_000);

    expect(result).toMatchObject({ ok: true, value: { summary: { conclusion: "好的那份" } } });
    expect(upstream.requests).toHaveLength(2);
  });

  it("兩份都不合格：單份重打，總共最多 4 次呼叫，全部失敗回現有錯誤、用量是四次總和", async () => {
    const upstream = fakeUpstream(() => reply(JSON.stringify(plan("抄不出核對碼"))));

    const { result } = await settleWithin(client(upstream.fetch).draft(draftInput()), 240_000);

    expect(upstream.requests).toHaveLength(4);
    expect(result).toMatchObject({
      ok: false,
      failure: SummarizeFailure.UPSTREAM_UNAVAILABLE,
      usage: { promptTokens: 400, completionTokens: 80, totalTokens: 480 },
    });
    // 重打的兩次照舊換內容：每次都不一樣。
    expect(new Set(upstream.requests.map(checkCodeOf)).size).toBe(4);
    expect(new Set(upstream.requests.map(systemOf)).size).toBe(4);
  });

  it("兩份都失敗、重打讀到：收下重打的那份", async () => {
    const upstream = fakeUpstream((request, index) => (index < 2 ? { status: 500, json: {} } : good(request, "重打的那份")));

    const { result } = await settleWithin(client(upstream.fetch).draft(draftInput()), 240_000);

    expect(result).toMatchObject({ ok: true, value: { summary: { conclusion: "重打的那份" } } });
    expect(upstream.requests).toHaveLength(3);
  });

  it.each([
    [400, SummarizeFailure.INPUT_REJECTED],
    [401, "model_config"],
  ] as const)("兩份都是上游 %i：不重打", async (status, failure) => {
    const upstream = fakeUpstream(() => ({ status, json: {} }));

    const { result } = await settleWithin(client(upstream.fetch).draft(draftInput()), 240_000);

    expect(result).toEqual({ ok: false, failure, run: expect.anything() });
    expect(upstream.requests).toHaveLength(2);
  });

  it("總時限仍是 240 秒：兩份都拖著不結束，到時限一起收掉、不再重打", async () => {
    const upstream = fakeUpstream(() => ({ trickleMs: 10_000 }));

    const { result, elapsedMs } = await settleWithin(client(upstream.fetch).draft(draftInput()), 300_000);

    expect(result).toMatchObject({ ok: false, failure: SummarizeFailure.UPSTREAM_UNAVAILABLE });
    expect(elapsedMs).toBeGreaterThanOrEqual(240_000);
    expect(elapsedMs).toBeLessThanOrEqual(241_000);
    expect(upstream.requests).toHaveLength(2);
    expect(upstream.requests.map((request) => request.signal?.aborted)).toEqual([true, true]);
  });

  it("用量兩份都算：先失敗那份回報過的用量，和勝出那份一起回", async () => {
    const upstream = fakeUpstream((request, index) =>
      index === 0 ? reply("不是 JSON") : good(request, "好的那份", { afterMs: 20_000 }),
    );

    const { result } = await settleWithin(client(upstream.fetch).draft(draftInput()), 240_000);

    expect(result).toMatchObject({ ok: true, usage: { promptTokens: 200, completionTokens: 40, totalTokens: 240 } });
  });

  it("其他呼叫維持單份：改寫成功只打一次", async () => {
    const upstream = fakeUpstream((request) => reply(JSON.stringify({ proposedText: "短一點", ack: checkCodeOf(request) })));

    const { result } = await settleWithin(
      client(upstream.fetch).rewrite({
        workspaceId: WorkspaceId.trust("ws_qinghe"),
        letterId: "letter_1",
        field: "subject",
        paragraphIndex: 0,
        originalText: "原本的主旨",
        ask: 1,
      }),
      10_000,
    );

    expect(result).toMatchObject({ ok: true, value: { proposedText: "短一點" } });
    expect(upstream.requests).toHaveLength(1);
  });
});

describe("草稿 HTTP 入口：兩份只存一份、用量算一次、紀錄只有數字（票 #401）", () => {
  const TRANSCRIPT = "林經理：總部這邊就能簽，下週三再對欄位。";
  const CONCLUSION = "下週三再對一次欄位";

  beforeEach(async () => {
    // 這一段不靠時間：DO 與 HTTP 走真的時鐘。
    vi.useRealTimers();
    await resetGlobalUsage();
  });

  async function post(upstream: ReturnType<typeof fakeUpstream>) {
    const app = makeApp({ providers: { ...createFakeProviders(), llm: client(upstream.fetch) } });
    const token = await tokenFor(uniqueWorkspace());
    const send = () =>
      call<{ draftId: string; error?: { code: string } }>(app, "POST", "/v1/recordings/rec_hedge/draft", {
        token,
        json: draftRequestJson(TRANSCRIPT, BRAND_QINGHE, { durationMs: 60_000, segmentCount: 1 }),
      });
    const logs: string[] = [];
    const spy = vi.spyOn(console, "log").mockImplementation((line: unknown) => {
      logs.push(String(line));
    });
    try {
      const response = await send();
      const draftLogs = logs.map((line) => JSON.parse(line) as Record<string, unknown>).filter((event) => event["evt"] === "draft");
      return { app, token, send, response, logs, draftLogs };
    } finally {
      spy.mockRestore();
    }
  }

  it("一份不合格、另一份合格：存一份草稿，用量兩份相加結算一次，紀錄一行", async () => {
    const upstream = fakeUpstream((request, index) => (index === 0 ? reply("不是 JSON") : good(request, CONCLUSION)));

    const { send, response, logs, draftLogs } = await post(upstream);

    expect(response.status).toBe(201);
    expect((await quotaUsage()).tokens).toBe(240);
    expect(draftLogs).toHaveLength(1);
    const [line = {}] = draftLogs;
    expect(Object.keys(line).sort()).toEqual(
      ["calls", "durationMs", "evt", "failure", "outputTokens", "thinkingTokens", "traceId", "winner", "workspaceId"],
    );
    expect(line).toMatchObject({ calls: 2, winner: 2, thinkingTokens: 16, outputTokens: 24, failure: "none" });
    const written = logs.join("\n");
    for (const content of ["總部這邊就能簽", CONCLUSION, "晴禾", "rec_hedge", ...upstream.requests.map(checkCodeOf)]) {
      expect(written).not.toContain(content);
    }

    // 同一場再送：回同一份，不再打模型、不再扣額度。
    const again = await send();
    expect(again.status).toBe(200);
    expect(again.body.draftId).toBe(response.body.draftId);
    expect(upstream.requests).toHaveLength(2);
    expect((await quotaUsage()).tokens).toBe(240);
  });

  it("全部失敗：回 502、已回報的用量只記一次，紀錄寫固定的失敗代碼", async () => {
    const upstream = fakeUpstream(() => reply(JSON.stringify({ ...plan(CONCLUSION), ack: "錯的" })));

    const { response, draftLogs } = await post(upstream);

    expect(response.status).toBe(502);
    expect((await quotaUsage()).tokens).toBe(480);
    expect(draftLogs).toHaveLength(1);
    expect(draftLogs[0]).toMatchObject({ calls: 4, winner: null, thinkingTokens: 32, outputTokens: 48, failure: "no_ack" });
  });

  it.each([
    ["拒絕先回來", 0, 1_000],
    ["拒絕後回來", 1_000, 0],
  ] as const)("一份被拒絕、一份 500（%s）：使用者拿到拒絕，紀錄也記拒絕（票 #405）", async (_order, rejectedMs, brokenMs) => {
    const upstream = fakeUpstream((_request, index) =>
      index === 0 ? { status: 400, json: {}, afterMs: rejectedMs } : { status: 500, json: {}, afterMs: brokenMs },
    );

    const { response, draftLogs } = await post(upstream);

    expect(response.status).toBe(400);
    expect(draftLogs[0]).toMatchObject({ calls: 2, winner: null, failure: "input_rejected" });
  });

  const CODES: readonly [string, FakeReply][] = [
    ["http_error", { status: 500, json: {} }],
    ["truncated", { sse: ['data: {"choices":[{"delta":{"content":"{\\"conc"}}]}\n\n'] }],
    ["stream_error", { sse: ['data: {"error":{"message":"upstream"}}\n\n'] }],
    ["network", { sse: [], errorAfterChunks: true }],
    ["invalid_json", reply("{ 壞掉")],
  ];

  it.each(CODES)("失敗原因記成固定代碼 %s", async (code, bad) => {
    const upstream = fakeUpstream(() => bad);

    const { response, draftLogs } = await post(upstream);

    expect(response.status).toBe(502);
    expect(draftLogs[0]).toMatchObject({ failure: code });
  });
});
