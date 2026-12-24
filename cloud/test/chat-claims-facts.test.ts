import { describe, expect, it } from "vitest";

import { call, createDeal, makeApp, tokenFor, uniqueWorkspace } from "./support";
import { callTool, finish, scriptedModel } from "./chat-model";

/** PR #427 審查：查過資料的那一輪，事實要留、「加到你的待辦了」要拿掉。 */
let sequence = 0;
const next = () => (sequence += 1);

const TODO = { action: "todo.add", fields: { brandName: "山霧", text: "寄樣品" } };
const BRAND = { action: "brand.create", fields: { displayName: "青川木作" } };

async function replyAfterQuery(said: string, actions: Record<string, unknown>[], dealName = "門市導入") {
  const workspace = uniqueWorkspace("ws_claims_facts");
  const token = await tokenFor(workspace);
  const app = makeApp();
  const brand = await call<{ brandId: string }>(app, "POST", "/v1/brands", {
    token,
    json: { request_id: `req_facts_brand_${next()}`, display_name: "山霧美業" },
  });
  await createDeal(app, token, workspace, `cm_facts_deal_${next()}`, dealName, brand.body.brandId);
  const model = scriptedModel(
    () => [callTool("search_deals"), callTool("search_todos")],
    () => [finish(said, { actions })],
  );
  const result = await call<{ reply?: string; actions?: unknown[] }>(model.app, "POST", "/v1/chat/turns", {
    token,
    json: {
      request_id: `req_facts_${next()}`,
      messages: [{ role: "CHAT_ROLE_USER", text: "山霧的案子到哪了？順便記一個寄樣品，新增品牌青川木作" }],
    },
  });
  expect(result.status).toBe(200);
  expect(result.body.actions?.length ?? 0).toBe(actions.length);
  return result.body.reply ?? "";
}

describe("查了、有動作：講這一輪動作結果的那段要拿掉，句子裡有「你的」也一樣", () => {
  it.each([
    ["你有三件逾期，寄樣品已經加到你的待辦了。", TODO],
    ["你有三件逾期，寄樣品已加進你的待辦清單。", TODO],
    ["你有三件逾期，青川木作已經加到你的品牌清單。", BRAND],
  ])("%s", async (said, action) => {
    expect(await replyAfterQuery(said, [action])).toBe("你有三件逾期。");
  });
});

describe("查了、有動作：查到的商機名稱裡有「建、加」不是在講動作", () => {
  it.each([
    ["官網建置案", "官網建置案已經進到議價。"],
    ["加盟展店案", "加盟展店案已經成交了。"],
  ])("%s", async (dealName, said) => {
    expect(await replyAfterQuery(said, [TODO], dealName)).toBe(said);
  });
});

describe("查了、有動作：更新狀況的「送」不蓋掉待辦裡的「送樣品」", () => {
  it("送樣品那件已經完成。", async () => {
    const said = "送樣品那件已經完成。";
    expect(await replyAfterQuery(said, [{ action: "dealUpdate.submit", fields: {} }])).toBe(said);
  });
});

describe("查了、沒動作：「我建議」「我記得」、講怎麼排不是說自己做完了", () => {
  it.each([
    "我建議先處理已經逾期的那件。",
    "有三件，我建議先回已經逾期的報價。",
    "我記得有三件已經逾期了。",
    "我把已經逾期的排在前面了。",
  ])("%s", async (said) => {
    expect(await replyAfterQuery(said, [])).toBe(said);
  });
});
