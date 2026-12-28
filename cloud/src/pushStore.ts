import { ApiError } from "./errors";
import type { SqlExecutor } from "./migrations";
import { maybeText, text } from "./rows";
import { WorkspaceId } from "./ids";

export interface PushDeviceRow {
  readonly workspaceId: WorkspaceId;
  readonly deviceId: string;
  readonly token: string;
  readonly updatedAt: string;
}

export interface RemovedPushDevice {
  readonly deviceId: string;
  readonly token: string;
}

const PUSH_TOKEN = /^[A-Za-z0-9_.:-]{1,4096}$/;
const REVOKE_TOKEN = /^prv_(ws[A-Za-z0-9_-]{1,150})\.([0-9a-f]{64})$/;

export function isValidPushToken(raw: unknown): raw is string {
  return typeof raw === "string" && PUSH_TOKEN.test(raw);
}

/** 雜湊不進日誌；只用來比對權杖／撤銷憑證／簽發它的 session token。 */
export async function hashPushSecret(raw: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(`missy.push.secret.v1\n${raw}`));
  return Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, "0")).join("");
}

/** 每次登記 mint 一個綁 workspace 的高熵撤銷憑證；雲端只存 hash，回應只給一次。 */
export function mintPushRevokeToken(workspaceId: WorkspaceId): string {
  const bytes = crypto.getRandomValues(new Uint8Array(32));
  const hex = Array.from(bytes, (byte) => byte.toString(16).padStart(2, "0")).join("");
  return `prv_${workspaceId}.${hex}`;
}

export function parsePushRevokeToken(raw: unknown): { readonly workspaceId: WorkspaceId; readonly token: string } | null {
  if (typeof raw !== "string") return null;
  const match = REVOKE_TOKEN.exec(raw);
  if (match === null) return null;
  const workspaceId = WorkspaceId.parse(match[1]);
  if (workspaceId === null) return null;
  return { workspaceId, token: raw };
}

/** 一個 workspace 的一台裝置只留最新一個權杖；同一個權杖也不能同時掛在兩台裝置。 */
export function registerPushDevice(
  sql: SqlExecutor,
  input: {
    readonly workspaceId: WorkspaceId;
    readonly deviceId: string;
    readonly token: string;
    readonly sessionTokenHash: string;
    readonly revokeTokenHash: string;
    readonly nowIso: string;
  },
): void {
  if (!isValidPushToken(input.token)) throw ApiError.badRequest("推播權杖格式不正確");
  sql.exec("DELETE FROM push_device WHERE token = ?", input.token);
  sql.exec(
    `INSERT INTO push_device (workspace_id, device_id, token, session_token_hash, revoke_token_hash, updated_at)
     VALUES (?, ?, ?, ?, ?, ?)
     ON CONFLICT (workspace_id, device_id) DO UPDATE SET
       token = excluded.token, session_token_hash = excluded.session_token_hash,
       revoke_token_hash = excluded.revoke_token_hash, updated_at = excluded.updated_at`,
    input.workspaceId,
    input.deviceId,
    input.token,
    input.sessionTokenHash,
    input.revokeTokenHash,
    input.nowIso,
  );
}

export function pushDeviceToken(sql: SqlExecutor, workspaceId: WorkspaceId, deviceId: string): string | null {
  const row = sql
    .exec("SELECT token FROM push_device WHERE workspace_id = ? AND device_id = ?", workspaceId, deviceId)
    .toArray()[0] as Record<string, unknown> | undefined;
  return row === undefined ? null : text(row, "token");
}

/** 只撤銷簽發這個 session token 的那次登記（舊 session 晚到的 DELETE 不刪同帳號新登記）。 */
export function revokePushDevice(sql: SqlExecutor, workspaceId: WorkspaceId, deviceId: string, sessionTokenHash: string): RemovedPushDevice | null {
  const row = sql
    .exec(
      "SELECT token FROM push_device WHERE workspace_id = ? AND device_id = ? AND session_token_hash = ?",
      workspaceId,
      deviceId,
      sessionTokenHash,
    )
    .toArray()[0] as Record<string, unknown> | undefined;
  if (row === undefined) return null;
  const token = text(row, "token");
  sql.exec(
    "DELETE FROM push_device WHERE workspace_id = ? AND device_id = ? AND session_token_hash = ?",
    workspaceId,
    deviceId,
    sessionTokenHash,
  );
  return { deviceId, token };
}

/** 用本次登記的撤銷憑證撤銷：重新登記過的裝置 hash 已換，舊憑證失效。 */
export function revokePushDeviceByCredential(sql: SqlExecutor, workspaceId: WorkspaceId, revokeTokenHash: string): RemovedPushDevice | null {
  const row = sql
    .exec(
      "SELECT device_id, token FROM push_device WHERE workspace_id = ? AND revoke_token_hash = ?",
      workspaceId,
      revokeTokenHash,
    )
    .toArray()[0] as Record<string, unknown> | undefined;
  if (row === undefined) return null;
  const deviceId = text(row, "device_id");
  const token = text(row, "token");
  sql.exec(
    "DELETE FROM push_device WHERE workspace_id = ? AND device_id = ? AND revoke_token_hash = ?",
    workspaceId,
    deviceId,
    revokeTokenHash,
  );
  return { deviceId, token };
}

export function revokeAllPushDevices(sql: SqlExecutor, workspaceId: WorkspaceId): void {
  sql.exec("DELETE FROM push_device WHERE workspace_id = ?", workspaceId);
}

export function listPushDevices(sql: SqlExecutor, workspaceId: WorkspaceId): PushDeviceRow[] {
  const rows = sql
    .exec("SELECT workspace_id, device_id, token, updated_at FROM push_device WHERE workspace_id = ? ORDER BY device_id", workspaceId)
    .toArray() as Record<string, unknown>[];
  return rows.map((row) => ({
    workspaceId: workspaceId,
    deviceId: text(row, "device_id"),
    token: text(row, "token"),
    updatedAt: maybeText(row, "updated_at") ?? "",
  }));
}

export function removePushDeviceByToken(sql: SqlExecutor, workspaceId: WorkspaceId, token: string): void {
  sql.exec("DELETE FROM push_device WHERE workspace_id = ? AND token = ?", workspaceId, token);
}
