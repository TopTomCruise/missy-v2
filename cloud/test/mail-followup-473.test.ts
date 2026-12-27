import { create } from "@bufbuild/protobuf";
import { runInDurableObject } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { contextFrom, verifySessionToken } from "../src/auth";
import { mintTraceId, WorkspaceId } from "../src/ids";
import { CreateWatchRequestSchema, WatchKind, WatchState } from "../../contract/gen/ts/missy/v2/watch_pb.js";
import { sentNoReplyDaysForDeal } from "../src/mailStore";
import { migrate } from "../src/migrations";
import { collectCandidates } from "../src/morningBrief";
import type { SqlExecutor } from "../src/migrations";
import { createOrMergeWatch, loadWatch } from "../src/watches";
import { mailSetup, type FakeMail } from "./mail-support";
import { at } from "./morning-brief-support";
import { call, storageContains } from "./support";

/** 票 #473：自動跟進只看真正回過我信的人，陌生首信交給 Gmail。 */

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

const rows = async <T>(context: Context, sql: string, ...args: (string | number)[]) =>
  runInDurableObject(context.stub, (_instance, state) =>
    (state.storage.sql as unknown as SqlExecutor).exec(sql, ...args).toArray() as T[],
  );

interface WaitingJson {
  mails?: { mailId: string; brandDisplayName: string; excerpt?: string }[];
}

interface BriefJson {
  pendingMails?: { mailId: string }[];
  items?: { dealId: string; reason: string; nextStep: string }[];
}

const waiting = async (context: Context) =>
  (await call<WaitingJson>(context.app, "GET", "/v1/mails/waiting", { token: context.token })).body.mails ?? [];

const brief = async (context: Context) =>
  (await call<BriefJson>(context.app, "GET", "/v1/brief", { token: context.token })).body;

const ctxOf = async (token: string, workspace: string, nowMs: number) => {
  const verified = await verifySessionToken("test-secret-do-not-use-anywhere-else", token, Math.floor(nowMs / 1000));
  return { ...contextFrom(verified), workspaceId: WorkspaceId.trust(workspace), traceId: mintTraceId() };
};

async function drain(context: Context, until: string) {
  for (let guard = 0; guard < 120; guard += 1) {
    const next = await context.alarmAt();
    if (next === null || next > at(until)) break;
    vi.setSystemTime(Math.max(next, Date.now()));
    await context.read();
  }
  vi.setSystemTime(at(until));
}

const sentTo = (id: string, threadId: string, time: string, to: string): FakeMail => ({
  id,
  threadId,
  at: time,
  from: "tom@qinghe.example",
  labels: ["SENT"],
  headers: { To: to },
});

const replyFrom = (id: string, threadId: string, time: string, from: string, text = "請問報價可以嗎？", extra: Partial<FakeMail> = {}): FakeMail => ({
  id,
  threadId,
  at: time,
  from,
  subject: "Re: 方案",
  text,
  ...extra,
});

describe("#473 陌生首信、單向寄出與未回過的人都不自動跟進", () => {
  it("陌生首信即使模型會說詢價且等回覆：不送模型、不留紀錄、不進早報待確認、不通知", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    context.gmail.mails = [
      { id: "stranger_biz", at: "2030-03-10T09:50:00", from: "王店長 <wang@newshop.example>", subject: "詢問系統", text: "想詢問三間店的報價，請盡快聯絡" },
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "想問三間店報價" });
    await context.connect();
    await context.read();
    await drain(context, "2030-03-11T07:00:00");

    expect(context.gmail.judgeCalls).toEqual([]);
    expect(await rows(context, "SELECT * FROM mail_record")).toEqual([]);
    expect(await rows(context, "SELECT * FROM mail_pending")).toEqual([]);
    expect((await brief(context)).pendingMails ?? []).toEqual([]);
    expect(await waiting(context)).toEqual([]);
    expect(await storageContains(context.workspace, "請盡快聯絡")).toBe(false);
  });

  it("已是聯絡人但對方第一次主動來信、從沒回過我的信：同樣留給 Gmail，不記錄也不通知", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    await context.contact([mist.brandId], "Amy", "amy@mist.example");
    context.gmail.mails = [
      { id: "first_contact", at: "2030-03-10T09:50:00", from: "Amy <amy@mist.example>", text: "請問報價可以分兩期嗎？" },
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: true, summary: "問報價分期" });
    await context.connect();
    await context.read();
    await drain(context, "2030-03-11T07:00:00");

    expect(context.gmail.judgeCalls).toEqual([]);
    expect(await rows(context, "SELECT * FROM mail_record")).toEqual([]);
    expect(await rows(context, "SELECT * FROM mail_pending")).toEqual([]);
    expect(await waiting(context)).toEqual([]);
  });

  it("只寄過信、對方從沒回過：不記錄、不通知，也不因寄出久了就自動催", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    context.gmail.mails = [
      sentTo("sent_only", "th_only", "2030-03-09T09:00:00", "王總 <ceo@mist.example>"),
    ];
    await context.connect();
    await context.read();
    await drain(context, "2030-03-17T07:00:00");

    expect(await rows(context, "SELECT * FROM mail_record")).toEqual([]);
    expect(await waiting(context)).toEqual([]);
    const candidate = await runInDurableObject(context.stub, (_instance, state) =>
      collectCandidates(state.storage.sql as unknown as SqlExecutor, at("2030-03-17T08:00:00"), context.workspace)[0] ?? null,
    );
    expect(candidate?.sentNoReplyDays ?? null).toBeNull();
    expect(await rows(context, "SELECT message_id FROM mail_record WHERE brand_id = ?", mist.brandId)).toEqual([]);
  });
});

