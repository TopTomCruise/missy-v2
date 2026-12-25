/**
 * `gmail_connection` 那一列的讀寫。登入檢查在 `WorkspaceDO` 的對外方法做完才進來；
 * 背景讀信（票 #433）沒有登入中的請求，只拿 [mailGmail] 讀寫自己這一份。
 */

import { GmailConnectionState } from "../../contract/gen/ts/missy/v2/gmail_pb.js";
import { textOf, type Row } from "./chatLookups";
import type { GmailConnectionRecord } from "./gmail";
import type { MailHost } from "./mailSync";
import type { SqlExecutor } from "./migrations";

const optionalText = (row: Row, column: string): string | null => {
  const value = row[column];
  return typeof value === "string" ? value : null;
};

export function loadGmailConnection(sql: SqlExecutor, workspaceId: string): GmailConnectionRecord | null {
  const row = sql.exec("SELECT * FROM gmail_connection WHERE workspace_id = ?", workspaceId).toArray()[0] as Row | undefined;
  if (row === undefined) return null;
  const scopes = JSON.parse(textOf(row, "scopes_json")) as unknown;
  return {
    state: Number(row["state"]) as GmailConnectionState,
    googleAccountEmail: textOf(row, "google_account_email"),
    scopes: Array.isArray(scopes) ? scopes.filter((entry): entry is string => typeof entry === "string") : [],
    connectedAt: textOf(row, "connected_at"),
    refreshTokenSealed: optionalText(row, "refresh_token_sealed"),
    accessTokenSealed: optionalText(row, "access_token_sealed"),
    accessTokenExpiresAt: optionalText(row, "access_token_expires_at"),
    clientMutationId: textOf(row, "client_mutation_id"),
  };
}

export function writeGmailAccessToken(
  sql: SqlExecutor,
  workspaceId: string,
  input: { readonly accessTokenSealed: string; readonly accessTokenExpiresAt: string; readonly expectedClientMutationId: string },
): boolean {
  const result = sql.exec(
    `UPDATE gmail_connection SET access_token_sealed = ?, access_token_expires_at = ?
      WHERE workspace_id = ? AND client_mutation_id = ?`,
    input.accessTokenSealed,
    input.accessTokenExpiresAt,
    workspaceId,
    input.expectedClientMutationId,
  );
  return result.rowsWritten > 0;
}

export function saveGmailConnectionRow(sql: SqlExecutor, workspaceId: string, record: GmailConnectionRecord): GmailConnectionRecord | null {
  sql.exec(
    `INSERT INTO gmail_connection (workspace_id, state, google_account_email, scopes_json, connected_at,
                                   refresh_token_sealed, access_token_sealed, access_token_expires_at, client_mutation_id,
                                   expired_at_ms, expiry_reminded_ms)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0)
     ON CONFLICT (workspace_id) DO UPDATE SET
       state = excluded.state,
       google_account_email = excluded.google_account_email,
       scopes_json = excluded.scopes_json,
       connected_at = excluded.connected_at,
       refresh_token_sealed = excluded.refresh_token_sealed,
       access_token_sealed = excluded.access_token_sealed,
       access_token_expires_at = excluded.access_token_expires_at,
       client_mutation_id = excluded.client_mutation_id,
       expired_at_ms = 0,
       expiry_reminded_ms = 0`,
    workspaceId,
    record.state,
    record.googleAccountEmail,
    JSON.stringify([...record.scopes]),
    record.connectedAt,
    record.refreshTokenSealed,
    record.accessTokenSealed,
    record.accessTokenExpiresAt,
    record.clientMutationId,
  );
  return loadGmailConnection(sql, workspaceId);
}

export function expireGmail(sql: SqlExecutor, workspaceId: string, expectedClientMutationId: string, nowMs = Date.now()): boolean {
  const result = sql.exec(
    `UPDATE gmail_connection
       SET state = ?, refresh_token_sealed = NULL, access_token_sealed = NULL, access_token_expires_at = NULL,
           expired_at_ms = CASE WHEN expired_at_ms = 0 THEN ? ELSE expired_at_ms END,
           expiry_reminded_ms = 0
     WHERE workspace_id = ? AND client_mutation_id = ?`,
    GmailConnectionState.EXPIRED,
    nowMs,
    workspaceId,
    expectedClientMutationId,
  );
  return result.rowsWritten > 0;
}

export interface GmailExpiryInfo {
  readonly state: GmailConnectionState;
  readonly expiredAtMs: number;
  readonly expiryRemindedMs: number;
}

export function loadGmailExpiry(sql: SqlExecutor, workspaceId: string): GmailExpiryInfo | null {
  const row = sql
    .exec("SELECT state, expired_at_ms, expiry_reminded_ms FROM gmail_connection WHERE workspace_id = ?", workspaceId)
    .toArray()[0] as Row | undefined;
  if (row === undefined) return null;
  return {
    state: Number(row["state"]) as GmailConnectionState,
    expiredAtMs: Number(row["expired_at_ms"] ?? 0),
    expiryRemindedMs: Number(row["expiry_reminded_ms"] ?? 0),
  };
}

export function backfillGmailExpiredAt(sql: SqlExecutor, workspaceId: string, nowMs: number): void {
  sql.exec(
    "UPDATE gmail_connection SET expired_at_ms = ? WHERE workspace_id = ? AND state = ? AND expired_at_ms = 0",
    nowMs,
    workspaceId,
    GmailConnectionState.EXPIRED,
  );
}

export function markGmailExpiryReminded(sql: SqlExecutor, workspaceId: string, nowMs: number): void {
  sql.exec("UPDATE gmail_connection SET expiry_reminded_ms = ? WHERE workspace_id = ? AND expiry_reminded_ms = 0", nowMs, workspaceId);
}

export function mailGmail(sql: SqlExecutor, workspaceId: string): Pick<MailHost, "gmail" | "isCurrent"> {
  return {
    gmail: {
      connection: async () => loadGmailConnection(sql, workspaceId),
      saveAccessToken: async (input) => writeGmailAccessToken(sql, workspaceId, input),
      markExpired: async (clientMutationId) => expireGmail(sql, workspaceId, clientMutationId),
    },
    isCurrent: (clientMutationId) => {
      const latest = loadGmailConnection(sql, workspaceId);
      return latest?.state === GmailConnectionState.CONNECTED && latest.clientMutationId === clientMutationId;
    },
  };
}
