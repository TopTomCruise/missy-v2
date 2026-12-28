import type { MigrationStep } from "./migrations";

/** 票 #486（V35）：非同步分段轉錄與雲端草稿。暫存逐字稿只在 WorkspaceDO，確認後或到期清除。 */
export const V35: readonly MigrationStep[] = [
  { addColumn: ["transcription_job", "draft_context_json"], sql: "ALTER TABLE transcription_job ADD COLUMN draft_context_json TEXT" },
  { addColumn: ["transcription_job", "expected_segment_count"], sql: "ALTER TABLE transcription_job ADD COLUMN expected_segment_count INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["transcription_job", "draft_id"], sql: "ALTER TABLE transcription_job ADD COLUMN draft_id TEXT" },
  { addColumn: ["transcription_job", "draft_failure"], sql: "ALTER TABLE transcription_job ADD COLUMN draft_failure INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["transcription_job", "draft_attempts"], sql: "ALTER TABLE transcription_job ADD COLUMN draft_attempts INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["transcription_job", "next_draft_at"], sql: "ALTER TABLE transcription_job ADD COLUMN next_draft_at INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["transcription_job", "confirmed_at"], sql: "ALTER TABLE transcription_job ADD COLUMN confirmed_at TEXT" },
  { addColumn: ["transcription_job", "expires_at"], sql: "ALTER TABLE transcription_job ADD COLUMN expires_at TEXT" },
  { addColumn: ["transcription_job", "expired"], sql: "ALTER TABLE transcription_job ADD COLUMN expired INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["transcription_job", "job_failure"], sql: "ALTER TABLE transcription_job ADD COLUMN job_failure INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["transcription_job", "updated_at"], sql: "ALTER TABLE transcription_job ADD COLUMN updated_at TEXT" },
  `CREATE TABLE IF NOT EXISTS async_transcription_job (
     recording_id TEXT NOT NULL,
     idx INTEGER NOT NULL,
     transcription_id TEXT,
     file_id TEXT,
     state TEXT NOT NULL,
     poll_attempts INTEGER NOT NULL DEFAULT 0,
     polls INTEGER NOT NULL DEFAULT 0,
     next_poll_at INTEGER NOT NULL DEFAULT 0,
     quota_day TEXT NOT NULL DEFAULT '',
     reserved_ms INTEGER NOT NULL DEFAULT 0,
     settled INTEGER NOT NULL DEFAULT 0,
     created_at TEXT NOT NULL,
     updated_at TEXT NOT NULL,
     PRIMARY KEY (recording_id, idx)
   )`,
  `CREATE INDEX IF NOT EXISTS async_transcription_job_next ON async_transcription_job (next_poll_at)`,
  `CREATE TABLE IF NOT EXISTS pending_transcript (
     recording_id TEXT NOT NULL,
     idx INTEGER NOT NULL,
     text TEXT NOT NULL,
     segments_json TEXT NOT NULL,
     created_at TEXT NOT NULL,
     expires_at TEXT NOT NULL,
     PRIMARY KEY (recording_id, idx)
   )`,
  `CREATE INDEX IF NOT EXISTS pending_transcript_expires ON pending_transcript (expires_at)`,
];

