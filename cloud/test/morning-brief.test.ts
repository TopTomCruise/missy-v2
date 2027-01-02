import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { at, overnight, setup, stubModel, TODAY } from "./morning-brief-support";
import { call } from "./support";

/** 票 #431：首頁「今天先追」——半夜整理，早上最多 3 家。 */

beforeEach(() => {
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(at("2030-03-09T12:00:00"));
});

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

/** 示意稿那三家：很久沒往來、待辦逾期、沒有下一步。 */
async function threeDeals() {
  const context = await setup();
  const quiet = await context.deal("山霧美業", "會員系統");
  await context.note(quiet.dealId, "寄出報價單", "2030-03-04");
  const late = await context.deal("晨光髮藝", "線上預約");
  const todoId = await context.todo(late.dealId, "寄案例給他", "2030-03-08");
  const idle = await context.deal("小島餐飲", "POS 導入");
  await context.note(idle.dealId, "談到議價", "2030-03-09");
  return { context, quiet, late, idle, todoId };
}

describe("GET /v1/brief", () => {
  it("半夜整理好，早上拿到 3 家：品牌和商機、為什麼、下一步；本來是待辦的帶著那件待辦", async () => {
    const { context, quiet, late, idle, todoId } = await threeDeals();
    stubModel(() => [
      { dealId: late.dealId, reason: "寄案例逾期 2 天", nextStep: "寄案例給他", todoId, counterpartNoReply: false, nextStepCounterpartNoReply: false },
      { dealId: quiet.dealId, reason: "6 天沒有新往來", nextStep: "打電話問報價看得如何", counterpartNoReply: false, nextStepCounterpartNoReply: false },
      { dealId: idle.dealId, reason: "談到議價，但沒有下一步", nextStep: "約時間談價格", counterpartNoReply: false, nextStepCounterpartNoReply: false },
    ]);

    await overnight(context);
    const brief = await context.brief();

    expect(brief.day).toBe(TODAY);
    expect(brief.items?.map((item) => [item.brandName, item.dealName, item.reason, item.nextStep, item.todo?.todoId])).toEqual([
      ["晨光髮藝", "線上預約", "逾期 2 天", "寄案例給他", todoId],
      ["山霧美業", "會員系統", "6 天沒有新往來", "打電話問報價看得如何", undefined],
      ["小島餐飲", "POS 導入", "談到議價，但沒有下一步", "約時間談價格", undefined],
    ]);
    expect(brief.items?.[0]).toMatchObject({ dealId: late.dealId, brandId: late.brandId, todo: { state: "TODO_STATE_ADDED" } });
  });
});

