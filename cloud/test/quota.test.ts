import { beforeEach, describe, expect, it } from "vitest";

import type { Env } from "../src/env";

import {
  BRAND_QINGHE,
  call,
  DEVICE_A,
  makeApp,
  quotaUsage,
  resetGlobalUsage,
  tokenFor,
  uniqueWorkspace,
  type DraftJson,
} from "./support";

const RECORDING = "rec_qinghe_20261211";
const MINUTE = 60_000;

function segment(
  app: ReturnType<typeof makeApp>,
  token: string,
  recording: string,
  index: number,
  startMs: number,
  endMs: number,
  bindings: Partial<Env>,
) {
  return call<{ error: { code: string; details: { kind: string; limit: number; used: number; resetsAt: string } } }>(
    app,
    "PUT",
    `/v1/recordings/${recording}/segments/${index}`,
    {
      token,
      bindings,
      raw: new Uint8Array([index + 1, 2, 3]),
      headers: {
        "x-local-digest": `sha256_quota_${index}`,
        "x-segment-start-ms": String(startMs),
        "x-segment-end-ms": String(endMs),
      },
    },
  );
}

describe("全域每日上限（不是每 workspace）", () => {
  beforeEach(resetGlobalUsage);

  it("音訊分鐘跨 workspace 累計：A 用完之後，B 也被擋", async () => {
    const app = makeApp();
    const tokenA = await tokenFor(uniqueWorkspace());
    const tokenB = await tokenFor(uniqueWorkspace());
    const bindings = { AUDIO_MINUTES_PER_DAY: "10" };

    const first = await segment(app, tokenA, "rec_quota_a", 0, 0, 10 * MINUTE, bindings);
    expect(first.status).toBe(200);
    expect((await quotaUsage()).audioMs).toBe(10 * MINUTE);

    const blocked = await segment(app, tokenB, "rec_quota_b", 0, 0, 10 * MINUTE, bindings);
    expect(blocked.status).toBe(429);
    expect(blocked.body.error.code).toBe("quota_exceeded");
    expect(blocked.body.error.details).toMatchObject({ kind: "audio_minutes", limit: 10 * MINUTE, used: 10 * MINUTE });
    expect(blocked.body.error.details.resetsAt).toMatch(/T00:00:00\.000Z$/);
    // 被擋下的請求不扣額度。
    expect((await quotaUsage()).audioMs).toBe(10 * MINUTE);
  });

  it("LLM token 跨 workspace 累計：A 用過的額度 B 也算", async () => {
    const app = makeApp();
    const tokenA = await tokenFor(uniqueWorkspace());
    const tokenB = await tokenFor(uniqueWorkspace());
    const bindings = { LLM_TOKENS_PER_DAY: "2000" };
    const transcript = (count: number) => "字".repeat(count);
    const draft = (token: string, recording: string) =>
      call<DraftJson & { error: { code: string; details: { kind: string; used: number } } }>(
        app,
        "POST",
        `/v1/recordings/${recording}/draft`,
        {
          token,
          bindings,
          json: { brandId: BRAND_QINGHE, transcript: transcript(4000), durationMs: 1, segmentCount: 1 },
        },
      );

    // estimateTokens = 4000/4 + 800 = 1800，兩人各一次就超過 2000。
    const first = await draft(tokenA, "rec_token_a");
    expect(first.status).toBe(201);
    const blocked = await draft(tokenB, "rec_token_b");
    expect(blocked.status).toBe(429);
    expect(blocked.body.error.details).toMatchObject({ kind: "llm_tokens", used: 1800 });
    expect((await quotaUsage()).tokens).toBe(1800);
  });

  it("跨日重新計算：同一個測試裡換日就換一份額度", async () => {
    const dayOne = makeApp({ now: () => Date.parse("2026-12-11T23:00:00Z") });
    const dayTwo = makeApp({ now: () => Date.parse("2026-12-12T01:00:00Z") });
    // app 的 now 固定在 2026-12，token 的有效期要涵蓋它（不是執行測試當下的時鐘）。
    const ttlSeconds = Math.max(3600, Math.floor(Date.parse("2027-01-01") / 1000) - Math.floor(Date.now() / 1000));
    const token = await tokenFor(uniqueWorkspace(), DEVICE_A, ttlSeconds);
    const bindings = { AUDIO_MINUTES_PER_DAY: "10" };

    expect((await segment(dayOne, token, "rec_day_1", 0, 0, 10 * MINUTE, bindings)).status).toBe(200);
    expect((await segment(dayOne, token, "rec_day_1", 1, 10 * MINUTE, 20 * MINUTE, bindings)).status).toBe(429);
    // UTC 跨日後是新的那一天，額度重新開始。
    expect((await segment(dayTwo, token, "rec_day_2", 0, 0, 10 * MINUTE, bindings)).status).toBe(200);
  });

  it("/healthz 只公布白名單與信任等級，不含金鑰", async () => {
    const app = makeApp();
    const health = await call<{ ok: boolean; providers: { kind: string; trust: string; model: string }[] }>(
      app,
      "GET",
      "/healthz",
    );
    expect(health.status).toBe(200);
    expect(health.body.ok).toBe(true);
    expect(health.body.providers).toEqual(
      expect.arrayContaining([
        expect.objectContaining({ kind: "stt", trust: "zdr", model: "stt-async-v6" }),
        expect.objectContaining({ kind: "llm", trust: "owner-accepted-risk", model: "deepseek-v4.1-flash" }),
      ]),
    );
    const raw = JSON.stringify(health.body);
    expect(raw).not.toContain("SONIOX_API_KEY");
    expect(raw).not.toContain("OPENDESIGN_API_KEY");
  });
});
