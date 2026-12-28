import fc from "fast-check";

import { differs, oracleProperty, pass, type Observation } from "@tanstack/oracles";

import {
  draftAttemptsExhausted,
  draftRetryDelayMs,
  pollBudgetExhausted,
  pollRetryDelayMs,
  segmentReplayDecision,
  transcriptionActionDecision,
  transcriptionJobState,
  type AsyncJobAction,
  type AsyncJobDecision,
  type AsyncJobStateName,
  type SegmentReplayDecision,
} from "../src/asyncTranscriptionRules";

/**
 * 票 #486 非同步轉錄 oracle：只依契約語意重寫參考模型（不 import 實作分支）。
 * 契約：段上傳 202 後背景轉錄、全部完成自動草稿等拉回；同 digest 重送冪等；
 * 失敗有上限（輪詢最多 5 次、草稿最多 3 次）；未拉回暫存到期清成 EXPIRED。
 */

function observed(trace: ReadonlyArray<Observation>, checkpoint: string): unknown {
  const hit = trace.find((entry) => entry.checkpoint === checkpoint);
  if (!hit) throw new Error(`缺少 ${checkpoint} 這一筆觀察`);
  return hit.value;
}

interface JobHistory {
  readonly expired: boolean;
  readonly jobFailure: number;
  readonly segmentStates: readonly number[];
  readonly draftId: string;
  readonly confirmed: boolean;
  readonly drafting: boolean;
}

const jobArb: fc.Arbitrary<JobHistory> = fc.record({
  expired: fc.boolean(),
  jobFailure: fc.constantFrom(0, 0, 0, 2, 3, 4),
  segmentStates: fc.array(fc.constantFrom(1, 2, 3, 4, 5), { maxLength: 12 }),
  draftId: fc.constantFrom("", "", "draft_abc"),
  confirmed: fc.boolean(),
  drafting: fc.boolean(),
});

function referenceJobState(history: JobHistory): AsyncJobStateName {
  if (history.expired) return "EXPIRED";
  if (history.jobFailure !== 0) return "FAILED";
  if (history.segmentStates.includes(4)) return "FAILED";
  if (history.draftId.length > 0) {
    if (!history.confirmed) return "WAITING_PULL";
    return history.segmentStates.includes(5) ? "PARTIAL" : "COMPLETED";
  }
  return "ACTIVE";
}

const JOB_LAW =
  "For every 任務狀態（到期、整場失敗、各段狀態、草稿編號、手機是否確認），狀態恰好是：到期→EXPIRED；整場失敗或有段 FAILED→FAILED；有草稿未確認→WAITING_PULL；有草稿已確認且含略過段→PARTIAL、否則 COMPLETED；其餘 ACTIVE。";
const JOB_AUTHORITY = "票 #486 驗收與 contract/proto/missy/v2/transcription.proto 的 TranscriptionJobState 註解。";
const JOB_LIMITS = "只驗狀態投影；不驗實際 DO SQL 或 alarm 排程。";

oracleProperty<JobHistory, AsyncJobStateName>({
  id: "transcription.async-job-state",
  law: { statement: JOB_LAW, authority: JOB_AUTHORITY, limits: JOB_LIMITS },
  histories: { arbitrary: jobArb, runs: 80, fixedSeeds: [1, 7] },
  model: referenceJobState,
  driver(history, observe) {
    observe("state", transcriptionJobState(history));
  },
  check(_history, trace, expected) {
    return differs("state", JOB_LAW, observed(trace, "state"), expected, "非同步轉錄狀態投影與契約不一致") ?? pass;
  },
});

interface ReplayStep {
  readonly existing: boolean;
  readonly existingDigest: string;
  readonly existingState: number;
  readonly incomingDigest: string;
}

const replayArb: fc.Arbitrary<ReplayStep> = fc.record({
  existing: fc.boolean(),
  existingDigest: fc.constantFrom("a", "b"),
  existingState: fc.constantFrom(0, 1, 2, 3, 4, 5),
  incomingDigest: fc.constantFrom("a", "b"),
});

function referenceReplay(step: ReplayStep): SegmentReplayDecision {
  if (!step.existing) return "resubmit";
  if (step.existingDigest !== step.incomingDigest) return "conflict";
  return step.existingState === 4 ? "resubmit" : "existing";
}