describe("#473 真正回過我信的人：首封回覆不漏、重送與亂序不重複", () => {
  it("沒存成聯絡人也能識別首封符合的回信，進商機往來並出現在等回覆通知", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    vi.setSystemTime(at("2030-03-10T08:50:00"));
    await context.connect();
    await context.read();
    vi.setSystemTime(at("2030-03-10T10:00:00"));
    context.gmail.mails = [
      sentTo("sent_new", "th_new", "2030-03-10T09:00:00", "新客戶 <lin@newshop.example>"),
      replyFrom("reply_first", "th_new", "2030-03-10T09:20:00", "新客戶 <lin@newshop.example>", "請問報價可以分兩期嗎？"),
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "問報價能否分兩期" });
    await context.read();
    await drain(context, "2030-03-10T12:30:00");

    expect(context.gmail.judgeCalls).toHaveLength(1);
    const records = await rows<{ message_id: string; brand_id: string; waiting: number; summary: string }>(
      context,
      "SELECT message_id, brand_id, waiting, summary FROM mail_record",
    );
    expect(records).toEqual([{ message_id: "reply_first", brand_id: mist.brandId, waiting: 1, summary: "問報價能否分兩期" }]);
    const waitingNow = await waiting(context);
    expect(waitingNow.map((mail) => [mail.mailId, mail.brandDisplayName, mail.excerpt])).toEqual([
      ["reply_first", "山霧美業", "問報價能否分兩期"],
    ]);
    expect((await brief(context)).pendingMails ?? []).toEqual([]);
  });

  it("先收到回信再同步到寄件備份，重跑與重送都只記一次、只通知一次", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    vi.setSystemTime(at("2030-03-10T08:50:00"));
    await context.connect();
    await context.read();
    vi.setSystemTime(at("2030-03-10T10:00:00"));
    context.gmail.mails = [
      sentTo("sent_late_sync", "th_order", "2030-03-10T09:00:00", "lin@newshop.example"),
      replyFrom("reply_before_sent", "th_order", "2030-03-10T09:10:00", "lin@newshop.example", "請問交期？"),
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "問交期" });
    await context.read();
    // 收件匣在 queue 裡排在寄件備份前：第一輪先暫時處理不到，下一輪要接上。
    await drain(context, "2030-03-10T13:00:00");
    await context.read();
    await drain(context, "2030-03-10T19:00:00");

    expect(context.gmail.judgeCalls).toHaveLength(1);
    expect(await rows<{ message_id: string; waiting: number }>(context, "SELECT message_id, waiting FROM mail_record")).toEqual([
      { message_id: "reply_before_sent", waiting: 1 },
    ]);
    const waitingNow = await waiting(context);
    expect(waitingNow.map((mail) => mail.mailId)).toEqual(["reply_before_sent"]);
  });

  it.each<[string, (sent: FakeMail) => { reply: FakeMail }]>([
    ["顯示名稱相同但不同信箱", (sent) => ({ ...sent, reply: replyFrom("r", "th_same", "2030-03-10T09:10:00", "林經理 <lin@impostor.example>") })],
    ["同品牌另一人回在同一串", (sent) => ({ ...sent, reply: replyFrom("r", "th_same", "2030-03-10T09:10:00", "助理 <assistant@newshop.example>") })],
    ["同一人寄相似主旨但不同串", (sent) => ({ ...sent, reply: replyFrom("r", "th_other", "2030-03-10T09:10:00", "林經理 <lin@newshop.example>", "Re: 方案") })],
    ["只有轉寄引文沒有新內容", (sent) => ({ ...sent, reply: replyFrom("r", "th_same", "2030-03-10T09:10:00", "林經理 <lin@newshop.example>", "---------- Forwarded message ---------\n寄件人: Tom\n舊報價內容", { subject: "Fwd: 方案" }) })],
    ["自動回條", (sent) => ({ ...sent, reply: replyFrom("r", "th_same", "2030-03-10T09:10:00", "林經理 <lin@newshop.example>", "我休假中", { headers: { "Auto-Submitted": "auto-replied" } }) })],
  ])("不可靠的線索不算回信：%s", async (_label, make) => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    const sent = sentTo("sent_same", "th_same", "2030-03-10T09:00:00", "林經理 <lin@newshop.example>");
    const pair = make(sent);
    context.gmail.mails = [pair.reply, sent];
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "不該被當成回信" });
    await context.connect();
    await drain(context, "2030-03-11T07:00:00");

    expect(context.gmail.judgeCalls).toEqual([]);
    expect(await rows(context, "SELECT * FROM mail_record")).toEqual([]);
    expect(await waiting(context)).toEqual([]);
  });

  it("已核實回過信的人之後開新串來信仍跟進，不再被當陌生首信擋掉", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    vi.setSystemTime(at("2030-03-10T08:50:00"));
    await context.connect();
    await context.read();
    vi.setSystemTime(at("2030-03-10T10:00:00"));
    context.gmail.mails = [
      sentTo("sent_then", "th_then", "2030-03-10T09:00:00", "lin@newshop.example"),
      replyFrom("reply_then", "th_then", "2030-03-10T09:10:00", "lin@newshop.example", "請問報價？"),
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: false, summary: "第一次回覆" });
    await context.read();
    await drain(context, "2030-03-10T12:30:00");
    expect(await rows(context, "SELECT message_id FROM mail_record")).toEqual([{ message_id: "reply_then" }]);

    context.gmail.mails.push(
      replyFrom("later_new_thread", "th_later", "2030-03-10T17:00:00", "lin@newshop.example", "再補充一件事"),
    );
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: false, summary: "再補充一件事" });
    vi.setSystemTime(at("2030-03-10T18:05:00"));
    await context.read();
    await drain(context, "2030-03-10T18:30:00");
    expect(await rows(context, "SELECT message_id FROM mail_record ORDER BY message_id")).toEqual([
      { message_id: "later_new_thread" },
      { message_id: "reply_then" },
    ]);
  });

  it("門鈴通知只是提示查證：已存聯絡人從沒回過我的信，查了也不記、不送模型、不通知", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    await context.contact([mist.brandId], "Amy", "amy@mist.example");
    vi.setSystemTime(at("2030-03-10T08:50:00"));
    await context.connect();
    await context.read();
    context.gmail.mails = [
      { id: "bell_unqualified", threadId: "th_bell", at: "2030-03-10T09:00:00", from: "Amy <amy@mist.example>", text: "第一次主動詢價" },
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: true, summary: "不該通知" });
    const bellNow = at("2030-03-10T09:05:00");
    const hit = await runInDurableObject(context.stub, async (instance) =>
      instance.checkMailFromSender(await ctxOf(context.token, context.workspace, bellNow), { name: "Amy", email: "amy@mist.example" }, bellNow),
    );

    expect(hit).toEqual({ checked: true, read: 0 });
    expect(context.gmail.judgeCalls).toEqual([]);
    expect(await rows(context, "SELECT * FROM mail_record")).toEqual([]);
    expect(await waiting(context)).toEqual([]);
  });

  it("兩帳號同一個寄件地址互不影響：甲有回信，乙沒寄過就不算", async () => {
    const first = await mailSetup();
    const firstDeal = await first.deal("山霧美業", "會員系統");
    vi.setSystemTime(at("2030-03-10T08:50:00"));
    await first.connect();
    await first.read();
    vi.setSystemTime(at("2030-03-10T10:00:00"));
    first.gmail.mails = [
      sentTo("sent_a", "th_a", "2030-03-10T09:00:00", "lin@newshop.example"),
      replyFrom("reply_a", "th_a", "2030-03-10T09:10:00", "lin@newshop.example", "甲帳號的信"),
    ];
    first.gmail.judge = () => ({ isCustomer: true, brandId: firstDeal.brandId, waitingForReply: true, summary: "甲的摘要" });
    await first.read();
    await drain(first, "2030-03-10T12:30:00");
    expect(await waiting(first)).toHaveLength(1);

    const second = await mailSetup();
    await second.deal("山霧美業", "會員系統");
    second.gmail.mails = [
      replyFrom("reply_b", "th_b", "2030-03-10T09:10:00", "lin@newshop.example", "乙帳號沒有寄過"),
    ];
    second.gmail.judge = () => ({ isCustomer: true, brandId: firstDeal.brandId, waitingForReply: true, summary: "乙不該有" });
    await second.connect();
    await drain(second, "2030-03-10T12:30:00");

    expect(second.gmail.judgeCalls).toEqual([]);
    expect(await rows(second, "SELECT * FROM mail_record")).toEqual([]);
    expect(await waiting(second)).toEqual([]);
    expect((await waiting(first)).map((mail) => mail.mailId)).toEqual(["reply_a"]);
  });
});

