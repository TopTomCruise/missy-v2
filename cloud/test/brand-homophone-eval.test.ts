import { describe, expect, it } from "vitest";

import fixtureRaw from "../scripts/fixtures/brand-homophone-eval.json?raw";
import { scoreHomophoneCase, type BrandHomophoneEvalFixture } from "../scripts/brandHomophoneEval.mjs";
import { planAutoEntityCreation } from "../src/entityAutoFacts";

const fixture = JSON.parse(fixtureRaw) as BrandHomophoneEvalFixture;

function score(id: string, model: Record<string, unknown>) {
  const item = fixture.cases.find((candidate) => candidate.id === id)!;
  const brands = item.brands ?? fixture.defaultBrands;
  const deals = item.deals ?? fixture.defaultDeals;
  return scoreHomophoneCase(item, model, brands, deals, planAutoEntityCreation as never);
}

describe("票 #577 驗收第 1 條：同音錯字評測題庫與計分", () => {
  it("至少 20 題且涵蓋同音錯字、簡稱、名字相近兩家、新公司", () => {
    expect(fixture.cases.length).toBeGreaterThanOrEqual(20);
    const categories = new Set(fixture.cases.map((c) => c.category));
    expect(categories.has("homophone_single")).toBe(true);
    expect(categories.has("short_name")).toBe(true);
    expect(categories.has("two_similar_brands")).toBe(true);
    expect(categories.has("truly_new_brand")).toBe(true);
  });

  it("唯一既有品牌歸對不扣分，歸錯算 wrongAssign，只列選項算 missedAssign", () => {
    expect(score("hp_single_01", { brandId: "brand_qinghe" })).toMatchObject({ wrongAssign: 0, missedAssign: 0, duplicateCreate: 0 });
    expect(score("hp_single_01", { brandId: "brand_shanlan" })).toMatchObject({ wrongAssign: 1, missedAssign: 0 });
    expect(score("hp_single_01", { similarBrandIds: ["brand_qinghe"] })).toMatchObject({ wrongAssign: 0, missedAssign: 1 });
    // 編輯距離 1 的同音字會被模糊比對攔成 similar（不重複建）；跨中英文才會真的誤建
    expect(score("hp_single_01", { suggestedBrandName: "青禾選品" })).toMatchObject({ wrongAssign: 0, missedAssign: 1, duplicateCreate: 0 });
    expect(score("hp_single_03", { suggestedBrandName: "陸米保養" })).toMatchObject({ wrongAssign: 0, missedAssign: 1, duplicateCreate: 1 });
  });

  it("名字相近兩家或真的是新公司：硬歸到既有品牌算 wrongAssign，不硬歸通過", () => {
    expect(score("two_sim_01", { similarBrandIds: ["brand_qinghe", "brand_qinghe_trade"] })).toMatchObject({ wrongAssign: 0, duplicateCreate: 0 });
    expect(score("two_sim_01", { brandId: "brand_qinghe" })).toMatchObject({ wrongAssign: 1 });
    expect(score("two_sim_01", { suggestedBrandName: "青合" })).toMatchObject({ wrongAssign: 0, duplicateCreate: 1 });
    expect(score("new_02", { suggestedBrandName: "青禾電子" })).toMatchObject({ wrongAssign: 0, duplicateCreate: 0 });
    expect(score("new_02", { brandId: "brand_qinghe" })).toMatchObject({ wrongAssign: 1 });
  });
});
