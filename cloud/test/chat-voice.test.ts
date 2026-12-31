import { afterEach, describe, expect, it, vi } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import type { SttInput } from "../src/providers/stt";
import { toneWav, silentWav } from "./profile-wav";
import { call, makeApp, tokenFor, uniqueWorkspace } from "./support";

/** 票 #527：在對話用說的。只轉成文字，跟打字走同一條路。 */

async function setup(stt: Parameters<typeof createFakeProviders>[0] = {}) {
  const providers = createFakeProviders(stt);
  const heard: SttInput[] = [];
  const client = providers.stt;
  const app = makeApp({
    providers: { ...providers, stt: { ...client, transcribe: (input) => (heard.push(input), client.transcribe(input)) } },
  });
  const token = await tokenFor(uniqueWorkspace());
  const send = (audio: Uint8Array) =>
    call<{ text?: string }>(app, "POST", "/v1/chat/voice", { token, raw: audio, headers: { "content-type": "audio/wav" } });
  return { app, token, send, heard };
}

afterEach(() => vi.restoreAllMocks());

describe("對話裡用說的", () => {
  it("回聽到的字；帶上品牌名稱讓語音辨識認得", async () => {
    const world = await setup({ stt: { transcript: "這份報價單多少錢" } });
    await call(world.app, "POST", "/v1/brands", { token: world.token, json: { request_id: "brand_req_voice_1", display_name: "晴禾食品" } });

    const { status, body } = await world.send(toneWav(2));

    expect(status).toBe(200);
    expect(body).toEqual({ text: "這份報價單多少錢" });
    expect(world.heard[0]?.hints).toEqual(["晴禾食品"]);
  });

  it("整段沒聲音：回空字串，不送去辨識", async () => {
    const world = await setup();

    const { body } = await world.send(silentWav(2));

    expect(body).toEqual({});
    expect(world.heard).toHaveLength(0);
  });

  it("超過 60 秒或不是 WAV 都拒絕", async () => {
    const world = await setup();

    expect((await world.send(toneWav(62))).status).toBe(400);
    expect((await world.send(new Uint8Array([1, 2, 3]))).status).toBe(400);
    expect(world.heard).toHaveLength(0);
  });

  it("辨識失敗照實回錯誤，手機可以再送", async () => {
    const world = await setup({ stt: { failure: 1 } });

    expect((await world.send(toneWav(2))).status).toBeGreaterThanOrEqual(500);
  });

  it("聽到的字不進日誌", async () => {
    const written: string[] = [];
    for (const level of ["log", "info", "warn", "error"] as const) vi.spyOn(console, level).mockImplementation((...parts) => void written.push(parts.join(" ")));
    const world = await setup({ stt: { transcript: "祕密底價九千八" } });

    await world.send(toneWav(2));

    expect(written.join("\n")).not.toContain("祕密底價");
  });
});
