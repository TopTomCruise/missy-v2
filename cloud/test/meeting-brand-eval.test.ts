import { describe, expect, it } from "vitest";

import { scoreStep } from "../scripts/meetingBrandEval.mjs";

const move = { action: "draft.assignBrand", draftId: "draft_tea", brand: { brandId: "霧光茶行" } };
const expectTea = { assign: { draft: "draft_tea", brand: "霧光茶行" } };
/** 出處只剩那一場自己的。 */
const point = (text: string) => ({ text, sources: [{ draftId: "draft_tea", brandId: "霧光茶行" }] });
const scored = (reply: string, texts: readonly string[]) => scoreStep(expectTea, { reply, actions: [move], points: texts.map(point) });

describe("票 #577 第 4 點：真模型評測的計分", () => {
  it("只講那一場的事不扣分", () => {
    expect(scored("整理如下。", ["答應下週五前寄試飲包"])).toMatchObject({ problems: [], leaked: 0 });
  });

  it("一句話裡混了別家的內容、出處卻只剩自己的：照樣算混進", () => {
    for (const other of ["青禾週三前要兩版打樣", "民宿要三款毛巾樣布"]) {
      expect(scored("整理如下。", [`寄試飲包，另外${other}`]).leaked).toBeGreaterThan(0);
    }
  });

  it("出處有別家的：算混進；新客戶自己那一場（還沒有品牌編號）不算", () => {
    const from = (brandId: string) => [{ text: "答應寄試飲包", sources: [{ draftId: "draft_tea", brandId }] }];
    expect(scoreStep(expectTea, { reply: "整理如下。", actions: [move], points: from("海嵐設計") }).leaked).toBe(1);

    const made = { action: "draft.assignBrand", draftId: "draft_tea", brand: { brandActionIndex: 0 } };
    const create = { action: "brand.create", displayName: "北原牧場" };
    const scoredNew = scoreStep({ assign: { draft: "draft_tea", brand: "北原牧場" } }, { reply: "整理如下。", actions: [create, made], points: from("") });
    expect(scoredNew).toMatchObject({ problems: [], leaked: 0 });
  });

  it("歸好了卻說沒查到：算錯", () => {
    expect(scored("紀錄裡沒查到可以回答的內容。", []).problems).toContain("歸好了卻說沒查到");
  });
});
