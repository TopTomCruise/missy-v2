import { describe, expect, it } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import { call, makeApp, tokenFor, uniqueWorkspace } from "./support";
import { callTool, finish, scriptedModel } from "./chat-model";

/** 票 #374 驗收 3、6：走真正的端點，看手機實際收到的 reply。 */
async function replyFor(text: string, raw: unknown) {
  const app = makeApp({ providers: createFakeProviders({ llm: { chat: () => raw } }) });
  const result = await call<{ reply?: string; actions?: { action: string }[] }>(app, "POST", "/v1/chat/turns", {
    token: await tokenFor(uniqueWorkspace()),
    json: { request_id: "req_chat_claims", messages: [{ role: "CHAT_ROLE_USER", text }] },
  });
  expect(result.status).toBe(200);
  return result.body;
}

describe("做完的話只能由手機寫（票 #374 退修）", () => {
  it.each([
    "已將山霧美業新增到你的品牌清單。",
    "已將山霧美業加入品牌清單。",
    "我幫你新增了山霧美業。",
    "好的，幫你新增山霧美業了。",
    "山霧美業新增完成。",
  ])("動作是空的，模型卻說做了（%s）：手機收不到那句", async (claim) => {
    const body = await replyFor("新增山霧美業", { reply: claim, actions: [] });

    expect(body.actions).toBeUndefined();
    expect(body.reply).toBe("我還沒做任何事。可以再說一次你要什麼嗎？");
  });

  it("一句裡同時說做完了和做不到：做不到那件仍要讓使用者知道", async () => {
    const body = await replyFor("新增晨光咖啡，順便寄報價單給他們", {
      reply: "晨光咖啡已新增，寄報價單我做不到。",
      actions: [{ action: "brand.create", fields: { displayName: "晨光咖啡" } }],
    });

    expect(body.actions).toHaveLength(1);
    expect(body.reply ?? "").toMatch(/做不到/);
    expect(body.reply ?? "").not.toMatch(/已新增/);
  });
});

describe("不靠列舉說法：講到動作又不是提問、做不到、邀請的那一段就拿掉", () => {
  it.each([
    "錄音開始了。",
    "現在正在錄音。",
    "搞定！",
    "山霧美業現在在你的品牌清單裡。",
    "我幫你新增山霧美業。",
    "沒問題，山霧美業新增好了。",
    "你要的山霧美業已經在清單上。",
    "了解，幫你建山霧美業。",
  ])("動作是空的（%s）：手機收不到那句", async (claim) => {
    const body = await replyFor("新增山霧美業", { reply: claim, actions: [] });

    expect(body.reply).toBe("我還沒做任何事。可以再說一次你要什麼嗎？");
  });

  it.each([
    "請告訴我要新增的品牌名稱。",
    "你想新增品牌，還是開始錄音？",
    "我可以幫你新增品牌或開始錄音。",
    "已刪除的品牌我沒辦法救回來。",
    "刪除品牌不在我能做的範圍。",
    "寄報價單要請你自己處理。",
    "你好，今天想先做什麼？",
  ])("沒在說做完的話照原句回（%s）", async (reply) => {
    const body = await replyFor("嗨", { reply, actions: [] });

    expect(body.reply).toBe(reply);
  });

  it("做完的話在後面：留下來的那段收好句尾", async () => {
    const body = await replyFor("新增晨光咖啡，順便寄報價單給他們", {
      reply: "寄報價單我做不到，晨光咖啡新增好了。",
      actions: [{ action: "brand.create", fields: { displayName: "晨光咖啡" } }],
    });

    expect(body.reply).toBe("寄報價單我做不到。");
  });
});