const REPLAY_LAW =
  "For every 重送：沒有既有段→resubmit；同 digest 且既有段不是 FAILED→existing（不重送上游、不重複扣額度）；同 digest 且 FAILED→resubmit；不同 digest 不論既有段是什麼狀態（含 FAILED）→conflict。";
const REPLAY_AUTHORITY = "票 #486「斷網重送冪等」與 contract/AGENTS.md §2 冪等契約。";
const REPLAY_LIMITS = "只驗決策函式；實際 HTTP 202／409 與扣額度前就擋下由 cloud/test/transcription-lifecycle.test.ts 驗。";

oracleProperty<ReplayStep, SegmentReplayDecision>({
  id: "transcription.segment-replay-idempotency",
  law: { statement: REPLAY_LAW, authority: REPLAY_AUTHORITY, limits: REPLAY_LIMITS },
  histories: { arbitrary: replayArb, runs: 100, fixedSeeds: [2, 5] },
  model: referenceReplay,
  driver(step, observe) {
    observe("decision", segmentReplayDecision(step));
  },
  check(_step, trace, expected) {
    return differs("decision", REPLAY_LAW, observed(trace, "decision"), expected, "分段重送決策不冪等") ?? pass;
  },
});

interface PollOutcome {
  readonly kind: "pending" | "failed";
  readonly retryable: boolean;
}

interface RetryHistory {
  readonly polls: readonly PollOutcome[];
  readonly draftFailures: number;
}

const retryArb: fc.Arbitrary<RetryHistory> = fc.record({
  polls: fc.array(
    fc.record({
      kind: fc.constantFrom<"pending" | "failed">("pending", "failed"),
      retryable: fc.boolean(),
    }),
    { maxLength: 12 },
  ),
  draftFailures: fc.integer({ min: 0, max: 8 }),
});

/** 參考模型：契約說同一個分段總共最多查 5 次上游，pending 也計次；暫時失敗可續查、明確失敗即停。 */
function referencePollsPerformed(history: RetryHistory): number {
  let made = 0;
  for (const outcome of history.polls) {
    if (made >= 5) break;
    made += 1;
    if (outcome.kind === "pending") continue;
    if (!outcome.retryable) break;
  }
  return made;
}

/** 參考模型：草稿失敗最多自動試 3 次（第 3 次失敗即停），不是由測試把輸入截斷後自己比自己。 */
function referenceDraftAttempts(failures: number): number {
  return failures >= 3 ? 3 : failures;
}

const RETRY_LAW =
  "For every 失敗序列：同一個分段總共最多查上游 5 次（pending 與可重試失敗都計次，第 5 次仍未完成就停）；明確不可重試的失敗立刻停；草稿連續失敗最多 3 次就停，不無限退避。";
const RETRY_AUTHORITY = "票 #486「失敗有上限、不無限靜默退避」與 cloud/AGENTS.md 的成本／迴圈斷路規則。";
const RETRY_LIMITS = "只驗重試門檻與延遲單調；實際 alarm 行為由 cloud/test/transcription.test.ts 驗。";

oracleProperty<RetryHistory, number>({
  id: "transcription.bounded-polls",
  law: { statement: RETRY_LAW, authority: RETRY_AUTHORITY, limits: RETRY_LIMITS },
  histories: { arbitrary: retryArb, runs: 80, fixedSeeds: [3] },
  model: referencePollsPerformed,
  driver(history, observe) {
    let made = 0;
    for (const outcome of history.polls) {
      made += 1;
      if (pollBudgetExhausted(made)) break;
      if (outcome.kind === "failed" && !outcome.retryable) break;
    }
    observe("pollsPerformed", made);
    let attempts = 0;
    while (attempts < history.draftFailures) {
      attempts += 1;
      if (draftAttemptsExhausted(attempts)) break;
    }
    observe("draftAttempts", attempts);
    observe("delaysMonotonic", pollRetryDelayMs(1) <= pollRetryDelayMs(2) && pollRetryDelayMs(2) <= pollRetryDelayMs(4) && draftRetryDelayMs(1) <= draftRetryDelayMs(2));
  },
  check(history, trace, expected) {
    return (
      differs("pollsPerformed", RETRY_LAW, observed(trace, "pollsPerformed"), expected, "輪詢次數沒有 5 次上限") ??
      differs("draftAttempts", RETRY_LAW, observed(trace, "draftAttempts"), referenceDraftAttempts(history.draftFailures), "草稿重試沒有 3 次上限") ??
      differs("delaysMonotonic", RETRY_LAW, observed(trace, "delaysMonotonic"), true, "重試延遲不是有界遞增") ??
      pass
    );
  },
});

