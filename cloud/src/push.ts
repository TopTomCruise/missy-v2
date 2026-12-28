import type { SqlExecutor } from "./migrations";
import type { PushClient } from "./providers/fcm";
import type { TraceId, WorkspaceId } from "./ids";
import { listPushDevices, removePushDeviceByToken } from "./pushStore";

export interface DraftDoorbellPayload {
  readonly event: "draft_ready";
  readonly id: string;
}

/** 訊號只有事件類型與不透明編號；不放任何客戶、品牌、摘要或逐字稿欄位。 */
export function draftDoorbellPayload(recordingId: string): DraftDoorbellPayload {
  return { event: "draft_ready", id: recordingId };
}

/** 對這個 workspace 已登記的裝置各送一次門鈴；失效權杖立刻清掉，其他裝置照送。 */
export async function sendDraftDoorbell(input: {
  readonly sql: SqlExecutor;
  readonly push?: PushClient;
  readonly workspaceId: WorkspaceId;
  readonly traceId: TraceId;
  readonly recordingId: string;
  /** 全域權杖歸屬查詢：同一權杖已改綁別的帳號就不推，避免跨工作區誤送。 */
  readonly ownedTokens?: (tokens: readonly string[]) => Promise<readonly string[]>;
}): Promise<number> {
  if (input.push === undefined || !input.push.configured) return 0;
  const devices = listPushDevices(input.sql, input.workspaceId);
  let allowed: Set<string> | null = null;
  if (input.ownedTokens !== undefined) {
    try {
      allowed = new Set(await input.ownedTokens(devices.map((device) => device.token)));
    } catch {
      return 0;
    }
  }
  let delivered = 0;
  for (const device of devices) {
    if (allowed !== null && !allowed.has(device.token)) continue;
    try {
      const outcome = await input.push.send({
        workspaceId: input.workspaceId,
        traceId: input.traceId,
        token: device.token,
        signal: draftDoorbellPayload(input.recordingId),
      });
      if (outcome.ok) {
        delivered += 1;
      } else if (outcome.invalidToken) {
        removePushDeviceByToken(input.sql, input.workspaceId, device.token);
      }
    } catch {
      // 單一裝置失敗不影響其他裝置；輪詢補拉仍是保底。
    }
  }
  return delivered;
}
