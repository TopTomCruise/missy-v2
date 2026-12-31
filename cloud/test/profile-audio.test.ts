import { describe, expect, it } from "vitest";

import { createFakeProviders, createProviders } from "../src/providers/index";
import { createGeminiProfileAudioClient } from "../src/providers/profileAudio";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";
import type { Env } from "../src/env";
import { silentWav, toneWav } from "./profile-wav";
import { call, makeApp, quotaUsage, tokenFor, uniqueWorkspace } from "./support";

/**
 * 票 #495：錄一段自我介紹。整段音檔交給 Gemini Helium 聽（不另轉文字稿），
 * 這個端點只聽懂、不寫資料；上游一律 store=false（Google 預設會留 55 天）。
 */

interface ResultJson {
  heard?: boolean;
  changes?: { field: string; previous?: string; value?: string }[];
  question?: string;
  error?: { code: string; message: string };
}

const spec = whitelistedSpecs().find((candidate) => candidate.kind === "profile_audio")!;

/** 走正式的 Gemini client，上游是假的；回模型這次的 JSON。 */
function appHearing(answer: unknown, status = "completed", httpStatus = 200) {
  const requests: { url: string; headers: Headers; body: Record<string, unknown> }[] = [];
  const fetchImpl = (async (url: RequestInfo | URL, init?: RequestInit) => {
    requests.push({
      url: String(url),
      headers: new Headers(init?.headers),
      body: JSON.parse(new TextDecoder().decode(init?.body as Uint8Array)) as Record<string, unknown>,
    });
    return new Response(
      JSON.stringify({
        status,
        steps: [{ type: "model_output", content: [{ type: "text", text: JSON.stringify(answer) }] }],
        usage: { total_input_tokens: 500, total_output_tokens: 40, total_tokens: 540 },
      }),
      { status: httpStatus, headers: { "content-type": "application/json" } },
    );
  }) as typeof fetch;
  const profileAudio = createGeminiProfileAudioClient(ZdrEndpoint.approve(spec), {
    apiKey: "test-gemini-key-not-real",
    fetch: fetchImpl,
    retryDelayMs: 0,
  });
  const app = makeApp({ providers: { ...createFakeProviders(), profileAudio } });
  return { app, requests };
}

const listen = (app: ReturnType<typeof makeApp>, token: string, audio: Uint8Array, field?: string) =>
  call<ResultJson>(app, "POST", "/v1/profile/audio", { token, raw: audio, headers: { "content-type": "audio/wav", ...(field === undefined ? {} : { "x-profile-field": field }) } });

const read = async (app: ReturnType<typeof makeApp>, token: string) =>
  (await call<Record<string, string>>(app, "GET", "/v1/profile", { token })).body;

