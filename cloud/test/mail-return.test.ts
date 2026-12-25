import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { mailSetup } from "./mail-support";
import { at, stubModel, type BriefJson } from "./morning-brief-support";
import { call, storageContains } from "./support";

beforeEach(() => {
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(at("2030-03-10T10:00:00"));
});

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

async function withLetter(text: string, time = "2030-03-07T18:00:00") {
  const context = await mailSetup();
  const deal = await context.deal("山霧美業", "會員系統");
  await context.contact([deal.brandId], "Amy", "amy@mist.example");
  context.gmail.mails = [{ id: "m1", at: time, from: "Amy <amy@mist.example>", subject: "Re: 報價", text }];
  await context.connect();
  return { context, ...deal };
}

describe("往來上的那一句是客戶真的寫的", () => {
  it.each([
    ["您好，報價單收到了，謝謝\n\n王小明\n山霧美業 採購部", "您好，報價單收到了，謝謝"],
    ["Tom 你好，週五下午可以\n\nAmy", "Tom 你好，週五下午可以"],
    ["Shipping today\n\nAmy Lin", "Shipping today"],
  ])("招呼跟正文寫在同一行，不會換成簽名：%j", async (text, expected) => {
    const { context, dealId } = await withLetter(text);

    await context.read();

    expect((await context.mails(dealId))[0]?.excerpt).toBe(expected);
  });
});

describe("招呼行照樣跳過", () => {
  it.each(["您好，", "王經理您好：", "Hi Amy,", "Dear Mr. Wang,", "哈囉～"])("只有招呼的那一行不當成客戶的話：%j", async (greeting) => {
    const { context, dealId } = await withLetter(`${greeting}\n\n合約請寄給我。`);

    await context.read();

    expect((await context.mails(dealId))[0]?.excerpt).toBe("合約請寄給我。");
  });
});

describe("中斷 Gmail：由來信日期推出來的也不留", () => {
  it("「今天先追」裡本身是待辦的卡，理由不再寫來信算出的天數", async () => {
    const { context, dealId } = await withLetter("合約請寄給我。");
    const todo = await call<{ todo: { todoId: string } }>(context.app, "POST", `/v1/deals/${dealId}/todos`, {
      token: context.token,
      json: { mutation: context.mutation(dealId), text: "寄合約給 Amy", due_date: "2030-03-12" },
    });
    stubModel(() => [{ dealId, reason: "4 天沒有新往來", nextStep: "寄合約給 Amy", todoId: todo.body.todo.todoId }]);
    const gmail = context.gmail.fetch;
    const openkodo = globalThis.fetch;
    vi.stubGlobal("fetch", (input: RequestInfo | URL, init?: RequestInit) =>
      /googleapis\.com/.test(String(input)) ? gmail(input, init) : openkodo(input, init),
    );
    const brief = async () => (await call<BriefJson>(context.app, "GET", "/v1/brief", { token: context.token })).body;
    await brief();
    vi.setSystemTime(at("2030-03-11T03:00:05"));
    await context.read();
    vi.setSystemTime(at("2030-03-11T08:00:00"));
    expect((await brief()).items?.map((item) => item.reason)).toEqual(["4 天沒有新往來"]);

    await context.disconnect();

    expect(JSON.stringify(await brief())).not.toContain("4 天沒有新往來");
    expect(await storageContains(context.workspace, "4 天沒有新往來")).toBe(false);
  });

  it("收到信之後改過階段：回執裡不留來信日期", async () => {
    const { context, dealId } = await withLetter("合約請寄給我。");
    await context.read();
    const { deal } = (await context.snapshot(dealId)) as unknown as { deal: { revision: string; lastNoteOn: string } };
    expect(deal.lastNoteOn).toBe("2030-03-07");
    const staged = await call(context.app, "POST", `/v1/deals/${dealId}/stage`, {
      token: context.token,
      json: { mutation: context.mutation(dealId, deal.revision), stage: "DEAL_STAGE_NEGOTIATION" },
    });
    expect(staged.status).toBe(200);

    await context.disconnect();

    expect(await storageContains(context.workspace, "2030-03-07")).toBe(false);
  });

  it("中斷後手機重送同一個改階段：照樣拿到原本的回執，日期是自己寫的那天", async () => {
    const { context, dealId } = await withLetter("合約請寄給我。");
    await call(context.app, "POST", `/v1/deals/${dealId}/notes`, {
      token: context.token,
      json: { mutation: context.mutation(dealId), text: "拜訪", occurred_on: "2030-03-01" },
    });
    await context.read();
    const { deal } = (await context.snapshot(dealId)) as unknown as { deal: { revision: string } };
    const json = { mutation: context.mutation(dealId, deal.revision), stage: "DEAL_STAGE_NEGOTIATION" };
    const stage = () => call<{ deal: { lastNoteOn?: string } }>(context.app, "POST", `/v1/deals/${dealId}/stage`, { token: context.token, json });
    await stage();

    await context.disconnect();

    const replay = await stage();
    expect(replay.status).toBe(200);
    expect(replay.body.deal.lastNoteOn).toBe("2030-03-01");
  });

  it("按過「明天再提」的待辦，中斷後今天還是不冒出來", async () => {
    const { context, dealId } = await withLetter("合約請寄給我。");
    const todo = await call<{ todo: { todoId: string } }>(context.app, "POST", `/v1/deals/${dealId}/todos`, {
      token: context.token,
      json: { mutation: context.mutation(dealId), text: "寄合約給 Amy", due_date: "2030-03-12" },
    });
    stubModel(() => [{ dealId, reason: "4 天沒有新往來", nextStep: "寄合約給 Amy", todoId: todo.body.todo.todoId }]);
    const gmail = context.gmail.fetch;
    const openkodo = globalThis.fetch;
    vi.stubGlobal("fetch", (input: RequestInfo | URL, init?: RequestInit) =>
      /googleapis\.com/.test(String(input)) ? gmail(input, init) : openkodo(input, init),
    );
    const brief = async () => (await call<BriefJson>(context.app, "GET", "/v1/brief", { token: context.token })).body;
    await brief();
    vi.setSystemTime(at("2030-03-11T03:00:05"));
    await context.read();
    vi.setSystemTime(at("2030-03-11T08:00:00"));
    const itemId = (await brief()).items?.[0]?.itemId ?? "";
    await call(context.app, "POST", `/v1/brief/items/${itemId}/actions`, {
      token: context.token,
      json: { mutation: context.mutation(itemId), kind: "MORNING_BRIEF_ACTION_KIND_SNOOZE" },
    });
    expect((await brief()).snoozedTodoIds).toEqual([todo.body.todo.todoId]);

    await context.disconnect();

    expect((await brief()).snoozedTodoIds).toEqual([todo.body.todo.todoId]);
    expect(await storageContains(context.workspace, "4 天沒有新往來")).toBe(false);
  });
});
