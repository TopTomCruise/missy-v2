import type { planCreateTodos } from "../src/draftAutoActions";
import type { DraftPlan } from "../src/draftProtocol";
import type { planAutoEntityCreation, ExistingBrandInfo, ExistingDealInfo } from "../src/entityAutoFacts";

export interface BrandDealEvalCase {
  readonly id: string;
  readonly category: string;
}

export interface BrandDealEvalFixture {
  readonly brands: ExistingBrandInfo[];
  readonly deals: ExistingDealInfo[];
  readonly cases: BrandDealEvalCase[];
}

export function scoreCase(
  item: BrandDealEvalCase,
  plan: DraftPlan,
  brands: readonly ExistingBrandInfo[],
  deals: readonly ExistingDealInfo[],
  decide: typeof planAutoEntityCreation,
  planTodos: typeof planCreateTodos,
): { readonly badOptions: number; readonly notes: readonly string[] };
