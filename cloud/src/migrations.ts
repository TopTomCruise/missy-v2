/**
 * `WorkspaceDO` 的 SQLite 結構。任何改表都要新增一版遷移，不能直接改舊語句：
 * 部署後既有租戶的 DO 會帶著舊資料醒來，沒有遷移就等於資料壞掉（cloud/AGENTS.md §3）。
 *
 * 只存契約裡的結構化狀態：沒有原音、沒有逐字稿正文、沒有信件寄出狀態（T3 才會有）。
 */
export interface SqlCursor {
  toArray(): unknown[];
  one(): unknown;
}

export interface SqlExecutor {
  exec(query: string, ...bindings: (string | number | null)[]): SqlCursor;
}

export const SCHEMA_VERSION = 6;

interface Migration {
  readonly version: number;
  readonly statements: readonly string[];
}

const V1: readonly string[] = [
  `CREATE TABLE schema_migration (
     version INTEGER PRIMARY KEY
   )`,
  `CREATE TABLE draft (
     draft_id TEXT PRIMARY KEY,
     recording_id TEXT NOT NULL UNIQUE,
     brand_id TEXT NOT NULL,
     revision INTEGER NOT NULL,
     state INTEGER NOT NULL,
     read_at TEXT,
     created_at TEXT NOT NULL,
     framework_json TEXT NOT NULL,
     transcript_meta_json TEXT
   )`,
  `CREATE TABLE summary (
     draft_id TEXT PRIMARY KEY,
     conclusion TEXT NOT NULL
   )`,
  `CREATE TABLE summary_point (
     draft_id TEXT NOT NULL,
     idx INTEGER NOT NULL,
     text TEXT NOT NULL,
     pending_id TEXT,
     source_ref_json TEXT,
     PRIMARY KEY (draft_id, idx)
   )`,
  `CREATE TABLE pending (
     pending_id TEXT PRIMARY KEY,
     draft_id TEXT NOT NULL,
     question_key TEXT NOT NULL,
     reason TEXT NOT NULL,
     status INTEGER NOT NULL,
     brand_fact_id TEXT,
     nearest_source_ref_json TEXT,
     revision INTEGER NOT NULL
   )`,
  `CREATE TABLE todo (
     todo_id TEXT PRIMARY KEY,
     draft_id TEXT NOT NULL,
     text TEXT NOT NULL,
     due_state INTEGER NOT NULL,
     due_at TEXT,
     due_date TEXT,
     due_source INTEGER NOT NULL,
     state INTEGER NOT NULL,
     snoozed_until TEXT,
     accepts_input INTEGER NOT NULL,
     quick_replies_json TEXT NOT NULL,
     source_ref_json TEXT,
     removal_reason INTEGER,
     revision INTEGER NOT NULL
   )`,
  // v1 還沒有欄位歸屬；v2 補上 ownership_json（人改過的欄位歸人）。
  `CREATE TABLE letter (
     letter_id TEXT PRIMARY KEY,
     draft_id TEXT NOT NULL,
     channel INTEGER NOT NULL,
     subject TEXT NOT NULL,
     revision INTEGER NOT NULL,
     to_json TEXT NOT NULL,
     cc_json TEXT NOT NULL,
     bcc_json TEXT NOT NULL,
     paragraphs_json TEXT NOT NULL,
     attachments_json TEXT NOT NULL
   )`,
  `CREATE TABLE suggestion (
     suggestion_id TEXT PRIMARY KEY,
     letter_id TEXT NOT NULL,
     field INTEGER NOT NULL,
     paragraph_index INTEGER NOT NULL,
     original_text TEXT NOT NULL,
     proposed_text TEXT NOT NULL,
     proposed_attachments_json TEXT NOT NULL,
     proposed_recipients_json TEXT NOT NULL,
     state INTEGER NOT NULL,
     origin INTEGER NOT NULL,
     ask INTEGER NOT NULL,
     base_revision INTEGER NOT NULL
   )`,
  `CREATE TABLE evidence (
     evidence_id TEXT PRIMARY KEY,
     draft_id TEXT NOT NULL,
     facet_key TEXT NOT NULL,
     status INTEGER NOT NULL,
     point TEXT NOT NULL,
     source_refs_json TEXT NOT NULL,
     pending_id TEXT,
     revision INTEGER NOT NULL,
     later_until TEXT,
     confirmed_at TEXT
   )`,
  `CREATE TABLE brand_fact (
     brand_fact_id TEXT PRIMARY KEY,
     draft_id TEXT NOT NULL,
     brand_id TEXT NOT NULL,
     text TEXT NOT NULL,
     pending_id TEXT,
     created_at TEXT NOT NULL
   )`,
  `CREATE TABLE suppression (
     brand_id TEXT NOT NULL,
     question_key TEXT NOT NULL,
     created_at TEXT NOT NULL,
     PRIMARY KEY (brand_id, question_key)
   )`,
  `CREATE TABLE receipt (
     client_mutation_id TEXT PRIMARY KEY,
     receipt_json TEXT NOT NULL
   )`,
  `CREATE TABLE segment (
     recording_id TEXT NOT NULL,
     idx INTEGER NOT NULL,
     device_id TEXT,
     start_ms INTEGER NOT NULL,
     end_ms INTEGER NOT NULL,
     local_digest TEXT NOT NULL,
     state INTEGER NOT NULL,
     attempts INTEGER NOT NULL,
     failure INTEGER,
     transcribed_at TEXT,
     PRIMARY KEY (recording_id, idx)
   )`,
  `CREATE TABLE transcription_job (
     recording_id TEXT PRIMARY KEY,
     device_id TEXT,
     started_at TEXT NOT NULL
   )`,
  // 舊的「每 workspace」每日配額表。上限已改成全域（DirectoryDO），這張表只留給既有 DO，
  // 不再讀寫；不刪表是因為舊租戶的資料庫不能靠「改舊遷移」升級（cloud/AGENTS.md §3）。
  `CREATE TABLE quota_day (
     day TEXT PRIMARY KEY,
     audio_ms INTEGER NOT NULL,
     tokens INTEGER NOT NULL
   )`,
];

