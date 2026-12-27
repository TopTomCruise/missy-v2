import { describe, expect, it, vi } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import { createSonioxSttClient } from "../src/providers/stt";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import { fakeUpstream, type FakeReply, type RecordedRequest } from "./fake-upstream";
import { call, makeApp, pullTranscription, runWorkspaceAlarm, storageContains, tokenFor, uniqueWorkspace } from "./support";

const API_KEY = "test-key-do-not-log-not-a-real-key";

interface UploadJson {
  text: string | null;
  segments?: { speakerLabel: string; startMs: string; endMs: string; text: string }[];
}

function sonioxEndpoint(): ZdrEndpoint {
  const spec = whitelistedSpecs().find((candidate) => candidate.kind === "stt");
  if (!spec) throw new Error("白名單缺少 STT");
  return ZdrEndpoint.approve(spec);
}

const vectorModules = import.meta.glob("../../contract/vectors/transcript-speaker-segments.json", {
  eager: true,
  import: "default",
}) as Record<string, Record<string, unknown>>;

function speakerVector(): Record<string, unknown> {
  const key = Object.keys(vectorModules)[0];
  const vector = key === undefined ? undefined : vectorModules[key];
  if (!vector) throw new Error("找不到 transcript-speaker-segments.json");
  return vector;
}

function appWithTranscript(tokens: unknown, text: string) {
  const upstream = fakeUpstream(
    (request: RecordedRequest): FakeReply => {
      if (request.method === "POST" && request.path === "/v1/files") return { json: { id: "file_segments" } };
      if (request.method === "POST" && request.path === "/v1/transcriptions") return { json: { id: "tr_segments" } };
      if (request.method === "GET" && request.path === "/v1/transcriptions/tr_segments") {
        return { json: { status: "completed" } };
      }
      if (request.method === "GET" && request.path === "/v1/transcriptions/tr_segments/transcript") {
        return { json: { text, tokens } };
      }
      if (request.method === "DELETE") return { status: 204, json: undefined };
      return { status: 404, json: {} };
    },
  );
  const fake = createFakeProviders();
  const app = makeApp({
    providers: {
      stt: createSonioxSttClient(sonioxEndpoint(), {
        apiKey: API_KEY,
        fetch: upstream.fetch,
        pollIntervalMs: 1,
        retryDelayMs: 1,
      }),
      llm: fake.llm,
      judgement: fake.judgement,
    },
  });
  return { app, upstream };
}

describe("講者分段（只在回應）", () => {
  it("契約向量重放：同一講者合併、時間碼換成整場毫秒、雲端與日誌都不留", async () => {
    const vector = speakerVector();
    const tokens = vector["soniox_tokens"];
    const text = "我們先用POS。好，下週再對。";
    const offset = Number(vector["segment_offset_ms"]);
    const expected = (vector["expected_segments"] as Record<string, string>[]).map((segment) => ({
      speakerLabel: segment["speaker_label"],
      startMs: segment["start_ms"],
      endMs: segment["end_ms"],
      text: segment["text"],
    }));

    const { app, upstream } = appWithTranscript(tokens, text);
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const logs: string[] = [];
    const spy = vi.spyOn(console, "log").mockImplementation((line: unknown) => {
      logs.push(String(line));
    });
    let uploaded;
    try {
      uploaded = await call<UploadJson>(app, "PUT", `/v1/recordings/rec_speaker_1/segments/1`, {
        token,
        raw: new Uint8Array([7, 7, 7]),
        headers: {
          "x-recording-started-at": "1797000000000",
          "x-local-digest": "sha256_speaker_seg_1",
          "x-segment-start-ms": String(offset),
          "x-segment-end-ms": String(offset + 3_000),
        },
      });
    } finally {
      spy.mockRestore();
    }

    expect(uploaded.status).toBe(202);
    await runWorkspaceAlarm(workspace);
    const pulled = await pullTranscription(app, token, "rec_speaker_1");
    expect(pulled.body.transcripts[0]?.text).toBe(text);
    expect(pulled.body.transcripts[0]?.segments).toEqual(expected);
    expect(pulled.body.transcripts[0]?.segments.map((segment) => segment.speakerLabel)).toEqual(["講者 1", "講者 2"]);

    // 確認前暫存只在 DO；日誌從頭到尾都不含逐字稿或講者文字。
    expect(await storageContains(workspace, text)).toBe(true);
    expect(logs.join("\n")).not.toContain(text);
    expect(logs.join("\n")).not.toContain(API_KEY);

    // 取回後刪轉寫與檔案；手機確認後清暫存正文與講者分段。
    expect(
      upstream.requests
        .filter((request) => request.method === "DELETE")
        .map((request) => request.path)
        .sort(),
    ).toEqual(["/v1/files/file_segments", "/v1/transcriptions/tr_segments"]);
    const confirmed = await call(app, "POST", "/v1/recordings/rec_speaker_1/transcription/confirm", {
      token,
      json: { draftId: pulled.body.draftId, segmentIndices: [1] },
    });
    expect(confirmed.status).toBe(200);
    expect(await storageContains(workspace, text)).toBe(false);
    expect(await storageContains(workspace, "講者 1")).toBe(false);
  });

  it("上游沒給講者標籤時仍是一段，不讓手機看到空陣列", async () => {
    const tokens = [
      { text: "先", start_ms: 0, end_ms: 200 },
      { text: "這樣。", start_ms: 220, end_ms: 600 },
    ];
    const { app } = appWithTranscript(tokens, "先這樣。");
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);

    const uploaded = await call<UploadJson>(app, "PUT", `/v1/recordings/rec_speaker_2/segments/0`, {
      token,
      raw: new Uint8Array([1]),
      headers: {
        "x-recording-started-at": "1797000000000",
        "x-local-digest": "sha256_speaker_seg_2",
        "x-segment-start-ms": "0",
        "x-segment-end-ms": "600",
      },
    });

    expect(uploaded.status).toBe(202);
    await runWorkspaceAlarm(workspace);
    const pulled = await pullTranscription(app, token, "rec_speaker_2");
    expect(pulled.body.transcripts[0]?.segments).toEqual([
      { speakerLabel: "講者 1", startMs: "0", endMs: "600", text: "先這樣。" },
    ]);
  });
});
