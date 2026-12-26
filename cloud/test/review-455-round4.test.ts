import { runInDurableObject } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { SqlExecutor } from "../src/migrations";
import { mailSetup, type FakeMail } from "./mail-support";
import { at } from "./morning-brief-support";

beforeEach(() => {
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(at("2030-03-10T10:00:00"));
});

afterEach(() => {
  vi.restoreAllMocks();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

type Context = Awaited<ReturnType<typeof mailSetup>>;

const idsIn = async (context: Context, table: "mail_record" | "mail_pending") =>
  runInDurableObject(context.stub, (_instance, state) =>
    ((state.storage.sql as unknown as SqlExecutor).exec(`SELECT message_id FROM ${table} ORDER BY message_id`).toArray() as { message_id: string }[]).map(
      (row) => row.message_id,
    ),
  );

/** 照排好的鬧鐘一路響到 `until`（含）。 */
async function runAlarmsUntil(context: Context, until: string) {
  for (let guard = 0; guard < 400; guard += 1) {
    const next = await context.alarmAt();
    if (next === null || next > at(until)) break;
    vi.setSystemTime(Math.max(next, Date.now()));
    await context.read();
  }
  vi.setSystemTime(at(until));
}

describe("PR #455 第四輪審查", () => {
  it("第一次連上時收件匣有 60 封陌生人的信：寄過信的客戶回信當天記得下來，待處理清單清得完", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    context.gmail.mails = [
      ...Array.from({ length: 60 }, (_, index): FakeMail => ({
        id: `stranger${String(index).padStart(2, "0")}`,
        at: `2030-03-08T10:${String(index % 60).padStart(2, "0")}:00`,
        from: `someone${index}@else.example`,
        text: "不相干",
      })),
      { id: "sent", threadId: "th_strangers", at: "2030-03-05T10:00:00", from: "tom@qinghe.example", labels: ["SENT"], headers: { To: "王總 <ceo@mist.example>" } },
      { id: "reply", threadId: "th_strangers", at: "2030-03-06T10:00:00", from: "王總 <ceo@mist.example>", text: "請問報價？" },
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "問報價" });
    await context.connect();
    await runAlarmsUntil(context, "2030-03-10T11:00:00");

    const queued = await runInDurableObject(context.stub, (_instance, state) =>
      (state.storage.sql as unknown as SqlExecutor).exec("SELECT kind, COUNT(*) AS count FROM mail_queue GROUP BY kind").toArray(),
    );
    expect.soft(await idsIn(context, "mail_record")).toEqual(["reply"]);
    expect.soft(queued).toEqual([]);
    expect(context.gmail.requests.length).toBeLessThan(60 * 5);
  });
});