const V2: readonly string[] = [
  `ALTER TABLE letter ADD COLUMN ownership_json TEXT NOT NULL DEFAULT '[]'`,
];

// v3：記住的詞（workspace 層級、只有詞本身，不含逐字稿正文）。
const V3: readonly string[] = [
  `CREATE TABLE pending_cleanup (
     resource TEXT NOT NULL,
     external_id TEXT NOT NULL,
     created_at TEXT NOT NULL,
     attempts INTEGER NOT NULL,
     stuck_at TEXT,
     PRIMARY KEY (resource, external_id)
   )`,
];

// v4：待查多一個「可確認」標記；舊資料一律 false（只能補答，不能直接確認）。
const V4: readonly string[] = [
  `ALTER TABLE pending ADD COLUMN confirmable INTEGER NOT NULL DEFAULT 0`,
];

// v5：待辦多一個給鎖定畫面用的短主題；舊租戶的既有待辦留空（手機顯示通用句）。
const V5: readonly string[] = [
  `ALTER TABLE todo ADD COLUMN reminder_title TEXT NOT NULL DEFAULT ''`,
];

// v6：登入世代（「登出所有裝置」＝這個帳號的世代 +1）。
// 固定一列：一個 DO 就是一個 workspace，不需要列舉。舊租戶從 0 起算，
// 所以升級後的第一次登出才開始撤銷，改版本身不會把現有登入一起登出。
const V6: readonly string[] = [
  `CREATE TABLE IF NOT EXISTS session_generation (
     id INTEGER PRIMARY KEY CHECK (id = 1),
     generation INTEGER NOT NULL
   )`,
  `INSERT OR IGNORE INTO session_generation (id, generation) VALUES (1, 0)`,
];

const MIGRATIONS: readonly Migration[] = [
  { version: 1, statements: V1 },
  { version: 2, statements: V2 },
  { version: 3, statements: V3 },
  { version: 4, statements: V4 },
  { version: 5, statements: V5 },
  { version: 6, statements: V6 },
];

/** 版本號存在自家的表，不用 `PRAGMA user_version`（DO SQLite 對它回 SQLITE_AUTH）。 */
function currentVersion(sql: SqlExecutor): number {
  try {
    const row = sql.exec("SELECT MAX(version) AS version FROM schema_migration").one();
    if (typeof row !== "object" || row === null) return 0;
    const value = (row as Record<string, unknown>)["version"];
    return typeof value === "number" ? value : 0;
  } catch {
    // 第一次啟動：還沒有版本表。
    return 0;
  }
}

/**
 * 冪等地把資料庫推到 `target` 版；每版逐句執行，版本號最後才寫入，
 * 中途失敗就維持舊版，下次啟動會重跑同一版（SQLite DDL 可重複執行）。
 */
export function migrate(sql: SqlExecutor, target: number = SCHEMA_VERSION): number {
  let version = currentVersion(sql);
  for (const migration of MIGRATIONS) {
    if (migration.version <= version || migration.version > target) continue;
    for (const statement of migration.statements) sql.exec(statement);
    sql.exec("INSERT INTO schema_migration (version) VALUES (?)", migration.version);
    version = migration.version;
  }
  return version;
}

export function migrationVersions(): readonly number[] {
  return MIGRATIONS.map((migration) => migration.version);
}
