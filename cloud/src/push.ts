import type { SqlExecutor } from "./migrations";
import type { PushClient } from "./providers/fcm";
import type { TraceId, WorkspaceId } from "./ids";
import { listPushDevices, removePushDeviceByToken } from "./pushStore";

export interface DraftDoorbellPayload {
  readonly event: "draft_ready";
  readonly id: string;
}

/** 工作區限定的不透明編號：SHA-256(固定前綴＋workspaceId＋recordingId)，手機可用同一公式對回自己的場次。 */
export async function doorbellOpaqueId(workspaceId: WorkspaceId, recordingId: string): Promise<string> {
  const digest = await crypto.subtle.digest(
    "SHA-256",
    new TextEncoder().encode(`missy.doorbell.v1\n${workspaceId}\n${recordingId}`),
  );
  return Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, "0")).join("");
}

/** 訊號只有事件類型與工作區限定不透明編號；不放任何客戶、品牌、摘要、逐字稿或客戶端可控編號。 */
export async function draftDoorbellPayload(workspaceId: WorkspaceId, recordingId: string): Promise<DraftDoorbellPayload> {
  return { event: "draft_ready", id: await doorbellOpaqueId(workspaceId, recordingId) };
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
  /** 失效權杖清掉後同步釋放全域歸屬（只刪仍屬這個 workspace 的）。 */
  readonly releaseOwnedTokens?: (tokens: readonly string[]) => Promise<void>;
}): Promise<number> {
  if (input.push === undefined || !input.push.configured) return 0;
  const signal = await draftDoorbellPayload(input.workspaceId, input.recordingId);
  const devices = listPushDevices(input.sql, input.workspaceId);
  let delivered = 0;
  for (const device of devices) {
    // 每台送前重讀當下登記與全域歸屬：前一台發送期間被輪替、撤銷或改綁別的帳號就不送。
    const current = listPushDevices(input.sql, input.workspaceId).find((row) => row.deviceId === device.deviceId);
    if (current === undefined || current.token !== device.token) continue;
    if (input.ownedTokens !== undefined) {
      try {
        const owned = await input.ownedTokens([device.token]);
        if (!owned.includes(device.token)) continue;
      } catch {
        continue;
      }
    }
    try {
      const outcome = await input.push.send({
        workspaceId: input.workspaceId,
        traceId: input.traceId,
        token: device.token,
        signal,
      });
      if (outcome.ok) {
        delivered += 1;
      } else if (outcome.invalidToken) {
        removePushDeviceByToken(input.sql, input.workspaceId, device.token);
        if (input.releaseOwnedTokens !== undefined) await input.releaseOwnedTokens([device.token]);
      }
    } catch {
      // 單一裝置失敗不影響其他裝置；輪詢補拉仍是保底。
    }
  }
  return delivered;
}
