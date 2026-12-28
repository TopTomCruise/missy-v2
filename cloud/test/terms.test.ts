import { describe, expect, it, vi } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import { createSonioxSttClient } from "../src/providers/stt";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import { fakeUpstream, type FakeReply, type RecordedRequest } from "./fake-upstream";
import {
  call,
  callStatus,
  makeApp,
  pullTranscription,
  quotaUsage,
  resetGlobalUsage,
  runWorkspaceAlarm,
  storageContains,
  tokenFor,
  uniqueWorkspace,
} from "./support";

const RECORDING = "rec_qinghe_20261211";
const API_KEY = "test-key-do-not-log-not-a-real-key";

interface TermJson {
  original: string;
  replacement: string;
}

function sonioxEndpoint(): ZdrEndpoint {
  const spec = whitelistedSpecs().find((candidate) => candidate.kind === "stt");
  if (!spec) throw new Error("白名單缺少 STT");
  return ZdrEndpoint.approve(spec);
}

function sonioxReplies(request: RecordedRequest): FakeReply {
  if (request.method === "POST" && request.path === "/v1/files") return { json: { id: "file_terms" } };
  if (request.method === "POST" && request.path === "/v1/transcriptions") return { json: { id: "tr_terms" } };
  if (request.method === "GET" && request.path === "/v1/transcriptions/tr_terms") return { json: { status: "completed" } };
  if (request.method === "GET" && request.path === "/v1/transcriptions/tr_terms/transcript") {
    return { json: { text: "門市的欄位要再對一次" } };
  }
  if (request.method === "DELETE") return { json: { ok: true } };
  return { status: 404, json: {} };
}

function appWithSoniox(fetchImpl: typeof fetch) {
  const fake = createFakeProviders();
  return makeApp({
    providers: {
      stt: createSonioxSttClient(sonioxEndpoint(), { apiKey: API_KEY, fetch: fetchImpl, pollIntervalMs: 1, retryDelayMs: 1 }),
      llm: fake.llm,
      judgement: fake.judgement,
    },
  });
}

/** 手機把 RememberedTerms 轉成 base64url(JSON) 放進標頭；Workers 沒有 Buffer，用 btoa。 */
function termsHeader(terms: readonly TermJson[]): string {
  const bytes = new TextEncoder().encode(JSON.stringify({ terms }));
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replaceAll("+", "-").replaceAll("/", "_").replace(/=+$/, "");
}

/** 組出 base64url 後剛好 `encodedBytes` bytes 的標頭（base64 長度必須是 4 的倍數）。 */
function headerWithEncodedBytes(encodedBytes: number): string {
  if (encodedBytes % 4 !== 0) throw new Error("base64url 長度必須是 4 的倍數");
  const payloadBytes = (encodedBytes / 4) * 3;
  const terms: TermJson[] = Array.from({ length: 80 }, () => ({ original: "a", replacement: "b" }));
  let remaining = payloadBytes - new TextEncoder().encode(JSON.stringify({ terms })).byteLength;
  for (const term of terms) {
    if (remaining <= 0) break;
    const growReplacement = Math.min(39, remaining);
    term.replacement = "r".repeat(1 + growReplacement);
    remaining -= growReplacement;
    if (remaining <= 0) break;
    const growOriginal = Math.min(39, remaining);
    term.original = "o".repeat(1 + growOriginal);
    remaining -= growOriginal;
  }
  if (remaining !== 0) throw new Error(`無法組出 ${encodedBytes} bytes 的標頭`);
  const header = termsHeader(terms);
  if (new TextEncoder().encode(header).byteLength !== encodedBytes) {
    throw new Error(`標頭大小不是 ${encodedBytes} bytes`);
  }
  return header;
}

const vectorModules = import.meta.glob("../../contract/vectors/remembered-terms-context.json", {
  eager: true,
  import: "default",
}) as Record<string, Record<string, unknown>>;

function rememberedTermsVector(): Record<string, unknown> {
  const key = Object.keys(vectorModules)[0];
  const vector = key === undefined ? undefined : vectorModules[key];
  if (!vector) throw new Error("找不到 remembered-terms-context.json");
  return vector;
}

