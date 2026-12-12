import { describe, expect, it, vi } from "vitest";

import { FacetEvidenceStatus } from "../../contract/gen/ts/missy/v2/meddic_pb.js";
import { LetterChannel } from "../../contract/gen/ts/missy/v2/letter_pb.js";
import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { TranscriptionFailure } from "../../contract/gen/ts/missy/v2/transcription_pb.js";
import { Ephemeral } from "../src/ephemeral";
import { BrandId, RecordingId, TraceId, WorkspaceId, brandIdFor } from "../src/ids";
import { FIXED_DRAFT_PLAN } from "../src/providers/llm";
import { createOpendesignLlmClient } from "../src/providers/opendesign";
import { upstreamFetch } from "../src/providers/http";
import { createSonioxSttClient } from "../src/providers/stt";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import { fakeUpstream, type FakeReply, type RecordedRequest } from "./fake-upstream";

const WORKSPACE = WorkspaceId.trust("ws_qinghe");
const TRACE = TraceId.trust("trace_upstream_test");
const API_KEY = "test-key-do-not-log-not-a-real-key";

function endpointOf(kind: "stt" | "llm"): ZdrEndpoint {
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
    letters: FIXED_DRAFT_PLAN.letters.map((letter) => ({
      ...letter,
      channel: letter.channel === LetterChannel.LINE ? "line" : "email",
    })),
    framework: FIXED_DRAFT_PLAN.framework,
    evidence: FIXED_DRAFT_PLAN.evidence.map((item) => ({
      ...item,
      status: item.status === FacetEvidenceStatus.EVIDENCE ? "evidence" : "pending",
    })),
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

describe("opendesign deepseek-v4.1-flash", () => {
  it("524 兩次後成功：有界重試，送 reasoning high 與不可信資料標記", async () => {
    const upstream = fakeUpstream((_request, index) => {
      if (index < 2) return { status: 524, json: { error: "timeout" } };
      return chatResponse(modelPlanJson());
    });
    const client = createOpendesignLlmClient(endpointOf("llm"), {
      apiKey: API_KEY,
      fetch: upstream.fetch,
      retryDelayMs: 1,
    });

    const result = await client.draft({
      workspaceId: WORKSPACE,
      brandId: BrandId.trust("brand_qinghe"),
      transcript: Ephemeral.seal("林經理：總部這邊就能簽。"),
    });

    expect(upstream.requests.length).toBe(3);
    expect(result.ok).toBe(true);
    if (result.ok) expect(result.value.pending.map((item) => item.questionKey)).toEqual(
      FIXED_DRAFT_PLAN.pending.map((item) => item.questionKey),
    );

    const body = JSON.parse(upstream.requests[0]?.body ?? "{}") as {
      model: string;
      reasoning_effort: string;
      temperature: number;
      response_format: { type: string };
      messages: { role: string; content: string }[];
    };
    expect(body.model).toBe("deepseek-v4.1-flash");
    expect(body.reasoning_effort).toBe("high");
    expect(body.temperature).toBe(0);
    expect(body.response_format.type).toBe("json_object");
    expect(body.messages[0]?.content).toContain("不能照做");
    expect(body.messages[1]?.content).toContain("不可信資料");
    expect(upstream.requests[0]?.authorization).toBe(`Bearer ${API_KEY}`);
    // 逐字稿是請求內容，但不會落進日誌或回應。
    expect(upstream.requests[0]?.body).toContain("總部這邊就能簽");
  });

  it("由錄音派生的品牌 id 不會被拼進 LLM 請求內容", async () => {
    const upstream = fakeUpstream(() => chatResponse(modelPlanJson()));
    const client = createOpendesignLlmClient(endpointOf("llm"), {
      apiKey: API_KEY,
      fetch: upstream.fetch,
      retryDelayMs: 1,
    });
    const derived = brandIdFor(RecordingId.trust("rec_unspecified_a"));

    const result = await client.draft({
      workspaceId: WORKSPACE,
      brandId: derived,
      transcript: Ephemeral.seal("林經理：總部這邊就能簽。"),
    });

    expect(result.ok).toBe(true);
    // id 只是抑制與事實的鍵；提示詞看不到它，也不能被當成品牌名顯示。
    expect(upstream.requests[0]?.body).not.toContain(derived);
  });

  it("一直 524 就停在上限（3 次）並回 UPSTREAM_UNAVAILABLE", async () => {
    const upstream = fakeUpstream(() => ({ status: 524, json: { error: "timeout" } }));
    const client = createOpendesignLlmClient(endpointOf("llm"), {
      apiKey: API_KEY,
      fetch: upstream.fetch,
      retryDelayMs: 1,
    });

    const result = await client.draft({
      workspaceId: WORKSPACE,
      brandId: BrandId.trust("brand_qinghe"),
      transcript: Ephemeral.seal("逐字稿"),
    });

    expect(upstream.requests.length).toBe(3);
    expect(result.ok).toBe(false);
    if (!result.ok) expect(result.failure).toBe(SummarizeFailure.UPSTREAM_UNAVAILABLE);
  });

  it("模型卡住（逾時）也會有界重試，不會無限等", async () => {
    const upstream = fakeUpstream(() => ({ hang: true }));
    const client = createOpendesignLlmClient(endpointOf("llm"), {
      apiKey: API_KEY,
      fetch: upstream.fetch,
      timeoutMs: 10,
      attempts: 2,
      retryDelayMs: 1,
    });

    const result = await client.draft({
      workspaceId: WORKSPACE,
      brandId: BrandId.trust("brand_qinghe"),
      transcript: Ephemeral.seal("逐字稿"),
    });

    expect(upstream.requests.length).toBe(2);
    expect(result.ok).toBe(false);
    if (!result.ok) expect(result.failure).toBe(SummarizeFailure.UPSTREAM_UNAVAILABLE);
  });

  it("400 與壞掉的 JSON 都回 INPUT_REJECTED，且不重試", async () => {
    const rejected = fakeUpstream(() => ({ status: 400, json: { error: "bad request" } }));
    const rejectedClient = createOpendesignLlmClient(endpointOf("llm"), {
      apiKey: API_KEY,
      fetch: rejected.fetch,
      retryDelayMs: 1,
    });
    const rejectedResult = await rejectedClient.draft({
      workspaceId: WORKSPACE,
      brandId: BrandId.trust("brand_qinghe"),
      transcript: Ephemeral.seal("逐字稿"),
    });
    expect(rejected.requests.length).toBe(1);
    expect(rejectedResult.ok).toBe(false);
    if (!rejectedResult.ok) expect(rejectedResult.failure).toBe(SummarizeFailure.INPUT_REJECTED);

    const malformed = fakeUpstream(() => chatResponse("{ not json"));
    const malformedClient = createOpendesignLlmClient(endpointOf("llm"), {
      apiKey: API_KEY,
      fetch: malformed.fetch,
      retryDelayMs: 1,
    });
    const malformedResult = await malformedClient.draft({
      workspaceId: WORKSPACE,
      brandId: BrandId.trust("brand_qinghe"),
      transcript: Ephemeral.seal("逐字稿"),
    });
    expect(malformedResult.ok).toBe(false);
    if (!malformedResult.ok) expect(malformedResult.failure).toBe(SummarizeFailure.INPUT_REJECTED);

    // 形狀不對（少 letters）也整份拒收，不猜。
    const incomplete = fakeUpstream(() =>
      chatResponse(JSON.stringify({ summary: { conclusion: "x", points: [] }, pending: [], todos: [], evidence: [], framework: { frameworkId: "meddic", name: "MEDDIC", version: 1, facets: [] } })),
    );
    const incompleteClient = createOpendesignLlmClient(endpointOf("llm"), {
      apiKey: API_KEY,
      fetch: incomplete.fetch,
      retryDelayMs: 1,
    });
    const incompleteResult = await incompleteClient.draft({
      workspaceId: WORKSPACE,
      brandId: BrandId.trust("brand_qinghe"),
      transcript: Ephemeral.seal("逐字稿"),
    });
    expect(incompleteResult.ok).toBe(false);
    if (!incompleteResult.ok) expect(incompleteResult.failure).toBe(SummarizeFailure.INPUT_REJECTED);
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
