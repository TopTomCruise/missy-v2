import type { MigrationStep } from "./migrations";

/**
 * 票 #543：對話提問表、不再問紀錄表與復原快照表（全部 additive-only，不動舊 deal_progress）。
 * 暫不寫死版號，等 PR #559（佔 V41）狀態確定後在 migrations.ts 接在最新號碼後面。
 */
export const PROGRESS_ASK_MIGRATION: readonly MigrationStep[] = [
  `CREATE TABLE IF NOT EXISTS progress_ask (
     question_id TEXT PRIMARY KEY,
     deal_id TEXT NOT NULL,
     brand_id TEXT NOT NULL,
     draft_id TEXT NOT NULL DEFAULT '',
     item_id TEXT NOT NULL DEFAULT '',
     topic_key TEXT NOT NULL,
     trigger_kind INTEGER NOT NULL,
     question TEXT NOT NULL,
     reason TEXT NOT NULL,
     options_json TEXT NOT NULL,
     source_quote TEXT NOT NULL DEFAULT '',
     source_occurred_at TEXT,
     source_expires_at TEXT,
     target_stage INTEGER NOT NULL DEFAULT 0,
     status INTEGER NOT NULL DEFAULT 1,
     answer_intent INTEGER NOT NULL DEFAULT 0,
     answer_text TEXT NOT NULL DEFAULT '',
     todo_id TEXT NOT NULL DEFAULT '',
     needs_won_confirm INTEGER NOT NULL DEFAULT 0,
     previous_stage INTEGER NOT NULL DEFAULT 0,
     applied_stage INTEGER NOT NULL DEFAULT 0,
     asked_date TEXT NOT NULL,
     asked_at TEXT NOT NULL,
     answered_at TEXT,
     suggested_todo_text TEXT NOT NULL DEFAULT '',
     suggested_todo_due TEXT NOT NULL DEFAULT '',
     result_summary TEXT NOT NULL DEFAULT '',
     revision INTEGER NOT NULL DEFAULT 1
   )`,
  `CREATE INDEX IF NOT EXISTS progress_ask_deal ON progress_ask (deal_id, asked_date)`,
  `CREATE INDEX IF NOT EXISTS progress_ask_date ON progress_ask (asked_date)`,
  `CREATE INDEX IF NOT EXISTS progress_ask_draft ON progress_ask (draft_id)`,
  `CREATE TABLE IF NOT EXISTS progress_ask_suppression (
     deal_id TEXT NOT NULL,
     topic_key TEXT NOT NULL,
     question_id TEXT NOT NULL,
     created_at TEXT NOT NULL,
     PRIMARY KEY (deal_id, topic_key)
   )`,
  `CREATE TABLE IF NOT EXISTS progress_ask_undo (
     question_id TEXT PRIMARY KEY,
     previous_status INTEGER NOT NULL,
     previous_stage INTEGER NOT NULL DEFAULT 0,
     applied_stage INTEGER NOT NULL DEFAULT 0,
     stage_human_seq INTEGER,
     progress_human_seq INTEGER,
     progress_item_id TEXT NOT NULL DEFAULT '',
     todo_id TEXT NOT NULL DEFAULT '',
     suppression_added INTEGER NOT NULL DEFAULT 0,
     previous_answer_intent INTEGER NOT NULL DEFAULT 0,
     previous_answer_text TEXT NOT NULL DEFAULT '',
     previous_result_summary TEXT NOT NULL DEFAULT ''
   )`,
];
