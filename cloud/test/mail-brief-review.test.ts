import { runInDurableObject } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { collectCandidates } from "../src/morningBrief";
import type { SqlExecutor } from "../src/migrations";
import { mailSetup } from "./mail-support";
import { at } from "./morning-brief-support";
import { call } from "./support";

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
  pendingMails?: { mailId: string }[];
}
const brief = async (context: Context) =>
  (await call<BriefJson>(context.app, "GET", "/v1/brief", { token: context.token })).body.pendingMails ?? [];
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
  expect((await brief(context)).map((mail) => mail.mailId).sort()).toEqual(["s_1", "s_2"]);
  return context;
}

describe("同一個寄件人有兩封待確認", () => {
  it("對其中一封按「不是客戶」：另一封不再問，也不留紀錄", async () => {
    const context = await strangerWroteTwice();
    expect((await act(context, "s_2", "cm_no", { kind: "PENDING_MAIL_ACTION_KIND_NOT_CUSTOMER" })).status).toBe(200);
    expect(await brief(context)).toEqual([]);
    expect(await rows(context, "SELECT message_id FROM mail_pending")).toEqual([]);
  });

  it("對其中一封按「新增品牌」：另一封跟著歸入，不再問", async () => {
    const context = await strangerWroteTwice();
    const body = { kind: "PENDING_MAIL_ACTION_KIND_CREATE_BRAND", brand_name: "陳店長" };
    await act(context, "s_2", "cm_new_1", body);
    expect(await brief(context)).toEqual([]);
    expect(await rows(context, "SELECT message_id FROM mail_record ORDER BY message_id")).toEqual([{ message_id: "s_1" }, { message_id: "s_2" }]);
  });

  it("兩封都按「新增品牌」：只多一個品牌", async () => {
    const context = await strangerWroteTwice();
    const body = { kind: "PENDING_MAIL_ACTION_KIND_CREATE_BRAND", brand_name: "陳店長" };
    await act(context, "s_2", "cm_new_1", body);
    await act(context, "s_1", "cm_new_2", body);
    expect(await rows(context, "SELECT display_name FROM brand")).toEqual([{ display_name: "陳店長" }]);
  });
});

describe("寄出幾天沒回", () => {
  const setup = async (replyThread: string) => {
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
    context.gmail.mails = [
      ...context.gmail.mails,
      { id: "in_2", threadId: replyThread, at: "2030-03-16T10:00:00", from: "Amy <amy@mist.example>", text: "報價收到了，週五回你" },
    ];
    vi.setSystemTime(at("2030-03-16T12:00:00"));
    await context.read();
    expect(await rows(context, "SELECT message_id FROM mail_record WHERE message_id = 'in_2'")).toHaveLength(1);
    return runInDurableObject(context.stub, (_i, state) =>
      collectCandidates(state.storage.sql as unknown as SqlExecutor, at("2030-03-17T06:30:00"), context.workspace)[0] ?? null);
  };
  it("對照組：客戶在同一串回了，不寫沒回", async () => {
    expect((await setup("th_q"))?.sentNoReplyDays).toBeNull();
  });
  it("客戶昨天另開一封新信回了，不寫「寄出 6 天沒回」", async () => {
    expect((await setup("th_new"))?.sentNoReplyDays).toBeNull();
  });
});

describe("按過「不是客戶」之後變成客戶", () => {
  it("按過「不是客戶」的人，之後存成聯絡人：來信要記得到", async () => {
    const context = await strangerWroteTwice();
    for (const id of ["s_1", "s_2"]) await act(context, id, `cm_${id}`, { kind: "PENDING_MAIL_ACTION_KIND_NOT_CUSTOMER" });
    const deal = await context.deal("新店美學", "導入");
    await context.contact([deal.brandId], "陳店長", "chen@newshop.example");
    context.gmail.mails = [...context.gmail.mails, { id: "s_3", at: "2030-03-11T10:00:00", from: "陳店長 <chen@newshop.example>", text: "今天方便通話嗎？" }];
    vi.setSystemTime(at("2030-03-11T12:00:00"));
    await context.read();
    expect(await rows(context, "SELECT message_id FROM mail_record WHERE message_id = 's_3'")).toHaveLength(1);
  });
});
