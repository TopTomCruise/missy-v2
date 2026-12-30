import { runInDurableObject } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { SqlExecutor } from "../src/migrations";
import { GMAIL_BINDINGS, mailSetup, type FakeMail } from "./mail-support";
import { at } from "./morning-brief-support";
import { call } from "./support";

/** 票 #602：Gmail 暫時出錯不能永久漏掉客戶的回信；真的讀不到的那封拉長間隔、不擋別人。 */

beforeEach(() => {
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(at("2030-03-10T10:00:00"));
});

afterEach(() => {
  vi.restoreAllMocks();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

const MINUTE = 60_000;
const HOUR = 60 * MINUTE;

type Context = Awaited<ReturnType<typeof mailSetup>>;

async function drainAlarms(context: Context, until: string) {
  for (let guard = 0; guard < 400; guard += 1) {
    const next = await context.alarmAt();
    if (next === null || next > at(until)) break;
    vi.setSystemTime(Math.max(next, Date.now()));
    await context.read();
  }
  vi.setSystemTime(at(until));
}

/** 讓某一封在 [down] 回 true 時一直回 500；回傳每次讀它的時間。 */
function breakMessage(context: Context, id: string, down: () => boolean): number[] {
  const reads: number[] = [];
  context.gmail.intercept = (url) => {
    if (!url.pathname.endsWith(`/messages/${id}`)) return null;
    reads.push(Date.now());
    return down() ? new Response("boom", { status: 500 }) : null;
  };
  return reads;
}

const sent = (id: string, time: string, to: string, threadId: string): FakeMail => ({
  id,
  threadId,
  at: time,
  from: "tom@qinghe.example",
  labels: ["SENT"],
  headers: { To: to },
});

async function amyDeal() {
  const context = await mailSetup();
  const deal = await context.deal("山霧美業", "會員系統");
  await context.contact([deal.brandId], "Amy", "amy@mist.example");
  return { context, ...deal };
}

const recordedIds = async (context: Context, dealId: string) => (await context.mails(dealId)).map((mail) => mail.mailId);

describe("寄件備份暫時讀不到", () => {
  it("連續出錯兩小時後恢復：客戶的回信自己補上", async () => {
    const { context, dealId } = await amyDeal();
    context.gmail.mails = [
      sent("s1", "2030-03-08T09:00:00", "amy@mist.example", "th_1"),
      { id: "r1", threadId: "th_1", at: "2030-03-09T09:00:00", from: "Amy <amy@mist.example>", text: "收到，週五見" },
    ];
    let down = true;
    breakMessage(context, "s1", () => down);
    await context.connect();
    await drainAlarms(context, "2030-03-10T12:00:00");
    expect(await recordedIds(context, dealId)).toEqual([]);

    down = false;
    await drainAlarms(context, "2030-03-11T00:00:00");

    expect(await recordedIds(context, dealId)).toEqual(["r1"]);
  });

  it("同一串後來又寄了一封：較早那封恢復後，中間那則回信仍補上", async () => {
    const { context, dealId } = await amyDeal();
    context.gmail.mails = [
      sent("s1", "2030-03-08T09:00:00", "amy@mist.example", "th_1"),
      { id: "r1", threadId: "th_1", at: "2030-03-09T09:00:00", from: "Amy <amy@mist.example>", text: "收到，週五見" },
      sent("s2", "2030-03-09T12:00:00", "amy@mist.example", "th_1"),
    ];
    let down = true;
    breakMessage(context, "s1", () => down);
    await context.connect();
    await drainAlarms(context, "2030-03-10T12:00:00");

    down = false;
    await drainAlarms(context, "2030-03-11T00:00:00");

    expect(await recordedIds(context, dealId)).toEqual(["r1"]);
  });
});

describe("一直讀不到的那一封寄件備份", () => {
  it("重試間隔一路拉長，最長六小時", async () => {
    const { context } = await amyDeal();
    context.gmail.mails = [sent("bad", "2030-03-09T09:00:00", "amy@mist.example", "th_bad")];
    const reads = breakMessage(context, "bad", () => true);
    await context.connect();

    await drainAlarms(context, "2030-03-12T10:00:00");

    const gaps = reads.slice(1).map((time, index) => time - reads[index]!);
    expect(gaps.slice(0, 7)).toEqual([10, 10, 20, 40, 80, 160, 320].map((minutes) => minutes * MINUTE));
    expect(gaps.slice(7).length).toBeGreaterThan(0);
    expect(gaps.slice(7).every((gap) => gap === 6 * HOUR)).toBe(true);
  });

  it("不擋別的信：等回覆照常通知，對不上的來信不會每分鐘重抓", async () => {
    const { context } = await amyDeal();
    await context.qualify("amy@mist.example");
    context.gmail.mails = [sent("bad", "2030-03-09T09:00:00", "amy@mist.example", "th_bad")];
    breakMessage(context, "bad", () => true);
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: true, summary: "約週五" });
    await context.connect();
    await drainAlarms(context, "2030-03-10T11:00:00");
    context.gmail.mails = [
      ...context.gmail.mails,
      { id: "a1", at: "2030-03-10T11:30:00", from: "Amy <amy@mist.example>", text: "週五可以嗎" },
      { id: "x1", at: "2030-03-10T11:31:00", from: "某人 <x@other.example>", text: "你好" },
    ];

    await drainAlarms(context, "2030-03-10T13:00:00");

    const waiting = await call<{ mails?: { mailId: string }[] }>(context.app, "GET", "/v1/mails/waiting", {
      token: context.token,
      bindings: GMAIL_BINDINGS,
    });
    expect((waiting.body.mails ?? []).map((mail) => mail.mailId)).toEqual(["a1"]);
    expect(context.gmail.metadataGets().filter((id) => id === "x1")).toHaveLength(1);
  });

  it("超過讀信範圍才放棄，留下只有封數的紀錄", async () => {
    const { context } = await amyDeal();
    context.gmail.mails = [sent("bad", "2030-03-09T09:00:00", "amy@mist.example", "th_bad")];
    const reads = breakMessage(context, "bad", () => true);
    const log = vi.spyOn(console, "log");
    const gaveUp = () =>
      log.mock.calls.map(([line]) => JSON.parse(String(line)) as { evt: string }).filter((event) => event.evt === "mail_give_up");
    await context.connect();
    await drainAlarms(context, "2030-03-10T12:00:00");
    vi.setSystemTime(at("2030-04-08T10:00:00"));
    await context.read();
    expect(gaveUp()).toEqual([]);

    vi.setSystemTime(at("2030-04-11T10:00:00"));
    await context.read();

    expect(gaveUp()).toEqual([{ evt: "mail_give_up", workspaceId: context.workspace, inbox: 0, sent: 1 }]);
    const before = reads.length;
    await drainAlarms(context, "2030-04-12T10:00:00");
    expect(reads).toHaveLength(before);
  });
});