describe("錄一段自我介紹", () => {
  it("整段音檔交給 gemini-helium、要求不保存；回要改的欄位，不寫資料", async () => {
    const { app, requests } = appHearing({
      heard: true,
      changes: [{ field: "company", value: "霽雲算力" }, { field: "sells", value: "GPU 伺服器租賃" }],
      question: "",
    });
    const token = await tokenFor(uniqueWorkspace());

    const result = await listen(app, token, toneWav(2));

    expect(result.status).toBe(200);
    expect(result.body).toEqual({
      heard: true,
      changes: [
        { field: "USER_PROFILE_FIELD_COMPANY", value: "霽雲算力" },
        { field: "USER_PROFILE_FIELD_SELLS", value: "GPU 伺服器租賃" },
      ],
    });
    expect(await read(app, token)).toEqual({});

    expect(requests).toHaveLength(1);
    const [sent] = requests;
    expect(sent?.url).toBe("https://generativelanguage.googleapis.com/v1beta/interactions");
    expect(sent?.headers.get("x-goog-api-key")).toBe("test-gemini-key-not-real");
    expect(sent?.body["model"]).toBe("gemini-helium");
    expect(sent?.body["store"]).toBe(false);
    const input = sent?.body["input"] as { type: string; mime_type?: string; data?: string }[];
    expect(input.map((part) => part.type)).toEqual(["text", "audio"]);
    expect(input[1]?.mime_type).toBe("audio/wav");
    expect(atob(input[1]?.data ?? "").length).toBe(toneWav(2).byteLength);
  });

  it("帶上現在記得的內容與品牌、聯絡人名字，改的欄位附舊值；沒變的不回", async () => {
    const { app, requests } = appHearing({
      heard: true,
      changes: [{ field: "company", value: "霽雲算力" }, { field: "target", value: "AI 新創" }],
      question: "最後那家公司的名字我沒聽清楚，再說一次好嗎？",
    });
    const token = await tokenFor(uniqueWorkspace());
    await call(app, "POST", "/v1/brands", { token, json: { request_id: "req_b", display_name: "澄海食品" } });
    await call(app, "POST", "/v1/profile", {
      token,
      json: { client_mutation_id: "pf_1", changes: [{ field: "USER_PROFILE_FIELD_COMPANY", value: "霽雲算力" }] },
    });

    const result = await listen(app, token, toneWav(2));

    expect(result.body.changes).toEqual([{ field: "USER_PROFILE_FIELD_TARGET", value: "AI 新創" }]);
    expect(result.body.question).toBe("最後那家公司的名字我沒聽清楚，再說一次好嗎？");
    const text = (requests[0]?.body["input"] as { text?: string }[])[0]?.text ?? "";
    expect(JSON.parse(text)).toEqual({ current: { company: "霽雲算力" }, knownNames: ["澄海食品"] });
  });

  it("問卷裡按單一題的麥克風（票 #498）：告訴模型他在答哪一題，別欄的改動不收", async () => {
    const { app, requests } = appHearing({
      heard: true,
      changes: [{ field: "company", value: "霽雲算力" }, { field: "sells", value: "GPU 伺服器租賃" }],
      question: "",
    });
    const token = await tokenFor(uniqueWorkspace());

    const result = await listen(app, token, toneWav(2), "sells");

    expect(result.body.changes).toEqual([{ field: "USER_PROFILE_FIELD_SELLS", value: "GPU 伺服器租賃" }]);
    const text = (requests[0]?.body["input"] as { text?: string }[])[0]?.text ?? "";
    expect(JSON.parse(text)).toMatchObject({ answering: "sells" });
    expect((await listen(app, token, toneWav(2), "nope")).status).toBe(400);
  });

  it("一邊問他一邊要清掉欄位：不清，聽不清楚新名字時舊的留著", async () => {
    const { app } = appHearing({
      heard: true,
      changes: [{ field: "company", value: "" }, { field: "sells", value: "醫療耗材" }],
      question: "新公司的名字怎麼寫？",
    });
    const token = await tokenFor(uniqueWorkspace());
    await call(app, "POST", "/v1/profile", {
      token,
      json: { client_mutation_id: "pf_1", changes: [{ field: "USER_PROFILE_FIELD_COMPANY", value: "霽雲算力" }] },
    });

    const result = await listen(app, token, toneWav(2));

    expect(result.body.changes).toEqual([{ field: "USER_PROFILE_FIELD_SELLS", value: "醫療耗材" }]);
    expect(result.body.question).toBe("新公司的名字怎麼寫？");
  });

  it("沒有聲音：照實回沒聽到，不叫模型", async () => {
    const { app, requests } = appHearing({ heard: true, changes: [{ field: "company", value: "亂編" }] });
    const token = await tokenFor(uniqueWorkspace());

    const result = await listen(app, token, silentWav(3));

    expect(result.status).toBe(200);
    expect(result.body).toEqual({});
    expect(requests).toHaveLength(0);
  });

  it("模型說聽不出內容：就算它附了改動也不收", async () => {
    const { app } = appHearing({ heard: false, changes: [{ field: "company", value: "亂編" }] });
    const result = await listen(app, await tokenFor(uniqueWorkspace()), toneWav(2));
    expect(result.body).toEqual({});
  });

  it.each([
    ["上游壞掉", appHearing({}, "completed", 503)],
    ["回覆沒講完", appHearing({ heard: true, changes: [] }, "incomplete")],
    ["回的不是約定的格式", appHearing("不是物件")],
  ])("%s：回可重送的錯誤，不改用別的模型", async (_name, { app }) => {
    const result = await listen(app, await tokenFor(uniqueWorkspace()), toneWav(2));
    expect(result.status).toBe(502);
    expect(result.body.error?.message).toBe("現在聽不了，錄音還在手機上，可以再送一次。");
  });

  it("不是約定的 WAV、超過 3 分鐘：擋下不送模型", async () => {
    const { app, requests } = appHearing({ heard: true, changes: [] });
    const token = await tokenFor(uniqueWorkspace());
    expect((await listen(app, token, new Uint8Array([1, 2, 3]))).status).toBe(400);
    const long = await listen(app, token, toneWav(182));
    expect(long.status).toBe(400);
    expect(long.body.error?.message).toBe("一次最多錄 3 分鐘。");
    expect(requests).toHaveLength(0);
  });

  it("沒設定金鑰：回明確的設定錯誤", async () => {
    // 對話用的供應商（預設 Command Code）金鑰有設，只缺聽錄音的那一把。
    const env = { SONIOX_API_KEY: "x", COMMANDCODE_API_KEY: "y" } as unknown as Env;
    const app = makeApp({ providers: createProviders(env) });
    const result = await listen(app, await tokenFor(uniqueWorkspace()), toneWav(1));
    expect(result.status).toBe(500);
    expect(result.body.error?.message).toBe("伺服器設定錯誤：GEMINI_API_KEY 未設定");
  });

  it("沒登入不給送", async () => {
    const { app, requests } = appHearing({ heard: true, changes: [] });
    expect((await call(app, "POST", "/v1/profile/audio", { raw: toneWav(1) })).status).toBe(401);
    expect(requests).toHaveLength(0);
  });

  it("自我介紹超過全域每日音訊分鐘上限不外呼", async () => {
    const { app, requests } = appHearing({ heard: true, changes: [], question: "" });
    const result = await call(app, "POST", "/v1/profile/audio", {
      token: await tokenFor(uniqueWorkspace()), raw: toneWav(61),
      headers: { "content-type": "audio/wav" },
      bindings: { AUDIO_MINUTES_PER_DAY: "1" },
    });
    expect.soft(result.status).toBe(429);
    expect(requests.length).toBe(0);
  });

  it("聽成了才算音訊分鐘數；上游失敗或沒聲音把預扣的退回", async () => {
    const token = await tokenFor(uniqueWorkspace());
    const used = async () => (await quotaUsage()).audioMs;
    const before = await used();

    const heard = appHearing({ heard: true, changes: [], question: "" });
    expect((await listen(heard.app, token, toneWav(3))).status).toBe(200);
    expect(await used()).toBe(before + 3000);

    const broken = appHearing({ heard: true, changes: [] }, "failed");
    expect((await listen(broken.app, token, toneWav(3))).status).toBe(502);
    expect((await listen(heard.app, token, silentWav(3))).status).toBe(200);
    expect(await used()).toBe(before + 3000);
  });
});
