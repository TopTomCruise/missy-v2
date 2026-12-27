import { env, evictDurableObject, runDurableObjectAlarm, runInDurableObject } from "cloudflare:test";
import { describe, expect, it, vi } from "vitest";

import { Ephemeral } from "../src/ephemeral";
import { TraceId, WorkspaceId } from "../src/ids";
import { createFakeProviders } from "../src/providers/index";
import { createSonioxSttClient } from "../src/providers/stt";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import { fakeUpstream, type FakeReply, type RecordedRequest } from "./fake-upstream";
import { call, makeApp, pendingCleanupRows, pullTranscription, runWorkspaceAlarm, tokenFor, uniqueWorkspace } from "./support";

const API_KEY = "test-key-do-not-log-not-a-real-key";

function sonioxEndpoint(): ZdrEndpoint {
  const spec = whitelistedSpecs().find((candidate) => candidate.kind === "stt");
  if (!spec) throw new Error("白名單缺少 STT");
  return ZdrEndpoint.approve(spec);
}

function failingDeleteReplies(request: RecordedRequest): FakeReply {
  if (request.method === "POST" && request.path === "/v1/files") return { json: { id: "file_retry" } };
  if (request.method === "POST" && request.path === "/v1/transcriptions") return { json: { id: "tr_retry" } };
  if (request.method === "GET" && request.path === "/v1/transcriptions/tr_retry") return { json: { status: "completed" } };
  if (request.method === "GET" && request.path === "/v1/transcriptions/tr_retry/transcript") {
    return { json: { text: "這段照樣回手機" } };
  }
  if (request.method === "DELETE") return { status: 500, json: { error: "boom" } };
  return { status: 404, json: {} };
}

function appWithDeletes(fetchImpl: typeof fetch) {
  const fake = createFakeProviders();
  return makeApp({
    providers: {
      stt: createSonioxSttClient(sonioxEndpoint(), {
        apiKey: API_KEY,
        fetch: fetchImpl,
        pollIntervalMs: 1,
        retryDelayMs: 1,
        cleanupAttempts: 3,
      }),
      llm: fake.llm,
      judgement: fake.judgement,
    },
  });
}

function workspaceStub(workspace: string) {
  return env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
}

/** 把待刪紀錄推回 31 分鐘前，模擬「請求已完成／已中止，alarm 到期」。 */
async function makeCleanupDue(workspace: string): Promise<void> {
  await runInDurableObject(workspaceStub(workspace), (_instance, state) => {
    const past = new Date(Date.now() - 31 * 60_000).toISOString();
    state.storage.sql.exec("UPDATE pending_cleanup SET created_at = ?", past);
  });
}

/** 假上游刪除回應：轉寫已刪（404 也算刪掉），檔案回 204。 */
function stubCleanupFetch(): void {
  vi.stubGlobal("fetch", async (input: RequestInfo | URL) => {
    const url = typeof input === "string" ? input : input instanceof URL ? input.toString() : input.url;
    const path = new URL(url).pathname;
    if (path.startsWith("/v1/transcriptions/")) return new Response(null, { status: 404 });
    if (path.startsWith("/v1/files/")) return new Response(null, { status: 204 });
    return new Response(null, { status: 500 });
  });
}

async function uploadWithFailingCleanup(app: ReturnType<typeof makeApp>, token: string, recording: string, workspace: string) {
  const uploaded = await call(app, "PUT", `/v1/recordings/${recording}/segments/0`, {
    token,
    raw: new Uint8Array([5, 6, 7]),
    headers: {
      "x-recording-started-at": "1797000000000",
      "x-local-digest": `sha256_${recording}`,
      "x-segment-start-ms": "0",
      "x-segment-end-ms": "600000",
    },
  });
  expect(uploaded.status).toBe(202);
  await runWorkspaceAlarm(workspace);
  const pulled = await pullTranscription(app, token, recording);
  expect(pulled.body.transcripts[0]?.text).toBe("這段照樣回手機");
}

