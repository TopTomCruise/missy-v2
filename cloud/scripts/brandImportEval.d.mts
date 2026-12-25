export interface ImportEvalContact {
  readonly name?: string;
  readonly title?: string;
  readonly email?: string;
  readonly phones?: readonly string[];
}
export interface ImportEvalEntry {
  readonly text: string;
  /** 原文裡寫日期的那幾個字。 */
  readonly date?: string;
}
export interface ImportEvalDeal {
  readonly name?: string;
  readonly stage?: "PROSPECT" | "PROPOSAL" | "NEGOTIATION" | "WON" | "LOST";
  readonly stageText?: string;
  readonly notes: readonly ImportEvalEntry[];
  readonly todos: readonly ImportEvalEntry[];
}
export interface ImportEvalFixture {
  readonly note: string;
  readonly cases: readonly {
    readonly id: string;
    readonly category: string;
    readonly sheets: readonly { readonly name: string; readonly rows: readonly (readonly string[])[] }[];
    readonly expect: {
      readonly companies: readonly {
        readonly name: string;
        readonly contacts: readonly ImportEvalContact[];
        readonly notes?: readonly string[];
        readonly deals?: readonly ImportEvalDeal[];
      }[];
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
  dealMissed: number;
  dealExtra: number;
  stageWrong: number;
  entryMissed: number;
  entryExtra: number;
  dateWrong: number;
};
