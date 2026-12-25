export interface ImportEvalContact {
  readonly name?: string;
  readonly title?: string;
  readonly email?: string;
  readonly phones?: readonly string[];
}
export interface ImportEvalFixture {
  readonly note: string;
  readonly cases: readonly {
    readonly id: string;
    readonly category: string;
    readonly sheets: readonly { readonly name: string; readonly rows: readonly (readonly string[])[] }[];
    readonly expect: {
      readonly companies: readonly { readonly name: string; readonly contacts: readonly ImportEvalContact[]; readonly notes?: readonly string[] }[];
      readonly unclearRows?: readonly number[];
    };
  }[];
}
export function caseRows(item: ImportEvalFixture["cases"][number]): { row: number; sheet: string; cells: readonly string[] }[];
export function scoreImport(
  expected: ImportEvalFixture["cases"][number]["expect"],
  rows: readonly { row: number; sheet: string; cells: readonly string[] }[],
  plans: readonly unknown[],
  final: unknown,
): {
  misfiled: number;
  missingFields: number;
  missed: number;
  extra: number;
  missedNotes: number;
  missedUnclear: number;
  fabricatedRaw: number;
  fabricatedShown: number;
};
