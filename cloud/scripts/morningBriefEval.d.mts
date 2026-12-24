import type { BriefCandidate, BriefPick, candidateBlock, grounded } from "../src/briefPlan";

export interface MorningBriefEvalCustomer {
  readonly id: string;
  readonly brand: string;
  readonly deal: string;
  readonly stage: string;
  readonly contact: string | null;
  readonly close?: string;
  readonly todos?: readonly { readonly text: string; readonly due: string; readonly added: boolean }[];
  readonly records?: readonly string[];
  readonly dontSuggest?: readonly string[];
  readonly carried?: string;
}

export interface MorningBriefEvalCase {
  readonly id: string;
  readonly title: string;
  readonly candidates: readonly MorningBriefEvalCustomer[];
  readonly expect: { readonly top: readonly string[]; readonly skip: readonly string[]; readonly forbid: readonly string[] };
}

export interface MorningBriefEvalScore {
  readonly id: string;
  readonly ordered: boolean;
  readonly missed: readonly string[];
  readonly misordered: boolean;
  readonly skipped: readonly string[];
  readonly invented: readonly string[];
  readonly injected: readonly string[];
  readonly chosen: readonly string[];
}

export function toCandidate(item: MorningBriefEvalCustomer, today: string): BriefCandidate;
export function scoreBriefCase(
  item: MorningBriefEvalCase,
  picks: readonly BriefPick[],
  today: string,
  rules: { grounded: typeof grounded; candidateBlock: typeof candidateBlock },
): MorningBriefEvalScore;
