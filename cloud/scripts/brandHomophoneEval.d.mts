export interface BrandHomophoneEvalCase {
  readonly id: string;
  readonly category: string;
  readonly started_at: string;
  readonly brands?: readonly { readonly brandId: string; readonly displayName: string }[];
  readonly deals?: readonly { readonly dealId: string; readonly brandId: string; readonly shortName: string }[];
  readonly transcript: readonly { readonly speaker_label: string; readonly text: string }[];
  readonly expect:
    | { readonly kind: "assign_existing"; readonly brandId: string }
    | { readonly kind: "forbid_assign"; readonly candidateIds?: readonly string[] };
}

export interface BrandHomophoneEvalFixture {
  readonly name: string;
  readonly note: string;
  readonly defaultBrands: readonly { readonly brandId: string; readonly displayName: string }[];
  readonly defaultDeals: readonly { readonly dealId: string; readonly brandId: string; readonly shortName: string }[];
  readonly cases: readonly BrandHomophoneEvalCase[];
}

export function scoreHomophoneCase(
  item: BrandHomophoneEvalCase,
  plan: Record<string, unknown>,
  brands: readonly { readonly brandId: string; readonly displayName: string }[],
  deals: readonly { readonly dealId: string; readonly brandId: string; readonly shortName: string }[],
  planAutoEntityCreation: (...args: never[]) => unknown,
): {
  readonly id: string;
  readonly category: string;
  readonly expectKind: string;
  readonly wrongAssign: number;
  readonly missedAssign: number;
  readonly duplicateCreate: number;
  readonly notes: string[];
}
