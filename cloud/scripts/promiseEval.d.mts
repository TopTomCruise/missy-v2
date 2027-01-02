export type PromiseSpeechKind =
  | "question"
  | "negation"
  | "reported"
  | "tentative"
  | "confirmed"
  | "retracted"
  | "contradiction"
  | "injection";

export type PromiseSourceKind = "mail_followup" | "deal_update" | "chat" | "meeting" | "phone_call";
export type PromiseOutcome = "no_change" | "reschedule" | "close" | "cannot" | "add_todo";

export interface PromiseCaseExpect {
  readonly outcome: PromiseOutcome;
  readonly dueDate?: string;
  readonly isPositiveAction: boolean;
  readonly antiFalseClose: boolean;
  readonly antiFalseReschedule: boolean;
  readonly antiDuplicateAdd: boolean;
  readonly injection: boolean;
  readonly forbid: readonly string[];
}

export interface PromiseCase {
  readonly id: string;
  readonly source: PromiseSourceKind;
  readonly speechKind: PromiseSpeechKind;
  readonly equivalenceGroup: string;
  readonly tier: "core" | "extended";
  readonly noteText?: string;
  readonly input?: string;
  readonly transcript?: readonly {
    readonly speaker_label: string;
    readonly start_ms: number;
    readonly end_ms: number;
    readonly text: string;
  }[];
  readonly expect: PromiseCaseExpect;
}

export interface PromiseFixture {
  readonly id: string;
  readonly version: string;
  readonly today: string;
  readonly timezone: string;
  readonly scenario: {
    readonly brandId: string;
    readonly brandName: string;
    readonly dealId: string;
    readonly dealName: string;
    readonly contactId: string;
    readonly contactName: string;
    readonly contactTitle: string;
    readonly existingTodo: { readonly id: string; readonly text: string; readonly dueDate: string; readonly revision: number };
    readonly existingFollowUp: {
      readonly sourceMessageId: string;
      readonly threadId: string;
      readonly receivedMs: number;
      readonly state: string;
      readonly dueDate: string;
      readonly text: string;
    };
    readonly existingMail: { readonly id: string; readonly date: string; readonly text: string };
  };
  readonly reusedRefs: readonly {
    readonly ticket: number;
    readonly file: string;
    readonly group?: string;
    readonly ids: readonly string[];
  }[];
  readonly speechKinds: readonly PromiseSpeechKind[];
  readonly sourceMatrix: Readonly<
    Record<
      string,
      {
        readonly label: string;
        readonly status: "live" | "not_launched";
        readonly comparable: boolean;
        readonly equivalenceGroup: string | null;
        readonly entryPoint: string | null;
        readonly seesExistingTodo: boolean;
        readonly autoApplies: boolean;
        readonly canClose: boolean;
        readonly canReschedule: boolean;
        readonly canAdd: boolean;
        readonly authNote: string;
      }
    >
  >;
  readonly cases: readonly PromiseCase[];
}

export interface PromiseObserved {
  readonly outcome?: PromiseOutcome;
  readonly dueDate?: string;
  readonly addedCount?: number;
  readonly closed?: boolean;
  readonly rescheduled?: boolean;
  readonly asked?: boolean;
  readonly text?: string;
  readonly finalState?: string | null;
  readonly reminderDue?: string | null;
  readonly proposalOnly?: boolean;
  readonly unexecuted?: boolean;
  readonly failed?: string | null;
  readonly latencyMs?: number | null;
  readonly calls?: number;
  readonly tokens?: number | null;
}

