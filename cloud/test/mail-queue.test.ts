import { runInDurableObject } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { SqlExecutor } from "../src/migrations";
import { mailSetup, type FakeMail } from "./mail-support";
import { at } from "./morning-brief-support";
import { call, tokenFor, uniqueWorkspace, DEVICE_A } from "./support";

/** 票 #433：待處理清單（兩步分開）——300 收＋300 寄剛好一次、試滿退回／丟掉、中斷清空。 */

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

const queryRows = async <T>(context: Context, sql: string) =>
  runInDurableObject(context.stub, (_instance, state) => (state.storage.sql as unknown as SqlExecutor).exec(sql).toArray() as T[]);

async function drainAlarms(context: Context, until: string) {
  for (let guard = 0; guard < 120; guard += 1) {
    const next = await context.alarmAt();
    if (next === null || next > at(until)) break;
    vi.setSystemTime(Math.max(next, Date.now()));
    await context.read();
  }
  vi.setSystemTime(at(until));
}

describe("先記下、再處理（mail_queue）", () => {
  it("第一次連上 300 封收信加 300 封寄件：每一封都處理到、剛好一次，清單清空", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    await context.contact([mist.brandId], "Amy", "amy@mist.example");
    await context.qualify("amy@mist.example");
    const inbox: FakeMail[] = Array.from({ length: 300 }, (_, i) => ({
      id: `in_${String(i).padStart(3, "0")}`,
      at: `2030-03-0${1 + (i % 9)}T${String(8 + (Math.floor(i / 30) % 12)).padStart(2, "0")}:${String(i % 60).padStart(2, "0")}:00`,
      from: "Amy <amy@mist.example>",
      text: `收信 ${i}`,
    }));
    const sent: FakeMail[] = Array.from({ length: 300 }, (_, i) => ({
      id: `se_${String(i).padStart(3, "0")}`,
      at: `2030-03-0${1 + (i % 9)}T${String(8 + (Math.floor(i / 30) % 12)).padStart(2, "0")}:${String(i % 60).padStart(2, "0")}:00`,
      from: "tom@qinghe.example",
      labels: ["SENT"],
      headers: { To: `c${i}@shop.example` },
    }));
    context.gmail.mails = [...inbox, ...sent];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: false, summary: "摘要" });
    await context.connect();

    await drainAlarms(context, "2030-03-10T11:50:00");

    expect(await queryRows(context, "SELECT message_id FROM mail_record")).toHaveLength(300);
    expect(await queryRows(context, "SELECT email FROM mail_known_sender")).toHaveLength(300);
    expect(await queryRows(context, "SELECT message_id FROM mail_queue")).toEqual([]);
    const fullGets = context.gmail.gets();
    expect(fullGets).toHaveLength(300);
    expect(new Set(fullGets).size).toBe(300);
  });

  it("模型試滿 3 次仍失敗：已存聯絡人退回開頭 60 字（不通知），陌生人丟掉不留紀錄", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    await context.contact([mist.brandId], "Amy", "amy@mist.example");
    await context.qualify("amy@mist.example");
    vi.setSystemTime(at("2030-03-11T05:50:00"));
    await context.connect();
    await context.read();

    context.gmail.mails = [
      { id: "amy_fail", at: "2030-03-11T05:55:00", from: "Amy <amy@mist.example>", text: "客戶開頭文字".repeat(15) },
      { id: "stranger_fail", at: "2030-03-11T05:56:00", from: "陌生人 <x@other.example>", text: "陌生信內容不可留下" },
    ];
    context.gmail.judge = () => null;
    vi.setSystemTime(at("2030-03-11T06:00:00"));
    await context.read();
    await drainAlarms(context, "2030-03-11T07:00:00");

    const records = await queryRows<{ message_id: string; waiting: number; excerpt: string; summary: string }>(
      context,
      "SELECT message_id, waiting, excerpt, summary FROM mail_record",
    );
    expect(records).toHaveLength(1);
    expect(records[0]?.message_id).toBe("amy_fail");
    expect(records[0]?.waiting).toBe(0);
    expect(records[0]?.summary).toBe("");
    expect([...(records[0]?.excerpt ?? "")].length).toBe(60);
    expect(await queryRows(context, "SELECT * FROM mail_pending")).toEqual([]);
    expect(await queryRows(context, "SELECT * FROM mail_queue")).toEqual([]);
  });

  it("列到一半或處理到一半中斷 Gmail：待處理清單一起刪乾淨", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    await context.contact([mist.brandId], "Amy", "amy@mist.example");
    await context.qualify("amy@mist.example");
    context.gmail.mails = Array.from({ length: 5 }, (_, i) => ({
      id: `m${i}`,
      at: `2030-03-10T09:0${i}:00`,
      from: "Amy <amy@mist.example>",
      text: `信 ${i}`,
    }));
    await context.connect();
    // 攔截第一封全文並直接中止，確認 mail_queue 真的留有東西，再中斷 Gmail 清掉。
    let aborted = false;
    context.gmail.intercept = async (url) => {
      if (url.searchParams.get("format") !== "full" || aborted) return null;
      aborted = true;
      return new Response("boom", { status: 500 });
    };
    await context.read();
    expect((await queryRows(context, "SELECT message_id FROM mail_queue")).length).toBeGreaterThan(0);

    await context.disconnect();
    expect(await queryRows(context, "SELECT * FROM mail_queue")).toEqual([]);
    expect(await queryRows(context, "SELECT * FROM mail_seen")).toEqual([]);
    expect(await queryRows(context, "SELECT * FROM mail_known_sender")).toEqual([]);
    expect(await queryRows(context, "SELECT * FROM mail_sent_thread")).toEqual([]);
    expect(await queryRows(context, "SELECT * FROM mail_record")).toEqual([]);
    expect(await queryRows(context, "SELECT * FROM mail_pending")).toEqual([]);
  });

  it("列到一半失敗（第 1 頁已存清單、第 2 頁 500）：重開後接得上，每封都記到且不重複", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    await context.contact([mist.brandId], "Amy", "amy@mist.example");
    await context.qualify("amy@mist.example");
    context.gmail.pageSize = 2;
    context.gmail.mails = Array.from({ length: 5 }, (_, i) => ({
      id: `p_${i}`,
      at: `2030-03-10T09:0${i}:00`,
      from: "Amy <amy@mist.example>",
      text: `分頁信 ${i}`,
    }));
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: false, summary: "摘要" });
    await context.connect();
    let failedOnce = false;
    context.gmail.intercept = (url) => {
      if (!failedOnce && url.searchParams.has("pageToken") && !/(?:^|\s)in:sent(?:\s|$)/.test(url.searchParams.get("q") ?? "")) {
        failedOnce = true;
        return new Response("boom", { status: 500 });
      }
      return null;
    };
    await context.read();
    expect((await queryRows(context, "SELECT message_id FROM mail_record")).length).toBeGreaterThan(0);
    expect((await queryRows(context, "SELECT message_id FROM mail_record")).length).toBeLessThan(5);

    context.gmail.intercept = null;
    await drainAlarms(context, "2030-03-10T11:50:00");

    expect(await queryRows(context, "SELECT message_id FROM mail_record")).toHaveLength(5);
    expect(await queryRows(context, "SELECT message_id FROM mail_queue")).toEqual([]);
  });

  it("一封寄件備份一直讀不到：自己留著拉長間隔，不會讓陌生信每分鐘無限重抓", async () => {
    const context = await mailSetup();
    context.gmail.mails = [
      { id: "bad_sent", at: "2030-03-08T10:00:00", from: "tom@qinghe.example", labels: ["SENT"], headers: { To: "x@shop.example" } },
      { id: "stranger", at: "2030-03-09T10:00:00", from: "someone@else.example", text: "陌生信" },
    ];
    context.gmail.intercept = (url) => (url.pathname.endsWith("/bad_sent") ? new Response("boom", { status: 500 }) : null);
    await context.connect();
    await drainAlarms(context, "2030-03-10T16:00:00");

    expect(await queryRows(context, "SELECT message_id FROM mail_queue")).toEqual([{ message_id: "bad_sent" }]);
    const tries = (id: string) => context.gmail.requests.filter((request) => request.includes(`/${id}?`)).length;
    // 6 小時：退避重試 7 次，加上固定時段補查寄件備份的 1 次。
    expect(tries("bad_sent")).toBeLessThanOrEqual(8);
    // 第 3 次失敗（10:20）前陌生信每分鐘等一次：10:00～10:21 共 22 次，加固定時段補查 1 次。
    expect(tries("stranger")).toBeLessThanOrEqual(23);
  });

  it("寄過信但沒存成聯絡人的客戶：試滿 3 次先不丟，每次固定檢查再試一次；3 天內恢復就記下", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    context.gmail.mails = [
      { id: "sent_to_lin", threadId: "th_lin", at: "2030-03-10T10:00:00", from: "tom@qinghe.example", labels: ["SENT"], headers: { To: "lin@mist.example" } },
    ];
    vi.setSystemTime(at("2030-03-11T05:50:00"));
    await context.connect();
    await context.read();

    context.gmail.mails = [
      ...context.gmail.mails,
      { id: "lin_reply", threadId: "th_lin", at: "2030-03-11T05:55:00", from: "林經理 <lin@mist.example>", text: "請問下週方便對報價嗎？" },
    ];
    context.gmail.judge = () => null;
    vi.setSystemTime(at("2030-03-11T06:00:00"));
    await context.read();
    await drainAlarms(context, "2030-03-11T07:00:00");

    // 試滿 3 次後仍在清單，且排到下一次固定檢查（12:00），不留紀錄也不丟掉。
    const queued = await queryRows<{ message_id: string; attempts: number; next_at: number; received_ms: number }>(
      context,
      "SELECT message_id, attempts, next_at, received_ms FROM mail_queue WHERE message_id = 'lin_reply'",
    );
    expect(queued).toHaveLength(1);
    expect(queued[0]?.attempts).toBe(3);
    expect(queued[0]?.next_at).toBe(at("2030-03-11T12:00:00"));
    expect(queued[0]?.received_ms).toBe(at("2030-03-11T05:55:00"));
    expect(await queryRows(context, "SELECT * FROM mail_record")).toEqual([]);

    // 12:00 固定檢查時模型恢復：這封成功記下，清單清空。
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "詢問下週對報價時間" });
    vi.setSystemTime(at("2030-03-11T12:00:00"));
    await context.read();
    expect(await queryRows(context, "SELECT message_id FROM mail_record")).toEqual([{ message_id: "lin_reply" }]);
    expect(await queryRows(context, "SELECT message_id FROM mail_queue")).toEqual([]);
  });

  it("寄過信但沒存成聯絡人的客戶：滿 3 天仍判斷失敗才丟掉、不留紀錄", async () => {
    const context = await mailSetup();
    await context.deal("山霧美業", "會員系統");
    context.gmail.mails = [
      { id: "sent_to_lin", threadId: "th_lin", at: "2030-03-10T10:00:00", from: "tom@qinghe.example", labels: ["SENT"], headers: { To: "lin@mist.example" } },
    ];
    vi.setSystemTime(at("2030-03-11T05:50:00"));
    await context.connect();
    await context.read();

    context.gmail.mails = [
      ...context.gmail.mails,
      { id: "lin_reply", threadId: "th_lin", at: "2030-03-11T05:55:00", from: "林經理 <lin@mist.example>", text: "請問下週方便對報價嗎？" },
    ];
    context.gmail.judge = () => null;
    vi.setSystemTime(at("2030-03-11T06:00:00"));
    await context.read();
    await drainAlarms(context, "2030-03-14T05:00:00");
    // 還沒滿 3 天：仍在清單。
    expect(await queryRows(context, "SELECT message_id FROM mail_queue WHERE message_id = 'lin_reply'")).toHaveLength(1);

    // 過了 2030-03-14T05:55:00（滿 3 天）後的 06:00 固定檢查：丟掉、不留紀錄。
    vi.setSystemTime(at("2030-03-14T06:00:00"));
    await context.read();
    expect(await queryRows(context, "SELECT message_id FROM mail_queue WHERE message_id = 'lin_reply'")).toEqual([]);
    expect(await queryRows(context, "SELECT * FROM mail_record")).toEqual([]);
    expect(await queryRows(context, "SELECT * FROM mail_pending")).toEqual([]);
  });
});

