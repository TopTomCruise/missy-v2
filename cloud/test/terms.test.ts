import { describe, expect, it, vi } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import { createSonioxSttClient } from "../src/providers/stt";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import { fakeUpstream, type FakeReply, type RecordedRequest } from "./fake-upstream";
import { call, makeApp, storageContains, tokenFor, uniqueWorkspace } from "./support";

const RECORDING = "rec_qinghe_20261211";
const API_KEY = "test-key-do-not-log-not-a-real-key";

interface TermJson {
  original: string;
  replacement: string;
  rememberedAt?: string;
}

interface TermListJson {
  workspaceId: string;
  terms?: TermJson[];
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
    },
  });
}

/** 契約沒有承諾清單順序；比對前自己排序。 */
function termsOf(body: TermListJson): TermJson[] {
  return (body.terms ?? [])
    .map((term) => ({ original: term.original, replacement: term.replacement }))
    .sort((left, right) => (left.original < right.original ? -1 : 1));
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

describe("記住的詞", () => {
  it("契約向量重放：詞彙清單直接變成 Soniox context.terms", async () => {
    const vector = rememberedTermsVector();
    const terms = vector["terms"] as { original: string; replacement: string }[];
    const expectBlock = vector["expect"] as { context_terms: string[] };
    const sttRequest = vector["stt_request"] as { language_hints: string[]; context: { terms: string[] } };

    const upstream = fakeUpstream(sonioxReplies);
    const app = appWithSoniox(upstream.fetch);
    const token = await tokenFor(uniqueWorkspace());

    const added = await call<TermListJson>(app, "POST", "/v1/terms", { token, json: { terms } });
    expect(added.status).toBe(200);
    expect(termsOf(added.body).map((term) => term.replacement)).toEqual(expectBlock.context_terms);

    const uploaded = await call(app, "PUT", `/v1/recordings/${RECORDING}/segments/0`, {
      token,
      raw: new Uint8Array([9, 9, 9]),
      headers: {
        "x-local-digest": "sha256_vector_terms",
        "x-segment-start-ms": "0",
        "x-segment-end-ms": "600000",
      },
    });
    expect(uploaded.status).toBe(200);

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
    // 向量要求：取回後刪轉寫與檔案，逐字稿不進雲端。
    expect(upstream.requests.some((request) => request.method === "DELETE" && request.path === "/v1/transcriptions/tr_terms")).toBe(true);
    expect(upstream.requests.some((request) => request.method === "DELETE" && request.path === "/v1/files/file_terms")).toBe(true);
  });

  it("新增、覆蓋同一個原詞、忘掉；清單是 workspace 層級", async () => {
    const app = makeApp();
    const workspace = uniqueWorkspace();
    const other = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const otherToken = await tokenFor(other);

    const added = await call<TermListJson>(app, "POST", "/v1/terms", {
      token,
      json: {
        terms: [
          { original: "九一APP", replacement: "91APP" },
          { original: "歐卡", replacement: "Ocard" },
        ],
      },
    });
    expect(added.status).toBe(200);
    expect(termsOf(added.body)).toEqual([
      { original: "九一APP", replacement: "91APP" },
      { original: "歐卡", replacement: "Ocard" },
    ]);
    expect(added.body.workspaceId).toBe(workspace);

    // 同一個原詞重送（例如重試）只覆蓋，不會長出第二列。
    const updated = await call<TermListJson>(app, "POST", "/v1/terms", {
      token,
      json: { terms: [{ original: "九一APP", replacement: "91APP 股份有限公司" }] },
    });
    expect(termsOf(updated.body)).toEqual([
      { original: "九一APP", replacement: "91APP 股份有限公司" },
      { original: "歐卡", replacement: "Ocard" },
    ]);

    const forgotten = await call<TermListJson>(app, "POST", "/v1/terms/forget", {
      token,
      json: { original: "歐卡" },
    });
    expect(termsOf(forgotten.body)).toEqual([{ original: "九一APP", replacement: "91APP 股份有限公司" }]);

    // 另一個 workspace 看不到，也不能被這裡的清單影響。
    const foreign = await call<TermListJson>(app, "GET", "/v1/terms", { token: otherToken });
    expect(termsOf(foreign.body)).toEqual([]);
  });

  it("詞的長度與空值會被擋下（不是默默存一個沒用的提示）", async () => {
    const app = makeApp();
    const token = await tokenFor(uniqueWorkspace());
    const empty = await call<{ error: { code: string } }>(app, "POST", "/v1/terms", {
      token,
      json: { terms: [{ original: "  ", replacement: "91APP" }] },
    });
    const tooLong = await call<{ error: { code: string } }>(app, "POST", "/v1/terms", {
      token,
      json: { terms: [{ original: "九".repeat(41), replacement: "91APP" }] },
    });
    const noTerms = await call<{ error: { code: string } }>(app, "POST", "/v1/terms", { token, json: { terms: [] } });
    expect(empty.status).toBe(400);
    expect(tooLong.status).toBe(400);
    expect(noTerms.status).toBe(400);
  });

  it("轉寫時把記住的詞放進 Soniox context，取回後刪轉寫與檔案；逐字稿不落地", async () => {
    const upstream = fakeUpstream(sonioxReplies);
    const app = appWithSoniox(upstream.fetch);
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);

    await call<TermListJson>(app, "POST", "/v1/terms", {
      token,
      json: {
        terms: [
          { original: "九一APP", replacement: "91APP" },
          { original: "歐卡", replacement: "Ocard" },
        ],
      },
    });

    const logs: string[] = [];
    const spy = vi.spyOn(console, "log").mockImplementation((line: unknown) => {
      logs.push(String(line));
    });
    let uploaded: Awaited<ReturnType<typeof call<{ text: string | null; segment: { state: string } }>>>;
    try {
      uploaded = await call<{ text: string | null; segment: { state: string } }>(
        app,
        "PUT",
        `/v1/recordings/${RECORDING}/segments/0`,
        {
          token,
          raw: new Uint8Array([1, 2, 3, 4]),
          headers: {
            "x-local-digest": "sha256_terms_seg_0",
            "x-segment-start-ms": "0",
            "x-segment-end-ms": "600000",
          },
        },
      );
    } finally {
      spy.mockRestore();
    }

    // 結構化日誌只有 request／cleanup 分類：沒有逐字稿、沒有金鑰。
    expect(logs.join("\n")).not.toContain("門市的欄位要再對一次");
    expect(logs.join("\n")).not.toContain(API_KEY);
    expect(uploaded.status).toBe(200);
    expect(uploaded.body.segment.state).toBe("SEGMENT_STATE_TRANSCRIBED");
    expect(uploaded.body.text).toBe("門市的欄位要再對一次");

    const created = upstream.requests.find((request) => request.method === "POST" && request.path === "/v1/transcriptions");
    const body = JSON.parse(created?.body ?? "{}") as { context?: { terms?: string[] } };
    expect(body.context?.terms).toEqual(["91APP", "Ocard"]);
    // 取回後一定發出刪轉寫與刪檔。
    expect(
      upstream.requests
        .filter((request) => request.method === "DELETE")
        .map((request) => request.path)
        .sort(),
    ).toEqual(["/v1/files/file_terms", "/v1/transcriptions/tr_terms"]);

    // 雲端只留詞（設定），不留逐字稿或音訊。
    expect(await storageContains(workspace, "91APP")).toBe(true);
    expect(await storageContains(workspace, "門市的欄位要再對一次")).toBe(false);
  });
});