describe("#473 撤權、隱私與舊資料", () => {
  it("撤銷授權後停止讀新信；中斷連接清掉新學到的名單，舊待確認只隱藏不刪", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    vi.setSystemTime(at("2030-03-10T08:50:00"));
    await context.connect();
    await context.read();
    vi.setSystemTime(at("2030-03-10T10:00:00"));
    context.gmail.mails = [
      sentTo("sent_revoke", "th_revoke", "2030-03-10T09:00:00", "lin@newshop.example"),
      replyFrom("reply_revoke", "th_revoke", "2030-03-10T09:10:00", "lin@newshop.example", "請問報價？"),
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "問報價" });
    await context.read();
    await drain(context, "2030-03-10T12:30:00");
    expect((await waiting(context)).map((mail) => mail.mailId)).toEqual(["reply_revoke"]);

    await runInDurableObject(context.stub, (_instance, state) => {
      (state.storage.sql as unknown as SqlExecutor).exec(
        `INSERT INTO mail_pending (message_id, sender_email, sender_name, received_ms, day, excerpt, brand_ids_json, kind, thread_id, summary, waiting)
         VALUES ('old_unknown', 'old@stranger.example', '舊陌生人', ?, '2030-03-09', '舊的待確認內容', '[]', 'unknown', 'th_old', '', 0)`,
        at("2030-03-09T09:00:00"),
      );
    });
    expect((await brief(context)).pendingMails ?? []).toEqual([]);
    expect(await rows(context, "SELECT message_id FROM mail_pending WHERE message_id = 'old_unknown'")).toEqual([{ message_id: "old_unknown" }]);

    context.gmail.revokedByUser = true;
    context.gmail.mails.push(
      replyFrom("reply_after_revoke", "th_revoke", "2030-03-10T17:00:00", "lin@newshop.example", "撤權後的內容不該讀"),
    );
    vi.setSystemTime(at("2030-03-10T18:05:00"));
    await context.read();
    expect(await context.connectionState()).toBe("GMAIL_CONNECTION_STATE_EXPIRED");
    expect(await rows(context, "SELECT message_id FROM mail_record WHERE message_id = 'reply_after_revoke'")).toEqual([]);

    await context.disconnect();
    expect(await rows(context, "SELECT * FROM mail_replied_sender")).toEqual([]);
    expect(await rows(context, "SELECT * FROM mail_sent_recipient")).toEqual([]);
    expect(await waiting(context)).toEqual([]);
  });

  it("合格回信的全文不落地、不進日誌；無關來信不送模型", async () => {
    const lines: string[] = [];
    vi.spyOn(console, "log").mockImplementation((line: string) => void lines.push(line));
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    context.gmail.mails = [
      sentTo("sent_privacy", "th_privacy", "2030-03-10T09:00:00", "lin@newshop.example"),
      replyFrom("reply_privacy", "th_privacy", "2030-03-10T09:10:00", "lin@newshop.example", `請問報價。\n${"內文很長".repeat(30)}尾段祕密字串`),
      { id: "unrelated", at: "2030-03-10T09:15:00", from: "路人 <nobody@else.example>", text: "無關內容也含祕密字串" },
    ];
    context.gmail.judge = (user) => ({
      isCustomer: true,
      brandId: mist.brandId,
      waitingForReply: true,
      summary: user.includes("尾段祕密字串") ? "問報價" : "不該判斷",
    });
    await context.connect();
    await drain(context, "2030-03-10T12:30:00");

    expect(context.gmail.judgeCalls).toHaveLength(1);
    expect(context.gmail.gets()).not.toContain("unrelated");
    expect(await rows(context, "SELECT message_id FROM mail_record")).toEqual([{ message_id: "reply_privacy" }]);
    expect(await storageContains(context.workspace, "尾段祕密字串")).toBe(false);
    expect(lines.join("\n")).not.toContain("尾段祕密字串");
    expect(lines.join("\n")).not.toContain("lin@newshop.example");
  });
});