describe("上游刪除待辦（DO alarm）", () => {
  it("Soniox 資源建立當下就登記待刪，成功刪除才銷帳", async () => {
    const events: string[] = [];
    const ledger = {
      track: async (resource: string, externalId: string) => {
        events.push(`track:${resource}:${externalId}`);
      },
      clear: async (resource: string, externalId: string) => {
        events.push(`clear:${resource}:${externalId}`);
      },
    };
    const upstream = fakeUpstream((request) => {
      if (request.method === "POST" && request.path === "/v1/files") return { json: { id: "file_created" } };
      if (request.method === "POST" && request.path === "/v1/transcriptions") {
        expect(events).toContain("track:file:file_created");
        return { json: { id: "tr_created" } };
      }
      if (request.method === "GET" && request.path === "/v1/transcriptions/tr_created") {
        expect(events).toContain("track:transcription:tr_created");
        return { json: { status: "completed", audio_duration_ms: 600_000 } };
      }
      if (request.method === "GET" && request.path === "/v1/transcriptions/tr_created/transcript") {
        return { json: { text: "測試逐字稿" } };
      }
      if (request.method === "DELETE") return { status: 204 };
      return { status: 404, json: {} };
    });
    const client = createSonioxSttClient(sonioxEndpoint(), {
      apiKey: API_KEY,
      fetch: upstream.fetch,
      pollIntervalMs: 1,
      retryDelayMs: 1,
    });

    const result = await client.transcribe({
      workspaceId: WorkspaceId.trust("ws_qinghe"),
      traceId: TraceId.trust("trace_cleanup_track"),
      audio: Ephemeral.seal(new Uint8Array([1, 2, 3])),
      index: 0,
      startMs: 0,
      endMs: 600_000,
      hints: [],
      cleanup: ledger,
    });

    expect(result.ok).toBe(true);
    expect(events).toEqual([
      "track:file:file_created",
      "track:transcription:tr_created",
      "clear:transcription:tr_created",
      "clear:file:file_created",
    ]);
  });

  it("請求中止後已建立的資源仍留在 DO，alarm 會接手", async () => {
    const fake = createFakeProviders();
    const app = makeApp({
      providers: {
        stt: {
          async transcribe() {
            throw new Error("client disconnected");
          },
          async submit(input) {
            await input.cleanup?.track("file", "file_aborted");
            await input.cleanup?.track("transcription", "tr_aborted");
            throw new Error("client disconnected");
          },
          async poll() {
            throw new Error("client disconnected");
          },
          async discard() {
            return { transcription: "skipped", file: "skipped", attempts: 0, pendingTranscriptionId: null, pendingFileId: null };
          },
        },
        llm: fake.llm,
        judgement: fake.judgement,
      },
    });
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);

    const crashed = await call(app, "PUT", "/v1/recordings/rec_cleanup_abort/segments/0", {
      token,
      raw: new Uint8Array([1, 2, 3]),
      headers: {
        "x-recording-started-at": "1797000000000",
        "x-local-digest": "sha256_cleanup_abort",
        "x-segment-start-ms": "0",
        "x-segment-end-ms": "1000",
      },
    });
    expect(crashed.status).toBe(500);

    const rows = await pendingCleanupRows(workspace);
    expect(rows.map((row) => row.externalId).sort()).toEqual(["file_aborted", "tr_aborted"]);
    const alarm = await runInDurableObject(workspaceStub(workspace), (_instance, state) => state.storage.getAlarm());
    expect(alarm).not.toBeNull();
  });

  it("第一次刪除全失敗：逐字稿照回，id 記進 DO；alarm 重試成功後清掉（404 視為已刪）", async () => {
    const upstream = fakeUpstream(failingDeleteReplies);
    const app = appWithDeletes(upstream.fetch);
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);

    await uploadWithFailingCleanup(app, token, "rec_cleanup_retry", workspace);

    expect(await pendingCleanupRows(workspace)).toEqual([
      expect.objectContaining({ resource: "file", externalId: "file_retry", attempts: 0 }),
      expect.objectContaining({ resource: "transcription", externalId: "tr_retry", attempts: 0 }),
    ]);
    const scheduled = await runInDurableObject(workspaceStub(workspace), (_instance, state) => state.storage.getAlarm());
    expect(scheduled).not.toBeNull();
    await makeCleanupDue(workspace);

    stubCleanupFetch();
    try {
      expect(await runDurableObjectAlarm(workspaceStub(workspace))).toBe(true);
    } finally {
      vi.unstubAllGlobals();
    }

    expect(await pendingCleanupRows(workspace)).toEqual([]);
    // 清理完成後仍有未拉回的暫存逐字稿，alarm 留給 TTL 到期清除；手機確認後就沒有下一次。
    const pulled = await pullTranscription(app, token, "rec_cleanup_retry");
    expect(pulled.body.transcripts[0]?.text).toBe("這段照樣回手機");
    expect((await call(app, "POST", "/v1/recordings/rec_cleanup_retry/transcription/confirm", {
      token,
      json: { draftId: pulled.body.draftId },
    })).status).toBe(200);
    const alarm = await runInDurableObject(workspaceStub(workspace), (_instance, state) => state.storage.getAlarm());
    expect(alarm).toBeNull();
  });

  it("紀錄只在 DO 儲存：evict 重啟後還在，alarm 也還排著", async () => {
    const upstream = fakeUpstream(failingDeleteReplies);
    const app = appWithDeletes(upstream.fetch);
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);

    await uploadWithFailingCleanup(app, token, "rec_cleanup_restart", workspace);
    const stub = workspaceStub(workspace);
    await evictDurableObject(stub);

    const rows = await pendingCleanupRows(workspace);
    expect(rows.map((row) => row.externalId).sort()).toEqual(["file_retry", "tr_retry"]);
    const alarm = await runInDurableObject(stub, (_instance, state) => state.storage.getAlarm());
    expect(alarm).not.toBeNull();
  });

  it("超過 24 小時仍失敗：記一次 upstream_cleanup_stuck，不含 id 或內容，之後繼續退避", async () => {
    const upstream = fakeUpstream(failingDeleteReplies);
    const app = appWithDeletes(upstream.fetch);
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);

    await uploadWithFailingCleanup(app, token, "rec_cleanup_stuck", workspace);
    const stub = workspaceStub(workspace);
    const old = new Date(Date.now() - 25 * 60 * 60_000).toISOString();
    await runInDurableObject(stub, (_instance, state) => {
      state.storage.sql.exec("UPDATE pending_cleanup SET created_at = ?", old);
    });

    vi.stubGlobal("fetch", async () => new Response(null, { status: 500 }));
    const logs: string[] = [];
    const spy = vi.spyOn(console, "log").mockImplementation((line: unknown) => {
      logs.push(String(line));
    });
    try {
      expect(await runDurableObjectAlarm(stub)).toBe(true);
      expect(await runDurableObjectAlarm(stub)).toBe(true);
    } finally {
      spy.mockRestore();
      vi.unstubAllGlobals();
    }

    const stuck = logs
      .map((line) => JSON.parse(line) as Record<string, unknown>)
      .filter((event) => event["evt"] === "upstream_cleanup_stuck");
    expect(stuck.map((event) => event["resource"]).sort()).toEqual(["file", "transcription"]);
    for (const event of stuck) {
      expect(Object.keys(event).sort()).toEqual([
        "attempts",
        "errorClass",
        "evt",
        "resource",
        "traceId",
        "upstream",
        "workspaceId",
      ]);
      expect(event["errorClass"]).toBe("delete_stuck");
      expect(event["attempts"]).toBe(1);
      expect(event["workspaceId"]).toBe(workspace);
    }
    // 卡住只記一次，重試不會洗版；事件裡沒有外部 id 或逐字稿。
    expect(logs.join("\n")).not.toContain("tr_retry");
    expect(logs.join("\n")).not.toContain("file_retry");
    expect(logs.join("\n")).not.toContain("這段照樣回手機");

    const rows = await pendingCleanupRows(workspace);
    expect(rows.map((row) => row.attempts)).toEqual([2, 2]);
    expect(rows.every((row) => row.stuckAt !== null)).toBe(true);
    const next = await runInDurableObject(stub, (_instance, state) => state.storage.getAlarm());
    expect(next).not.toBeNull();
    expect(next ?? 0).toBeGreaterThan(Date.now());
  });
});