describe("GET /v1/mails/waiting（等回覆清單）", () => {
  it("只在等回覆且寄件備份已處理完時回傳；不含已回、不用回與別租戶的信", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    await context.contact([mist.brandId], "Amy", "amy@mist.example");
    await context.qualify("amy@mist.example");
    vi.setSystemTime(at("2030-03-10T08:50:00"));
    await context.connect();
    await context.read();

    context.gmail.mails = [
      { id: "wait_1", threadId: "th_1", at: "2030-03-10T09:00:00", from: "Amy <amy@mist.example>", text: "請問報價單何時寄？" },
      { id: "info_1", threadId: "th_2", at: "2030-03-10T09:05:00", from: "Amy <amy@mist.example>", text: "收到，謝謝！" },
      { id: "replied_1", threadId: "th_3", at: "2030-03-10T09:06:00", from: "Amy <amy@mist.example>", text: "請問下週有空嗎？" },
      { id: "my_reply", threadId: "th_3", at: "2030-03-10T09:20:00", from: "tom@qinghe.example", labels: ["SENT"], headers: { To: "amy@mist.example" } },
    ];
    context.gmail.judge = (userMessage) =>
      userMessage.includes("報價單")
        ? { isCustomer: true, brandId: null, waitingForReply: true, summary: "詢問報價單何時寄出" }
        : userMessage.includes("下週有空")
          ? { isCustomer: true, brandId: null, waitingForReply: true, summary: "詢問下週時間" }
          : { isCustomer: true, brandId: null, waitingForReply: false, summary: "表達收到感謝" };
    vi.setSystemTime(at("2030-03-10T12:00:00"));
    await context.read();
    // 寄件備份處理完之前不得放行；先跑完後續佇列讓 my_reply 生效。
    await drainAlarms(context, "2030-03-10T12:10:00");

    // 寄件備份還沒處理完時：一律回空清單，避免對已回過的信誤響。
    await runInDurableObject(context.stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      sql.exec(
        "INSERT INTO mail_queue (message_id, kind, thread_id, scan_all, attempts, next_at, enqueued_ms) VALUES ('s_pending', 'sent', 'th_1', 0, 0, 0, ?)",
        at("2030-03-10T09:10:00"),
      );
    });
    const blocked = await call<{ mails?: unknown[] }>(context.app, "GET", "/v1/mails/waiting", { token: context.token });
    expect(blocked.status).toBe(200);
    expect(blocked.body.mails ?? []).toEqual([]);

    // 寄件備份清完：回傳 wait_1，不回 info_1。
    await runInDurableObject(context.stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      sql.exec("DELETE FROM mail_queue WHERE kind = 'sent'");
    });
    const ready = await call<{
      mails: { mailId: string; brandDisplayName: string; dealId: string; excerpt: string }[];
    }>(context.app, "GET", "/v1/mails/waiting", { token: context.token });
    expect(ready.status).toBe(200);
    expect(ready.body.mails).toHaveLength(1);
    expect(ready.body.mails[0]?.mailId).toBe("wait_1");
    expect(ready.body.mails[0]?.brandDisplayName).toBe("山霧美業");
    expect(ready.body.mails[0]?.dealId).toBe(mist.dealId);
    expect(ready.body.mails[0]?.excerpt).toBe("詢問報價單何時寄出");

    // 商機快照的 MailRecord 也帶著 waitingForReply。
    const dealMails = await context.mails(mist.dealId);
    expect(dealMails.find((m) => m.mailId === "wait_1")).toMatchObject({ waitingForReply: true });
    expect(dealMails.find((m) => m.mailId === "info_1")).not.toMatchObject({ waitingForReply: true });

    // 另一個租戶看不到。
    const otherToken = await tokenFor(uniqueWorkspace("ws_other_mail"), DEVICE_A, 3600);
    const other = await call<{ mails?: unknown[] }>(context.app, "GET", "/v1/mails/waiting", { token: otherToken });
    expect(other.status).toBe(200);
    expect(other.body.mails ?? []).toEqual([]);
  });
});