describe("#473 審查回歸：遲到的寄件備份、同人兩串、舊待確認與資格保留", () => {
  it("第一輪寄件備份還沒看到寄出信：回信先不永久丟掉，之後同步到寄件備份仍認得", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    vi.setSystemTime(at("2030-03-10T08:50:00"));
    await context.connect();
    await context.read();
    vi.setSystemTime(at("2030-03-10T12:05:00"));
    context.gmail.mails = [
      sentTo("sent_late", "th_late", "2030-03-10T11:10:00", "lin@newshop.example"),
      replyFrom("reply_early", "th_late", "2030-03-10T11:20:00", "lin@newshop.example", "請問報價？"),
    ];
    let sentListCalls = 0;
    context.gmail.intercept = (url) => {
      if (url.pathname.endsWith("/messages") && /(?:^|\s)in:sent(?:\s|$)/.test(url.searchParams.get("q") ?? "")) {
        sentListCalls += 1;
        if (sentListCalls === 1) return Response.json({ resultSizeEstimate: 0 });
      }
      return null;
    };
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "問報價" });
    await context.read();
    await drain(context, "2030-03-10T18:30:00");

    expect(await rows(context, "SELECT message_id FROM mail_record WHERE message_id = 'reply_early'")).toEqual([
      { message_id: "reply_early" },
    ]);
  });

  it("升級前 mail_seen 已記過寄出信：遷移後重新列寄件備份，首封回信仍認得", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    vi.setSystemTime(at("2030-03-10T08:50:00"));
    await context.connect();
    await context.read();
    await runInDurableObject(context.stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      sql.exec("DELETE FROM schema_migration WHERE version >= 33");
      sql.exec("INSERT OR IGNORE INTO mail_seen (message_id, received_ms) VALUES ('sent_old_seen', ?)", at("2030-03-10T08:40:00"));
      migrate(sql);
    });
    context.gmail.mails = [
      sentTo("sent_old_seen", "th_upgrade_reply", "2030-03-10T09:00:00", "lin@newshop.example"),
      replyFrom("reply_after_upgrade", "th_upgrade_reply", "2030-03-10T09:10:00", "lin@newshop.example", "請問報價？"),
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "問報價" });
    vi.setSystemTime(at("2030-03-10T12:05:00"));
    await context.read();
    await drain(context, "2030-03-10T12:30:00");

    expect(await rows(context, "SELECT message_id FROM mail_record WHERE message_id = 'reply_after_upgrade'")).toEqual([
      { message_id: "reply_after_upgrade" },
    ]);
  });

  it("同一個人兩串：昨天陌生首信不因今天回信被追記，昨天真回覆後今天新串仍跟進", async () => {
    const first = await mailSetup();
    const mist = await first.deal("山霧美業", "會員系統");
    first.gmail.mails = [
      sentTo("sent_today", "th_today", "2030-03-10T09:00:00", "lin@newshop.example"),
      replyFrom("m0", "th_today", "2030-03-10T09:10:00", "lin@newshop.example", "今天的回覆"),
      replyFrom("m1", "th_yesterday", "2030-03-09T09:00:00", "lin@newshop.example", "昨天的陌生首信"),
    ];
    first.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "回覆" });
    await first.connect();
    await first.read();
    await drain(first, "2030-03-10T12:30:00");
    expect(await rows(first, "SELECT message_id FROM mail_record ORDER BY message_id")).toEqual([{ message_id: "m0" }]);
    expect(first.gmail.judgeCalls).toHaveLength(1);

    const second = await mailSetup();
    const mist2 = await second.deal("山霧美業", "會員系統");
    second.gmail.mails = [
      sentTo("sent_yesterday", "th_yesterday", "2030-03-09T08:00:00", "lin@newshop.example"),
      replyFrom("m1", "th_yesterday", "2030-03-09T09:00:00", "lin@newshop.example", "昨天的回覆"),
      replyFrom("m0", "th_today", "2030-03-10T09:00:00", "lin@newshop.example", "今天的新串"),
    ];
    second.gmail.judge = () => ({ isCustomer: true, brandId: mist2.brandId, waitingForReply: true, summary: "回覆" });
    await second.connect();
    await second.read();
    await drain(second, "2030-03-10T18:30:00");
    expect(await rows(second, "SELECT message_id FROM mail_record ORDER BY message_id")).toEqual([
      { message_id: "m0" },
      { message_id: "m1" },
    ]);
  });

  it("昨天的舊待確認陌生信：今天同址真的回信後也不再提示，但不刪資料", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    vi.setSystemTime(at("2030-03-10T08:50:00"));
    await context.connect();
    await context.read();
    await runInDurableObject(context.stub, (_instance, state) => {
      (state.storage.sql as unknown as SqlExecutor).exec(
        `INSERT INTO mail_pending (message_id, sender_email, sender_name, received_ms, day, excerpt, brand_ids_json, kind, thread_id, summary, waiting)
         VALUES ('old', 'lin@newshop.example', '舊寄件人', ?, '2030-03-09', '昨天的陌生信', '[]', 'unknown', 'th_old', '', 0)`,
        at("2030-03-09T09:00:00"),
      );
    });
    context.gmail.mails = [
      sentTo("sent_after_old", "th_after_old", "2030-03-10T09:00:00", "lin@newshop.example"),
      replyFrom("reply_after_old", "th_after_old", "2030-03-10T09:10:00", "lin@newshop.example", "今天真的回信"),
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "今天回信" });
    vi.setSystemTime(at("2030-03-10T10:00:00"));
    await context.read();
    await drain(context, "2030-03-10T12:30:00");

    expect((await brief(context)).pendingMails ?? []).toEqual([]);
    expect(await rows(context, "SELECT message_id FROM mail_pending WHERE message_id = 'old'")).toEqual([{ message_id: "old" }]);
  });

  it("舊版已記錄的主動詢價我回過、對方沒再回：不寫寄出幾天沒回", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    vi.setSystemTime(at("2030-03-10T08:50:00"));
    await context.connect();
    const days = await runInDurableObject(context.stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      sql.exec(
        `INSERT INTO mail_record (message_id, brand_id, deal_id, sender_email, sender_name, received_ms, day, excerpt, waiting, thread_id, summary)
         VALUES ('legacy_in', ?, ?, 'amy@mist.example', 'Amy', ?, '2030-03-08', '主動詢價', 1, 'th_legacy', '')`,
        mist.brandId,
        mist.dealId,
        at("2030-03-08T09:00:00"),
      );
      sql.exec("INSERT INTO mail_sent_thread (thread_id, last_sent_ms) VALUES ('th_legacy', ?)", at("2030-03-09T09:00:00"));
      return sentNoReplyDaysForDeal(sql, context.workspace, mist.dealId, "2030-03-10");
    });
    expect(days).toBeNull();
  });

  it("首封回覆只回謝謝（模型說不是客戶）仍算回过信，之後另串詢價要跟進", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    vi.setSystemTime(at("2030-03-10T08:50:00"));
    await context.connect();
    await context.read();
    vi.setSystemTime(at("2030-03-10T10:00:00"));
    context.gmail.mails = [
      sentTo("sent_thanks", "th_thanks", "2030-03-10T09:00:00", "lin@newshop.example"),
      replyFrom("m0", "th_thanks", "2030-03-10T09:10:00", "lin@newshop.example", "謝謝"),
      replyFrom("m1", "th_new_ask", "2030-03-10T09:30:00", "lin@newshop.example", "請問報價？"),
    ];
    let calls = 0;
    context.gmail.judge = () => {
      calls += 1;
      return calls === 1
        ? { isCustomer: false, brandId: null, waitingForReply: false, summary: "" }
        : { isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "問報價" };
    };
    await context.read();
    await drain(context, "2030-03-10T12:30:00");

    expect(context.gmail.judgeCalls).toHaveLength(2);
    expect(await rows(context, "SELECT message_id FROM mail_record ORDER BY message_id")).toEqual([{ message_id: "m1" }]);
  });

  it("已回信客戶一個多月後再開新串：資格不因 31 天清除而失效", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    vi.setSystemTime(at("2030-03-10T08:50:00"));
    await context.connect();
    await context.read();
    vi.setSystemTime(at("2030-03-10T10:00:00"));
    context.gmail.mails = [
      sentTo("sent_long", "th_long", "2030-03-10T09:00:00", "lin@newshop.example"),
      replyFrom("m0", "th_long", "2030-03-10T09:10:00", "lin@newshop.example", "第一次回覆"),
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: false, summary: "回覆" });
    await context.read();
    await drain(context, "2030-03-10T12:30:00");
    expect(await rows(context, "SELECT message_id FROM mail_record")).toEqual([{ message_id: "m0" }]);

    context.gmail.mails.push(
      replyFrom("m1", "th_later_month", "2030-04-11T09:59:50", "lin@newshop.example", "下個月的需求"),
    );
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "新需求" });
    vi.setSystemTime(at("2030-04-11T12:05:00"));
    await context.read();
    await drain(context, "2030-04-11T12:30:00");

    expect(await rows(context, "SELECT message_id FROM mail_record ORDER BY message_id")).toEqual([
      { message_id: "m0" },
      { message_id: "m1" },
    ]);
  });
});


