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
  for (let guard = 0; guard < 60; guard += 1) {
    const next = await context.alarmAt();
    if (next === null || next > at(until)) break;
    vi.setSystemTime(Math.max(next, Date.now()));
    await context.read();
  }
  vi.setSystemTime(at(until));
}

async function withAmy() {
  const context = await mailSetup();
  const deal = await context.deal("山霧美業", "會員系統");
  await context.contact([deal.brandId], "Amy", "amy@mist.example");
  await context.qualify("amy@mist.example");
  return { context, ...deal };
}

describe("PR #455 審查", () => {
  it("最近 30 天寄出超過 25 封：比較早寄過信的人回信，當天就看得到", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    context.gmail.mails = Array.from({ length: 30 }, (_, index): FakeMail => ({
      id: `sent${index}`,
      at: `2030-03-${String(9 - Math.floor(index / 5)).padStart(2, "0")}T${String(18 - (index % 5)).padStart(2, "0")}:00:00`,
      from: "tom@qinghe.example",
      labels: ["SENT"],
      headers: { To: `customer${index}@shop.example` },
    }));
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "問報價" });
    await context.connect();
    await runAlarmsUntil(context, "2030-03-10T11:00:00");

    context.gmail.mails.push({ id: "reply_old", threadId: "t_sent29", at: "2030-03-10T11:30:00", from: "customer29@shop.example", text: "請問報價？" });
    context.gmail.mails.push({ id: "reply_new", threadId: "t_sent0", at: "2030-03-10T11:31:00", from: "customer0@shop.example", text: "請問報價？" });
    await runAlarmsUntil(context, "2030-03-10T19:00:00");

    expect(await idsIn(context, "mail_record")).toEqual(["reply_new", "reply_old"]);
  });

  it("模型一直答不出某一封：比它早的其他客戶來信照樣記下", async () => {
    const { context } = await withAmy();
    context.gmail.mails = [
      { id: "bad", at: "2030-03-10T09:50:00", from: "Amy <amy@mist.example>", text: "怪信" },
      { id: "good", at: "2030-03-10T09:40:00", from: "Amy <amy@mist.example>", text: "請問報價？" },
    ];
    context.gmail.judge = (user) =>
      user.includes("怪信") ? null : { isCustomer: true, brandId: null, waitingForReply: true, summary: "問報價" };
    await context.connect();
    await runAlarmsUntil(context, "2030-03-12T19:00:00");

    expect(await idsIn(context, "mail_record")).toEqual(["bad", "good"]);
    const rows = await runInDurableObject(context.stub, (_instance, state) =>
      (state.storage.sql as unknown as SqlExecutor).exec("SELECT message_id, waiting, summary, excerpt FROM mail_record ORDER BY message_id").toArray(),
    );
    expect(rows).toEqual([
      { message_id: "bad", waiting: 0, summary: "", excerpt: "怪信" },
      { message_id: "good", waiting: 0, summary: "問報價", excerpt: "" },
    ]);
  });

  it("傍晚那次讀信失敗：已回過信客戶的回信隔天照樣記下，陌生信仍不進待選", async () => {
    const { context } = await withAmy();
    await context.connect();
    await runAlarmsUntil(context, "2030-03-10T10:30:00");
    context.gmail.mails = [
      { id: "real", at: "2030-03-10T10:45:00", from: "Amy <amy@mist.example>", text: "想詢問報價" },
      { id: "stranger", at: "2030-03-10T10:46:00", from: "王店長 <wang@newshop.example>", text: "陌生詢問" },
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: true, summary: "想問報價" });
    await runAlarmsUntil(context, "2030-03-10T17:59:00");
    context.gmail.intercept = () => new Response("boom", { status: 500 });
    await runAlarmsUntil(context, "2030-03-10T19:00:00");
    context.gmail.intercept = null;
    await runAlarmsUntil(context, "2030-03-12T19:00:00");

    expect(await idsIn(context, "mail_record")).toEqual(["real"]);
    expect(await idsIn(context, "mail_pending")).toEqual([]);
  });

  it("引用開頭前沒有空行：客戶自己寫的那一行還在", async () => {
    const { context } = await withAmy();
    context.gmail.mails = [
      { id: "m1", at: "2030-03-10T09:50:00", from: "Amy <amy@mist.example>", text: "請問可以分兩期嗎？\nTom <tom@qinghe.example> 於 2030年3月5日 上午10:00寫道：\n> 舊報價" },
    ];
    await context.connect();
    await context.read();

    expect(context.gmail.judgeCalls[0]).toContain("請問可以分兩期嗎？");
    expect(context.gmail.judgeCalls[0]).not.toContain("舊報價");
  });
});
