import type { MigrationStep } from "./migrations";

/** 票 #487（V36）：裝置推播權杖登記與草稿完成門鈴只送一次。 */
export const V36: readonly MigrationStep[] = [
  { addColumn: ["transcription_job", "push_sent_at"], sql: "ALTER TABLE transcription_job ADD COLUMN push_sent_at TEXT" },
  `CREATE TABLE IF NOT EXISTS push_device (
     workspace_id TEXT NOT NULL,
     device_id TEXT NOT NULL,
     token TEXT NOT NULL,
     session_token_hash TEXT NOT NULL DEFAULT '',
     revoke_token_hash TEXT NOT NULL DEFAULT '',
     updated_at TEXT NOT NULL,
     PRIMARY KEY (workspace_id, device_id)
   )`,
  `CREATE UNIQUE INDEX IF NOT EXISTS push_device_token ON push_device (token)`,
];
