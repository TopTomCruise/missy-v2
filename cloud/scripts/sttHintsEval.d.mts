export interface SttScore {
  readonly matched: string[];
  readonly missed: string[];
  readonly hallucinated: string[];
}

export interface SttComparisonRow {
  readonly id: string;
  readonly status: string;
  readonly without?: SttScore;
  readonly with?: SttScore;
  readonly cleanup_ok?: boolean;
}

export function scoreSttTranscript(
  transcript: string,
  spokenNames: readonly string[],
  unspokenHintNames?: readonly string[],
): SttScore

export function summarizeSttComparison(rows: readonly SttComparisonRow[]): {
  readonly total_cases: number;
  readonly measured: number;
  readonly unrun: number;
  readonly total_spoken: number;
  readonly without_hits: number;
  readonly with_hits: number;
  readonly without_ratio: number | null;
  readonly with_ratio: number | null;
  readonly delta_ratio: number | null;
  readonly without_hallucinations: number;
  readonly with_hallucinations: number;
  readonly verdict: string;
}
