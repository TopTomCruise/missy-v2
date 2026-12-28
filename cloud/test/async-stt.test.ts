import { describe, expect, it } from "vitest";

import { Ephemeral } from "../src/ephemeral";
import { TraceId, WorkspaceId } from "../src/ids";
import { createSonioxSttClient } from "../src/providers/stt";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import { fakeUpstream, type FakeReply, type RecordedRequest } from "./fake-upstream";

const API_KEY = "test-key-do-not-log-not-a-real-key";
const WORKSPACE = WorkspaceId.trust("ws_qinghe");
const TRACE = TraceId.trust("trace_async_stt");

function endpoint(): ZdrEndpoint {
  const spec = whitelistedSpecs().find((candidate) => candidate.kind === "stt");
  if (!spec) throw new Error("白名單缺少 STT");
  return ZdrEndpoint.approve(spec);
}

function input() {
  return {
    workspaceId: WORKSPACE,
    traceId: TRACE,
    audio: Ephemeral.seal(new Uint8Array([1, 2, 3])),
    index: 0,
    startMs: 0,
    endMs: 600_000,
    hints: ["91APP"],
  };
}

function pollInput() {
  return {
    workspaceId: WORKSPACE,
    traceId: TRACE,
    transcriptionId: "tr_async",
    fileId: "file_async",
    index: 0,
    startMs: 0,
    endMs: 600_000,
  };
}

describe("Soniox 非同步 submit／poll（票 #486）", () => {
  it("submit 只上傳與建轉寫立刻返回，不輪詢；poll 完成才取逐字稿並立刻刪轉寫與檔案", async () => {
    let statusCalls = 0;
    const upstream = fakeUpstream((request: RecordedRequest): FakeReply => {
      if (request.method === "POST" && request.path === "/v1/files") return { json: { id: "file_async" } };
      if (request.method === "POST" && request.path === "/v1/transcriptions") return { json: { id: "tr_async" } };
      if (request.method === "GET" && request.path === "/v1/transcriptions/tr_async") {
        statusCalls += 1;
        return { json: statusCalls === 1 ? { status: "processing" } : { status: "completed", audio_duration_ms: 600_000 } };
      }
      if (request.method === "GET" && request.path === "/v1/transcriptions/tr_async/transcript") {
        return { json: { text: "非同步逐字稿", tokens: [{ text: "非同步逐字稿", start_ms: 0, end_ms: 1_000, speaker: 1 }] } };
      }
      if (request.method === "DELETE") return { status: 204 };
      return { status: 404, json: {} };
    });
    const client = createSonioxSttClient(endpoint(), { apiKey: API_KEY, fetch: upstream.fetch, retryDelayMs: 1 });

    const submitted = await client.submit(input());
    expect(submitted.ok).toBe(true);
    if (!submitted.ok) return;
    expect(submitted.transcriptionId).toBe("tr_async");
    expect(upstream.requests.map((request) => `${request.method} ${request.path}`)).toEqual([
      "POST /v1/files",
      "POST /v1/transcriptions",
    ]);

    const pending = await client.poll(pollInput());
    expect(pending.kind).toBe("pending");
    expect(upstream.requests.filter((request) => request.method === "DELETE")).toHaveLength(0);

    const completed = await client.poll(pollInput());
    expect(completed.kind).toBe("completed");
    if (completed.kind !== "completed") return;
    expect(completed.text.use((value) => value)).toBe("非同步逐字稿");
    expect(completed.segments.use((value) => value)).toHaveLength(1);
    expect(completed.audioMs).toBe(600_000);
    expect(completed.cleanup.transcription).toBe("deleted");
    expect(completed.cleanup.file).toBe("deleted");
    expect(
      upstream.requests
        .filter((request) => request.method === "DELETE")
        .map((request) => request.path)
        .sort(),
    ).toEqual(["/v1/files/file_async", "/v1/transcriptions/tr_async"]);
  });

  it("poll 遇到上游 5xx 是可重試失敗且不先刪；discard 才清理兩個資源", async () => {
    const upstream = fakeUpstream((request: RecordedRequest): FakeReply => {
      if (request.method === "GET" && request.path === "/v1/transcriptions/tr_async") {
        return { status: 503, json: { error: "busy" } };
      }
      if (request.method === "DELETE") return { status: 204 };
      return { status: 404, json: {} };
    });
    const client = createSonioxSttClient(endpoint(), { apiKey: API_KEY, fetch: upstream.fetch, retryDelayMs: 1 });
    const failed = await client.poll(pollInput());
    expect(failed.kind).toBe("failed");
    if (failed.kind !== "failed") return;
    expect(failed.retryable).toBe(true);
    expect(upstream.requests.filter((request) => request.method === "DELETE")).toHaveLength(0);

    const discarded = await client.discard(pollInput());
    expect(discarded.transcription).toBe("deleted");
    expect(discarded.file).toBe("deleted");
    expect(
      upstream.requests
        .filter((request) => request.method === "DELETE")
        .map((request) => request.path)
        .sort(),
    ).toEqual(["/v1/files/file_async", "/v1/transcriptions/tr_async"]);
  });

  it("submit 建轉寫被上游拒絕（422）時刪掉已上傳檔案，回 AUDIO_UNREADABLE", async () => {
    const upstream = fakeUpstream((request: RecordedRequest): FakeReply => {
      if (request.method === "POST" && request.path === "/v1/files") return { json: { id: "file_bad" } };
      if (request.method === "POST" && request.path === "/v1/transcriptions") return { status: 422, json: { error: "bad audio" } };
      if (request.method === "DELETE") return { status: 204 };
      return { status: 404, json: {} };
    });
    const client = createSonioxSttClient(endpoint(), { apiKey: API_KEY, fetch: upstream.fetch, retryDelayMs: 1 });
    const result = await client.submit(input());
    expect(result.ok).toBe(false);
    if (result.ok) return;
    expect(result.failure).toBe(1);
    expect(result.cleanup.file).toBe("deleted");
    expect(upstream.requests.some((request) => request.method === "DELETE" && request.path === "/v1/files/file_bad")).toBe(true);
  });
});
