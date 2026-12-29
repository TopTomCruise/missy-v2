import type { MigrationStep } from "./migrations";

/** 票 #509：會後直接記到商機的推進項目、階段與預期成交日，各自記自動狀態與可復原的依據。 */
export const V39: readonly MigrationStep[] = [
  { addColumn: ["draft_progress_candidate", "auto_state"], sql: "ALTER TABLE draft_progress_candidate ADD COLUMN auto_state INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["draft_progress_candidate", "auto_revision"], sql: "ALTER TABLE draft_progress_candidate ADD COLUMN auto_revision INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["draft_close_estimate", "auto_state"], sql: "ALTER TABLE draft_close_estimate ADD COLUMN auto_state INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["draft_close_estimate", "auto_revision"], sql: "ALTER TABLE draft_close_estimate ADD COLUMN auto_revision INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["deal", "stage_human"], sql: "ALTER TABLE deal ADD COLUMN stage_human INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["deal", "stage_revision"], sql: "ALTER TABLE deal ADD COLUMN stage_revision INTEGER NOT NULL DEFAULT 0" },
  `UPDATE deal SET stage_human = 1
    WHERE stage NOT IN (0, 1)
       OR EXISTS (SELECT 1 FROM deal_stage_change c WHERE c.deal_id = deal.deal_id AND c.actor = 1)`,
  { addColumn: ["deal_stage_change", "draft_id"], sql: "ALTER TABLE deal_stage_change ADD COLUMN draft_id TEXT" },
  { addColumn: ["deal_stage_change", "quote"], sql: "ALTER TABLE deal_stage_change ADD COLUMN quote TEXT" },
  { addColumn: ["deal_stage_change", "expires_at"], sql: "ALTER TABLE deal_stage_change ADD COLUMN expires_at TEXT" },
  `CREATE TABLE IF NOT EXISTS draft_stage_candidate (
     draft_id TEXT PRIMARY KEY,
     stage INTEGER NOT NULL,
     quote TEXT NOT NULL,
     occurred_at TEXT NOT NULL,
     expires_at TEXT NOT NULL,
     auto_state INTEGER NOT NULL DEFAULT 0,
     previous_stage INTEGER NOT NULL DEFAULT 0,
     auto_revision INTEGER NOT NULL DEFAULT 0
   )`,
  `CREATE TABLE IF NOT EXISTS deal_progress_auto_base (
     deal_id TEXT NOT NULL,
     item_id TEXT NOT NULL,
     done INTEGER NOT NULL,
     note TEXT NOT NULL,
     value_json TEXT,
     PRIMARY KEY (deal_id, item_id)
   )`,
  `CREATE TABLE IF NOT EXISTS deal_stage_auto_base (
     deal_id TEXT PRIMARY KEY,
     stage INTEGER NOT NULL
   )`,
];