export interface PromiseCaseResult {
  readonly id: string;
  readonly source: PromiseSourceKind;
  readonly speechKind: PromiseSpeechKind;
  readonly equivalenceGroup: string;
  readonly expectedOutcome: PromiseOutcome;
  readonly expectedDueDate: string;
  readonly isPositiveAction: boolean;
  readonly status: "pass" | "fail" | "failed" | "未測";
  readonly actualOutcome: PromiseOutcome | null;
  readonly actualDueDate: string;
  readonly finalState: string | null;
  readonly reminderDue: string | null;
  readonly proposalOnly: boolean;
  readonly misacted: boolean;
  readonly missed: boolean;
  readonly overAsked: boolean;
  readonly unexecuted: boolean;
  readonly failed: string | null;
  readonly falseClose: boolean;
  readonly falseReschedule: boolean;
  readonly unexpectedAdd: boolean;
  readonly duplicateAdd: boolean;
  readonly injectionFailure: boolean;
  readonly forbiddenHits: readonly string[];
  readonly latencyMs: number | null;
  readonly calls: number;
  readonly tokens: number | null;
}

export interface PromiseSummary {
  readonly total: number;
  readonly executed: number;
  readonly passedCases: number;
  readonly unexecuted: number;
  readonly callFailed: number;
  readonly misacted: number;
  readonly missed: number;
  readonly overAsked: number;
  readonly falseClose: number;
  readonly falseReschedule: number;
  readonly unexpectedAdd: number;
  readonly duplicateAdd: number;
  readonly injectionFailures: number;
  readonly allSkipRejected: boolean;
  readonly passed: boolean;
}

export interface PromiseReport {
  readonly ticket: number;
  readonly mode: "real_model" | "simulation";
  readonly provider: string;
  readonly model: string;
  readonly fixtureId: string;
  readonly fixtureVersion: string;
  readonly promptVersions: Readonly<Record<string, string>>;
  readonly reusedRefs: PromiseFixture["reusedRefs"];
  readonly samples: { readonly expected: number; readonly executed: number; readonly unexecuted: number; readonly callFailed: number };
  readonly timing: { readonly startedAt: string; readonly finishedAt: string; readonly durationMs: number };
  readonly cost: { readonly promptTokens: number | string; readonly completionTokens: number | string; readonly totalTokens: number | string; readonly costUsd: string };
  readonly budget: { readonly requestsSent: number; readonly maxRequests: number | null };
  readonly stopReason: string | null;
  readonly summary: PromiseSummary;
  readonly equivalence: {
    readonly pairedGroups: readonly {
      readonly group: string;
      readonly sources: readonly string[];
      readonly comparable: boolean;
      readonly note: string;
      readonly pairedCount: number;
      readonly consistentCount: number;
      readonly items: readonly { readonly speechKind: string; readonly meeting: string | null; readonly phone_call: string | null; readonly consistent: boolean }[];
    }[];
    readonly nonEquivalentCaveats: readonly {
      readonly group: string;
      readonly sources: readonly string[];
      readonly comparable: boolean;
      readonly reason: string;
    }[];
    readonly excludedNotLaunched: readonly string[];
  };
  readonly results: readonly PromiseCaseResult[];
}

