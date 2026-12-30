import type { MigrationStep } from "./migrations";

/**
 * 票 #539：客戶在意的事（brand_fact）以出處列（brand_fact_contribution）為唯一真相。
 * 每一份內容來源（會議、業務補充、待查填答）都是一列；brand_fact.text 與 source_json 只是快取。
 * 升級時不動任何舊資料；舊卡第一次被寫入時才補成一列出處。
 * （版號 45：43 為 #463、44 為 #543。）
 */
export const V45: readonly MigrationStep[] = [
  `CREATE TABLE IF NOT EXISTS brand_fact_contribution (
     contribution_id TEXT PRIMARY KEY,
     brand_fact_id TEXT NOT NULL,
     draft_id TEXT NOT NULL,
     deal_id TEXT,
     text TEXT NOT NULL,
     change_kind TEXT NOT NULL,
     source_kind TEXT NOT NULL DEFAULT 'meeting',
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
  { addColumn: ["brand_fact", "human_action_seq"], sql: "ALTER TABLE brand_fact ADD COLUMN human_action_seq INTEGER" },
];
