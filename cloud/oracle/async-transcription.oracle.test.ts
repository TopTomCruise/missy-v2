import fc from "fast-check";

import { differs, oracleProperty, pass, type Observation } from "@tanstack/oracles";

import {
  MAX_DRAFT_ATTEMPTS,
  MAX_SEGMENT_POLL_ATTEMPTS,
  canRetryPoll,
  draftRetryDelayMs,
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

interface RetryHistory {
  readonly polls: readonly { readonly retryable: boolean }[];
  readonly draftAttempts: number;
}

const retryArb: fc.Arbitrary<RetryHistory> = fc.record({
  polls: fc.array(fc.record({ retryable: fc.boolean() }), { maxLength: 12 }),
  draftAttempts: fc.integer({ min: 0, max: 8 }),
});

function referencePollRetries(history: RetryHistory): number {
  let used = 0;
  for (const poll of history.polls) {
    if (!poll.retryable) break;
    if (used >= MAX_SEGMENT_POLL_ATTEMPTS - 1) break;
    used += 1;
  }
  return used;
}

const RETRY_LAW =
  "For every 失敗序列：輪詢只在 retryable 且已用次數未達上限（最多 4 次再重試、第 5 次失敗即停）時繼續，次數用完就停；草稿重試延遲隨次數遞增且最多自動 3 次，不無限退避。";
const RETRY_AUTHORITY = "票 #486「失敗有上限、不無限靜默退避」與 cloud/AGENTS.md 的成本／迴圈斷路規則。";
const RETRY_LIMITS = "只驗重試門檻與延遲單調；實際 alarm 行為由 cloud/test/transcription.test.ts 驗。";

oracleProperty<RetryHistory, number>({
  id: "transcription.bounded-retries",
  law: { statement: RETRY_LAW, authority: RETRY_AUTHORITY, limits: RETRY_LIMITS },
  histories: { arbitrary: retryArb, runs: 80, fixedSeeds: [3] },
  model: referencePollRetries,
  driver(history, observe) {
    let used = 0;
    while (used < history.polls.length && canRetryPoll(used, history.polls[used]?.retryable === true)) used += 1;
    observe("pollRetries", used);
    observe("draftAttemptsBounded", history.draftAttempts >= MAX_DRAFT_ATTEMPTS ? MAX_DRAFT_ATTEMPTS : history.draftAttempts);
    observe("delaysMonotonic", pollRetryDelayMs(0) <= pollRetryDelayMs(3) && draftRetryDelayMs(1) <= draftRetryDelayMs(2));
  },
  check(_history, trace, expected) {
    const bounded = observed(trace, "draftAttemptsBounded") as number;
    return (
      differs("pollRetries", RETRY_LAW, observed(trace, "pollRetries"), expected, "輪詢重試次數沒有上限") ??
      differs("draftAttemptsBounded", RETRY_LAW, bounded, Math.min((_history as RetryHistory).draftAttempts, MAX_DRAFT_ATTEMPTS), "草稿重試沒有上限") ??
      differs("delaysMonotonic", RETRY_LAW, observed(trace, "delaysMonotonic"), true, "重試延遲不是有界遞增") ??
      pass
    );
  },
});
