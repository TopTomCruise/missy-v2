import type { MigrationStep } from "./migrations";

/**
 * 票 #539：客戶在意的事（brand_fact）多場會議出處、短標題更新與復原。
 * 舊資料一列都不動（字和張數不自動改）；第一次有新會議合併到舊卡時，才把原貌快照進 base_*。
 * （編號先用 45；41～44 已分給別張。）
 */
export const V45: readonly MigrationStep[] = [
  `CREATE TABLE IF NOT EXISTS brand_fact_contribution (
     contribution_id TEXT PRIMARY KEY,
     brand_fact_id TEXT NOT NULL,
     draft_id TEXT NOT NULL,
     deal_id TEXT,
     text TEXT NOT NULL,
     change_kind TEXT NOT NULL,
     quote TEXT NOT NULL DEFAULT '',
     start_ms INTEGER NOT NULL DEFAULT 0,
     end_ms INTEGER NOT NULL DEFAULT 0,
     occurred_at TEXT NOT NULL,
     fact_seq INTEGER NOT NULL DEFAULT 0,
     auto_state INTEGER NOT NULL DEFAULT 1,
     undone_at TEXT,
     created_at TEXT NOT NULL
   )`,
  `CREATE INDEX IF NOT EXISTS brand_fact_contribution_fact ON brand_fact_contribution (brand_fact_id)`,
  `CREATE INDEX IF NOT EXISTS brand_fact_contribution_draft ON brand_fact_contribution (draft_id)`,
  { addColumn: ["brand_fact", "base_text"], sql: "ALTER TABLE brand_fact ADD COLUMN base_text TEXT" },
  { addColumn: ["brand_fact", "base_source_json"], sql: "ALTER TABLE brand_fact ADD COLUMN base_source_json TEXT" },
  { addColumn: ["brand_fact", "base_occurred_at"], sql: "ALTER TABLE brand_fact ADD COLUMN base_occurred_at TEXT" },
  { addColumn: ["brand_fact", "human_edited_seq"], sql: "ALTER TABLE brand_fact ADD COLUMN human_edited_seq INTEGER" },
  { addColumn: ["brand_fact", "human_edited_at"], sql: "ALTER TABLE brand_fact ADD COLUMN human_edited_at TEXT" },
  { addColumn: ["brand_fact", "human_action_seq"], sql: "ALTER TABLE brand_fact ADD COLUMN human_action_seq INTEGER" },
];
