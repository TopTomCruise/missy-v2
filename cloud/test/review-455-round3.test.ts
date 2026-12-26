import { env, runInDurableObject } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { DIRECTORY_OBJECT_NAME } from "../src/directory-do";
import type { SqlExecutor } from "../src/migrations";
import { mailSetup } from "./mail-support";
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

describe("PR #455 第三輪審查", () => {
  it("第一次連上：以前寄過信、還沒存成聯絡人的客戶，他回的信記得下來", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    context.gmail.mails = [
      { id: "sent", threadId: "th_upgrade", at: "2030-03-05T10:00:00", from: "tom@qinghe.example", labels: ["SENT"], headers: { To: "王總 <ceo@mist.example>" } },
      { id: "reply", threadId: "th_upgrade", at: "2030-03-06T10:00:00", from: "王總 <ceo@mist.example>", text: "請問報價？" },
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "問報價" });
    await context.connect();
    await runAlarmsUntil(context, "2030-03-12T19:00:00");

    expect(await idsIn(context, "mail_record")).toEqual(["reply"]);
  });

  it("上午第一次寄信給新客戶、他中午前回信：中午那次就記得下來", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "問報價" });
    await context.connect();
    await runAlarmsUntil(context, "2030-03-10T10:20:00");
    context.gmail.mails = [
      { id: "sent", threadId: "th_noon", at: "2030-03-10T10:30:00", from: "tom@qinghe.example", labels: ["SENT"], headers: { To: "王總 <ceo@mist.example>" } },
      { id: "reply", threadId: "th_noon", at: "2030-03-10T11:00:00", from: "王總 <ceo@mist.example>", text: "請問報價？" },
    ];
    await runAlarmsUntil(context, "2030-03-10T17:00:00");

    expect(await idsIn(context, "mail_record")).toEqual(["reply"]);
  });

  it("前一天額度用完（台北 08:00 才恢復）：已回過信客戶的信之後還是會記下，陌生信不進待選", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    await context.contact([mist.brandId], "Amy", "amy@mist.example");
    await context.qualify("amy@mist.example");
    await context.connect();
    await runAlarmsUntil(context, "2030-03-10T10:20:00");
    context.gmail.mails = [
      { id: "m_quota", at: "2030-03-10T20:00:00", from: "Amy <amy@mist.example>", text: "想詢問報價" },
      { id: "stranger", at: "2030-03-10T20:01:00", from: "王店長 <wang@newshop.example>", text: "陌生詢問" },
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: true, summary: "想問報價" });
    const directory = env.DIRECTORY.get(env.DIRECTORY.idFromName(DIRECTORY_OBJECT_NAME));
    const limit = Number(env.LLM_TOKENS_PER_DAY);
    await directory.spend({ audioMs: 0, tokens: limit, audioLimitMs: 0, tokenLimit: limit, nowMs: at("2030-03-10T21:00:00") });
    await runAlarmsUntil(context, "2030-03-12T19:00:00");

    expect(await idsIn(context, "mail_record")).toEqual(["m_quota"]);
    expect(await idsIn(context, "mail_pending")).toEqual([]);
  });
});
