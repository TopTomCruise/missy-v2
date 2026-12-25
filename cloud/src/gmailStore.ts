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

export function expireGmail(sql: SqlExecutor, workspaceId: string, expectedClientMutationId: string): boolean {
  const result = sql.exec(
    `UPDATE gmail_connection
       SET state = ?, refresh_token_sealed = NULL, access_token_sealed = NULL, access_token_expires_at = NULL
     WHERE workspace_id = ? AND client_mutation_id = ?`,
    GmailConnectionState.EXPIRED,
    workspaceId,
    expectedClientMutationId,
  );
  return result.rowsWritten > 0;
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