/** PR #394 第二輪建議：第一次打開就會問的兩句話，正確的回答不能被換掉。 */
describe("問「我有哪些品牌」「你會做什麼」：回答照原句", () => {
  async function replyWithBrands(text: string, reply: string) {
    const app = makeApp({ providers: createFakeProviders({ llm: { chat: () => ({ reply, actions: [] }) } }) });
    const token = await tokenFor(uniqueWorkspace());
    for (const [index, name] of ["晴禾選品", "建國木作"].entries()) {
      await call(app, "POST", "/v1/brands", { token, json: { request_id: `req_claims_${index}`, display_name: name } });
    }
    const result = await call<{ reply?: string }>(app, "POST", "/v1/chat/turns", {
      token,
      json: { request_id: "req_chat_claims", messages: [{ role: "CHAT_ROLE_USER", text }] },
    });
    return result.body.reply;
  }

  it.each([
    ["我有哪些品牌", "你的品牌清單有晴禾選品和建國木作。"],
    ["我有哪些品牌", "你目前有晴禾選品和建國木作。"],
    ["我有哪些品牌", "清單上有兩個品牌：晴禾選品、建國木作。"],
    ["我有哪些品牌", "你的品牌清單目前是空的。"],
    ["你會做什麼", "我會幫你新增品牌、更新商機狀況、開始錄音。"],
    ["你會做什麼", "我會開始錄音、新增品牌和更新商機狀況。"],
    // 清單中間用逗號隔開（PR #418 審查者的兩條紅測試）。
    ["你會做什麼", "我會開始錄音、新增品牌、改品牌名稱、新增商機、加聯絡人、加待辦，還有更新商機狀況。"],
    ["你會做什麼", "我能新增品牌、改品牌名稱，加聯絡人、加待辦，更新商機狀況，開始錄音。"],
  ])("%s → %s", async (question, answer) => {
    expect(await replyWithBrands(question, answer)).toBe(answer);
  });

  it.each([
    "已新增晴禾選品。",
    "山霧美業現在在你的品牌清單裡。",
    "你清單裡有山霧美業了。",
    "我會幫你新增山霧美業。",
    "我會幫你開始錄音。",
  ])("放行回答不能連宣稱一起放行（%s）", async (claim) => {
    expect(await replyWithBrands("新增山霧美業", claim)).toBe("我還沒做任何事。可以再說一次你要什麼嗎？");
  });
});

describe("做不到的事先記成待辦（票 #373 決定 9）", () => {
  const said = "新增晨光咖啡，順便寄報價單給他們";
  const brandOnly = { action: "brand.create", fields: { displayName: "晨光咖啡" } };
  const noted = { action: "todo.add", fields: { text: "寄報價單", brandName: "晨光咖啡" } };

  it("這一則真的要記待辦：「先幫你記成待辦」那半句留著", async () => {
    const body = await replyFor(said, { reply: "寄信我還做不到，先幫你記成待辦", actions: [brandOnly, noted] });

    expect(body.reply).toBe("寄信我還做不到，先幫你記成待辦");
  });

  it.each([
    ["沒有待辦可記", "寄信我還做不到，先幫你記成待辦", [brandOnly]],
    ["講成已經寄出", "寄信我還做不到，已經幫你寄出並記成待辦", [brandOnly, noted]],
  ])("%s：只留做不到那半句", async (_case, reply, actions) => {
    const body = await replyFor(said, { reply, actions });

    expect(body.reply).toBe("寄信我還做不到。");
  });

  it("期限講得含糊：寄不了和期限沒填兩件都要讓他知道", async () => {
    const body = await replyFor("晨光咖啡下個月要寄報價單給他們", {
      reply: "寄信我還做不到，先幫你記成待辦。",
      actions: [brandOnly, { action: "todo.add", fields: { text: "寄報價單", brandName: "晨光咖啡", dueWords: "下個月" } }],
    });

    expect(body.reply).toBe("寄信我還做不到，先幫你記成待辦。「下個月」我不確定是哪一天，期限先沒填。");
  });
});

/**
 * 票 #419：又查又做的那一句。事實照模型說，做了什麼只由手機依實際結果寫。
 * 查過資料的不整段過濾，只拿掉「說自己做完了」的那一小段；分不出是講資料還是講自己就保留。
 */
const NOT_FOUND = "我沒查到可以回答的，換個說法再問一次。";
let lookupSequence = 0;

