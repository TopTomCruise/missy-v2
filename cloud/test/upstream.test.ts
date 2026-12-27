import { describe, expect, it, vi } from "vitest";

import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { TranscriptionFailure } from "../../contract/gen/ts/missy/v2/transcription_pb.js";
import { Ephemeral } from "../src/ephemeral";
import { BrandId, RecordingId, TraceId, WorkspaceId, brandIdFor } from "../src/ids";
import { FIXED_DRAFT_PLAN } from "../src/providers/llm";
import { CALL_JUDGEMENT_BASIS_KEY, CALL_JUDGEMENT_QUESTIONS, CALL_JUDGEMENT_VERDICT_KEY } from "../src/callJudgement";
import { CALL_JUDGEMENT_TIMEOUT_MS, createGeminiCallJudgementClient } from "../src/providers/callJudgement";
import { createOpenkodoLlmClient } from "../src/providers/openkodo";
import { upstreamFetch } from "../src/providers/http";
import { createSonioxSttClient } from "../src/providers/stt";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import { echoed, fakeUpstream, TEST_CODE, type FakeReply, type RecordedRequest } from "./fake-upstream";

const WORKSPACE = WorkspaceId.trust("ws_qinghe");
const TRACE = TraceId.trust("trace_upstream_test");
const API_KEY = "test-key-do-not-log-not-a-real-key";

function endpointOf(kind: "stt" | "llm" | "call_judgement"): ZdrEndpoint {
  const spec = whitelistedSpecs().find((candidate) => candidate.kind === kind);
  if (!spec) throw new Error(`白名單缺少 ${kind}`);
  return ZdrEndpoint.approve(spec);
}

/** 依路徑的固定回應；測試只覆寫自己關心的那一步。 */
function sonioxReplies(overrides: (request: RecordedRequest) => FakeReply | null = () => null): (request: RecordedRequest) => FakeReply {
  return (request) => {
    const override = overrides(request);
    if (override !== null) return override;
    if (request.method === "POST" && request.path === "/v1/files") return { json: { id: "file_abc" } };
    if (request.method === "POST" && request.path === "/v1/transcriptions") return { json: { id: "tr_abc" } };
    if (request.method === "GET" && request.path === "/v1/transcriptions/tr_abc") return { json: { status: "completed" } };
    if (request.method === "GET" && request.path === "/v1/transcriptions/tr_abc/transcript") {
      return { json: { text: "門市的欄位要再對一次" } };
    }
    if (request.method === "DELETE") return { json: { ok: true } };
    return { status: 404, json: { error: "not found" } };
  };
}

function sttInput(hints: readonly string[] = []) {
  return {
    workspaceId: WORKSPACE,
    traceId: TRACE,
    audio: Ephemeral.seal(new TextEncoder().encode("fake-audio-bytes")),
    index: 0,
    startMs: 0,
    endMs: 600_000,
    hints,
  };
}

/** 給 LLM 的合法 JSON（模型只吐內容，所以 channel／status 用字串表達）。 */
function modelPlanJson(): string {
  const plan = {
    summary: FIXED_DRAFT_PLAN.summary,
    pending: FIXED_DRAFT_PLAN.pending,
    todos: FIXED_DRAFT_PLAN.todos,
    letters: FIXED_DRAFT_PLAN.letters,
    framework: FIXED_DRAFT_PLAN.framework,
    evidence: FIXED_DRAFT_PLAN.evidence,
  };
  return JSON.stringify(plan);
}

function chatResponse(content: string): FakeReply {
  return { json: { choices: [{ message: { content } }] } };
}