describe("#473 與主線 #468 幫我盯著並存", () => {
  it("已存聯絡人沒回過我的信，但使用者明確盯了他回信：來信仍記錄並觸發追蹤，但不進自動等回覆通知", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    await context.contact([mist.brandId], "Amy", "amy@mist.example");
    vi.setSystemTime(at("2030-03-10T08:50:00"));
    await context.connect();
    await context.read();
    const watchId = await runInDurableObject(context.stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const req = create(CreateWatchRequestSchema, {
        clientMutationId: "cm_watch_473",
        brandId: mist.brandId,
        kind: WatchKind.MAIL_REPLY,
        contactLabel: "Amy回信",
      });
      return createOrMergeWatch(sql, context.workspace, req, at("2030-03-10T09:00:00"), true).watch.watchId;
    });
    context.gmail.mails = [
      replyFrom("watched_mail", "th_watch", "2030-03-10T09:10:00", "Amy <amy@mist.example>", "我回信了"),
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "Amy 回信" });
    vi.setSystemTime(at("2030-03-10T12:05:00"));
    await context.read();
    await drain(context, "2030-03-10T12:30:00");

    expect(await rows(context, "SELECT message_id FROM mail_record")).toEqual([{ message_id: "watched_mail" }]);
    const watch = await runInDurableObject(context.stub, (_instance, state) =>
      loadWatch(state.storage.sql as unknown as SqlExecutor, watchId),
    );
    expect(watch?.state).toBe(WatchState.TRIGGERED);
    expect(watch?.triggerMailId).toBe("watched_mail");
    expect(await waiting(context)).toEqual([]);
  });
});