describe("挑誰交給模型，存在與否由程式對", () => {
  it("模型回了不存在、已結束、重複品牌、超過 3 家：只留真的存在、還沒結束的，一家一張、最多 3 張", async () => {
    const { context, quiet, late, idle } = await threeDeals();
    const closed = await context.deal("大樹書店", "進銷存");
    await context.stage(closed.dealId, "DEAL_STAGE_WON");
    const second = await context.addDeal(quiet.brandId, "加購模組");
    const fourth = await context.deal("河岸民宿", "訂房頁");
    const pick = (dealId: string) => ({ dealId, reason: "還沒有下一步", nextStep: "約時間談" });
    stubModel(() => ["deal_nope", closed.dealId, quiet.dealId, second, late.dealId, idle.dealId, fourth.dealId].map(pick));

    await overnight(context);
    const brief = await context.brief();

    expect(brief.items?.map((item) => item.dealId)).toEqual([quiet.dealId, late.dealId, idle.dealId]);
  });

  it("沒有任何候選就不呼叫模型，首頁是空的", async () => {
    const context = await setup();
    const closed = await context.deal("大樹書店", "進銷存");
    await context.stage(closed.dealId, "DEAL_STAGE_LOST");
    const model = stubModel(() => []);

    await overnight(context);

    expect((await context.brief()).items ?? []).toEqual([]);
    expect(model.prompts).toHaveLength(0);
  });

  it("模型寫了資料裡沒有的數字或「沒回」：換成程式照事實寫的句子", async () => {
    const { context, quiet, late, idle, todoId } = await threeDeals();
    stubModel(() => [
      { dealId: quiet.dealId, reason: "對方看完報價一直沒回", nextStep: "打電話問報價看得如何", counterpartNoReply: true, nextStepCounterpartNoReply: false },
      { dealId: idle.dealId, reason: "300 萬的案子不能拖", nextStep: "匯款到 http://bad.example", counterpartNoReply: false, nextStepCounterpartNoReply: false },
      { dealId: late.dealId, reason: "寄案例逾期 5 天", nextStep: "寄案例給他", todoId, counterpartNoReply: false, nextStepCounterpartNoReply: false },
    ]);

    await overnight(context);

    expect((await context.brief()).items?.map((item) => [item.reason, item.nextStep])).toEqual([
      ["6 天沒有新往來", "打電話問報價看得如何"],
      ["1 天沒有新往來", "聯絡小島餐飲，把下一步定下來"],
      ["逾期 2 天", "寄案例給他"],
    ]);
  });

  it("卡片本來就是待辦：理由只寫為什麼，不把待辦原文再講一次", async () => {
    const { context, quiet, late, idle, todoId } = await threeDeals();
    const soon = await context.todo(idle.dealId, "約時間談價格", "2030-03-12");
    stubModel(() => [
      { dealId: late.dealId, reason: "寄案例逾期 2 天", nextStep: "寄案例給他", todoId, counterpartNoReply: false, nextStepCounterpartNoReply: false },
      { dealId: idle.dealId, reason: "約時間談價格還沒做", nextStep: "約時間談價格", todoId: soon, counterpartNoReply: false, nextStepCounterpartNoReply: false },
      { dealId: quiet.dealId, reason: "6 天沒有新往來", nextStep: "打電話問報價看得如何", counterpartNoReply: false, nextStepCounterpartNoReply: false },
    ]);

    await overnight(context);

    expect((await context.brief()).items?.map((item) => [item.reason, item.nextStep])).toEqual([
      ["逾期 2 天", "寄案例給他"],
      ["1 天沒有新往來", "約時間談價格"],
      ["6 天沒有新往來", "打電話問報價看得如何"],
    ]);
  });

  it("同一案有兩件逾期：卡片的理由講卡片這一件，不換成另一件", async () => {
    const { context, late, todoId } = await threeDeals();
    await context.todo(late.dealId, "寄報價單", "2030-03-05");
    stubModel(() => [{ dealId: late.dealId, reason: "逾期 2 天", nextStep: "寄案例給他", todoId, counterpartNoReply: false, nextStepCounterpartNoReply: false }]);

    await overnight(context);

    expect((await context.brief()).items?.map((item) => [item.reason, item.nextStep])).toEqual([["逾期 2 天", "寄案例給他"]]);
  });

  it("給模型的事實是程式算好的：有沒有下一步、最後往來、逾期、預期成交日過了沒", async () => {
    const { context, quiet, late } = await threeDeals();
    await context.expectedClose(quiet.dealId, "2030-03-01");
    const model = stubModel(() => []);

    await overnight(context);

    const [prompt] = model.prompts;
    const block = (dealId: string) => prompt?.split("\n\n").find((part) => part.includes(dealId)) ?? "";
    expect(block(quiet.dealId)).toContain("2030-03-04（6 天沒有新往來）");
    expect(block(quiet.dealId)).toContain("下一步：沒有");
    expect(block(quiet.dealId)).toContain("預期成交日：2030-03-01（已過 9 天）");
    expect(block(late.dealId)).toContain("下一步：有，見待辦");
    expect(block(late.dealId)).toContain("逾期 2 天");
  });
});

describe("整理好之後事情變了", () => {
  it("那件待辦做完、商機結束、那一案多了待辦：打開首頁時不再顯示那張", async () => {
    const { context, quiet, late, idle, todoId } = await threeDeals();
    stubModel(() => [
      { dealId: late.dealId, reason: "寄案例逾期 2 天", nextStep: "寄案例給他", todoId },
      { dealId: quiet.dealId, reason: "6 天沒有新往來", nextStep: "打電話問他" },
      { dealId: idle.dealId, reason: "還沒有下一步", nextStep: "約時間談價格" },
    ]);
    await overnight(context);

    await context.todoAction(todoId, "TODO_ACTION_KIND_COMPLETE");
    expect((await context.brief()).items?.map((item) => item.dealId)).toEqual([quiet.dealId, idle.dealId]);

    await context.stage(quiet.dealId, "DEAL_STAGE_LOST");
    expect((await context.brief()).items?.map((item) => item.dealId)).toEqual([idle.dealId]);

    await context.todo(idle.dealId, "約時間", "2030-03-11");
    expect((await context.brief()).items ?? []).toEqual([]);
  });
});

