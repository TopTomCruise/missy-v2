import fc from "fast-check";

import { differs, oracleProperty, pass, type Observation } from "@tanstack/oracles";

import {
  draftAttemptsExhausted,
  draftRetryDelayMs,
  pollBudgetExhausted,
  pollRetryDelayMs,
  segmentReplayDecision,
  transcriptionJobState,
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
}

const jobArb: fc.Arbitrary<JobHistory> = fc.record({
  expired: fc.boolean(),
  jobFailure: fc.constantFrom(0, 0, 0, 2, 3, 4),
  segmentStates: fc.array(fc.constantFrom(1, 2, 3, 4, 5), { maxLength: 12 }),
  draftId: fc.constantFrom("", "", "draft_abc"),
  confirmed: fc.boolean(),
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
  if (step.existingDigest === step.incomingDigest && step.existingState !== 4) return "existing";
  if (step.existingDigest !== step.incomingDigest && (step.existingState === 2 || step.existingState === 3)) {
    return "conflict";
  }
  return "resubmit";
}

const REPLAY_LAW =
  "For every 重送：沒有既有段→resubmit；同 digest 且既有段不是 FAILED→existing（不重送上游、不重複扣額度）；不同 digest 且既有段已 UPLOADED／TRANSCRIBED→conflict；其餘→resubmit。";
const REPLAY_AUTHORITY = "票 #486「斷網重送冪等」與 contract/AGENTS.md §2 冪等契約。";
const REPLAY_LIMITS = "只驗決策函式；實際 HTTP 202 與跨租戶拒絕由 cloud/test/transcription.test.ts 驗。";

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
