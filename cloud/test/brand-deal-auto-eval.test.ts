import { describe, expect, it } from "vitest";

import fixtureRaw from "../scripts/fixtures/brand-deal-auto-eval.json?raw";
import { scoreCase, type BrandDealEvalFixture } from "../scripts/brandDealAutoEval.mjs";
import { planCreateTodos } from "../src/draftAutoActions";
import type { DraftPlan } from "../src/draftProtocol";
import { planAutoEntityCreation } from "../src/entityAutoFacts";

/** 票 #510：評測計分用假的模型輸出驗證；這裡不呼叫模型。 */

const fixture = JSON.parse(fixtureRaw) as BrandDealEvalFixture;

function score(id: string, model: Partial<DraftPlan>) {
  const item = fixture.cases.find((candidate) => candidate.id === id)!;
  const plan = { todos: [], ...model } as unknown as DraftPlan;
  return scoreCase(item, plan, fixture.brands, fixture.deals, planAutoEntityCreation, planCreateTodos);
}

describe("新客戶／新商機評測計分：相近選項", () => {
  it("預期有相近選項、模型什麼都沒列：扣分", () => {
    expect(score("sim_brand_02", {}).badOptions).toBe(1);
    expect(score("sim_deal_01", { brandId: "brand_shanlan" }).badOptions).toBe(1);
  });

  it("列出預期那一個不扣分", () => {
    expect(score("sim_brand_02", { similarBrandIds: ["brand_lumi"] }).badOptions).toBe(0);
    expect(score("sim_deal_01", { brandId: "brand_shanlan", similarDealIds: ["deal_shanlan_5"] }).badOptions).toBe(0);
  });

  it("直接對到預期那一筆既有紀錄不扣分", () => {
    expect(score("sim_brand_05", { brandId: "brand_shanlan" }).badOptions).toBe(0);
    expect(score("sim_deal_01", { brandId: "brand_shanlan", dealId: "deal_shanlan_5" }).badOptions).toBe(0);
  });

  it("列錯、或沒預期相近卻列了：扣分", () => {
    expect(score("sim_brand_02", { similarBrandIds: ["brand_bfc"] }).badOptions).toBe(1);
    expect(score("generic_01", { similarBrandIds: ["brand_bfc"] }).badOptions).toBe(1);
    expect(score("generic_01", {}).badOptions).toBe(0);
  });
});