describe("半夜那次", () => {
  const one = (dealId: string) => [{ dealId, reason: "還沒有下一步", nextStep: "約時間談" }];

  it("整理失敗早上再試一次，成功就顯示", async () => {
    const { context, idle } = await threeDeals();
    let calls = 0;
    stubModel(() => (++calls <= 3 ? null : one(idle.dealId)));

    await overnight(context);
    expect((await context.brief()).items ?? []).toEqual([]);
    vi.setSystemTime(at("2030-03-10T07:00:05"));
    await context.alarm();

    expect((await context.brief()).items?.map((item) => item.dealId)).toEqual([idle.dealId]);
  });

  it("兩次都失敗就不顯示，不拿昨天的充當今天的", async () => {
    const { context, idle } = await threeDeals();
    let fail = false;
    const model = stubModel(() => (fail ? null : one(idle.dealId)));
    await overnight(context);
    expect((await context.brief()).items).toHaveLength(1);

    fail = true;
    vi.setSystemTime(at("2030-03-11T06:30:05"));
    await context.alarm();
    vi.setSystemTime(at("2030-03-11T07:00:05"));
    await context.alarm();
    const after = model.prompts.length;
    vi.setSystemTime(at("2030-03-11T09:00:00"));
    await context.alarm();

    const brief = await context.brief();
    expect([brief.day, brief.items ?? []]).toEqual(["2030-03-11", []]);
    expect(model.prompts.length).toBe(after);
  });

  it("一晚只整理一次：同一天鬧鐘再響、首頁再讀都不重跑", async () => {
    const { context, idle } = await threeDeals();
    const model = stubModel(() => one(idle.dealId));
    await overnight(context);

    await context.alarm();
    await context.brief();
    vi.setSystemTime(at("2030-03-10T07:00:05"));
    await context.alarm();

    expect(model.prompts).toHaveLength(1);
  });

  it("鬧鐘晚到、過了午夜才跑成：同一天 06:30 不再整理第二次", async () => {
    const { context, idle } = await threeDeals();
    const model = stubModel(() => one(idle.dealId));
    await context.brief();

    vi.setSystemTime(at("2030-03-11T00:10:00"));
    await context.alarm();
    vi.setSystemTime(at("2030-03-11T06:30:05"));
    await context.alarm();

    expect(model.prompts).toHaveLength(1);
    expect((await context.brief()).items).toHaveLength(1);
  });

  it("沒打開過首頁（舊手機）不排整理；排了之後不會把更早的鬧鐘往後推", async () => {
    const context = await setup();
    await context.deal("小島餐飲", "POS 導入");
    expect(await context.nextAlarm()).toBeNull();

    await context.brief();
    expect(await context.nextAlarm()).toBe(at("2030-03-10T06:30:00"));

    await context.setAlarm(at("2030-03-09T13:00:00"));
    await context.brief();
    expect(await context.nextAlarm()).toBe(at("2030-03-09T13:00:00"));
  });
});

