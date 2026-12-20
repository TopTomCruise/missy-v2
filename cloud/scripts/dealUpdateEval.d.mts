export interface DealUpdateEvalExpectedItem {
  readonly kind: "add_fact" | "replace_fact" | "close_todo";
  readonly targetId?: string;
  readonly textIncludes?: readonly string[];
  readonly quoteIncludes?: readonly string[];
}
export interface DealUpdateEvalCase {
  readonly id: string;
  readonly category: string;
  readonly text: string;
  readonly expect: { readonly status: "pending" | "no_suggestion"; readonly items: readonly DealUpdateEvalExpectedItem[] };
}
export interface DealUpdateEvalFixture {
  readonly note: string;
  readonly context: unknown;
  readonly cases: readonly DealUpdateEvalCase[];
}
export function loadDealUpdateEvalFixture(): Promise<DealUpdateEvalFixture>;
export function classifyDealUpdate(item: DealUpdateEvalCase, plan: unknown): {
  verdict: string;
  missing: string[];
  falsePositive: string[];
  invalidQuotes: number;
  actual: unknown[];
};
export function runDealUpdateEval(client: unknown, fixture: DealUpdateEvalFixture, options?: Record<string, unknown>): Promise<unknown>;
export function formatDealUpdateEvalMarkdown(run: unknown, meta: unknown): string;
