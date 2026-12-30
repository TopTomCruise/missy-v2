// 票 #543：推進提問的純確定性規則（不碰 SQL／LLM，也不比對使用者字句）。
// 該不該問、問哪件、回答的意思都由模型決定；這裡只守每日與每商機上限、不重複、標成交先問。

export const DAILY_ASK_LIMIT = 2;
export const DEAL_DAILY_ASK_LIMIT = 1;

const STAGE_WON = 4;
const STAGE_LOST = 5;

export type ProgressAskTriggerName = "post_meeting" | "stage_gate" | "agreed_date";
export type ProgressAskStatusName = "asked" | "answered" | "todo_created" | "suppressed" | "undone";

export type ProgressAskBlockReason =
  | "ok"
  | "invalid_trigger"
  | "duplicate_draft"
  | "suppressed"
  | "already_done"
  | "has_todo"
  | "has_watch"
  | "already_asked"
  | "already_handled"
  | "daily_limit"
  | "deal_daily_limit";

export interface ProgressAskRecord {
  readonly questionId: string;
  readonly dealId: string;
  readonly draftId: string;
  readonly itemId: string;
  readonly topicKey: string;
  readonly status: ProgressAskStatusName;
  readonly askedDate: string; // YYYY-MM-DD（當地日）
  readonly askedAt: string; // ISO
}

export interface ProgressAskSuppression {
  readonly dealId: string;
  readonly topicKey: string;
}

export interface ProgressAskGateState {
  readonly questions: readonly ProgressAskRecord[];
  readonly suppressed: readonly ProgressAskSuppression[];
  readonly completedItemIds: ReadonlyMap<string, ReadonlySet<string>>;
  readonly openTodoItemIds: ReadonlyMap<string, ReadonlySet<string>>;
  readonly openWatchItemIds: ReadonlyMap<string, ReadonlySet<string>>;
}

export interface ProgressAskCandidate {
  readonly dealId: string;
  readonly draftId: string;
  readonly itemId: string;
  readonly topicKey: string;
  readonly trigger: ProgressAskTriggerName;
  readonly occurredAt: string; // ISO
}

export type ProgressAskGateDecision =
  | { readonly ok: true; readonly reason: "ok" }
  | { readonly ok: false; readonly reason: Exclude<ProgressAskBlockReason, "ok"> };

const VALID_TRIGGERS = new Set<string>(["post_meeting", "stage_gate", "agreed_date"]);

/** 判斷現在能不能提出這一題；只看結構化狀態與上限，不看文字。 */
export function canAskProgressQuestion(
  state: ProgressAskGateState,
  candidate: ProgressAskCandidate,
  today: string,
): ProgressAskGateDecision {
  if (!VALID_TRIGGERS.has(candidate.trigger)) {
    return { ok: false, reason: "invalid_trigger" };
  }
  // 一題只屬於提問當下的商機：同一場改歸後，舊商機留下的紀錄不擋新商機。
  if (candidate.draftId !== "" && state.questions.some((item) => item.draftId === candidate.draftId && item.dealId === candidate.dealId)) {
    return { ok: false, reason: "duplicate_draft" };
  }
  if (state.suppressed.some((item) => item.dealId === candidate.dealId && item.topicKey === candidate.topicKey)) {
    return { ok: false, reason: "suppressed" };
  }
  if (candidate.itemId !== "") {
    if (state.completedItemIds.get(candidate.dealId)?.has(candidate.itemId)) {
      return { ok: false, reason: "already_done" };
    }
    if (state.openTodoItemIds.get(candidate.dealId)?.has(candidate.itemId)) {
      return { ok: false, reason: "has_todo" };
    }
    if (state.openWatchItemIds.get(candidate.dealId)?.has(candidate.itemId)) {
      return { ok: false, reason: "has_watch" };
    }
  }
  const sameTopic = state.questions.filter(
    (item) => item.dealId === candidate.dealId && item.topicKey === candidate.topicKey,
  );
  if (sameTopic.some((item) => item.status === "answered" || item.status === "todo_created" || item.status === "suppressed")) {
    return { ok: false, reason: "already_handled" };
  }
  const latestAsked = sameTopic
    .filter((item) => item.status === "asked")
    .sort((left, right) => right.askedAt.localeCompare(left.askedAt))[0];
  if (latestAsked !== undefined) {
    // 沒回答就放著，只有明確的新進展（不同且更晚的場次）才允許再問。
    const hasNewerProgress =
      candidate.draftId !== "" &&
      candidate.draftId !== latestAsked.draftId &&
      candidate.occurredAt.localeCompare(latestAsked.askedAt) > 0;
    if (!hasNewerProgress) {
      return { ok: false, reason: "already_asked" };
    }
  }
  const todayAsked = state.questions.filter((item) => item.askedDate === today);
  if (todayAsked.length >= DAILY_ASK_LIMIT) {
    return { ok: false, reason: "daily_limit" };
  }
  if (todayAsked.some((item) => item.dealId === candidate.dealId)) {
    return { ok: false, reason: "deal_daily_limit" };
  }
  return { ok: true, reason: "ok" };
}

export interface StageAfterDonePlan {
  readonly autoAdvance: boolean;
  readonly needsWonConfirm: boolean;
  readonly nextStage: number;
}

/** 回答「做了」後決定要不要推進階段：標成交一律先問，不直接改成成交。 */
export function planStageAfterDone(currentStage: number, targetStage: number): StageAfterDonePlan {
  if (currentStage === STAGE_WON || currentStage === STAGE_LOST) {
    return { autoAdvance: false, needsWonConfirm: false, nextStage: currentStage };
  }
  if (targetStage <= 0 || targetStage > STAGE_WON) {
    return { autoAdvance: false, needsWonConfirm: false, nextStage: currentStage };
  }
  if (targetStage === STAGE_WON) {
    return { autoAdvance: false, needsWonConfirm: true, nextStage: currentStage };
  }
  if (targetStage > currentStage) {
    return { autoAdvance: true, needsWonConfirm: false, nextStage: targetStage };
  }
  return { autoAdvance: false, needsWonConfirm: false, nextStage: currentStage };
}

/** 把主題字串壓成穩定的鍵（只用來去重與不再問，不比對語意）。 */
export function normalizeTopicKey(itemId: string, topicKey: string): string {
  const fromItem = itemId.trim();
  if (fromItem !== "") return fromItem;
  return topicKey.trim().toLowerCase().replace(/\s+/g, "_").slice(0, 80);
}