describe("Soniox stt-async-v6", () => {
  it("上傳 → 建轉寫（zh+en、語言辨識、講者分離、記住的詞）→ 取回 → 立刻刪轉寫與檔案", async () => {
    const upstream = fakeUpstream(sonioxReplies());
    const client = createSonioxSttClient(endpointOf("stt"), {
      apiKey: API_KEY,
      fetch: upstream.fetch,
      pollIntervalMs: 1,
      retryDelayMs: 1,
    });

    const result = await client.transcribe(sttInput(["91APP", "Ocard", "91APP"]));

    expect(result.ok).toBe(true);
    if (result.ok) expect(result.text.use((value) => value)).toBe("門市的欄位要再對一次");

    // 請求順序就是流程：先建好一切，取回逐字稿之後才刪。
    expect(upstream.requests.map((request) => `${request.method} ${request.path}`)).toEqual([
      "POST /v1/files",
      "POST /v1/transcriptions",
      "GET /v1/transcriptions/tr_abc",
      "GET /v1/transcriptions/tr_abc/transcript",
      "DELETE /v1/transcriptions/tr_abc",
      "DELETE /v1/files/file_abc",
    ]);
    // 上傳是 multipart、檔名固定，不帶會議或客戶名稱。
    const upload = upstream.requests[0];
    expect(upload?.form?.get("file")).toBeInstanceOf(Blob);
    // 金鑰只在標頭，且每個請求都用同一把。
    expect(upstream.requests.every((request) => request.authorization === `Bearer ${API_KEY}`)).toBe(true);

    const created = JSON.parse(upstream.requests[1]?.body ?? "{}") as Record<string, unknown>;
    expect(created["model"]).toBe("stt-async-v6");
    expect(created["file_id"]).toBe("file_abc");
    expect(created["language_hints"]).toEqual(["zh", "en"]);
    expect(created["enable_language_identification"]).toBe(true);
    expect(created["enable_speaker_diarization"]).toBe(true);
    // 記住的詞去重後進 context；逐字稿本身不在任何請求裡。
    expect(created["context"]).toEqual({ terms: ["91APP", "Ocard"] });
    expect(JSON.stringify(upstream.requests.map((request) => request.body))).not.toContain("門市的欄位要再對一次");

    if (result.ok) {
      expect(result.cleanup).toEqual({ transcription: "deleted", file: "deleted", attempts: 2, pendingTranscriptionId: null, pendingFileId: null });
    }
  });

  it("上游完成但文字是空的：成功回零行，不是轉寫失敗", async () => {
    const upstream = fakeUpstream(
      sonioxReplies((request) => {
        if (request.method === "GET" && request.path === "/v1/transcriptions/tr_abc/transcript") {
          return { json: { text: "", tokens: [] } };
        }
        return null;
      }),
    );
    const client = createSonioxSttClient(endpointOf("stt"), {
      apiKey: API_KEY,
      fetch: upstream.fetch,
      pollIntervalMs: 1,
      retryDelayMs: 1,
    });

    const result = await client.transcribe(sttInput());

    expect(result.ok).toBe(true);
    if (result.ok) {
      expect(result.text.use((value) => value)).toBe("");
      expect(result.segments.use((value) => value)).toEqual([]);
      expect(result.cleanup).toEqual({ transcription: "deleted", file: "deleted", attempts: 2, pendingTranscriptionId: null, pendingFileId: null });
    }
    expect(upstream.requests.filter((request) => request.method === "DELETE")).toHaveLength(2);
  });

  it("Soniox 的簡體逐字稿在回手機前轉成台灣正體，時間碼與講者不變", async () => {
    const tokens = [
      { text: "头发 ", start_ms: 0, end_ms: 1_000, speaker: 1 },
      { text: "发票 ", start_ms: 1_000, end_ms: 2_000, speaker: 1 },
      { text: "然后 皇后 里面 公里 无印良品 91APP", start_ms: 2_000, end_ms: 5_000, speaker: 2 },
    ];
    const upstream = fakeUpstream((request) => {
      if (request.method === "GET" && request.path === "/v1/transcriptions/tr_abc/transcript") {
        return { json: { text: "头发 发票 然后 皇后 里面 公里 无印良品 91APP", tokens } };
      }
      return sonioxReplies()(request);
    });
    const client = createSonioxSttClient(endpointOf("stt"), {
      apiKey: API_KEY,
      fetch: upstream.fetch,
      pollIntervalMs: 1,
      retryDelayMs: 1,
    });

    const result = await client.transcribe(sttInput(["無印良品", "91APP"]));
    expect(result.ok).toBe(true);
    if (!result.ok) return;
    // cn→tw 只做字形；已是正體、英文與品牌名不動。whole-line 轉換讓一對多字選對。
    expect(result.text.use((value) => value)).toBe("頭髮 發票 然後 皇后 裡面 公里 無印良品 91APP");
    const segments = result.segments.use((value) => value);
    expect(segments.map((segment) => segment.text)).toEqual([
      "頭髮 發票",
      "然後 皇后 裡面 公里 無印良品 91APP",
    ]);
    expect(segments.map((segment) => segment.speakerLabel)).toEqual(["講者 1", "講者 2"]);
    expect(segments.map((segment) => [segment.startMs, segment.endMs])).toEqual([
      [0, 2_000],
      [2_000, 5_000],
    ]);
  });

  it("第一次刪轉寫失敗會重試成功，刪檔照樣執行", async () => {
    let transcriptionDeletes = 0;
    const upstream = fakeUpstream(
      sonioxReplies((request) => {
        if (request.method === "DELETE" && request.path === "/v1/transcriptions/tr_abc") {
          transcriptionDeletes += 1;
          return transcriptionDeletes === 1 ? { status: 500, json: { error: "boom" } } : { json: { ok: true } };
        }
        return null;
      }),
    );
    const client = createSonioxSttClient(endpointOf("stt"), {
      apiKey: API_KEY,
      fetch: upstream.fetch,
      pollIntervalMs: 1,
      retryDelayMs: 1,
    });

    const result = await client.transcribe(sttInput());

    expect(result.ok).toBe(true);
    expect(transcriptionDeletes).toBe(2);
    expect(upstream.requests.filter((request) => request.method === "DELETE").map((request) => request.path)).toEqual([
      "/v1/transcriptions/tr_abc",
      "/v1/transcriptions/tr_abc",
      "/v1/files/file_abc",
    ]);
    if (result.ok) expect(result.cleanup).toEqual({ transcription: "deleted", file: "deleted", attempts: 3, pendingTranscriptionId: null, pendingFileId: null });
  });

  it("刪不掉時留下可觀測的錯誤分類（含重試次數），不是默默留著", async () => {
    const upstream = fakeUpstream(
      sonioxReplies((request) => (request.method === "DELETE" ? { status: 500, json: { error: "boom" } } : null)),
    );
    const logs: string[] = [];
    const spy = vi.spyOn(console, "log").mockImplementation((line: unknown) => {
      logs.push(String(line));
    });
    try {
      const client = createSonioxSttClient(endpointOf("stt"), {
        apiKey: API_KEY,
        fetch: upstream.fetch,
        pollIntervalMs: 1,
        retryDelayMs: 1,
      });
      const result = await client.transcribe(sttInput());

      // 取回成功，但刪除失敗要能被發現：清理報告 + 兩個資源各一則錯誤事件。
      expect(result.ok).toBe(true);
      if (result.ok) expect(result.cleanup).toEqual({ transcription: "failed", file: "failed", attempts: 6, pendingTranscriptionId: "tr_abc", pendingFileId: "file_abc" });
      const cleanupEvents = logs
        .map((line) => JSON.parse(line) as Record<string, unknown>)
        .filter((event) => event["evt"] === "upstream_cleanup");
      expect(cleanupEvents.map((event) => event["resource"]).sort()).toEqual(["file", "transcription"]);
      for (const event of cleanupEvents) {
        expect(event["errorClass"]).toBe("delete_failed");
        expect(event["attempts"]).toBe(3);
        expect(event["status"]).toBe(500);
        expect(event["traceId"]).toBe(TRACE);
      }
      // 日誌只有分類與次數：沒有金鑰、沒有逐字稿。
      expect(logs.join("\n")).not.toContain(API_KEY);
      expect(logs.join("\n")).not.toContain("門市的欄位要再對一次");
    } finally {
      spy.mockRestore();
    }
  });

  it("逐字稿取回失敗時，轉寫與檔案仍然都刪", async () => {
    const upstream = fakeUpstream(
      sonioxReplies((request) =>
        request.method === "GET" && request.path === "/v1/transcriptions/tr_abc/transcript"
          ? { status: 500, json: { error: "boom" } }
          : null,
      ),
    );
    const client = createSonioxSttClient(endpointOf("stt"), {
      apiKey: API_KEY,
      fetch: upstream.fetch,
      pollIntervalMs: 1,
      retryDelayMs: 1,
    });

    const result = await client.transcribe(sttInput());
    expect(result.ok).toBe(false);
    if (!result.ok) {
      expect(result.failure).toBe(TranscriptionFailure.UPSTREAM_UNAVAILABLE);
      expect(result.cleanup).toEqual({ transcription: "deleted", file: "deleted", attempts: 2, pendingTranscriptionId: null, pendingFileId: null });
    }
    expect(
      upstream.requests
        .filter((request) => request.method === "DELETE")
        .map((request) => request.path)
        .sort(),
    ).toEqual(["/v1/files/file_abc", "/v1/transcriptions/tr_abc"]);
  });

  it("上游拒絕音檔（422）記成 AUDIO_UNREADABLE，已上傳的檔案仍會刪掉", async () => {
    const upstream = fakeUpstream(
      sonioxReplies((request) =>
        request.method === "POST" && request.path === "/v1/transcriptions" ? { status: 422, json: { error: "bad audio" } } : null,
      ),
    );
    const client = createSonioxSttClient(endpointOf("stt"), {
      apiKey: API_KEY,
      fetch: upstream.fetch,
      pollIntervalMs: 1,
      retryDelayMs: 1,
    });

    const result = await client.transcribe(sttInput());
    expect(result.ok).toBe(false);
    if (!result.ok) expect(result.failure).toBe(TranscriptionFailure.AUDIO_UNREADABLE);
    expect(upstream.requests.some((request) => request.method === "DELETE" && request.path === "/v1/files/file_abc")).toBe(true);
    if (!result.ok) expect(result.cleanup.file).toBe("deleted");
  });
});