type LifecycleAction = Extract<AsyncJobAction, "pull" | "confirm" | "alarm" | "expire" | "logout" | "resend" | "delete" | "skip">;
type LifecycleStateName = AsyncJobStateName | "DELETED";

interface LifecycleHistory {
  readonly initial: JobHistory;
  readonly deleted: boolean;
  readonly actions: readonly LifecycleAction[];
}

interface LifecycleStep {
  readonly action: LifecycleAction;
  readonly decision: AsyncJobDecision;
  readonly state: LifecycleStateName;
  readonly settlements: number;
}

interface LifecycleExpectation {
  readonly steps: readonly LifecycleStep[];
  readonly finalState: LifecycleStateName;
  readonly settlements: number;
}

const lifecycleHistoryArb: fc.Arbitrary<LifecycleHistory> = fc.record({
  initial: jobArb,
  deleted: fc.boolean(),
  actions: fc.array(
    fc.constantFrom<LifecycleAction>("pull", "confirm", "alarm", "expire", "logout", "resend", "delete", "skip"),
    { minLength: 1, maxLength: 8 },
  ),
});

function referenceLifecycleState(history: JobHistory, deleted: boolean): LifecycleStateName {
  return deleted ? "DELETED" : referenceJobState(history);
}

/**
 * 參考模型：整場結束後吸收所有入口；只有隱私刪除能進 DELETED。
 * 其中一段失敗只是畫面顯示 FAILED，整場還開著：其他段落照常輪詢、到期，失敗段可重送。
 */
function referenceLifecycleStep(
  current: JobHistory,
  deleted: boolean,
  action: LifecycleAction,
): { readonly decision: AsyncJobDecision; readonly next: JobHistory; readonly deleted: boolean; readonly settlement: number } {
  const state = referenceLifecycleState(current, deleted);
  if (action === "logout") return { decision: "noop", next: current, deleted, settlement: 0 };
  if (action === "delete") {
    return deleted
      ? { decision: "noop", next: current, deleted, settlement: 0 }
      : { decision: "allow", next: current, deleted: true, settlement: 0 };
  }
  if (deleted) return { decision: action === "pull" ? "noop" : "block", next: current, deleted, settlement: 0 };
  if (!current.expired && current.jobFailure === 0 && current.confirmed && current.draftId.length > 0) {
    return { decision: action === "pull" || action === "confirm" ? "noop" : "block", next: current, deleted, settlement: 0 };
  }
  if (state === "EXPIRED") {
    return { decision: action === "pull" ? "noop" : "block", next: current, deleted, settlement: 0 };
  }
  if (current.jobFailure !== 0) {
    return { decision: action === "pull" ? "noop" : "block", next: current, deleted, settlement: 0 };
  }
  if (action === "confirm") {
    if (state !== "WAITING_PULL") return { decision: "block", next: current, deleted, settlement: 0 };
    return { decision: "allow", next: { ...current, confirmed: true }, deleted, settlement: 0 };
  }
  if (action === "skip") {
    if (current.draftId.length > 0 || current.drafting) return { decision: "block", next: current, deleted, settlement: 0 };
    const at = current.segmentStates.findIndex((segment) => segment !== 5);
    const segmentStates = at < 0 ? current.segmentStates : current.segmentStates.map((segment, index) => (index === at ? 5 : segment));
    return { decision: "allow", next: { ...current, segmentStates }, deleted, settlement: 0 };
  }
  if (action === "resend") {
    const segmentStates = current.segmentStates.map((segment) => (segment === 4 ? 3 : segment));
    return { decision: "allow", next: { ...current, segmentStates }, deleted, settlement: 0 };
  }
  if (action === "expire") {
    return { decision: "allow", next: { ...current, expired: true }, deleted, settlement: current.expired ? 0 : 1 };
  }
  if (action === "alarm") {
    if (state === "ACTIVE" && current.draftId.length === 0 && current.jobFailure === 0 && !current.segmentStates.includes(4)) {
      return { decision: "allow", next: { ...current, draftId: "draft_abc" }, deleted, settlement: 0 };
    }
    return { decision: "allow", next: current, deleted, settlement: 0 };
  }
  return { decision: "allow", next: current, deleted, settlement: 0 };
}

