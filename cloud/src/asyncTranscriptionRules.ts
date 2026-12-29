/**
 * 票 #486 非同步轉錄的純規則（Node oracle 可直接 import，不碰 DO／env）。
 * 狀態機、重送冪等與有限重試的門檻只寫在這裡，asyncTranscription 與 oracle 共用同一份契約語意。
 */
import type { DraftSourceKind } from "./draftProtocol";

export const MAX_LINE_NAME_CHARS = 64;
export const MAX_LINE_NAME_HEADER_BYTES = 256;

export interface AsyncDraftContext {
  readonly brandId: string;
  readonly dealId: string;
  readonly startedAt: string;
  readonly timezone: string;
  readonly durationMs: number;
  readonly segmentCount: number;
  readonly source: DraftSourceKind;
  /** 票 #541：僅在 line_call 排隊期間暫存，這份整理結束（成功或放棄）就清掉。 */
  readonly counterpartLineName?: string;
}

export type AsyncJobStateName = "ACTIVE" | "COMPLETED" | "PARTIAL" | "WAITING_PULL" | "FAILED" | "EXPIRED";
export type SegmentReplayDecision = "existing" | "resubmit" | "conflict";

export const ASYNC_DRAFT_CLAIM_PREFIX = "async_draft:";
export const MAX_SEGMENT_POLL_ATTEMPTS = 5;
export const MAX_DRAFT_ATTEMPTS = 3;
export const TRANSCRIPT_TTL_MS = 24 * 60 * 60_000;
export const SEGMENT_POLL_TIMEOUT_MS = 30 * 60_000;
export const INITIAL_POLL_DELAY_MS = 5_000;
let initialPollDelayOverride: number | null = null;

/** 雲端測試把第一次背景輪詢排遠一點，避免上一個測試的 alarm 在後面的測試裡自動跑掉污染全域配額。 */
export function setInitialPollDelayForTests(ms: number | null): void {
  initialPollDelayOverride = ms;
}

export function initialPollDelayMs(): number {
  return initialPollDelayOverride ?? INITIAL_POLL_DELAY_MS;
}

export function transcriptionJobState(input: {
  readonly expired: boolean;
  readonly jobFailure: number;
  readonly segmentStates: readonly number[];
  readonly draftId: string;
  readonly confirmed: boolean;
}): AsyncJobStateName {
  if (input.expired) return "EXPIRED";
  if (input.jobFailure !== 0) return "FAILED";
  if (input.segmentStates.some((state) => state === 4)) return "FAILED";
  if (input.draftId.length > 0) {
    if (!input.confirmed) return "WAITING_PULL";
    return input.segmentStates.some((state) => state === 5) ? "PARTIAL" : "COMPLETED";
  }
  return "ACTIVE";
}

export type AsyncJobAction = "pull" | "confirm" | "alarm" | "expire" | "logout" | "resend" | "delete" | "retry" | "skip";
export type AsyncJobDecision = "allow" | "noop" | "block";

export interface AsyncJobGuardInput {
  readonly expired: boolean;
  readonly jobFailure: number;
  readonly segmentStates: readonly number[];
  readonly draftId: string;
  readonly confirmed: boolean;
  readonly deleted: boolean;
  /** 整理草稿的互斥佔位還握著：整理途中不能再受理略過，否則舊快照會產出完整草稿。 */
  readonly drafting?: boolean;
}

/**
 * 整場是否已結束：已刪除、已過期、已確認、整場失敗。
 * 單一段落失敗**不算**結束——畫面會顯示 FAILED 請使用者重試那一段，但其他段落照常轉完。
 */
export function transcriptionClosed(input: AsyncJobGuardInput): boolean {
  return input.deleted || input.expired || input.jobFailure !== 0 || (input.confirmed && input.draftId.length > 0);
}

/**
 * 票 #486 狀態轉換的唯一守門：所有入口（拉回、確認、排程、到期、重送、重試、刪除）都先問這裡。
 * 整場結束後吸收所有入口，只有「整理失敗」可以由使用者明確重試。
 */
export function transcriptionActionDecision(input: AsyncJobGuardInput, action: AsyncJobAction): AsyncJobDecision {
  if (action === "logout") return "noop";
  if (action === "delete") return input.deleted ? "noop" : "allow";
  if (action === "retry") {
    const retryable = !input.deleted && !input.expired && input.jobFailure === 4 && input.draftId.length === 0;
    return retryable ? "allow" : "block";
  }
  if (action === "skip") {
    const skippable =
      !input.deleted && !input.expired && input.jobFailure === 0 && input.draftId.length === 0 && input.drafting !== true;
    return skippable ? "allow" : "block";
  }
  if (transcriptionClosed(input)) {
    if (action === "pull") return "noop";
    const alreadyConfirmed = !input.deleted && !input.expired && input.jobFailure === 0;
    return action === "confirm" && alreadyConfirmed ? "noop" : "block";
  }
  if (action === "confirm") return transcriptionJobState(input) === "WAITING_PULL" ? "allow" : "block";
  return "allow";
}

/** 一個段落編號只認第一次收到的那份音檔：失敗可以重送同一份，換一份一律拒絕。 */
export function segmentReplayDecision(input: {
  readonly existing: boolean;
  readonly existingDigest: string;
  readonly existingState: number;
  readonly incomingDigest: string;
}): SegmentReplayDecision {
  if (!input.existing) return "resubmit";
  if (input.existingDigest !== input.incomingDigest) return "conflict";
  return input.existingState === 4 ? "resubmit" : "existing";
}

export function canRetryPoll(attempts: number, retryable: boolean): boolean {
  return retryable && attempts + 1 < MAX_SEGMENT_POLL_ATTEMPTS;
}

/** 不論 pending 還是暫時失敗，同一個分段總共最多查 5 次上游。 */
export function pollBudgetExhausted(pollsMade: number): boolean {
  return pollsMade >= MAX_SEGMENT_POLL_ATTEMPTS;
}

export function draftAttemptsExhausted(attemptsMade: number): boolean {
  return attemptsMade >= MAX_DRAFT_ATTEMPTS;
}

/** 第 1～4 次重試的等待：5 秒、30 秒、2 分鐘、5 分鐘，總等待有界。 */
export function pollRetryDelayMs(pollsMade: number): number {
  const delays = [0, 5_000, 30_000, 120_000, 300_000];
  return delays[Math.max(0, Math.min(delays.length - 1, Math.trunc(pollsMade)))] ?? 300_000;
}

export function draftRetryDelayMs(attempts: number): number {
  return 5_000 * Math.max(1, attempts);
}

export function transcriptExpired(expiresAtMs: number, nowMs: number): boolean {
  return expiresAtMs <= nowMs;
}
