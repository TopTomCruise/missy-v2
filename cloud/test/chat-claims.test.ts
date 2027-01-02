import { describe, expect, it } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import { call, makeApp, tokenFor, uniqueWorkspace } from "./support";
import { callTool, finish, scriptedModel } from "./chat-model";

/** 票 #374、#419、#420、#499：不再用中文詞彙／句型猜意思，改由模型明確欄位 `replyKind` 決定。 */
async function replyFor(text: string, raw: unknown) {
  const app = makeApp({ providers: createFakeProviders({ llm: { chat: () => raw } }) });
  const result = await call<{ reply?: string; doneReply?: string; actions?: { action: string }[] }>(app, "POST", "/v1/chat/turns", {
    token: await tokenFor(uniqueWorkspace()),
    json: { request_id: "req_chat_claims", messages: [{ role: "CHAT_ROLE_USER", text }] },
  });
  expect(result.status).toBe(200);
  return result.body;
}

describe("做完的話只能由手機寫（票 #374、#499）", () => {
  it.each([
    ["completion", "已將山霧美業新增到你的品牌清單。"],
    ["completion", "我幫你新增了山霧美業。"],
    ["none", "好的，幫你新增山霧美業了。"],
    [undefined, "山霧美業新增完成。"],
  ])("動作是空的，replyKind=%s（%s）：手機收不到那句", async (replyKind, claim) => {
    const body = await replyFor("新增山霧美業", { reply: claim, actions: [], ...(replyKind === undefined ? {} : { replyKind }) });

    expect(body.actions).toBeUndefined();
    expect(body.reply).toBe("我還沒做任何事。可以再說一次你要什麼嗎？");
    expect(body.doneReply ?? "").toBe("");
  });

  it("純寫入動作：雲端不回完成句，doneReply 必為空，完成文案交給手機依執行結果產生", async () => {
    const body = await replyFor("新增晨光咖啡", {
      reply: "晨光咖啡已新增。",
      replyKind: "completion",
      actions: [{ action: "brand.create", fields: { displayName: "晨光咖啡" } }],
    });

    expect(body.actions).toHaveLength(1);
    expect(body.reply ?? "").toBe("");
    expect(body.doneReply ?? "").toBe("");
  });

  it("有動作且 replyKind=cannot：只留做不到那句，不宣稱已完成", async () => {
    const body = await replyFor("新增晨光咖啡，順便寄報價單給他們", {
      reply: "寄報價單我做不到。",
      replyKind: "cannot",
      actions: [{ action: "brand.create", fields: { displayName: "晨光咖啡" } }],
    });

    expect(body.actions).toHaveLength(1);
    expect(body.reply).toBe("寄報價單我做不到。");
    expect(body.doneReply ?? "").toBe("");
  });

  it.each([
    ["question", "請告訴我要新增的品牌名稱。"],
    ["question", "你想新增品牌，還是開始錄音？"],
    ["capabilities", "我可以幫你新增品牌或開始錄音。"],
    ["cannot", "已刪除的品牌我沒辦法救回來。"],
    ["cannot", "刪除品牌不在我能做的範圍。"],
    ["cannot", "寄報價單要請你自己處理。"],
    ["chat", "你好，今天想先做什麼？"],
    ["list_brands", "你的品牌清單有晴禾選品和建國木作。"],
  ])("明確標示 replyKind=%s 且無動作時照原句回（%s）", async (replyKind, reply) => {
    const body = await replyFor("嗨", { reply, replyKind, actions: [] });

    expect(body.reply).toBe(reply);
  });

  it("缺 replyKind（fail-closed）：未標示類型的一句不放行", async () => {
    const body = await replyFor("嗨", { reply: "我已經幫你搞定了。", actions: [] });

    expect(body.reply).toBe("我還沒做任何事。可以再說一次你要什麼嗎？");
  });

  it("沒查過資料卻標 replyKind=fact：不放行", async () => {
    const body = await replyFor("有哪些待辦", { reply: "你有三件逾期。", replyKind: "fact", actions: [] });

    expect(body.reply).toBe("我還沒做任何事。可以再說一次你要什麼嗎？");
  });
});