describe("#473 統一按實際先後：門鈴、遲到寄件備份與升級回補", () => {
  it("門鈴當輪查到 Gmail 已有寄件備份：不用等定期同步，首次回覆當輪讀到", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    await context.contact([mist.brandId], "Amy", "amy@mist.example");
    vi.setSystemTime(at("2030-03-10T09:00:00"));
    await context.connect();
    await context.read();
    context.gmail.mails = [
      sentTo("sent_bell", "th_bell_new", "2030-03-10T09:57:00", "Amy <amy@mist.example>"),
      replyFrom("reply_bell", "th_bell_new", "2030-03-10T09:59:00", "Amy <amy@mist.example>", "請問報價？"),
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "問報價" });
    vi.setSystemTime(at("2030-03-10T10:00:00"));
    const hit = await call<{ checked?: boolean; read?: number }>(context.app, "POST", "/v1/mails/doorbell", {
      token: context.token,
      json: { email: "amy@mist.example", name: "Amy" },
    });

    expect(hit.status).toBe(200);
    expect(hit.body).toEqual({ checked: true, read: 1 });
    expect(await rows(context, "SELECT message_id FROM mail_record")).toEqual([{ message_id: "reply_bell" }]);
  });

  it("未建聯絡人：寄件清單整整 48 小時不可見，證據出現後下一次既有同步補回首封回覆且只處理一次", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    context.gmail.mails = [
      sentTo("sent_before_reply", "th_gap", "2030-03-10T07:59:00", "Amy <amy@mist.example>"),
      replyFrom("reply_after_gap", "th_gap", "2030-03-10T09:59:00", "Amy <amy@mist.example>", "請問報價？"),
    ];
    const visibleAt = at("2030-03-12T10:00:00");
    context.gmail.intercept = (url) => {
      const q = url.searchParams.get("q") ?? "";
      if (url.pathname.endsWith("/messages") && /(?:^|\s)in:sent(?:\s|$)/.test(q)) {
        if (Date.now() < visibleAt) return Response.json({ resultSizeEstimate: 0 });
        const to = /(?:^|\s)to:(\S+)/.exec(q)?.[1]?.toLowerCase() ?? "";
        if (to !== "" && to !== "amy@mist.example") return Response.json({ resultSizeEstimate: 0 });
      }
      return null;
    };
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "問報價" });
    vi.setSystemTime(at("2030-03-10T10:00:00"));
    await context.connect();
    await context.read();
    await drain(context, "2030-03-11T18:30:00");
    expect(await rows(context, "SELECT sender_email FROM mail_unverified WHERE message_id = 'reply_after_gap'")).toEqual([
      { sender_email: "" },
    ]);
    expect(await rows(context, "SELECT message_id FROM mail_record")).toEqual([]);

    await drain(context, "2030-03-12T12:30:00");
    expect(await rows(context, "SELECT message_id FROM mail_record")).toEqual([{ message_id: "reply_after_gap" }]);
    expect(context.gmail.judgeCalls).toHaveLength(1);
    await context.read();
    expect(context.gmail.judgeCalls).toHaveLength(1);
  });

  it("熟客兩次同步間先寄再收到回覆：保留當前待回，重播不重複，後來真的回覆才結清", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    await context.contact([mist.brandId], "Amy", "amy@mist.example");
    vi.setSystemTime(at("2030-03-10T09:00:00"));
    await context.connect();
    await context.read();
    await context.qualify("amy@mist.example");
    context.gmail.mails = [
      sentTo("sent_quote", "th_wait", "2030-03-10T09:57:00", "Amy <amy@mist.example>"),
      replyFrom("m0", "th_wait", "2030-03-10T09:59:00", "Amy <amy@mist.example>", "請幫我報價"),
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "請報價" });
    await drain(context, "2030-03-10T12:30:00");

    expect((await waiting(context)).map((mail) => mail.mailId)).toEqual(["m0"]);
    expect(context.gmail.judgeCalls).toHaveLength(1);
    expect(await rows(context, "SELECT message_id, waiting FROM mail_record WHERE message_id = 'm0'")).toEqual([
      { message_id: "m0", waiting: 1 },
    ]);

    context.gmail.mails.push({
      id: "sent_real_reply",
      threadId: "th_wait",
      at: "2030-03-10T13:00:00",
      from: "tom@qinghe.example",
      labels: ["SENT"],
      headers: { To: "amy@mist.example" },
    });
    await drain(context, "2030-03-10T18:30:00");
    expect(await waiting(context)).toEqual([]);
    expect(context.gmail.judgeCalls).toHaveLength(1);
    expect(await rows(context, "SELECT message_id, waiting FROM mail_record WHERE message_id = 'm0'")).toEqual([
      { message_id: "m0", waiting: 0 },
    ]);
  });

  it("V32 升 V33 用舊往來與寄件備份恢復資格：兩天前真回信足以辨識今天另串來信，不補發舊通知", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    await context.contact([mist.brandId], "Amy", "amy@mist.example");
    vi.setSystemTime(at("2030-03-10T10:00:00"));
    await context.connect();
    await runInDurableObject(context.stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      sql.exec("DELETE FROM schema_migration WHERE version >= 33");
      sql.exec("DROP TABLE IF EXISTS mail_sent_recipient");
      sql.exec("DROP TABLE IF EXISTS mail_replied_sender");
      sql.exec("DROP TABLE IF EXISTS mail_unverified");
      sql.exec(
        `INSERT INTO mail_record (message_id, brand_id, deal_id, sender_email, sender_name, received_ms, day, excerpt, waiting, thread_id, summary)
         VALUES ('m0', ?, ?, 'amy@mist.example', 'Amy', ?, '2030-03-08', '兩天前的真回信', 1, 'th_old', '')`,
        mist.brandId,
        mist.dealId,
        at("2030-03-08T09:00:00"),
      );
      sql.exec("INSERT OR IGNORE INTO mail_seen (message_id, received_ms) VALUES ('m0', ?)", at("2030-03-08T09:00:00"));
      const sync = {
        cursorMs: at("2030-03-10T09:00:00"),
        earlyCursorMs: at("2030-03-10T06:00:00"),
        sentCursorMs: 0,
        fromMs: 0,
        toMs: 0,
        pageToken: "",
        sentFromMs: 0,
        sentToMs: 0,
        sentPageToken: "",
        nextAtMs: 0,
        nextSlotAtMs: 0,
        quietBeforeMs: at("2030-03-03T10:00:00"),
        failures: 0,
      };
      sql.exec(
        `INSERT INTO mail_sync (id, cursor_ms, early_cursor_ms, sent_cursor_ms, from_ms, to_ms, page_token, sent_from_ms, sent_to_ms, sent_page_token, next_at, next_slot_at, quiet_before_ms, failures)
         VALUES (1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
         ON CONFLICT (id) DO UPDATE SET cursor_ms=excluded.cursor_ms, early_cursor_ms=excluded.early_cursor_ms,
           sent_cursor_ms=excluded.sent_cursor_ms, from_ms=excluded.from_ms, to_ms=excluded.to_ms, page_token=excluded.page_token,
           sent_from_ms=excluded.sent_from_ms, sent_to_ms=excluded.sent_to_ms, sent_page_token=excluded.sent_page_token,
           next_at=excluded.next_at, next_slot_at=excluded.next_slot_at, quiet_before_ms=excluded.quiet_before_ms, failures=excluded.failures`,
        sync.cursorMs,
        sync.earlyCursorMs,
        sync.sentCursorMs,
        sync.fromMs,
        sync.toMs,
        sync.pageToken,
        sync.sentFromMs,
        sync.sentToMs,
        sync.sentPageToken,
        sync.nextAtMs,
        sync.nextSlotAtMs,
        sync.quietBeforeMs,
        sync.failures,
      );
      migrate(sql);
    });
    context.gmail.mails = [
      sentTo("s0", "th_old", "2030-03-08T08:00:00", "Amy <amy@mist.example>"),
      replyFrom("m1", "th_new_today", "2030-03-10T09:50:00", "Amy <amy@mist.example>", "今天另串詢價"),
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "問報價" });
    await context.read();
    await drain(context, "2030-03-12T12:30:00");

    expect(await rows(context, "SELECT message_id FROM mail_record ORDER BY message_id")).toEqual([
      { message_id: "m0" },
      { message_id: "m1" },
    ]);
    expect(context.gmail.judgeCalls).toHaveLength(1);
    expect(await rows(context, "SELECT message_id, waiting FROM mail_record WHERE message_id = 'm0'")).toEqual([
      { message_id: "m0", waiting: 0 },
    ]);
    expect((await waiting(context)).map((mail) => mail.mailId)).toEqual(["m1"]);
    await context.read();
    expect(context.gmail.judgeCalls).toHaveLength(1);
    expect(await rows(context, "SELECT message_id FROM mail_record ORDER BY message_id")).toEqual([
      { message_id: "m0" },
      { message_id: "m1" },
    ]);
  });
});