describe("收件匣的試滿次數", () => {
  it("Gmail 出錯不算模型失敗：兩次 500 加一次模型失敗，沒存聯絡人的回信不丟", async () => {
    const context = await mailSetup();
    context.gmail.mails = [
      sent("s1", "2030-03-01T09:00:00", "lin@shop.example", "th_1"),
      { id: "r1", threadId: "th_1", at: "2030-03-05T09:00:00", from: "Lin <lin@shop.example>", text: "想再了解" },
    ];
    let gmailFailures = 2;
    context.gmail.intercept = (url) =>
      url.pathname.endsWith("/messages/r1") && url.searchParams.get("format") === "full" && gmailFailures-- > 0
        ? new Response("boom", { status: 500 })
        : null;
    const modelUpAt = at("2030-03-10T10:25:00");
    context.gmail.judge = () => (Date.now() < modelUpAt ? null : { isCustomer: true, brandId: null, waitingForReply: false, summary: "想再了解" });
    await context.connect();

    await drainAlarms(context, "2030-03-10T11:50:00");

    const pending = await runInDurableObject(context.stub, (_instance, state) =>
      (state.storage.sql as unknown as SqlExecutor).exec("SELECT message_id FROM mail_pending").toArray(),
    );
    expect(pending).toEqual([{ message_id: "r1" }]);
  });
});
