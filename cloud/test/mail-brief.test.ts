import { runInDurableObject } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { GmailConnectionState } from "../../contract/gen/ts/missy/v2/gmail_pb.js";
import { expireGmail } from "../src/gmailStore";
import { factReason } from "../src/briefPlan";
import { collectCandidates } from "../src/morningBrief";
import type { SqlExecutor } from "../src/migrations";
import { mailSetup } from "./mail-support";
import { at } from "./morning-brief-support";
import { call } from "./support";

/** 票 #433 PR 3：早報待確認來信按鈕（記住選擇）、寄出幾天沒回、授權過期 30 天自動刪與刪前提醒。 */

beforeEach(() => {
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(at("2030-03-11T05:50:00"));
});

afterEach(() => {
  vi.restoreAllMocks();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

type Context = Awaited<ReturnType<typeof mailSetup>>;

const queryRows = async <T>(context: Context, sql: string) =>
  runInDurableObject(context.stub, (_instance, state) => (state.storage.sql as unknown as SqlExecutor).exec(sql).toArray() as T[]);

interface BriefJson {
  pendingMails?: { mailId: string; kind: string; senderName: string; candidates?: { brandId: string; brandName: string }[] }[];
  gmailExpiryNotice?: string;
}

describe("早報待確認來信（陌生寄件人與兩品牌）", () => {
  it("兩品牌聯絡人出現在早報；選品牌後移進往來並記住", async () => {
    const context = await mailSetup();
    const a = await context.deal("山霧美業", "案 A");
    const b = await context.deal("小島餐飲", "案 B");
    await context.contact([a.brandId, b.brandId], "林經理", "lin@group.example");
    await context.qualify("lin@group.example");
    await context.connect();
    await context.read();

    context.gmail.mails = [
      { id: "amb_1", at: "2030-03-11T05:55:00", from: "林經理 <lin@group.example>", text: "請問下週方便對報價嗎？" },
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: true, summary: "詢問對報價時間" });
    vi.setSystemTime(at("2030-03-11T06:00:00"));
    await context.read();

    const brief1 = await call<BriefJson>(context.app, "GET", "/v1/brief", { token: context.token });
    expect(brief1.status).toBe(200);
    expect(brief1.body.pendingMails).toHaveLength(1);
    expect(brief1.body.pendingMails?.[0]?.candidates?.map((c) => c.brandId).sort()).toEqual([a.brandId, b.brandId].sort());

    const act = await call(context.app, "POST", "/v1/mails/pending/amb_1/actions", {
      token: context.token,
      json: { client_mutation_id: "cm_assign_1", kind: "PENDING_MAIL_ACTION_KIND_ASSIGN_BRAND", brand_id: b.brandId },
    });
    expect(act.status).toBe(200);
    // 重送同一動作冪等。
    const replay = await call(context.app, "POST", "/v1/mails/pending/amb_1/actions", {
      token: context.token,
      json: { client_mutation_id: "cm_assign_1", kind: "PENDING_MAIL_ACTION_KIND_ASSIGN_BRAND", brand_id: b.brandId },
    });
    expect(replay.status).toBe(200);

    expect(await queryRows(context, "SELECT message_id, brand_id FROM mail_record")).toEqual([{ message_id: "amb_1", brand_id: b.brandId }]);
    const brief2 = await call<BriefJson>(context.app, "GET", "/v1/brief", { token: context.token });
    expect(brief2.body.pendingMails ?? []).toEqual([]);

    // 記住選擇：同一個寄件人下一封直接歸入 b，不再問。
    context.gmail.mails = [
      ...context.gmail.mails,
      { id: "amb_2", at: "2030-03-11T09:00:00", from: "林經理 <lin@group.example>", text: "再補充一件事" },
    ];
    vi.setSystemTime(at("2030-03-11T12:00:00"));
    await context.read();
    expect(await queryRows(context, "SELECT message_id FROM mail_record WHERE message_id = 'amb_2' AND brand_id = '" + b.brandId + "'")).toHaveLength(1);
    expect(await queryRows(context, "SELECT * FROM mail_pending")).toEqual([]);
  });

  it("陌生寄件人：可選「新增品牌」或「不是客戶」，選過的記住", async () => {
    const context = await mailSetup();
    await context.connect();
    await context.read();
    await context.qualify("chen@newshop.example");
    await context.qualify("ming@vendor.example");

    context.gmail.mails = [
      { id: "unk_create", at: "2030-03-11T05:55:00", from: "陳店長 <chen@newshop.example>", text: "想問導入方案" },
      { id: "unk_no", at: "2030-03-11T05:56:00", from: "阿明 <ming@vendor.example>", text: "下週團購便當" },
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: true, summary: "詢問方案" });
    vi.setSystemTime(at("2030-03-11T06:00:00"));
    await context.read();

    const created = await call(context.app, "POST", "/v1/mails/pending/unk_create/actions", {
      token: context.token,
      json: { client_mutation_id: "cm_create_1", kind: "PENDING_MAIL_ACTION_KIND_CREATE_BRAND", brand_name: "新店美學" },
    });
    expect(created.status).toBe(200);
    expect(await queryRows(context, "SELECT display_name FROM brand WHERE display_name = '新店美學'")).toHaveLength(1);
    expect(await queryRows(context, "SELECT message_id FROM mail_record WHERE message_id = 'unk_create'")).toHaveLength(1);

    const dismissed = await call(context.app, "POST", "/v1/mails/pending/unk_no/actions", {
      token: context.token,
      json: { client_mutation_id: "cm_no_1", kind: "PENDING_MAIL_ACTION_KIND_NOT_CUSTOMER" },
    });
    expect(dismissed.status).toBe(200);
    expect(await queryRows(context, "SELECT message_id FROM mail_record WHERE message_id = 'unk_no'")).toEqual([]);

    // 阿明下次再寄信：直接略過，不呼叫模型、不留紀錄。
    const judgeBefore = context.gmail.judgeCalls.length;
    context.gmail.mails = [
      ...context.gmail.mails,
      { id: "unk_no_2", at: "2030-03-12T05:55:00", from: "阿明 <ming@vendor.example>", text: "團購再來一次" },
    ];
    vi.setSystemTime(at("2030-03-12T06:00:00"));
    await context.read();
    expect(context.gmail.judgeCalls.length).toBe(judgeBefore);
    expect(await queryRows(context, "SELECT * FROM mail_pending")).toEqual([]);
  });
});

