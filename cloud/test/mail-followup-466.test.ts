import { runInDurableObject } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { normalizeBrandDisplayName } from "../src/brands";
import { expireGmail } from "../src/gmailStore";
import { matchesMailCircle } from "../src/mailStore";
import type { SqlExecutor } from "../src/migrations";
import { mailSetup } from "./mail-support";
import { at } from "./morning-brief-support";
import { call } from "./support";

/** 票 #466：歸到品牌的人當天就通知、升級前已過期也刪、刪前提醒看了才算、AI 重點標記、新增品牌名正規化。 */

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

const rows = async <T>(context: Context, sql: string) =>
  runInDurableObject(context.stub, (_i, state) => (state.storage.sql as unknown as SqlExecutor).exec(sql).toArray() as T[]);

interface BriefJson {
  pendingMails?: { mailId: string; excerpt?: string; excerptIsSummary?: boolean }[];
  gmailExpiryNotice?: string;
}

const getBrief = async (context: Context) =>
  (await call<BriefJson>(context.app, "GET", "/v1/brief", { token: context.token })).body;

const act = (context: Context, mailId: string, id: string, body: Record<string, string>) =>
  call(context.app, "POST", `/v1/mails/pending/${mailId}/actions`, { token: context.token, json: { client_mutation_id: id, ...body } });

async function strangerWroteTwice() {
  const context = await mailSetup();
  await context.connect();
  await context.read();
  await context.qualify("chen@newshop.example");
  context.gmail.mails = [
    { id: "s_1", at: "2030-03-11T05:52:00", from: "陳店長 <chen@newshop.example>", text: "想問導入方案" },
    { id: "s_2", at: "2030-03-11T05:55:00", from: "陳店長 <chen@newshop.example>", text: "補充一下，我們有三間店" },
  ];
  context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: true, summary: "詢問方案" });
  vi.setSystemTime(at("2030-03-11T06:00:00"));
  await context.read();
  return context;
}

