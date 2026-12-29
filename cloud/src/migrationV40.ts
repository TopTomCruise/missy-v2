import type { MigrationStep } from "./migrations";

/** 票 #510：會後草稿自動新建品牌／商機的事實紀錄，以及名稱相近的候選選項。 */
export const V40: readonly MigrationStep[] = [
  `CREATE TABLE IF NOT EXISTS draft_auto_brand (
     draft_id TEXT PRIMARY KEY,
     brand_id TEXT NOT NULL,
     initial_name TEXT NOT NULL,
     fallback_brand_id TEXT NOT NULL,
     initial_revision INTEGER NOT NULL DEFAULT 1,
     undone_at TEXT
   )`,
  `CREATE INDEX IF NOT EXISTS draft_auto_brand_brand ON draft_auto_brand (brand_id)`,
  `CREATE TABLE IF NOT EXISTS draft_auto_deal (
     draft_id TEXT PRIMARY KEY,
     deal_id TEXT NOT NULL,
     brand_id TEXT NOT NULL,
     initial_name TEXT NOT NULL,
     initial_revision INTEGER NOT NULL DEFAULT 1,
     undone_at TEXT
   )`,
  `CREATE INDEX IF NOT EXISTS draft_auto_deal_deal ON draft_auto_deal (deal_id)`,
  `CREATE TABLE IF NOT EXISTS draft_similar_candidate (
     draft_id TEXT NOT NULL,
     kind TEXT NOT NULL,
     entity_id TEXT NOT NULL,
     heard_name TEXT NOT NULL DEFAULT '',
     PRIMARY KEY (draft_id, kind, entity_id)
   )`,
];