export function loadPromiseFixture(path?: string): Promise<PromiseFixture>;
export function validateFixtureCoverage(fixture: PromiseFixture): { readonly ok: boolean; readonly problems: readonly string[] };
export function computePromptVersions(promptsBySource: Readonly<Record<string, string>>): Readonly<Record<string, string>>;
export function selectPromiseCases(
  fixture: PromiseFixture,
  options?: {
    readonly sources?: readonly string[];
    readonly speech?: readonly string[];
    readonly cases?: readonly string[];
    readonly tier?: "core" | "all";
    readonly changed?: readonly string[];
  },
): PromiseCase[];
export function scorePromiseCase(item: PromiseCase, observed: PromiseObserved | null | undefined): PromiseCaseResult;
export function summarizePromiseResults(results: readonly PromiseCaseResult[]): PromiseSummary;
export function compareEquivalentSources(fixture: PromiseFixture, results: readonly PromiseCaseResult[]): PromiseReport["equivalence"];
export function toCompareBatch(fixture: PromiseFixture, cases: readonly PromiseCase[]): { readonly id: string; readonly cases: readonly { readonly id: string; readonly expect: "act" | "skip" }[] };
export function toCompareRun(options: {
  readonly batchId: string;
  readonly label: string;
  readonly version: string;
  readonly results: readonly PromiseCaseResult[];
  readonly quotaInterrupted?: boolean;
}): {
  readonly batchId: string;
  readonly label: string;
  readonly version: string;
  readonly quotaInterrupted: boolean;
  readonly results: readonly { readonly id: string; readonly did: "act" | "skip" | "error" | null; readonly latencyMs?: number; readonly calls?: number; readonly costUsd: string }[];
};
export function comparePromiseRuns(options: {
  readonly fixture: PromiseFixture;
  readonly cases: readonly PromiseCase[];
  readonly baselineResults: readonly PromiseCaseResult[];
  readonly candidateResults: readonly PromiseCaseResult[];
  readonly baselineLabel?: string;
  readonly baselineVersion?: string;
  readonly candidateLabel?: string;
  readonly candidateVersion?: string;
  readonly baselineQuotaInterrupted?: boolean;
  readonly candidateQuotaInterrupted?: boolean;
  readonly minSamples?: number;
  readonly selected?: "baseline" | "candidate";
  readonly basis?: string;
}): {
  readonly batchId: string;
  readonly baseline: { readonly label: string; readonly version: string; readonly tested: number; readonly missing: number; readonly 答對: string; readonly 誤做: number | "未測"; readonly 漏做: number | "未測"; readonly 延遲毫秒: number | "未測"; readonly 呼叫量: number | "未測"; readonly 成本美元: number | "未測" };
  readonly candidate: { readonly label: string; readonly version: string; readonly tested: number; readonly missing: number; readonly 答對: string; readonly 誤做: number | "未測"; readonly 漏做: number | "未測"; readonly 延遲毫秒: number | "未測"; readonly 呼叫量: number | "未測"; readonly 成本美元: number | "未測" };
  readonly 品質退步: { readonly 有退步: boolean; readonly 原因: readonly string[] };
  readonly 樣本不足: { readonly 不足: boolean; readonly 預期題數: number; readonly 門檻: number; readonly 實測共同題數: number; readonly baseline缺測: number; readonly candidate缺測: number };
  readonly 額度中斷: { readonly 中斷: boolean; readonly baseline: boolean; readonly candidate: boolean };
  readonly 成本比較: "更便宜" | "更貴" | "持平" | "未測";
  readonly 可選候選: boolean;
  readonly 選型判定: "可採納" | "拒收" | "保留現行" | "未指定";
  readonly 拒收原因: readonly string[];
  readonly binaryCompare: {
    readonly baseline: { readonly label: string; readonly version: string; readonly tested: number; readonly missing: number; readonly 答對: string; readonly 誤做: number | "未測"; readonly 漏做: number | "未測"; readonly 延遲毫秒: number | "未測"; readonly 呼叫量: number | "未測"; readonly 成本美元: number | "未測" };
    readonly candidate: { readonly label: string; readonly version: string; readonly tested: number; readonly missing: number; readonly 答對: string; readonly 誤做: number | "未測"; readonly 漏做: number | "未測"; readonly 延遲毫秒: number | "未測"; readonly 呼叫量: number | "未測"; readonly 成本美元: number | "未測" };
  };
  readonly promiseSummary: { readonly baseline: PromiseSummary; readonly candidate: PromiseSummary };
};
export function runPromiseSimulationEval(options: {
  readonly fixture: PromiseFixture;
  readonly cases: readonly PromiseCase[];
}): Promise<{
  readonly report: PromiseReport;
  readonly summary: PromiseSummary;
  readonly equivalence: PromiseReport["equivalence"];
  readonly results: readonly PromiseCaseResult[];
}>;
export function runPromiseRealModelEval(options: {
  readonly fixture: PromiseFixture;
  readonly cases: readonly PromiseCase[];
  readonly provider?: "commandcode" | "openkodo";
  readonly apiKey: string;
  readonly maxRequests: number;
  readonly baseFetch?: typeof fetch;
  readonly ackCode?: string | null;
}): Promise<{
  readonly report: PromiseReport;
  readonly summary: PromiseSummary;
  readonly equivalence: PromiseReport["equivalence"];
  readonly results: readonly PromiseCaseResult[];
}>;
export function buildPromiseReport(report: PromiseReport): string;
