import { env, evictDurableObject, runDurableObjectAlarm, runInDurableObject } from "cloudflare:test";
import { describe, expect, it, vi } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import { createSonioxSttClient } from "../src/providers/stt";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import { fakeUpstream, type FakeReply, type RecordedRequest } from "./fake-upstream";
import { call, makeApp, pendingCleanupRows, tokenFor, uniqueWorkspace } from "./support";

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
    },
  });
}

function workspaceStub(workspace: string) {
  return env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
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

async function uploadWithFailingCleanup(app: ReturnType<typeof makeApp>, token: string, recording: string) {
  const uploaded = await call<{ text: string | null }>(app, "PUT", `/v1/recordings/${recording}/segments/0`, {
    token,
    raw: new Uint8Array([5, 6, 7]),
    headers: {
      "x-local-digest": `sha256_${recording}`,
      "x-segment-start-ms": "0",
      "x-segment-end-ms": "600000",
    },
  });
  expect(uploaded.status).toBe(200);
  expect(uploaded.body.text).toBe("這段照樣回手機");
}

describe("上游刪除待辦（DO alarm）", () => {
  it("第一次刪除全失敗：逐字稿照回，id 記進 DO；alarm 重試成功後清掉（404 視為已刪）", async () => {
    const upstream = fakeUpstream(failingDeleteReplies);
    const app = appWithDeletes(upstream.fetch);
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);

    await uploadWithFailingCleanup(app, token, "rec_cleanup_retry");

    expect(await pendingCleanupRows(workspace)).toEqual([
      expect.objectContaining({ resource: "file", externalId: "file_retry", attempts: 0 }),
      expect.objectContaining({ resource: "transcription", externalId: "tr_retry", attempts: 0 }),
    ]);
    const scheduled = await runInDurableObject(workspaceStub(workspace), (_instance, state) => state.storage.getAlarm());
    expect(scheduled).not.toBeNull();

    stubCleanupFetch();
    try {
      expect(await runDurableObjectAlarm(workspaceStub(workspace))).toBe(true);
    } finally {
      vi.unstubAllGlobals();
    }

    expect(await pendingCleanupRows(workspace)).toEqual([]);
    const alarm = await runInDurableObject(workspaceStub(workspace), (_instance, state) => state.storage.getAlarm());
    expect(alarm).toBeNull();
  });

  it("紀錄只在 DO 儲存：evict 重啟後還在，alarm 也還排著", async () => {
    const upstream = fakeUpstream(failingDeleteReplies);
    const app = appWithDeletes(upstream.fetch);
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);

    await uploadWithFailingCleanup(app, token, "rec_cleanup_restart");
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

    await uploadWithFailingCleanup(app, token, "rec_cleanup_stuck");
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
