import type { TraceId, WorkspaceId } from "./ids";
import { logChatTiming } from "./log";

export interface ChatTimingTracker {
  /** 回覆已可送出時叫一次；重複呼叫不覆蓋第一次時間。 */
  markVisible(): void;
  /** 整次請求結束（成功或失敗）記一筆；重複呼叫只記一次。 */
  finish(outcome: "ok" | "failed"): void;
}

/** 聊天計時從路由收到請求開始，到回覆實際可送出（含用量結算）為止。 */
export function trackChatTiming(input: {
  readonly sentAt: number;
  readonly now: () => number;
  readonly traceId: TraceId;
  readonly workspaceId: WorkspaceId;
}): ChatTimingTracker {
  let visibleAt: number | null = null;
  let logged = false;
  return {
    markVisible(): void {
      if (visibleAt === null) visibleAt = input.now();
    },
    finish(outcome): void {
      if (logged) return;
      logged = true;
      logChatTiming({
        evt: "chat_timing",
        traceId: input.traceId,
        workspaceId: input.workspaceId,
        outcome,
        userSendToFirstVisibleMs: outcome === "ok" && visibleAt !== null ? Math.max(0, visibleAt - input.sentAt) : null,
        totalMs: Math.max(0, input.now() - input.sentAt),
      });
    },
  };
}