describe("早報：寄出幾天沒回", () => {
  it("看得到同一串寄出且沒收到新回信才算天數；斷線後不顯示", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    await context.contact([mist.brandId], "Amy", "amy@mist.example");
    await context.qualify("amy@mist.example");
    await context.connect();
    await context.read();

    context.gmail.mails = [
      { id: "in_1", threadId: "th_q", at: "2030-03-11T09:00:00", from: "Amy <amy@mist.example>", text: "請問報價" },
      { id: "sent_1", threadId: "th_q", at: "2030-03-11T10:00:00", from: "tom@qinghe.example", labels: ["SENT"], headers: { To: "amy@mist.example" } },
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: false, summary: "詢問報價" });
    vi.setSystemTime(at("2030-03-11T12:00:00"));
    await context.read();

    const day6 = at("2030-03-17T06:30:00");
    const candidate = await runInDurableObject(context.stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      return collectCandidates(sql, day6, context.workspace)[0] ?? null;
    });
    expect(candidate?.sentNoReplyDays).toBe(6);
    expect(factReason(candidate!)).toBe("寄出 6 天沒回");

    // 過期後不再顯示「寄出幾天沒回」。
    await runInDurableObject(context.stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      sql.exec("UPDATE gmail_connection SET state = ?, expired_at_ms = ? WHERE workspace_id = ?", GmailConnectionState.EXPIRED, day6, context.workspace);
    });
    const afterExpire = await runInDurableObject(context.stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      return collectCandidates(sql, day6, context.workspace)[0] ?? null;
    });
    expect(afterExpire?.sentNoReplyDays).toBeNull();
  });
});

describe("Gmail 授權過期 30 天自動刪與刪前提醒", () => {
  it("過期第 23 天早報提醒一次（同一天重讀不變、隔天不再提醒）；滿 30 天自動刪乾淨", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    await context.contact([mist.brandId], "Amy", "amy@mist.example");
    await context.qualify("amy@mist.example");
    await context.connect();
    await context.read();

    context.gmail.mails = [
      { id: "keep_1", at: "2030-03-11T05:55:00", from: "Amy <amy@mist.example>", text: "客戶來信" },
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: false, summary: "摘要" });
    vi.setSystemTime(at("2030-03-11T06:00:00"));
    await context.read();
    expect(await queryRows(context, "SELECT message_id FROM mail_record")).toHaveLength(1);

    // 模擬授權在 2030-03-12 08:00 過期。
    const expiredAt = at("2030-03-12T08:00:00");
    await runInDurableObject(context.stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const cmId = (sql.exec("SELECT client_mutation_id FROM gmail_connection WHERE workspace_id = ?", context.workspace).one() as { client_mutation_id: string }).client_mutation_id;
      expireGmail(sql, context.workspace, cmId, expiredAt);
    });

    // 第 23 天（剩 7 天）：早報提醒一次。
    vi.setSystemTime(at("2030-04-04T08:00:00"));
    const remind1 = await call<BriefJson>(context.app, "GET", "/v1/brief", { token: context.token });
    expect(remind1.body.gmailExpiryNotice).toContain("7 天後將自動刪除");
    // 使用者真的看到後 ack；同一天重讀仍顯示同一句。
    expect((await call(context.app, "POST", "/v1/gmail/expiry-notice/ack", { token: context.token })).status).toBe(200);
    const remindSameDay = await call<BriefJson>(context.app, "GET", "/v1/brief", { token: context.token });
    expect(remindSameDay.body.gmailExpiryNotice).toContain("7 天後將自動刪除");
    // 隔天（第 24 天）：不再提醒。
    vi.setSystemTime(at("2030-04-05T08:00:00"));
    const nextDay = await call<BriefJson>(context.app, "GET", "/v1/brief", { token: context.token });
    expect(nextDay.body.gmailExpiryNotice ?? "").toBe("");
    // 還沒滿 30 天：資料仍在。
    expect(await queryRows(context, "SELECT message_id FROM mail_record")).toHaveLength(1);

    // 滿 30 天（2030-04-11 08:00）：自動刪光所有從信讀來的資料。
    vi.setSystemTime(at("2030-04-11T08:00:00"));
    await context.read();
    expect(await queryRows(context, "SELECT * FROM mail_record")).toEqual([]);
    expect(await queryRows(context, "SELECT * FROM mail_pending")).toEqual([]);
    expect(await queryRows(context, "SELECT * FROM mail_known_sender")).toEqual([]);
    expect(await queryRows(context, "SELECT * FROM mail_sender_choice")).toEqual([]);
  });
});
