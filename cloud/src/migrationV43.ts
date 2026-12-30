import type { MigrationStep } from "./migrations";

/**
 * 票 #463：公司與產品資料（#530 網址、#527 檔案、#526 管理畫面都接這一張表）。
 * 資料庫版本 43：#541 用 42、這張先進 main 用 43（#543 後改 44）。
 */
export const V43: readonly MigrationStep[] = [
  `CREATE TABLE IF NOT EXISTS company_info (
     info_id TEXT PRIMARY KEY,
     category TEXT NOT NULL,
     content TEXT NOT NULL,
     original_content TEXT NOT NULL,
     content_hash TEXT NOT NULL,
     original_hash TEXT NOT NULL,
     source_kind INTEGER NOT NULL,
     source_label TEXT NOT NULL,
     source_ref TEXT NOT NULL DEFAULT '',
     source_date TEXT NOT NULL,
     source_excerpt TEXT NOT NULL DEFAULT '',
     state INTEGER NOT NULL DEFAULT 1,
     edited INTEGER NOT NULL DEFAULT 0,
     revision INTEGER NOT NULL DEFAULT 1,
     created_at TEXT NOT NULL,
     updated_at TEXT NOT NULL,
     deleted_at TEXT
   )`,
  `CREATE INDEX IF NOT EXISTS company_info_state ON company_info (state, updated_at DESC)`,
  `CREATE INDEX IF NOT EXISTS company_info_content_hash ON company_info (content_hash)`,
  `CREATE INDEX IF NOT EXISTS company_info_original_hash ON company_info (original_hash)`,
  // 繁體中文短詞（2 字以上）與產品代碼（含去連字號／大小寫／全半形）的倒排索引。
  `CREATE TABLE IF NOT EXISTS company_info_term (
     term TEXT NOT NULL,
     info_id TEXT NOT NULL,
     PRIMARY KEY (term, info_id)
   )`,
  `CREATE INDEX IF NOT EXISTS company_info_term_info ON company_info_term (info_id)`,
];