describe("做不到的事先記成待辦（票 #373 決定 9、#499）", () => {
  const said = "新增晨光咖啡，順便寄報價單給他們";
  const brandOnly = { action: "brand.create", fields: { displayName: "晨光咖啡" } };
  const noted = { action: "todo.add", fields: { text: "寄報價單", brandName: "晨光咖啡" } };

  it("這一則真的要記待辦且 replyKind=note_todo：留著", async () => {
    const body = await replyFor(said, { reply: "寄信我還做不到，先幫你記成待辦", replyKind: "note_todo", actions: [brandOnly, noted] });

    expect(body.reply).toBe("寄信我還做不到，先幫你記成待辦");
  });

  it("沒有 todo.add 卻標 replyKind=note_todo：不放行", async () => {
    const body = await replyFor(said, { reply: "寄信我還做不到，先幫你記成待辦", replyKind: "note_todo", actions: [brandOnly] });

    expect(body.reply ?? "").toBe("");
  });

  it("期限講得含糊：寄不了和期限沒填兩件都要讓他知道", async () => {
    const body = await replyFor("晨光咖啡下個月要寄報價單給他們", {
      reply: "寄信我還做不到，先幫你記成待辦。",
      replyKind: "note_todo",
      actions: [brandOnly, { action: "todo.add", fields: { text: "寄報價單", brandName: "晨光咖啡", dueWords: "下個月" } }],
    });

    expect(body.reply).toBe("寄信我還做不到，先幫你記成待辦。「下個月」我不確定是哪一天，期限先沒填。");
  });
});

let lookupSequence = 0;

async function replyAfterQuery(said: string, replyKind: string, acts: boolean, questionKind?: string) {
  const token = await tokenFor(uniqueWorkspace("ws_claims"));
  await call(makeApp(), "POST", "/v1/brands", { token, json: { request_id: `req_claims_brand_${(lookupSequence += 1)}`, display_name: "山霧美業" } });
  const actions = acts ? [{ action: "todo.add", fields: { brandName: "山霧", text: "寄樣品" } }] : [];
  const model = scriptedModel(
    () => [callTool("search_todos")],
    () => [finish(said, { actions, replyKind, ...(questionKind === undefined ? {} : { questionKind }) })],
  );
  const result = await call<{ reply?: string; doneReply?: string; actions?: { action: string }[] }>(model.app, "POST", "/v1/chat/turns", {
    token,
    json: { request_id: `req_claims_${(lookupSequence += 1)}`, messages: [{ role: "CHAT_ROLE_USER", text: "山霧有哪些待辦？順便記一個寄樣品" }] },
  });
  expect(result.status).toBe(200);
  expect(result.body.actions?.length ?? 0).toBe(acts ? 1 : 0);
  expect(result.body.doneReply ?? "").toBe("");
  return result.body.reply ?? "";
}

describe("查了、依明確欄位 replyKind 決定留不留（票 #419、#499）", () => {
  it("有動作、replyKind=completion：不顯示模型完成句", async () => {
    expect(await replyAfterQuery("已經幫你新增了。", "completion", true)).toBe("");
  });

  it("有動作、replyKind=fact：事實照留，不帶 doneReply", async () => {
    expect(await replyAfterQuery("報價單 12/20 已經寄出。", "fact", true)).toBe("報價單 12/20 已經寄出。");
    expect(await replyAfterQuery("建議的那件已經逾期了。", "fact", true)).toBe("建議的那件已經逾期了。");
  });

  it("沒動作、replyKind=completion：換成找不到提示", async () => {
    expect(await replyAfterQuery("替你改好了。", "completion", false)).toBe("我沒查到可以回答的，換個說法再問一次。");
  });

  it("沒動作、replyKind=fact：照留（不含中文猜測）", async () => {
    expect(await replyAfterQuery("寄報價那件已完成，樣品已寄出。", "fact", false)).toBe("寄報價那件已完成，樣品已寄出。");
  });
});

describe("查到的事實不被手機要補的那句蓋掉（票 #419、#499）", () => {
  async function replyWith(message: string, said: string, replyKind: string, fields: Record<string, unknown>, questionKind = "none") {
    const token = await tokenFor(uniqueWorkspace("ws_claims"));
    await call(makeApp(), "POST", "/v1/brands", { token, json: { request_id: `req_claims_brand_${(lookupSequence += 1)}`, display_name: "山霧美業" } });
    const model = scriptedModel(
      () => [callTool("search_todos")],
      () => [finish(said, { replyKind, questionKind, actions: [{ action: "todo.add", fields }] })],
    );
    const result = await call<{ reply?: string }>(model.app, "POST", "/v1/chat/turns", {
      token,
      json: { request_id: `req_claims_${(lookupSequence += 1)}`, messages: [{ role: "CHAT_ROLE_USER", text: message }] },
    });
    return result.body.reply ?? "";
  }

  it("期限沒填：事實與期限提示兩件都說", async () => {
    const reply = await replyWith("山霧有哪些待辦？下個月要寄樣品，幫我記", "山霧美業還有一件", "fact", {
      brandName: "山霧",
      text: "寄樣品",
      dueWords: "下個月",
    });

    expect(reply).toBe("山霧美業還有一件。「下個月」我不確定是哪一天，期限先沒填。");
  });

  it("模型原句也是提問（replyKind=question），程式要反問：只留程式那一問", async () => {
    const reply = await replyWith("山霧有哪些待辦？幫青川記寄樣品", "要我記嗎？", "question", { brandName: "青川", text: "寄樣品" }, "choice");

    expect(reply).toBe("還沒有「青川」這個品牌，要先新增嗎？");
  });
});