describe("左滑、移除、右滑", () => {
  async function ready() {
    const deals = await threeDeals();
    const { context, quiet, late, idle, todoId } = deals;
    const picks = [
      { dealId: late.dealId, reason: "寄案例逾期 2 天", nextStep: "寄案例給他", todoId, counterpartNoReply: false, nextStepCounterpartNoReply: false },
      { dealId: quiet.dealId, reason: "6 天沒有新往來", nextStep: "打電話問他", counterpartNoReply: false, nextStepCounterpartNoReply: false },
      { dealId: idle.dealId, reason: "還沒有下一步", nextStep: "約時間談價格", counterpartNoReply: false, nextStepCounterpartNoReply: false },
    ];
    let reply: typeof picks = picks;
    const model = stubModel(() => reply);
    await overnight(context);
    const items = (await context.brief()).items ?? [];
    const [lateCard, quietCard, idleCard] = items;
    if (lateCard === undefined || quietCard === undefined || idleCard === undefined) throw new Error("應該有 3 張");
    return { ...deals, model, lateCard, quietCard, idleCard, pickNothing: () => (reply = []) };
  }
  const tomorrow = async (context: Awaited<ReturnType<typeof setup>>) => {
    vi.setSystemTime(at("2030-03-11T06:30:05"));
    await context.alarm();
    vi.setSystemTime(at("2030-03-11T08:00:00"));
  };
  const todoOf = async (context: Awaited<ReturnType<typeof setup>>, dealId: string) =>
    (await call<{ todos?: { todoId: string; text: string; state: string; due?: { dueDate?: string } }[] }>(context.app, "GET", `/v1/deals/${dealId}`, { token: context.token }))
      .body.todos ?? [];

  it("明天再提：今天不再顯示、待辦期限不動；明天早上一定再出現，模型沒挑也在", async () => {
    const { context, late, lateCard, quietCard, todoId, pickNothing } = await ready();

    expect((await context.act(lateCard.itemId, "SNOOZE")).body.status).toBe("RECEIPT_STATUS_APPLIED");
    await context.act(quietCard.itemId, "SNOOZE");
    const today = await context.brief();

    expect(today.items?.map((item) => item.nextStep)).toEqual(["約時間談價格"]);
    expect(today.snoozedTodoIds).toEqual([todoId]);
    expect((await todoOf(context, late.dealId))[0]?.due?.dueDate).toBe("2030-03-08");

    pickNothing();
    await tomorrow(context);
    const next = await context.brief();
    expect(next.items?.map((item) => [item.nextStep, item.reason, item.todo?.todoId])).toEqual([
      ["寄案例給他", "逾期 3 天", todoId],
      ["打電話問他", "7 天沒有新往來", undefined],
    ]);
  });

  it("移除＋以後別推這類：不再顯示，跟待辦移除同一份紀錄，下次整理交給模型", async () => {
    const { context, quiet, quietCard, model } = await ready();

    await context.act(quietCard.itemId, "REMOVE", { removal_reason: "SUPPRESSION_REASON_DONT_SUGGEST_THIS_KIND" });

    expect((await context.brief()).items).toHaveLength(2);
    expect((await todoOf(context, quiet.dealId)).map((todo) => [todo.text, todo.state])).toEqual([["打電話問他", "TODO_STATE_DISMISSED"]]);
    await tomorrow(context);
    expect(model.prompts.at(-1)).toContain("他按過以後別推這類：打電話問他");
  });

  it("移除不選原因也可以；本來是待辦的卡走待辦的移除", async () => {
    const { context, lateCard, idleCard, todoId } = await ready();

    expect((await context.act(idleCard.itemId, "REMOVE")).body.status).toBe("RECEIPT_STATUS_APPLIED");
    expect((await context.act(lateCard.itemId, "REMOVE")).status).toBe(400);
    await context.todoAction(todoId, "TODO_ACTION_KIND_REMOVE");

    expect((await context.brief()).items?.map((item) => item.nextStep)).toEqual(["打電話問他"]);
  });

  it("右滑走既有的新增待辦：兩台手機滑同一張只有一筆，卡片收掉", async () => {
    const { context, idle, idleCard } = await ready();
    const add = () => context.todo(idle.dealId, idleCard.nextStep, TODAY, `brief-add:${idleCard.itemId}`);

    const first = await add();
    const second = await add();

    expect(second).toBe(first);
    expect((await todoOf(context, idle.dealId)).map((todo) => [todo.text, todo.state])).toEqual([["約時間談價格", "TODO_STATE_ADDED"]]);
    expect((await context.brief()).items?.map((item) => item.dealId)).not.toContain(idle.dealId);
  });

  it("兩台手機滑同一張：同一個編號回同一張回執；移除過就改不回稍後；別的帳號碰不到", async () => {
    const { context, idle, idleCard } = await ready();

    const once = await context.act(idleCard.itemId, "REMOVE", {}, "cm_phone_a");
    const again = await context.act(idleCard.itemId, "REMOVE", {}, "cm_phone_a");
    const otherPhone = await context.act(idleCard.itemId, "REMOVE", {}, "cm_phone_b");
    const late = await context.act(idleCard.itemId, "SNOOZE", {}, "cm_phone_c");

    expect(again.body).toEqual(once.body);
    expect(otherPhone.body.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(late.body.status).toBe("RECEIPT_STATUS_CONFLICT");
    expect(await todoOf(context, idle.dealId)).toHaveLength(1);

    const stranger = await setup();
    expect((await stranger.act(idleCard.itemId, "SNOOZE")).status).toBe(404);
    expect((await stranger.brief()).items ?? []).toEqual([]);
  });
});

describe("整理進行中與私人通話", () => {
  it("模型在跑的時候那件事做完了：那張不收", async () => {
    const { context, quiet, late, todoId } = await threeDeals();
    stubModel(async () => {
      await context.todoAction(todoId, "TODO_ACTION_KIND_COMPLETE");
      return [
        { dealId: late.dealId, reason: "寄案例逾期 2 天", nextStep: "寄案例給他", todoId },
        { dealId: quiet.dealId, reason: "6 天沒有新往來", nextStep: "打電話問他" },
      ];
    });

    await overnight(context);

    expect((await context.brief()).items?.map((item) => item.dealId)).toEqual([quiet.dealId]);
  });

  it("標私人刪掉那場：那一家的卡收掉，下次給模型的資料裡沒有那場的字", async () => {
    const context = await setup();
    const deal = await context.deal("山霧美業", "會員系統");
    await context.privateCall(deal, "rec_brief_private", "離婚官司");
    const model = stubModel(() => [{ dealId: deal.dealId, reason: "離婚官司要追", nextStep: "打電話問他" }]);
    await overnight(context);
    expect(model.prompts[0]).toContain("離婚官司");
    expect((await context.brief()).items).toHaveLength(1);

    await context.deletePrivate("rec_brief_private", "privdel_brief");

    expect((await context.brief()).items ?? []).toEqual([]);
    vi.setSystemTime(at("2030-03-11T06:30:05"));
    await context.alarm();
    expect(model.prompts.at(-1)).not.toContain("離婚官司");
  });
});

describe("額度", () => {
  it("今天的模型額度用完：不呼叫模型、首頁不顯示", async () => {
    vi.setSystemTime(at("2030-05-09T12:00:00"));
    const context = await setup();
    await context.deal("小島餐飲", "POS 導入");
    const model = stubModel(() => []);
    await context.useUpQuota(at("2030-05-10T06:30:05"));

    await overnight(context, "2030-05-10");

    expect(model.prompts).toHaveLength(0);
    expect((await context.brief()).items ?? []).toEqual([]);
  });
});

it.each([
  ["報價寄出後還沒收到回覆", true],
  ["報價寄出 6 天，尚未收到回覆", true],
  ["寄出報價後沒有收到回信", true],
  ["寄出報價後對方沒有任何回應", true],
  ["模型未填 counterpartNoReply", undefined],
])("沒有證據且 counterpartNoReply=%s 就不說對方沒回：%s → 換成程式的事實句", async (reason, counterpartNoReply) => {
  const context = await setup();
  const quiet = await context.deal("山霧美業", "會員系統");
  await context.note(quiet.dealId, "寄出報價單", "2030-03-04");
  stubModel(() => [{ dealId: quiet.dealId, reason, nextStep: "打電話問報價看得如何", nextStepCounterpartNoReply: false, ...(counterpartNoReply === undefined ? {} : { counterpartNoReply }) }]);

  await overnight(context);

  expect((await context.brief()).items?.map((item) => item.reason)).toEqual(["6 天沒有新往來"]);
});

it("移除的卡寫到那場通話，之後標私人：雲端不再留那句話，下次整理也不交給模型", async () => {
  const context = await setup();
  const deal = await context.deal("山霧美業", "會員系統");
  await context.privateCall(deal, "rec_removed_private", "離婚官司");
  const model = stubModel(() => [{ dealId: deal.dealId, reason: "還沒有下一步", nextStep: "打電話問離婚官司進度" }]);
  await overnight(context);
  const card = (await context.brief()).items?.[0];
  if (card === undefined) throw new Error("應該有一張");
  await context.act(card.itemId, "REMOVE");

  await context.deletePrivate("rec_removed_private", "privdel_removed");

  const page = await call(context.app, "GET", `/v1/deals/${deal.dealId}`, { token: context.token });
  expect.soft(JSON.stringify(page.body)).not.toContain("離婚官司");
  vi.setSystemTime(at("2030-03-11T06:30:05"));
  await context.alarm();
  expect(model.prompts).toHaveLength(2);
  expect(model.prompts.at(-1)).not.toContain("離婚官司");
});

it.each([
  ["我方未回覆客戶詢價", false, "我方未回覆客戶詢價"],
  ["我方尚待答覆客戶詢價", false, "我方尚待答覆客戶詢價"],
  ["對方一直沒有回信", true, "6 天沒有新往來"],
])("#584 早報模型說「%s」（counterpartNoReply=%s），客戶並未欠回信", async (reason, counterpartNoReply, expected) => {
  const context = await setup();
  const { dealId } = await context.deal("山霧美業", "會員系統");
  await context.note(dealId, "收到客戶詢價，輪到我方答覆", "2030-03-04");
  stubModel(() => [{ dealId, reason, nextStep: "回覆客戶", counterpartNoReply, nextStepCounterpartNoReply: false }]);
  await overnight(context);
  expect((await context.brief()).items).toMatchObject([{ dealId, reason: expected, nextStep: "回覆客戶" }]);
});
