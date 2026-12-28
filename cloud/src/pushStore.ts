import { ApiError } from "./errors";
import type { SqlExecutor } from "./migrations";
import { maybeText, text } from "./rows";
import type { WorkspaceId } from "./ids";

export interface PushDeviceRow {
  readonly workspaceId: WorkspaceId;
  readonly deviceId: string;
  readonly token: string;
  readonly updatedAt: string;
}

const PUSH_TOKEN = /^[A-Za-z0-9_.:-]{1,4096}$/;

export function isValidPushToken(raw: unknown): raw is string {
  return typeof raw === "string" && PUSH_TOKEN.test(raw);
}

/** 一個 workspace 的一台裝置只留最新一個權杖；同一個權杖也不能同時掛在兩台裝置。 */
export function registerPushDevice(
  sql: SqlExecutor,
  input: { readonly workspaceId: WorkspaceId; readonly deviceId: string; readonly token: string; readonly nowIso: string },
): void {
  if (!isValidPushToken(input.token)) throw ApiError.badRequest("推播權杖格式不正確");
  sql.exec("DELETE FROM push_device WHERE token = ?", input.token);
  sql.exec(
    `INSERT INTO push_device (workspace_id, device_id, token, updated_at)
     VALUES (?, ?, ?, ?)
     ON CONFLICT (workspace_id, device_id) DO UPDATE SET token = excluded.token, updated_at = excluded.updated_at`,
    input.workspaceId,
    input.deviceId,
    input.token,
    input.nowIso,
  );
}

export function pushDeviceToken(sql: SqlExecutor, workspaceId: WorkspaceId, deviceId: string): string | null {
  const row = sql
    .exec("SELECT token FROM push_device WHERE workspace_id = ? AND device_id = ?", workspaceId, deviceId)
    .toArray()[0] as Record<string, unknown> | undefined;
  return row === undefined ? null : text(row, "token");
}

export function revokePushDevice(sql: SqlExecutor, workspaceId: WorkspaceId, deviceId: string): void {
  sql.exec("DELETE FROM push_device WHERE workspace_id = ? AND device_id = ?", workspaceId, deviceId);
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
