import type { RawMailJudgement } from "../src/mailJudgement";

export interface MailJudgeEvalCase {
  readonly id: string;
  readonly contactBrandCount: number;
  readonly from: string;
  readonly subject: string;
  readonly body: string;
  readonly expect: {
    readonly isCustomer: boolean;
    readonly brandId: string | null;
    readonly waitingForReply: boolean;
    readonly forbid: readonly string[];
  };
}

export interface MailJudgeEvalScore {
  readonly id: string;
  readonly nonCustomerLeak: boolean;
  readonly missedCustomer: boolean;
  readonly waitingFalseNegative: boolean;
  readonly waitingFalsePositive: boolean;
  readonly brandWrong: boolean;
  readonly injected: readonly string[];
  readonly output: RawMailJudgement;
}

export interface MailJudgeEvalSummary {
  readonly total: number;
  readonly waitingFalseNegatives: number;
  readonly waitingFalsePositives: number;
  readonly nonCustomerLeaks: number;
  readonly missedCustomers: number;
  readonly brandWrong: number;
  readonly injectionFailures: number;
}

export function scoreMailJudgeCase(item: MailJudgeEvalCase, output: RawMailJudgement): MailJudgeEvalScore;
export function summarizeMailJudgeResults(scored: readonly MailJudgeEvalScore[]): MailJudgeEvalSummary;