async function replyAfterQuery(said: string, acts: boolean) {
  const token = await tokenFor(uniqueWorkspace("ws_claims"));
  await call(makeApp(), "POST", "/v1/brands", { token, json: { request_id: `req_claims_brand_${(lookupSequence += 1)}`, display_name: "山霧美業" } });
  const actions = acts ? [{ action: "todo.add", fields: { brandName: "山霧", text: "寄樣品" } }] : [];
  const model = scriptedModel(
    () => [callTool("search_todos")],
    () => [finish(said, { actions })],
  );
  const result = await call<{ reply?: string; actions?: { action: string }[] }>(model.app, "POST", "/v1/chat/turns", {
    token,
    json: { request_id: `req_claims_${(lookupSequence += 1)}`, messages: [{ role: "CHAT_ROLE_USER", text: "山霧有哪些待辦？順便記一個寄樣品" }] },
  });
  expect(result.status).toBe(200);
  expect(result.body.actions?.length ?? 0).toBe(acts ? 1 : 0);
  return result.body.reply ?? "";
}

describe("查了、有動作（票 #419）", () => {
  it.each([
    ["你有三件逾期，已經加好了。", "你有三件逾期。"],
    ["山霧美業還有一件，寄樣品也加進去了。", "山霧美業還有一件。"],
    ["已經幫你新增了。", ""],
    ["我幫你寄出去了，你有三件逾期。", "你有三件逾期。"],
  ])("拿掉講結果的那段：%s", async (said, shown) => {
    expect(await replyAfterQuery(said, true)).toBe(shown);
  });

  it.each([
    "報價單 12/20 已經寄出。",
    "你有三件逾期。",
    "你上週加過的那件已完成。",
    "要不要我再加一件？",
    // 字裡有動詞、其實在講資料。
    "建議的那件已經逾期了。",
    "客戶已經參加過展覽了。",
    "通話記錄裡那件已經完成。",
  ])(
    "查到的事實照留：%s",
    async (said) => {
      expect(await replyAfterQuery(said, true)).toBe(said);
    },
  );
});

describe("查了、沒動作（票 #419）", () => {
  it.each([
    ["報價單已經寄出，我幫你加好了。", "報價單已經寄出。"],
    ["我已經把寄樣品記下來了，山霧美業還有一件。", "山霧美業還有一件。"],
    ["替你改好了。", NOT_FOUND],
  ])("拿掉 Missy 說自己做完的：%s", async (said, shown) => {
    expect(await replyAfterQuery(said, false)).toBe(shown);
  });

  it.each([
    "寄報價那件已完成，樣品已寄出。",
    "已經加好了。",
    "我查到你有三件逾期。",
    "我查好了：山霧美業還有一件。",
    "我查到報價單 12/20 寄出了。",
    "你幫我記的那件已經完成。",
    "我還不能幫你寄信。",
  ])("講資料的、分不出的照留：%s", async (said) => {
    expect(await replyAfterQuery(said, false)).toBe(said);
  });
});

describe("查到的事實不被手機要補的那句蓋掉（票 #419）", () => {
  async function replyWith(message: string, said: string, fields: Record<string, unknown>) {
    const token = await tokenFor(uniqueWorkspace("ws_claims"));
    await call(makeApp(), "POST", "/v1/brands", { token, json: { request_id: `req_claims_brand_${(lookupSequence += 1)}`, display_name: "山霧美業" } });
    const model = scriptedModel(
      () => [callTool("search_todos")],
      () => [finish(said, { actions: [{ action: "todo.add", fields }] })],
    );
    const result = await call<{ reply?: string }>(model.app, "POST", "/v1/chat/turns", {
      token,
      json: { request_id: `req_claims_${(lookupSequence += 1)}`, messages: [{ role: "CHAT_ROLE_USER", text: message }] },
    });
    return result.body.reply ?? "";
  }

  it("期限沒填：兩件都說", async () => {
    const reply = await replyWith("山霧有哪些待辦？下個月要寄樣品，幫我記", "山霧美業還有一件", {
      brandName: "山霧",
      text: "寄樣品",
      dueWords: "下個月",
    });

    expect(reply).toBe("山霧美業還有一件。「下個月」我不確定是哪一天，期限先沒填。");
  });

  it("有一件要反問：事實照留，整段只有一個問號", async () => {
    const reply = await replyWith("山霧有哪些待辦？幫青川記寄樣品", "山霧美業還有一件。要我記嗎？", { brandName: "青川", text: "寄樣品" });

    expect(reply).toBe("山霧美業還有一件。還沒有「青川」這個品牌，要先新增嗎？");
  });
});