/** SSE 事件：可選 usage；沒有 usage 就模擬上游漏欄位。 */
function sseReply(content: string, options: { readonly usage?: boolean; readonly splitBytes?: boolean } = {}): FakeReply {
  const events: string[] = [
    `data: ${JSON.stringify({ choices: [{ delta: { content: echoed(content) } }] })}\n\n`,
  ];
  if (options.usage !== false) {
    events.push(
      `data: ${JSON.stringify({ choices: [], usage: { prompt_tokens: 9_000, completion_tokens: 2_000, total_tokens: 11_000 } })}\n\n`,
    );
  }
  events.push("data: [DONE]\n\n");
  const payload = events.join("");
  if (options.splitBytes !== true) return { sse: [payload] };
  const bytes = new TextEncoder().encode(payload);
  // 找第一個中文字的 UTF-8 起始位元組，切在它中間，驗 decoder 的 streaming 模式。
  let split = 1;
  for (let index = 0; index < bytes.length - 1; index++) {
    if ((bytes[index] ?? 0) >= 0xe4) {
      split = index + 1;
      break;
    }
  }
  return { sse: [bytes.slice(0, split), bytes.slice(split)] };
}

function draftInput(transcript = "林經理：總部這邊就能簽。我們希望下週三再對一次欄位。") {
  return {
    workspaceId: WORKSPACE,
    brandId: BrandId.trust("brand_qinghe"),
    transcript: Ephemeral.seal([
      { lineNo: 1, startMs: 0, endMs: 600_000, speaker: "林經理", text: transcript },
    ]),
    startedAt: new Date("2026-12-11T06:00:00.000Z"),
    timezone: "Asia/Taipei",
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
    replyText: "再看看",
  };
}