describe("票 #466", () => {
  it("1. 記成某品牌的陌生人中午再來信：中午就歸入且門鈴認得出", async () => {
    const context = await strangerWroteTwice();
    const brandId = await context.brand("新店美學");
    await act(context, "s_1", "cm_assign", { kind: "PENDING_MAIL_ACTION_KIND_ASSIGN_BRAND", brand_id: brandId });

    const doorbellByEmail = await runInDurableObject(context.stub, (_i, state) =>
      matchesMailCircle(state.storage.sql as unknown as SqlExecutor, { email: "chen@newshop.example" }),
    );
    const doorbellByName = await runInDurableObject(context.stub, (_i, state) =>
      matchesMailCircle(state.storage.sql as unknown as SqlExecutor, { name: "陳店長" }),
    );
    expect({ doorbellByEmail, doorbellByName }).toEqual({ doorbellByEmail: true, doorbellByName: true });

    context.gmail.mails = [
      ...context.gmail.mails,
      { id: "s_3", at: "2030-03-11T10:00:00", from: "陳店長 <chen@newshop.example>", text: "今天方便通話嗎？" },
    ];
    vi.setSystemTime(at("2030-03-11T12:00:00"));
    await context.read();
    expect(await rows(context, "SELECT message_id, waiting FROM mail_record WHERE message_id = 's_3'")).toEqual([
      { message_id: "s_3", waiting: 1 },
    ]);
  });

  it("2. 升級前就已過期的連接，滿 30 天也會自動刪", async () => {
    const context = await strangerWroteTwice();
    await runInDurableObject(context.stub, (_i, state) => {
      (state.storage.sql as unknown as SqlExecutor).exec(
        "UPDATE gmail_connection SET state = 3, refresh_token_sealed = NULL, expired_at_ms = 0",
      );
    });
    for (const day of ["2030-03-12", "2030-04-20", "2030-05-25"]) {
      vi.setSystemTime(at(`${day}T08:00:00`));
      await getBrief(context);
    }
    expect(await rows(context, "SELECT * FROM mail_known_sender")).toEqual([]);
    expect(await rows(context, "SELECT * FROM mail_pending")).toEqual([]);
  });

  it("3. 刪前提醒只在背景讀早報不算已看；確認看過後隔天才不再提醒", async () => {
    const context = await mailSetup();
    const mist = await context.deal("山霧美業", "會員系統");
    await context.contact([mist.brandId], "Amy", "amy@mist.example");
    await context.qualify("amy@mist.example");
    await context.connect();
    await context.read();
    context.gmail.mails = [{ id: "keep_1", at: "2030-03-11T05:55:00", from: "Amy <amy@mist.example>", text: "客戶來信" }];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: false, summary: "摘要" });
    vi.setSystemTime(at("2030-03-11T06:00:00"));
    await context.read();

    const expiredAt = at("2030-03-12T08:00:00");
    await runInDurableObject(context.stub, (_i, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const cmId = (sql.exec("SELECT client_mutation_id FROM gmail_connection WHERE workspace_id = ?", context.workspace).one() as { client_mutation_id: string }).client_mutation_id;
      expireGmail(sql, context.workspace, cmId, expiredAt);
    });

    // 第 23 天只讀早報（模擬背景抓資料）：沒有確認看到。
    vi.setSystemTime(at("2030-04-04T08:00:00"));
    expect((await getBrief(context)).gmailExpiryNotice).toContain("7 天後將自動刪除");

    // 第 24 天再讀：因為使用者還沒真的看過，提醒仍在。
    vi.setSystemTime(at("2030-04-05T08:00:00"));
    expect((await getBrief(context)).gmailExpiryNotice).toContain("6 天後將自動刪除");

    // 使用者真的看到後 ack。
    const acked = await call(context.app, "POST", "/v1/gmail/expiry-notice/ack", { token: context.token });
    expect(acked.status).toBe(200);
    // 同一天仍顯示。
    expect((await getBrief(context)).gmailExpiryNotice).toContain("6 天後將自動刪除");
    // 隔天不再提醒。
    vi.setSystemTime(at("2030-04-06T08:00:00"));
    expect((await getBrief(context)).gmailExpiryNotice ?? "").toBe("");
  });

  it("4. 早報與商機往來區分 AI 重點（excerptIsSummary=true）與客戶原話（false）", async () => {
    const context = await strangerWroteTwice();
    const pending = (await getBrief(context)).pendingMails ?? [];
    expect(pending.some((mail) => mail.excerpt === "詢問方案" && mail.excerptIsSummary === true)).toBe(true);

    const deal = await context.deal("山霧美業", "會員系統");
    await context.contact([deal.brandId], "Amy", "amy@mist.example");
    await context.qualify("amy@mist.example");
    context.gmail.mails = [
      ...context.gmail.mails,
      { id: "m_ai", at: "2030-03-11T09:00:00", from: "Amy <amy@mist.example>", text: "請問報價單何時寄出？" },
    ];
    context.gmail.judge = () => ({ isCustomer: true, brandId: null, waitingForReply: false, summary: "詢問報價寄出時間" });
    vi.setSystemTime(at("2030-03-11T12:00:00"));
    await context.read();

    const snap = await call<{ mails?: { mailId: string; excerpt?: string; excerptIsSummary?: boolean }[] }>(
      context.app,
      "GET",
      `/v1/deals/${deal.dealId}`,
      { token: context.token },
    );
    const aiMail = snap.body.mails?.find((m) => m.mailId === "m_ai");
    expect(aiMail?.excerpt).toBe("詢問報價寄出時間");
    expect(aiMail?.excerptIsSummary).toBe(true);

    // 客戶原話退回：excerptIsSummary 為 false。
    await runInDurableObject(context.stub, (_i, state) => {
      (state.storage.sql as unknown as SqlExecutor).exec(
        "UPDATE mail_record SET summary = '', excerpt = '請問報價單何時寄出？' WHERE message_id = 'm_ai'",
      );
    });
    const snapRaw = await call<{ mails?: { mailId: string; excerpt?: string; excerptIsSummary?: boolean }[] }>(
      context.app,
      "GET",
      `/v1/deals/${deal.dealId}`,
      { token: context.token },
    );
    const rawMail = snapRaw.body.mails?.find((m) => m.mailId === "m_ai");
    expect(rawMail?.excerptIsSummary ?? false).toBe(false);
  });

  it("6. 新增品牌遇超長或控制字元會自動清理與縮短，不卡住使用者", async () => {
    const context = await strangerWroteTwice();
    const rawName = `店名\n\t${"長".repeat(45)}`;
    const reply = await act(context, "s_2", "cm_long", { kind: "PENDING_MAIL_ACTION_KIND_CREATE_BRAND", brand_name: rawName });
    expect(reply.status).toBe(200);
    const created = await rows<{ display_name: string }>(context, "SELECT display_name FROM brand");
    expect(created).toHaveLength(1);
    const savedName = created[0]!.display_name;
    expect(normalizeBrandDisplayName(savedName)).toEqual({ ok: true, value: savedName });
    expect([...savedName].length).toBeLessThanOrEqual(40);
    expect(savedName).toBe(`店名 ${"長".repeat(37)}`);
    expect(/[\u0000-\u001f\u007f]/.test(savedName)).toBe(false);
  });
});