describe("記住的詞（只存在手機）", () => {
  it("契約向量重放：上傳標頭直接變成 Soniox context.terms，雲端不存清單", async () => {
    const vector = rememberedTermsVector();
    const terms = vector["terms"] as TermJson[];
    const expectBlock = vector["expect"] as { context_terms: string[] };
    const sttRequest = vector["stt_request"] as { language_hints: string[]; context: { terms: string[] } };

    const upstream = fakeUpstream(sonioxReplies);
    const app = appWithSoniox(upstream.fetch);
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);

    const logs: string[] = [];
    const spy = vi.spyOn(console, "log").mockImplementation((line: unknown) => {
      logs.push(String(line));
    });
    let uploaded;
    try {
      uploaded = await call<{ text: string | null; segment: { state: string }; segments: unknown[] }>(
        app,
        "PUT",
        `/v1/recordings/${RECORDING}/segments/0`,
        {
          token,
          raw: new Uint8Array([9, 9, 9]),
          headers: {
            "x-recording-started-at": "1797000000000",
            "x-local-digest": "sha256_vector_terms",
            "x-segment-start-ms": "0",
            "x-segment-end-ms": "600000",
            "x-remembered-terms": termsHeader(terms),
          },
        },
      );
    } finally {
      spy.mockRestore();
    }
    expect(uploaded.status).toBe(202);
    await runWorkspaceAlarm(workspace);
    const pulled = await pullTranscription(app, token, RECORDING);
    expect(pulled.body.transcripts[0]?.text).toBe("門市的欄位要再對一次");

    // 向量檔描述的請求形狀與真 client 送出的一致（語言、辨識、分離、context）。
    expect(sttRequest.language_hints).toEqual(["zh", "en"]);
    expect(sttRequest.context.terms).toEqual(expectBlock.context_terms);
    const created = upstream.requests.find((request) => request.method === "POST" && request.path === "/v1/transcriptions");
    const body = JSON.parse(created?.body ?? "{}") as {
      language_hints: string[];
      enable_language_identification: boolean;
      enable_speaker_diarization: boolean;
      context: { terms: string[] };
    };
    expect(body.language_hints).toEqual(sttRequest.language_hints);
    expect(body.enable_language_identification).toBe(true);
    expect(body.enable_speaker_diarization).toBe(true);
    expect(body.context.terms).toEqual(expectBlock.context_terms);

    // 詞彙是這次請求的輸入，不是雲端的資料：DO 裡沒有詞，日誌也沒有。
    expect(await storageContains(workspace, "91APP")).toBe(false);
    expect(await storageContains(workspace, "Ocard")).toBe(false);
    expect(await storageContains(workspace, "九一APP")).toBe(false);
    expect(logs.join("\n")).not.toContain("91APP");
    expect(logs.join("\n")).not.toContain(API_KEY);

    // 取回後刪轉寫與檔案；逐字稿只暫存到手機確認，確認後清掉。
    expect(
      upstream.requests
        .filter((request) => request.method === "DELETE")
        .map((request) => request.path)
        .sort(),
    ).toEqual(["/v1/files/file_terms", "/v1/transcriptions/tr_terms"]);
    expect(await storageContains(workspace, "門市的欄位要再對一次")).toBe(true);
    const confirmed = await call(app, "POST", `/v1/recordings/${RECORDING}/transcription/confirm`, {
      token,
      json: { draftId: pulled.body.draftId },
    });
    expect(confirmed.status).toBe(200);
    expect(await storageContains(workspace, "門市的欄位要再對一次")).toBe(false);
  });

  it("重送同一段冪等：不重新轉寫、不重複清理；新的一次上傳才送新詞", async () => {
    const upstream = fakeUpstream(sonioxReplies);
    const app = appWithSoniox(upstream.fetch);
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const headers = {
      "x-recording-started-at": "1797000000000",
      "x-local-digest": "sha256_terms_replay",
      "x-segment-start-ms": "0",
      "x-segment-end-ms": "600000",
    };

    const first = await call(app, "PUT", `/v1/recordings/${RECORDING}/segments/0`, {
      token,
      raw: new Uint8Array([1, 2, 3]),
      headers,
    });
    expect(first.status).toBe(202);
    await runWorkspaceAlarm(workspace);
    const created = upstream.requests.find((request) => request.method === "POST" && request.path === "/v1/transcriptions");
    expect(JSON.parse(created?.body ?? "{}")).not.toHaveProperty("context");

    const replay = await call<{ segment: { state: string } }>(app, "PUT", `/v1/recordings/${RECORDING}/segments/0`, {
      token,
      raw: new Uint8Array([1, 2, 3]),
      headers: { ...headers, "x-remembered-terms": termsHeader([{ original: "歐卡", replacement: "Ocard" }]) },
    });
    expect(replay.status).toBe(202);
    expect(replay.body.segment.state).toBe("SEGMENT_STATE_UPLOADED");

    const transcriptions = upstream.requests.filter(
      (request) => request.method === "POST" && request.path === "/v1/transcriptions",
    );
    expect(transcriptions).toHaveLength(1);
    // 重送不重轉也不重刪，上游只留一次建立與一次清理。
    expect(upstream.requests.filter((request) => request.method === "DELETE")).toHaveLength(2);

    // 另一段新上傳才送這次的詞。
    const next = await call(app, "PUT", `/v1/recordings/${RECORDING}/segments/1`, {
      token,
      raw: new Uint8Array([4, 5, 6]),
      headers: {
        ...headers,
        "x-recording-started-at": "1797000000000",
        "x-local-digest": "sha256_terms_next",
        "x-segment-start-ms": "600000",
        "x-segment-end-ms": "1200000",
        "x-remembered-terms": termsHeader([{ original: "歐卡", replacement: "Ocard" }]),
      },
    });
    expect(next.status).toBe(202);
    const createdAfter = upstream.requests.filter(
      (request) => request.method === "POST" && request.path === "/v1/transcriptions",
    );
    expect(createdAfter).toHaveLength(2);
    expect(JSON.parse(createdAfter[1]?.body ?? "{}")).toMatchObject({ context: { terms: ["Ocard"] } });
  });

  it("標頭格式與單詞長度會被擋下，且不會偷偷呼叫上游", async () => {
    const upstream = fakeUpstream(sonioxReplies);
    const app = appWithSoniox(upstream.fetch);
    const token = await tokenFor(uniqueWorkspace());
    const put = (encoded: string) =>
      call<{ error: { code: string } }>(app, "PUT", `/v1/recordings/${RECORDING}/segments/0`, {
        token,
        raw: new Uint8Array([1]),
        headers: {
          "x-recording-started-at": "1797000000000",
          "x-local-digest": "sha256_terms_bad",
          "x-segment-start-ms": "0",
          "x-segment-end-ms": "1000",
          "x-remembered-terms": encoded,
        },
      });

    expect((await put("!!!not-base64url!!!")).status).toBe(400);
    expect((await put(termsHeader([{ original: "九".repeat(41), replacement: "91APP" }]))).status).toBe(400);
    expect((await put(termsHeader([{ original: "  ", replacement: "91APP" }]))).status).toBe(400);
    expect((await put(termsHeader([{ original: "九一APP", replacement: "九".repeat(41) }]))).status).toBe(400);
    expect(upstream.requests.length).toBe(0);
  });

  it("標頭剛好 8 KB 可以通過；超過 1 byte 在扣配額與呼叫上游前就回 400", async () => {
    const upstream = fakeUpstream(sonioxReplies);
    const app = appWithSoniox(upstream.fetch);
    const token = await tokenFor(uniqueWorkspace());
    const headers = {
      "x-recording-started-at": "1797000000000",
      "x-local-digest": "sha256_terms_8kb",
      "x-segment-start-ms": "0",
      "x-segment-end-ms": "600000",
    };
    const exact = headerWithEncodedBytes(8 * 1024);

    const ok = await call<{ text: string | null }>(app, "PUT", `/v1/recordings/${RECORDING}/segments/0`, {
      token,
      raw: new Uint8Array([1, 2, 3]),
      headers: { ...headers, "x-remembered-terms": exact },
    });
    expect(ok.status).toBe(202);
    const created = upstream.requests.find((request) => request.method === "POST" && request.path === "/v1/transcriptions");
    const body = JSON.parse(created?.body ?? "{}") as { context?: { terms?: string[] } };
    expect((body.context?.terms ?? []).length).toBeGreaterThan(0);

    // 配額歸零後再送超標 1 byte：必須在扣配額與呼叫上游之前擋下。
    await resetGlobalUsage();
    const requestsBefore = upstream.requests.length;
    const over = await call<{ error: { code: string } }>(app, "PUT", `/v1/recordings/${RECORDING}/segments/1`, {
      token,
      raw: new Uint8Array([1, 2, 3]),
      headers: { ...headers, "x-local-digest": "sha256_terms_8kb_over", "x-remembered-terms": `${exact}A` },
    });
    expect(over.status).toBe(400);
    expect(over.body.error.code).toBe("bad_request");
    expect(upstream.requests.length).toBe(requestsBefore);
    expect(await quotaUsage()).toEqual({ audioMs: 0, tokens: 0 });
  });

  it("舊的 /v1/terms 路由已移除（詞彙不是雲端資料）", async () => {
    const app = makeApp();
    const token = await tokenFor(uniqueWorkspace());
    expect(await callStatus(app, "GET", "/v1/terms", { token })).toBe(404);
    expect(await callStatus(app, "POST", "/v1/terms", { token })).toBe(404);
    expect(await callStatus(app, "POST", "/v1/terms/forget", { token })).toBe(404);
  });
});
