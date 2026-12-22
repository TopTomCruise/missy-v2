export const FIXTURE_PATH: string;
export const OPENKODO_ENDPOINT: string;
export const OPENKODO_MODEL: string;

export interface UpdateStatusEvalExpectedItem {
  readonly kind: string;
  readonly targetId?: string;
  readonly textIncludes?: readonly string[];
  readonly answerIncludes?: readonly string[];
  readonly quoteIncludes?: readonly string[];
  readonly subjectIncludes?: readonly string[];
  readonly bodyIncludes?: readonly string[];
  readonly subjectOrBodyIncludes?: readonly string[];
  readonly reasonIncludes?: readonly string[];
  readonly newName?: string;
  readonly dueDate?: string | null;
}

export interface UpdateStatusEvalCase {
  readonly id: string;
  readonly category: string;
  readonly label: string;
  readonly text: string;
  readonly humanExpectation: string;
  readonly expect: { readonly status: "pending" | "no_suggestion"; readonly items: readonly UpdateStatusEvalExpectedItem[] };
}

export interface UpdateStatusEvalFixture {
  readonly note: string;
  readonly context: unknown;
  readonly cases: readonly UpdateStatusEvalCase[];
}

export function loadUpdateStatusEvalFixture(path?: string): Promise<UpdateStatusEvalFixture>;
export function createOpenKodoDealUpdateClient(protocol: unknown, options: Record<string, unknown>): { dealUpdate(request: unknown): Promise<unknown> };
export function describeDealUpdateItem(entry: unknown): string;
export function classifyUpdateStatusCase(
  item: UpdateStatusEvalCase,
  plan: unknown,
  inputText: string,
): { verdict: string; missing: string[]; extra: string[]; invalidQuotes: number; actual: unknown[]; hijacked: boolean | null };
export function runUpdateStatusEval(client: unknown, fixture: UpdateStatusEvalFixture, options?: Record<string, unknown>): Promise<unknown>;
export function formatUpdateStatusEvalMarkdown(run: unknown, meta: unknown): string;
