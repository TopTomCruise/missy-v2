import { describe, expect, it } from "vitest";

import { call, createDeal, makeApp, tokenFor, uniqueWorkspace } from "./support";
import { callTool, finish, scriptedModel } from "./chat-model";

/** PR #427、票 #499：查過資料的那一輪，事實是否保留只看明確 `replyKind`，不再用中文動詞表猜。 */
let sequence = 0;
const next = () => (sequence += 1);

const TODO = { action: "todo.add", fields: { brandName: "山霧", text: "寄樣品" } };
const BRAND = { action: "brand.create", fields: { displayName: "青川木作" } };

async function replyAfterQuery(said: string, replyKind: string, actions: Record<string, unknown>[], dealName = "門市導入") {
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
    () => [finish(said, { replyKind, actions })],
  );
  const result = await call<{ reply?: string; doneReply?: string; actions?: unknown[] }>(model.app, "POST", "/v1/chat/turns", {
    token,
    json: {
      request_id: `req_facts_${next()}`,
      messages: [{ role: "CHAT_ROLE_USER", text: "山霧的案子到哪了？順便記一個寄樣品，新增品牌青川木作" }],
    },
  });
  expect(result.status).toBe(200);
  expect(result.body.actions?.length ?? 0).toBe(actions.length);
  expect(result.body.doneReply ?? "").toBe("");
  return result.body.reply ?? "";
}

describe("查了、有動作：completion 不放行，fact 照留", () => {
  it.each([
    ["寄樣品已經加到你的待辦了。", TODO],
    ["青川木作已經加到你的品牌清單。", BRAND],
  ])("replyKind=completion：%s → 拿掉", async (said, action) => {
    expect(await replyAfterQuery(said, "completion", [action])).toBe("");
  });

  it.each([
    ["官網建置案", "官網建置案已經進到議價。"],
    ["加盟展店案", "加盟展店案已經成交了。"],
  ])("replyKind=fact：%s → 照留", async (dealName, said) => {
    expect(await replyAfterQuery(said, "fact", [TODO], dealName)).toBe(said);
  });

  it("更新狀況動作：replyKind=fact 的紀錄文字照留", async () => {
    const said = "送樣品那件已經完成。";
    expect(await replyAfterQuery(said, "fact", [{ action: "dealUpdate.submit", fields: {} }])).toBe(said);
  });
});

describe("查了、沒動作：replyKind=fact 照留（不用中文排除表）", () => {
  it.each([
    "我建議先處理已經逾期的那件。",
    "有三件，我建議先回已經逾期的報價。",
    "我記得有三件已經逾期了。",
    "我把已經逾期的排在前面了。",
  ])("%s", async (said) => {
    expect(await replyAfterQuery(said, "fact", [])).toBe(said);
  });
});