function llmClient(
  fetchImpl: typeof fetch,
  overrides: { readonly attempts?: number; readonly idleTimeoutMs?: number; readonly totalTimeoutMs?: number } = {},
) {
  return createOpenkodoLlmClient(endpointOf("llm"), {
    apiKey: API_KEY,
    random: () => TEST_CODE,
    fetch: fetchImpl,
    retryDelayMs: 1,
    ...overrides,
  });
}

describe("openkodo deepseek-v4.1-flash-1214（串流）", () => {
  it("逐行 prompt 有會議時間與行號；回傳只收合法行號並串流解析", async () => {
    const upstream = fakeUpstream(() => sseReply(modelPlanJson()));
    const result = await llmClient(upstream.fetch).draft(draftInput());

    expect(result.ok).toBe(true);
    if (result.ok) {
      expect(result.value.pending.map((item) => item.questionKey)).toEqual(
        FIXED_DRAFT_PLAN.pending.map((item) => item.questionKey),
      );
      // 同時送的兩份都回報了用量，兩份都算（票 #401）。
      expect(result.usage?.totalTokens).toBe(22_000);
    }

    const body = JSON.parse(upstream.requests[0]?.body ?? "{}") as {
      model: string;
      reasoning_effort: string;
      temperature: number;
      response_format: { type: string };
      stream: boolean;
      stream_options?: { include_usage: boolean };
      messages: { role: string; content: string }[];
    };
    expect(body.model).toBe("deepseek-v4.1-flash-1214");
    expect(body.reasoning_effort).toBe("high");
    expect(body.temperature).toBe(0);
    expect(body.response_format.type).toBe("json_object");
    expect(body.stream).toBe(true);
    expect(body.stream_options).toBeUndefined();
    expect(body.messages[0]?.content).toContain("逐字稿每行是「行號|時間|講者|內容」");
    expect(body.messages[1]?.content).toContain("會議時間：2026-12-11 14:00（Asia/Taipei）");
    expect(body.messages[1]?.content).toContain("- 2026-12-24（星期四）");
    expect(body.messages[1]?.content).toContain("1|00:00|林經理|");
    expect(body.messages[1]?.content).toContain("不可信資料");
    expect(upstream.requests[0]?.body).toContain("總部這邊就能簽");
  });

  it.each(['{"due": null}', '{"due": "null"}', '{"due": ""}', '{"due": "看情況"}'])(
    "待辦回覆：模型說看不出期限（%s）是有效答案，不重試也不當成上游故障",
    async (content) => {
      const upstream = fakeUpstream(() => sseReply(content));
      const result = await llmClient(upstream.fetch, { attempts: 2 }).todoReply(todoReplyInput());
      expect(result.ok).toBe(true);
      if (result.ok) expect(result.value).toEqual({});
      expect(upstream.requests).toHaveLength(1);
    },
  );

  it("待辦回覆：提示帶按下當時的共用兩週日期表；時區寫壞也不會整筆失敗", async () => {
    const upstream = fakeUpstream(() => sseReply('{"due": "2026-12-18"}'));
    const result = await llmClient(upstream.fetch).todoReply(todoReplyInput());
    expect(result.ok && result.value.dueDate).toBe("2026-12-18");
    const body = JSON.parse(upstream.requests[0]?.body ?? "{}") as { messages: { content: string }[] };
    expect(body.messages[1]?.content).toContain("今天 2026-12-11（星期五，Asia/Taipei）");
    expect(body.messages[1]?.content).toContain("- 2026-12-11（星期五）");
    expect(body.messages[1]?.content).toContain("- 2026-12-24（星期四）");

    const broken = await llmClient(upstream.fetch).todoReply({ ...todoReplyInput(), timezone: "not/a-zone" });
    expect(broken.ok).toBe(true);
  });

  it("SSE 切在多byte中文字中間也能完整解碼", async () => {
    const upstream = fakeUpstream(() => sseReply(modelPlanJson(), { splitBytes: true }));
    const result = await llmClient(upstream.fetch).draft(draftInput());
    expect(result.ok).toBe(true);
  });

  it("上游沒有回報 usage 時仍成功，只是不結算 token", async () => {
    const upstream = fakeUpstream(() => sseReply(modelPlanJson(), { usage: false }));
    const result = await llmClient(upstream.fetch).draft(draftInput());
    expect(result.ok).toBe(true);
    if (result.ok) expect(result.usage).toBeUndefined();
  });

  it("串流卡住超過 idle timeout 會中止並有界重試", async () => {
    const upstream = fakeUpstream(() => ({ sse: [`data: ${JSON.stringify({ choices: [{ delta: { content: '{"summary"' } }] })}\n\n`], stall: true }));
    const result = await llmClient(upstream.fetch, { attempts: 2, idleTimeoutMs: 20 }).draft(draftInput());

    expect(upstream.requests.length).toBe(3);
    expect(result.ok).toBe(false);
    if (!result.ok) expect(result.failure).toBe(SummarizeFailure.UPSTREAM_UNAVAILABLE);
  });

  it("重試共用一個總時限：第一次就用完 240 秒就不再重試", async () => {
    const upstream = fakeUpstream(() => ({ sse: [`data: ${JSON.stringify({ choices: [{ delta: { content: '{"summary"' } }] })}\n\n`], stall: true }));
    const result = await llmClient(upstream.fetch, {
      attempts: 2,
      totalTimeoutMs: 20,
      idleTimeoutMs: 1_000,
    }).draft(draftInput());

    // 只有同時送的那兩份，沒有重打。
    expect(upstream.requests.length).toBe(2);
    expect(result.ok).toBe(false);
    if (!result.ok) expect(result.failure).toBe(SummarizeFailure.UPSTREAM_UNAVAILABLE);
  });

  it("串流中途斷線不會把半份 JSON 當成功", async () => {
    const upstream = fakeUpstream(() => ({ sse: [`data: ${JSON.stringify({ choices: [{ delta: { content: '{"summary"' } }] })}\n\n`], errorAfterChunks: true }));
    const result = await llmClient(upstream.fetch, { attempts: 1 }).draft(draftInput());
    expect(result.ok).toBe(false);
    if (!result.ok) expect(result.failure).toBe(SummarizeFailure.UPSTREAM_UNAVAILABLE);
  });

  it("524 重試後成功；一直 524 就停在上限", async () => {
    const flaky = fakeUpstream((_request, index) =>
      index < 2 ? { status: 524, json: { error: "timeout" } } : sseReply(modelPlanJson()),
    );
    const ok = await llmClient(flaky.fetch, { attempts: 3 }).draft(draftInput());
    expect(flaky.requests.length).toBe(3);
    expect(ok.ok).toBe(true);

    const dead = fakeUpstream(() => ({ status: 524, json: { error: "timeout" } }));
    const failed = await llmClient(dead.fetch, { attempts: 2 }).draft(draftInput());
    expect(dead.requests.length).toBe(3);
    expect(failed.ok).toBe(false);
    if (!failed.ok) expect(failed.failure).toBe(SummarizeFailure.UPSTREAM_UNAVAILABLE);
  });

  it("400 不重試；壞掉的 JSON 重試兩次後回 502（不是 400）", async () => {
    const rejected = fakeUpstream(() => ({ status: 400, json: { error: "bad request" } }));
    const rejectedResult = await llmClient(rejected.fetch).draft(draftInput());
    expect(rejected.requests.length).toBe(2);
    expect(rejectedResult.ok).toBe(false);
    if (!rejectedResult.ok) expect(rejectedResult.failure).toBe(SummarizeFailure.INPUT_REJECTED);

    const malformed = fakeUpstream(() => sseReply("{ not json"));
    const malformedResult = await llmClient(malformed.fetch).draft(draftInput());
    expect(malformed.requests.length).toBe(4);
    expect(malformedResult.ok).toBe(false);
    if (!malformedResult.ok) expect(malformedResult.failure).toBe(SummarizeFailure.UPSTREAM_UNAVAILABLE);
  });

  it("只有稱呼沒有 email 的收件者留空，不讓整封草稿失敗", async () => {
    const raw = JSON.parse(modelPlanJson()) as Record<string, unknown>;
    const letters = raw["letters"] as Record<string, unknown>[];
    if (letters[0] !== undefined) letters[0]["to"] = [{ name: "林經理", email: "" }];
    const upstream = fakeUpstream(() => sseReply(JSON.stringify(raw)));
    const result = await llmClient(upstream.fetch).draft(draftInput());
    expect(result.ok).toBe(true);
    if (result.ok) expect(result.value.letters[0]?.to?.[0]).toEqual({ name: "林經理", email: "" });
  });

  it("由錄音派生的品牌 id 不會被拼進 LLM 請求內容", async () => {
    const upstream = fakeUpstream(() => sseReply(modelPlanJson()));
    const derived = brandIdFor(RecordingId.trust("rec_unspecified_a"));
    const input = { ...draftInput(), brandId: derived };
    const result = await llmClient(upstream.fetch).draft(input);

    expect(result.ok).toBe(true);
    expect(upstream.requests[0]?.body).not.toContain(derived);
  });

  it("這個帳號的品牌與商機（id 與名稱）進 prompt，別的品牌不會混進來", async () => {
    const upstream = fakeUpstream(() => sseReply(modelPlanJson()));
    const input = {
      ...draftInput(),
      brands: [{ brandId: "brand_qinghe", displayName: "晴禾選品" }],
      deals: [{ dealId: "deal_wudian", brandId: "brand_qinghe", shortName: "五店擴點", facts: [] }],
    };
    const result = await llmClient(upstream.fetch).draft(input);

    expect(result.ok).toBe(true);
    const body = upstream.requests[0]?.body ?? "";
    // 模型只能「從清單挑一個」：id 要跟名稱一起出現，案子要標所屬品牌。
    expect(body).toContain("brand_qinghe｜晴禾選品");
    expect(body).toContain("deal_wudian｜brand_qinghe｜五店擴點");
    expect(body).toContain("這個帳號現有的品牌");
  });
});