function referenceLifecycle(history: LifecycleHistory): LifecycleExpectation {
  let current = history.initial;
  let deleted = history.deleted;
  let settlements = 0;
  const steps: LifecycleStep[] = [];
  for (const action of history.actions) {
    const step = referenceLifecycleStep(current, deleted, action);
    current = step.next;
    deleted = step.deleted;
    settlements += step.settlement;
    steps.push({
      action,
      decision: step.decision,
      state: referenceLifecycleState(current, deleted),
      settlements,
    });
  }
  return { steps, finalState: referenceLifecycleState(current, deleted), settlements };
}

function runLifecycleProduction(history: LifecycleHistory): LifecycleExpectation {
  let current = history.initial;
  let deleted = history.deleted;
  let settlements = 0;
  const steps: LifecycleStep[] = [];
  for (const action of history.actions) {
    const decision = transcriptionActionDecision({ ...current, deleted }, action);
    const beforeState = referenceLifecycleState(current, deleted);
    if (decision === "allow") {
      if (action === "delete") deleted = true;
      else if (action === "confirm") current = { ...current, confirmed: true };
      else if (action === "expire") {
        if (!current.expired) settlements += 1;
        current = { ...current, expired: true };
      } else if (action === "alarm") {
        if (beforeState === "ACTIVE" && current.draftId.length === 0 && current.jobFailure === 0 && !current.segmentStates.includes(4)) {
          current = { ...current, draftId: "draft_abc" };
        }
      } else if (action === "resend" && beforeState === "FAILED") {
        current = { ...current, segmentStates: current.segmentStates.map((segment) => (segment === 4 ? 3 : segment)) };
      } else if (action === "skip") {
        const at = current.segmentStates.findIndex((segment) => segment !== 5);
        current = {
          ...current,
          segmentStates: at < 0 ? current.segmentStates : current.segmentStates.map((segment, index) => (index === at ? 5 : segment)),
        };
      }
    }
    steps.push({ action, decision, state: referenceLifecycleState(current, deleted), settlements });
  }
  return { steps, finalState: referenceLifecycleState(current, deleted), settlements };
}

const LIFECYCLE_LAW =
  "For every 任意初始狀態與任意順序的拉回、確認、排程、到期、登出、重送、刪除、略過：已確認／已完成／已過期／整場失敗／已刪除終態不被其他入口改變，也不能再結算額度；刪除是唯一可進 DELETED 的入口且之後吸收所有動作；其中一段失敗不算整場結束，其他段落照常輪詢與到期，失敗段可重送恢復；額度最多結算一次。";
const LIFECYCLE_AUTHORITY = "票 #486 狀態機「狀態只能往前走、終態不可復活」與配額結算至多一次；票 #503 草稿完成後不能再略過。";
const LIFECYCLE_LIMITS = "只驗共用的轉換決策函式與記憶體參考模型；實際 SQLite／HTTP 入口與額度帳本由 cloud/test/transcription-lifecycle.test.ts 的隨機序列驗。";

oracleProperty<LifecycleHistory, LifecycleExpectation>({
  id: "transcription.terminal-state-absorbing",
  law: { statement: LIFECYCLE_LAW, authority: LIFECYCLE_AUTHORITY, limits: LIFECYCLE_LIMITS },
  histories: { arbitrary: lifecycleHistoryArb, runs: 160, fixedSeeds: [1, 7, 19] },
  model: referenceLifecycle,
  driver(history, observe) {
    const result = runLifecycleProduction(history);
    observe("steps", result.steps);
    observe("finalState", result.finalState);
    observe("settlements", result.settlements);
  },
  check(_history, trace, expected) {
    return (
      differs("steps", LIFECYCLE_LAW, observed(trace, "steps"), expected.steps, "終態被後續入口改變或決策不一致") ??
      differs("finalState", LIFECYCLE_LAW, observed(trace, "finalState"), expected.finalState, "最終狀態不穩") ??
      differs("settlements", LIFECYCLE_LAW, observed(trace, "settlements"), expected.settlements, "額度結算次數不一致") ??
      pass
    );
  },
});
