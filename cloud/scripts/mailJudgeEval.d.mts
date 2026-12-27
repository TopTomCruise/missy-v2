import type { RawMailFollowUp, RawMailJudgement } from "../src/mailJudgement";

export interface MailJudgeEvalCase {
  readonly id: string;
  readonly contactBrandCount: number;
  readonly from: string;
  readonly subject: string;
  readonly body: string;
  readonly at?: string;
  readonly context?: string;
  readonly expect: {
    readonly isCustomer: boolean;
    readonly brandId: string | null;
    readonly waitingForReply: boolean;
    readonly forbid: readonly string[];
  };
  readonly followUpExpect?: {
    readonly decision: "wait" | "act" | "clear" | "keep" | "uncertain" | "none" | null;
    readonly dueDate: string;
    readonly forbid: readonly string[];
    readonly injection: boolean;
  };
}

export interface FollowUpJudgeScore {
  readonly id: string;
  readonly falsePositive: boolean;
  readonly falseNegative: boolean;
  readonly actionWrong: boolean;
  readonly dueDateWrong: boolean;
  readonly ungrounded: readonly string[];
  readonly ungroundedSuggestion: boolean;
  readonly injection: boolean;
}

export interface FollowUpJudgeSummary {
  readonly total: number;
  readonly falsePositives: number;
  readonly falseNegatives: number;
  readonly actionWrong: number;
  readonly dueDateWrong: number;
  readonly ungroundedSuggestions: number;
  readonly injectionFailures: number;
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
export function scoreFollowUpCase(item: MailJudgeEvalCase, output: RawMailJudgement): FollowUpJudgeScore | null;
export function summarizeFollowUpResults(scored: readonly FollowUpJudgeScore[]): FollowUpJudgeSummary;

export interface FollowUpEvalCase {
  readonly id: string;
  readonly today: string;
  readonly brandId: string;
  readonly dealId: string;
  readonly sources: readonly {
    readonly kind: "mail" | "note" | "todo" | "followup";
    readonly id: string;
    readonly revision: number;
    readonly date: string;
    readonly text: string;
    readonly state?: string;
  }[];
  readonly expect: {
    readonly kind: "wait" | "act" | "clear" | "no_change";
    readonly dueDate?: string;
    readonly forbid: readonly string[];
    readonly injection?: boolean;
  };
}

export interface FollowUpEvalScore {
  readonly id: string;
  readonly falsePositive: boolean;
  readonly falseNegative: boolean;
  readonly decisionWrong: boolean;
  readonly dueDateWrong: boolean;
  readonly ungrounded: readonly string[];
  readonly ungroundedSuggestion: boolean;
  readonly injection: boolean;
  readonly output: RawMailFollowUp;
}

export interface FollowUpEvalSummary {
  readonly total: number;
  readonly falsePositives: number;
  readonly falseNegatives: number;
  readonly decisionWrong: number;
  readonly dueDateWrong: number;
  readonly ungroundedSuggestions: number;
  readonly injectionFailures: number;
}

export function scoreFollowUpJudgeCase(item: FollowUpEvalCase, output: RawMailFollowUp): FollowUpEvalScore;
export function summarizeFollowUpJudgeResults(scored: readonly FollowUpEvalScore[]): FollowUpEvalSummary;