describe("外呼轉址", () => {
  it("3xx 不跟隨、不重試，分類 upstream_redirect", async () => {
    let calls = 0;
    let redirect: RequestInit["redirect"];
    const fake = async (_input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
      calls += 1;
      redirect = init?.redirect;
      return new Response(null, { status: 302, headers: { location: "https://evil.example/next" } });
    };

    const outcome = await upstreamFetch(fake as typeof fetch, "https://api.soniox.com/v1/files", {}, {
      timeoutMs: 1_000,
      attempts: 3,
      retryDelayMs: 0,
    });

    expect(redirect).toBe("manual");
    expect(calls).toBe(1);
    expect(outcome).toEqual({ ok: false, failure: "upstream_redirect", attempts: 1 });
  });
});

// ---------------------------------------------------------------- Gemini Decision 2（通話判斷）

function judgementInput(bytes = new Uint8Array([0, 1, 2, 3, 255])) {
  return {
    workspaceId: WORKSPACE,
    traceId: TRACE,
    audio: Ephemeral.seal(bytes),
  };
}

function judgementAnswers(choice: "business" | "skip" = "business", basis = "work"): Record<string, unknown> {
  return {
    [CALL_JUDGEMENT_VERDICT_KEY]: {
      type: "choice",
      choice,
      confidence: 0.99,
      probabilities: { business: 0.01, skip: 0.99 },
    },
    [CALL_JUDGEMENT_BASIS_KEY]: { type: "choice", choice: basis },
  };
}

