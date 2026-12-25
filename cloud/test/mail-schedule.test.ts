import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { mailSetup } from "./mail-support";
import { at } from "./morning-brief-support";

/** 票 #433 第二段：每天固定查三次（早報前、中午、傍晚）。今天是 2030-03-10（台北）。 */

beforeEach(() => {
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(at("2030-03-10T10:00:00"));
});

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe("什麼時候讀信", () => {
  it("剛連上讀一次，之後只在 06:00、12:00、18:00 讀，中間不再每 10 分鐘查", async () => {
    const context = await mailSetup();
    await context.connect();
    await context.read();
    expect(context.gmail.requests.length).toBeGreaterThan(0);

    for (const [now, next] of [
      ["2030-03-10T10:10:00", "2030-03-10T12:00:00"],
      ["2030-03-10T11:59:00", "2030-03-10T12:00:00"],
    ] as const) {
      const before = context.gmail.requests.length;
      vi.setSystemTime(at(now));
      await context.read();
      expect(context.gmail.requests, now).toHaveLength(before);
      expect(await context.alarmAt(), now).toBe(at(next));
    }

    for (const [now, next] of [
      ["2030-03-10T12:00:00", "2030-03-10T18:00:00"],
      ["2030-03-10T18:00:00", "2030-03-11T06:00:00"],
      ["2030-03-11T06:00:00", "2030-03-11T12:00:00"],
    ] as const) {
      const before = context.gmail.requests.length;
      vi.setSystemTime(at(now));
      await context.read();
      expect(context.gmail.requests.length, now).toBeGreaterThan(before);
      expect(await context.alarmAt(), now).toBe(at(next));
    }
  });

  it("固定時段那次連不上：10 分鐘後再試兩次，還是不行就等下一個時段", async () => {
    const context = await mailSetup();
    await context.connect();
    await context.read();
    context.gmail.intercept = () => new Response("boom", { status: 500 });

    for (const [now, next] of [
      ["2030-03-10T12:00:00", "2030-03-10T12:10:00"],
      ["2030-03-10T12:10:00", "2030-03-10T12:20:00"],
      ["2030-03-10T12:20:00", "2030-03-10T18:00:00"],
      ["2030-03-10T18:00:00", "2030-03-10T18:10:00"],
    ] as const) {
      vi.setSystemTime(at(now));
      await context.read();
      expect(await context.alarmAt(), now).toBe(at(next));
    }
  });
});