describe("#473 補查跨輪公平：有上限、會輪替、不讓較早回覆一直排不到", () => {
  it.each([19, 20])("未建檔首回覆之後陸續來 %i 封同寄件人新信：48 小時後證據可見仍補回 m0 一次", async (newerCount) => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    context.gmail.mails = [
      sentTo("sent_fair", "th_fair", "2030-03-10T07:59:00", "Amy <amy@mist.example>"),
      replyFrom("m0", "th_fair", "2030-03-10T09:59:00", "Amy <amy@mist.example>", "請問報價？"),
      ...Array.from({ length: newerCount }, (_, index) => ({
        id: `stranger_new_${index}`,
        threadId: `th_stranger_${index}`,
        at: `2030-03-10T10:${String(5 + index).padStart(2, "0")}:00`,
        from: "路人 <someone@else.example>",
        subject: `新信 ${index}`,
        text: `普通新信 ${index}`,
      })),
    ];
    const visibleAt = at("2030-03-12T10:00:00");
    context.gmail.intercept = (url) => {
      const q = url.searchParams.get("q") ?? "";
      if (url.pathname.endsWith("/messages") && /(?:^|\s)in:sent(?:\s|$)/.test(q)) {
        if (Date.now() < visibleAt) return Response.json({ resultSizeEstimate: 0 });
        const to = /(?:^|\s)to:(\S+)/.exec(q)?.[1]?.toLowerCase() ?? "";
        if (to !== "" && to !== "amy@mist.example") return Response.json({ resultSizeEstimate: 0 });
      }
      return null;
    };
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "問報價" });
    vi.setSystemTime(at("2030-03-10T10:00:00"));
    await context.connect();
    await context.read();
    await drain(context, "2030-03-10T12:05:00");
    expect((await rows(context, "SELECT message_id FROM mail_unverified")).length).toBe(newerCount + 1);
    await context.read();
    await drain(context, "2030-03-12T18:30:00");

    expect(await rows(context, "SELECT message_id FROM mail_record")).toEqual([{ message_id: "m0" }]);
    expect(context.gmail.judgeCalls).toHaveLength(1);
    await context.read();
    expect(context.gmail.judgeCalls).toHaveLength(1);
  });

  it("20 個已知寄件人地址用滿名額時，未建檔的較早回覆仍會在後續輪次被補查", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    context.gmail.mails = [
      sentTo("sent_known_full", "th_known_full", "2030-03-10T07:59:00", "Amy <amy@mist.example>"),
      replyFrom("m0", "th_known_full", "2030-03-10T09:59:00", "Amy <amy@mist.example>", "請問報價？"),
    ];
    const visibleAt = at("2030-03-12T10:00:00");
    context.gmail.intercept = (url) => {
      const q = url.searchParams.get("q") ?? "";
      if (url.pathname.endsWith("/messages") && /(?:^|\s)in:sent(?:\s|$)/.test(q)) {
        if (Date.now() < visibleAt) return Response.json({ resultSizeEstimate: 0 });
        const to = /(?:^|\s)to:(\S+)/.exec(q)?.[1]?.toLowerCase() ?? "";
        if (to !== "" && to !== "amy@mist.example") return Response.json({ resultSizeEstimate: 0 });
      }
      return null;
    };
    context.gmail.judge = () => ({ isCustomer: true, brandId: mist.brandId, waitingForReply: true, summary: "問報價" });
    vi.setSystemTime(at("2030-03-10T10:00:00"));
    await context.connect();
    await context.read();
    await runInDurableObject(context.stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      for (let index = 0; index < 20; index += 1) {
        sql.exec(
          `INSERT INTO mail_unverified (message_id, thread_id, sender_email, received_ms)
           VALUES (?, ?, ?, ?)`,
          `known_pending_${index}`,
          `th_known_${index}`,
          `known${index}@shop.example`,
          at("2030-03-10T10:05:00") + index * 1000,
        );
      }
    });
    await drain(context, "2030-03-12T18:30:00");

    expect(await rows(context, "SELECT message_id FROM mail_record")).toEqual([{ message_id: "m0" }]);
    expect(context.gmail.judgeCalls).toHaveLength(1);
  });
});