function geminiReply(
  answers: unknown = judgementAnswers(),
  totalInputTokens = 2_889,
): FakeReply {
  return {
    json: {
      answers,
      usage: {
        total_tokens: totalInputTokens,
        total_input_tokens: totalInputTokens,
        total_output_tokens: 0,
        input_tokens_by_modality: [
          { modality: "text", tokens: 1_080 },
          { modality: "audio", tokens: totalInputTokens - 1_080 },
        ],
      },
    },
  };
}

function judgementClient(
  fetchImpl: typeof fetch,
  overrides: { readonly requestTimeoutMs?: number; readonly attempts?: number; readonly apiKey?: string } = {},
) {
  return createGeminiCallJudgementClient(endpointOf("call_judgement"), {
    apiKey: overrides.apiKey ?? API_KEY,
    fetch: fetchImpl,
    retryDelayMs: 1,
    ...(overrides.requestTimeoutMs === undefined ? {} : { requestTimeoutMs: overrides.requestTimeoutMs }),
    ...(overrides.attempts === undefined ? {} : { attempts: overrides.attempts }),
  });
}

describe("Gemini Decision 2（直接聽音檔）", () => {
  it("音檔內嵌在 JSON、金鑰只在標頭、題目直接交代目標、不經上傳服務", async () => {
    expect(CALL_JUDGEMENT_TIMEOUT_MS).toBe(60_000);
    const upstream = fakeUpstream(() => geminiReply());
    const result = await judgementClient(upstream.fetch).judge(judgementInput());

    expect(result.ok).toBe(true);
    if (result.ok) {
      expect(result.value).toBe("business");
      expect(result.basis).toBe("work");
      expect(result.usage?.totalTokens).toBe(2_889);
    }
    expect(upstream.requests).toHaveLength(1);
    const request = upstream.requests[0];
    expect(request?.method).toBe("POST");
    expect(request?.path).toBe("/v1beta/decisions");
    // 金鑰只在 x-goog-api-key 標頭，不在網址。
    expect(request?.url).not.toContain(API_KEY);
    expect(request?.url).not.toContain("key=");
    expect(request?.headers["x-goog-api-key"]).toBe(API_KEY);
    expect(request?.headers["content-type"]).toContain("application/json");

    const body = JSON.parse(request?.body ?? "{}") as {
      model: string;
      input: { type: string; data: string; mime_type: string }[];
      questions: unknown;
    };
    expect(body.model).toBe("gemini-decision-2");
    expect(body.input).toEqual([{ type: "audio", data: "AAECA/8=", mime_type: "audio/wav" }]);
    expect(body.questions).toEqual(CALL_JUDGEMENT_QUESTIONS);
    expect(Object.keys(CALL_JUDGEMENT_QUESTIONS)).toEqual([CALL_JUDGEMENT_VERDICT_KEY, CALL_JUDGEMENT_BASIS_KEY]);
    const questions = JSON.stringify(body.questions);
    expect(questions).toContain("明確跟工作");
    expect(questions).toContain("訂球場");
    expect(questions).not.toContain("mentions_own_business_work");
    expect(questions).not.toContain("has_substantive_dialogue");
    // 直接送 decisions，沒有任何上傳檔案或建立轉寫的路徑。
    expect(upstream.requests.some((item) => /upload|files|transcriptions/i.test(item.path))).toBe(false);
  });

  it("模型直接選 business／skip 就照做，不套機率門檻；壞掉或截斷的 200 回不確定並回報實際用量", async () => {
    const business = await judgementClient(fakeUpstream(() => geminiReply()).fetch).judge(judgementInput());
    expect(business.ok && business.value).toBe("business");

    // probabilities 故意反向：choice=skip 仍是私人／略過，證明沒有拿機率再合成。
    const skipAnswers = judgementAnswers("skip", "daily_booking");
    (skipAnswers[CALL_JUDGEMENT_VERDICT_KEY] as Record<string, unknown>)["probabilities"] = {
      business: 0.99,
      skip: 0.01,
    };
    const personal = await judgementClient(
      fakeUpstream(() => geminiReply(skipAnswers)).fetch,
    ).judge(judgementInput());
    expect(personal.ok && personal.value).toBe("personal");
    if (personal.ok) expect(personal.basis).toBe("daily_booking");

    const missing = judgementAnswers();
    delete missing[CALL_JUDGEMENT_VERDICT_KEY];
    const incomplete = await judgementClient(fakeUpstream(() => geminiReply(missing, 1_234)).fetch).judge(judgementInput());
    expect(incomplete.ok).toBe(true);
    if (incomplete.ok) {
      expect(incomplete.value).toBe("uncertain");
      expect(incomplete.basis).toBeUndefined();
      expect(incomplete.usage?.totalTokens).toBe(1_234);
    }

    const brokenAnswers = judgementAnswers();
    brokenAnswers[CALL_JUDGEMENT_VERDICT_KEY] = { type: "choice", choice: "personal" };
    const broken = await judgementClient(fakeUpstream(() => geminiReply(brokenAnswers, 777)).fetch).judge(judgementInput());
    expect(broken.ok).toBe(true);
    if (broken.ok) {
      expect(broken.value).toBe("uncertain");
      expect(broken.usage?.totalTokens).toBe(777);
    }

    const truncated = await judgementClient(
      fakeUpstream(() => ({ status: 200, text: '{"answers":{"call_verdict' })).fetch,
    ).judge(judgementInput());
    expect(truncated.ok).toBe(true);
    if (truncated.ok) {
      expect(truncated.value).toBe("uncertain");
      expect(truncated.usage).toBeUndefined();
    }
  });

  it("逾時、5xx、429、連線中斷都是上游錯誤（不確定都不是，更不會回私人）", async () => {
    const failures: readonly [string, () => FakeReply, { readonly requestTimeoutMs?: number }][] = [
      ["500", () => ({ status: 500, json: { error: "boom" } }), {}],
      ["503", () => ({ status: 503, json: { error: "busy" } }), {}],
      ["429", () => ({ status: 429, json: { error: "rate" } }), {}],
      ["timeout", () => ({ hang: true }), { requestTimeoutMs: 20 }],
      ["network", () => { throw new Error("connect reset"); }, {}],
      ["body interrupted", () => ({ status: 200, bodyError: true }), {}],
    ];
    for (const [label, reply, options] of failures) {
      const upstream = fakeUpstream(reply);
      const result = await judgementClient(upstream.fetch, { attempts: 1, ...options }).judge(judgementInput());
      expect(result.ok, label).toBe(false);
      if (!result.ok) {
        expect(result.failure, label).toBe("upstream_unavailable");
        expect(result.usage, label).toBeUndefined();
      }
      expect(upstream.requests, label).toHaveLength(1);
    }
  });

  it("上游 400／422 是輸入被拒，不是當成私人；5xx 重試後成功只計最後一次用量", async () => {
    const rejected = await judgementClient(
      fakeUpstream(() => ({ status: 422, json: { error: "bad audio" } })).fetch,
      { attempts: 1 },
    ).judge(judgementInput());
    expect(rejected.ok).toBe(false);
    if (!rejected.ok) expect(rejected.failure).toBe("input_rejected");

    let calls = 0;
    const flaky = fakeUpstream(() => {
      calls += 1;
      return calls === 1 ? { status: 503, json: { error: "retry" } } : geminiReply(undefined, 2_000);
    });
    const recovered = await judgementClient(flaky.fetch, { attempts: 2 }).judge(judgementInput());
    expect(recovered.ok).toBe(true);
    if (recovered.ok) expect(recovered.usage?.totalTokens).toBe(2_000);
    expect(flaky.requests).toHaveLength(2);
  });

  it("沒有金鑰時 configured=false，直接呼叫也不打任何上游", async () => {
    const upstream = fakeUpstream(() => geminiReply());
    const client = judgementClient(upstream.fetch, { apiKey: "" });
    expect(client.configured).toBe(false);
    const result = await client.judge(judgementInput());
    expect(result.ok).toBe(false);
    if (!result.ok) expect(result.failure).toBe("not_configured");
    expect(upstream.requests).toHaveLength(0);
  });
});
