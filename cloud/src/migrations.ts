/**
 * `WorkspaceDO` 的 SQLite 結構。任何改表都要新增一版遷移，不能直接改舊語句：
 * 部署後既有租戶的 DO 會帶著舊資料醒來，沒有遷移就等於資料壞掉（cloud/AGENTS.md §3）。
 *
 * 只存契約裡的結構化狀態：沒有原音、沒有逐字稿正文、沒有信件寄出狀態（T3 才會有）。
 */
export interface SqlCursor {
  readonly rowsWritten: number;
  toArray(): unknown[];
  one(): unknown;
}

export interface SqlExecutor {
  exec(query: string, ...bindings: (string | number | null)[]): SqlCursor;
}

export const SCHEMA_VERSION = 48;

interface Migration {
  readonly version: number;
  readonly statements: readonly MigrationStep[];
}

/**
 * 一般語句（要能重跑：DDL 一律帶 `IF NOT EXISTS`）或「補欄位」：
 * SQLite 的 `ALTER TABLE ... ADD COLUMN` 不能重跑，所以先查欄位在不在再執行。
 */
export type MigrationStep = string | { readonly sql: string; readonly addColumn: readonly [table: string, column: string] };

/** 品牌 id 的前綴；預設案 id 是「換前綴」（deal_ + 品牌 id 的尾碼），尾碼長度不變才不會撞到 DealId 上限。 */
const BRAND_PREFIX_LENGTH = "brand_".length;

function addColumn(table: string, column: string, sql: string): readonly MigrationStep[] {
  return [{ sql, addColumn: [table, column] }];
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

// v7：案子（deal）。同一品牌可以有多個案子，事實、待辦、草稿都靠 deal_id 歸屬。
// 既有資料：每個已有資料的品牌自動建一個預設案子，短名稱用品牌鍵（雲端沒有品牌名），
// 舊事實、待辦、草稿全部歸進去並標「已確認」（assignment_status = 2，見 deal.proto）。
// 新欄位都允許 NULL／預設值：舊版手機讀到的欄位一個都沒少。
const V7: readonly MigrationStep[] = [
  `CREATE TABLE IF NOT EXISTS deal (
     deal_id TEXT PRIMARY KEY,
     brand_id TEXT NOT NULL,
     short_name TEXT NOT NULL,
     revision INTEGER NOT NULL,
     created_at TEXT NOT NULL,
     updated_at TEXT NOT NULL
   )`,
  `CREATE INDEX IF NOT EXISTS deal_brand ON deal (brand_id)`,
  // 回執多記「這是哪個操作寫的」：同一個 client_mutation_id 換端點重用時要拒絕，
  // 不能把信稿的回執當成歸案的回執回給手機（replayReceipt）。舊回執留 NULL。
  ...addColumn("receipt", "operation", "ALTER TABLE receipt ADD COLUMN operation TEXT"),
  ...addColumn("draft", "deal_id", "ALTER TABLE draft ADD COLUMN deal_id TEXT"),
  ...addColumn("draft", "assignment_status", "ALTER TABLE draft ADD COLUMN assignment_status INTEGER NOT NULL DEFAULT 0"),
  ...addColumn("draft", "assignment_source", "ALTER TABLE draft ADD COLUMN assignment_source INTEGER NOT NULL DEFAULT 0"),
  ...addColumn("draft", "suggested_short_name", "ALTER TABLE draft ADD COLUMN suggested_short_name TEXT"),
  ...addColumn("todo", "deal_id", "ALTER TABLE todo ADD COLUMN deal_id TEXT"),
  ...addColumn("brand_fact", "deal_id", "ALTER TABLE brand_fact ADD COLUMN deal_id TEXT"),
  // 預設案的 id 用「換前綴」而不是再拼一次 brand_id：尾碼上限 160 字，
  // 照 ids.ts 的 draftIdFor 慣例，合法的長 brand_id 才不會生出超長 id。
  `INSERT OR IGNORE INTO deal (deal_id, brand_id, short_name, revision, created_at, updated_at)
   SELECT 'deal_' || substr(brand_id, ${BRAND_PREFIX_LENGTH + 1}), brand_id, brand_id, 1,
          strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), strftime('%Y-%m-%dT%H:%M:%fZ', 'now')
   FROM draft GROUP BY brand_id`,
  // 只補沒有案的列：中斷重跑時已經搬過的不會被搬回去。
  `UPDATE draft SET deal_id = 'deal_' || substr(brand_id, ${BRAND_PREFIX_LENGTH + 1}), assignment_status = 2 WHERE deal_id IS NULL`,
  `UPDATE todo SET deal_id = (SELECT deal_id FROM draft WHERE draft.draft_id = todo.draft_id) WHERE deal_id IS NULL`,
  `UPDATE brand_fact SET deal_id = (SELECT deal_id FROM draft WHERE draft.draft_id = brand_fact.draft_id) WHERE deal_id IS NULL`,
  `CREATE INDEX IF NOT EXISTS draft_deal ON draft (deal_id)`,
  `CREATE INDEX IF NOT EXISTS todo_deal ON todo (deal_id)`,
  `CREATE INDEX IF NOT EXISTS brand_fact_deal ON brand_fact (deal_id)`,
];

// v8：Gmail 連接（一個 workspace 一個帳號）。只存狀態與密文，沒有信件內容；
// refresh／access 權杖以 GMAIL_TOKEN_ENCRYPTION_KEY 加密，這個資料庫裡看不到明文。
const V8: readonly MigrationStep[] = [
  `CREATE TABLE IF NOT EXISTS gmail_connection (
     workspace_id TEXT PRIMARY KEY,
     state INTEGER NOT NULL,
     google_account_email TEXT NOT NULL,
     scopes_json TEXT NOT NULL,
     connected_at TEXT NOT NULL,
     refresh_token_sealed TEXT,
     access_token_sealed TEXT,
     access_token_expires_at TEXT,
     client_mutation_id TEXT NOT NULL
   )`,
];

// v9：品牌身分（brand）。雲端從來沒存過品牌名，只有 `brand_<錄音>` 這個儲存鍵，
// 所以升級只給每個既有的品牌鍵一個品牌，顯示名稱一律「未命名品牌」，等業務改名；
// 同名也不自動合併（那是業務的決定）。既有的草稿一律標「已確認」：它們本來就有家，
// 不是系統猜的（跟 v7 的既有草稿一樣）。新欄位都允許 NULL／預設值，舊版手機一個都沒少。
const V9: readonly MigrationStep[] = [
  `CREATE TABLE IF NOT EXISTS brand (
     brand_id TEXT PRIMARY KEY,
     display_name TEXT NOT NULL,
     revision INTEGER NOT NULL,
     created_at TEXT NOT NULL,
     updated_at TEXT NOT NULL
   )`,
  ...addColumn("draft", "brand_assignment_status", "ALTER TABLE draft ADD COLUMN brand_assignment_status INTEGER NOT NULL DEFAULT 0"),
  ...addColumn("draft", "brand_assignment_source", "ALTER TABLE draft ADD COLUMN brand_assignment_source INTEGER NOT NULL DEFAULT 0"),
  ...addColumn("draft", "suggested_brand_name", "ALTER TABLE draft ADD COLUMN suggested_brand_name TEXT"),
  // 草稿、案子、事實上的品牌鍵都算：只出現在案子或事實上的品牌也要有名字可顯示。
  `INSERT OR IGNORE INTO brand (brand_id, display_name, revision, created_at, updated_at)
   SELECT brand_id, '未命名品牌', 1, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'), strftime('%Y-%m-%dT%H:%M:%fZ', 'now')
   FROM (SELECT brand_id FROM draft UNION SELECT brand_id FROM deal UNION SELECT brand_id FROM brand_fact)`,
  // 只補沒標過的列：中斷重跑不會把已經分過品牌的草稿改回去。
  `UPDATE draft SET brand_assignment_status = 2 WHERE brand_assignment_status = 0`,
];

// v10：同一個動作的「處理中」記號（票 #164）。
// 一段「先查回執 → 叫模型／扣額度 → 寫回執」的窗口裡，第二筆同名請求以前會再做一次；
// 現在先原子搶下這一列，第二筆看到它就什麼都不做、回可重試的「處理中」。
// 完成的結果留在 result_json，同一個 id 重放直接拿回那一次的回應，不再叫模型。
// 沒有完成結果且超過有效期的列＝上一次請求死在半路，下一個同名請求接手做完（不會永久卡住）。
// 這張表只留 24 小時（每次搶記號時順手清掉更舊的），長期來源仍是各自的回執與草稿表。
const V10: readonly MigrationStep[] = [
  `CREATE TABLE IF NOT EXISTS mutation_claim (
     claim_key TEXT PRIMARY KEY,
     operation TEXT NOT NULL,
     entity_id TEXT NOT NULL,
     claimed_at TEXT NOT NULL,
     result_json TEXT
   )`,
  `CREATE INDEX IF NOT EXISTS mutation_claim_claimed_at ON mutation_claim (claimed_at)`,
];

// v11：案情事實分「已確認」與「客戶希望」（票 #58）。
// 舊資料沒有新欄位時一律當已確認：既有事實都已經過人確認歸案（v7 的既定語意），
// confirmed_at 回填成建立的時間，版本從 1 起算；source 留空（舊事實沒有會議來源）。
// 新欄位都有安全的預設值，舊版手機讀到的欄位一個都沒少。
const V11: readonly MigrationStep[] = [
  ...addColumn("brand_fact", "state", "ALTER TABLE brand_fact ADD COLUMN state INTEGER NOT NULL DEFAULT 1"),
  ...addColumn("brand_fact", "revision", "ALTER TABLE brand_fact ADD COLUMN revision INTEGER NOT NULL DEFAULT 1"),
  ...addColumn("brand_fact", "confirmed_at", "ALTER TABLE brand_fact ADD COLUMN confirmed_at TEXT"),
  ...addColumn("brand_fact", "later_until", "ALTER TABLE brand_fact ADD COLUMN later_until TEXT"),
  ...addColumn("brand_fact", "source_json", "ALTER TABLE brand_fact ADD COLUMN source_json TEXT"),
  `UPDATE brand_fact SET confirmed_at = created_at WHERE confirmed_at IS NULL`,
];

// v12：更新狀況（票 #222）的建議。只存建議內容與每項最多 60 字原句引用，不存輸入全文；
// 未處理的建議 30 天後由 alarm 直接刪除，不等下一次有人打開案子。舊資料一列都不動。
const V12: readonly MigrationStep[] = [
  `CREATE TABLE IF NOT EXISTS deal_update_suggestion (
     suggestion_id TEXT PRIMARY KEY,
     client_mutation_id TEXT NOT NULL UNIQUE,
     deal_id TEXT NOT NULL,
     status INTEGER NOT NULL,
     source INTEGER NOT NULL,
     items_json TEXT NOT NULL,
     created_at TEXT NOT NULL,
     expires_at TEXT NOT NULL
   )`,
  `CREATE INDEX IF NOT EXISTS deal_update_suggestion_deal ON deal_update_suggestion (deal_id)`,
  `CREATE INDEX IF NOT EXISTS deal_update_suggestion_expires ON deal_update_suggestion (expires_at)`,
];

// v13：按完成套用（票 #223）。建議記下套用後的逐項結果供新編號重按時原樣回傳；
// 待辦記下「被哪份建議、哪句原句、何時收掉」的來源（業務自己按完成留空）；
// 案情記下取代時間供下一場草稿排序，讓很久以前被取代的案情回到最新。舊資料一列都不動。
const V13: readonly MigrationStep[] = [
  ...addColumn("deal_update_suggestion", "apply_result_json", "ALTER TABLE deal_update_suggestion ADD COLUMN apply_result_json TEXT"),
  ...addColumn("todo", "close_source_json", "ALTER TABLE todo ADD COLUMN close_source_json TEXT"),
  ...addColumn("brand_fact", "updated_at", "ALTER TABLE brand_fact ADD COLUMN updated_at TEXT"),
];

// v14：單獨建立的品牌（票 #246）沒有會議或案子時也要列得出來。以前靠 display_name
// 不是「未命名品牌」判斷是不是真的品牌；業務自己取同名時就分不出來。明確建立或改名的
// 品牌記 listed = 1，草稿自動產生的備用品牌維持 0（只有真的被確認或掛上案子才列入）。
const V14: readonly MigrationStep[] = [
  ...addColumn("brand", "listed", "ALTER TABLE brand ADD COLUMN listed INTEGER NOT NULL DEFAULT 0"),
];

// v15：待辦刪除原因與刪除時間（票 #280）。原因只在使用者點膠囊時寫入，
// 刪除時間供會後草稿與更新狀況挑最近 10 筆「以後別推這類」；舊資料一列都不動。
const V15: readonly MigrationStep[] = [
  ...addColumn("todo", "removed_at", "ALTER TABLE todo ADD COLUMN removed_at TEXT"),
];

// v16：會後草稿的詞彙建議（票 #304）。只存那份草稿建議的詞（最多 3 筆），不存手機詞表；
// 舊草稿沒有這一欄＝沒有建議，手機不顯示卡片。
const V16: readonly MigrationStep[] = [
  ...addColumn("draft", "terminology_suggestions_json", "ALTER TABLE draft ADD COLUMN terminology_suggestions_json TEXT"),
];

// v17：聯絡人上雲（票 #291）。只存品牌、稱呼、Email 與職稱；電話、LINE、公司、統編
// 與名片刻意沒有欄位。active email 的部分唯一索引供同帳號唯一檢查與日後 Gmail 查信。
const V17: readonly string[] = [
  `CREATE TABLE IF NOT EXISTS contact (
     contact_id TEXT PRIMARY KEY,
     name TEXT NOT NULL,
     email TEXT NOT NULL,
     email_norm TEXT NOT NULL,
     title TEXT NOT NULL,
     revision INTEGER NOT NULL,
     state INTEGER NOT NULL,
     created_at TEXT NOT NULL,
     updated_at TEXT NOT NULL,
     deleted_at TEXT
   )`,
  `CREATE TABLE IF NOT EXISTS contact_brand (
     contact_id TEXT NOT NULL,
     brand_id TEXT NOT NULL,
     PRIMARY KEY (contact_id, brand_id)
   )`,
  `CREATE INDEX IF NOT EXISTS contact_brand_brand ON contact_brand (brand_id)`,
  `CREATE UNIQUE INDEX IF NOT EXISTS contact_active_email ON contact (email_norm) WHERE state = 1 AND email_norm <> ''`,
];

/**
 * v7 建預設案時把品牌代碼填成名稱；只改還等於代碼的那幾筆（改過名的不動），版本加一讓手機拿到。
 * 不動 updated_at：品牌清單照最近更新排序，資料升級不算有更新。
 */
const V18: readonly string[] = [
  `UPDATE deal SET short_name = '未命名商機', revision = revision + 1
   WHERE short_name = brand_id`,
];

// v19：商機階段與只增不改的階段紀錄（票 #395）。舊商機變潛在（欄位預設值），不補假紀錄，
// 也不動 revision 與 updated_at：品牌清單照最近更新排序，資料升級不算有更新。
const V19: readonly MigrationStep[] = [
  ...addColumn("deal", "stage", "ALTER TABLE deal ADD COLUMN stage INTEGER NOT NULL DEFAULT 1"),
  `CREATE TABLE IF NOT EXISTS deal_stage_change (
     deal_id TEXT NOT NULL,
     from_stage INTEGER NOT NULL,
     to_stage INTEGER NOT NULL,
     changed_at TEXT NOT NULL,
     actor INTEGER NOT NULL
   )`,
  `CREATE INDEX IF NOT EXISTS deal_stage_change_deal ON deal_stage_change (deal_id)`,
];

// v20：往來紀錄、品牌備註、草稿的開始時間（票 #396）。舊資料不補假紀錄，
// 也不動 revision 與 updated_at；舊草稿沒有開始時間，讀的時候用建立時間。
const V20: readonly MigrationStep[] = [
  ...addColumn("deal", "notes_revision", "ALTER TABLE deal ADD COLUMN notes_revision INTEGER NOT NULL DEFAULT 0"),
  ...addColumn("brand", "note", "ALTER TABLE brand ADD COLUMN note TEXT NOT NULL DEFAULT ''"),
  ...addColumn("draft", "started_at", "ALTER TABLE draft ADD COLUMN started_at TEXT"),
  `CREATE TABLE IF NOT EXISTS deal_note (
     note_id TEXT PRIMARY KEY,
     deal_id TEXT NOT NULL,
     text TEXT NOT NULL,
     occurred_on TEXT NOT NULL,
     revision INTEGER NOT NULL,
     created_at TEXT NOT NULL,
     updated_at TEXT NOT NULL
   )`,
  `CREATE INDEX IF NOT EXISTS deal_note_deal ON deal_note (deal_id)`,
];

// v21：私人通話的刪除記號（票 #415）。只有編號與時間、沒有任何內容；
// deleted_at 空＝撤銷先到、刪除不執行。
const V21: readonly MigrationStep[] = [
  `CREATE TABLE IF NOT EXISTS private_deletion (
     deletion_id TEXT PRIMARY KEY,
     recording_id TEXT NOT NULL,
     deleted_at TEXT,
     revoked_at TEXT
   )`,
  `CREATE INDEX IF NOT EXISTS private_deletion_recording ON private_deletion (recording_id)`,
];

// v22（票 #412）：待查記下是確認還是打字答的（升級前答好的留 0）；預期成交日與清除過的依據句子。
const V22: readonly MigrationStep[] = [
  `CREATE TABLE IF NOT EXISTS deal_expected_close (
     deal_id TEXT PRIMARY KEY,
     date TEXT,
     origin INTEGER NOT NULL,
     basis_suggestion_id TEXT,
     basis_quote TEXT,
     basis_at TEXT,
     revision INTEGER NOT NULL,
     previous_json TEXT
   )`,
  `CREATE TABLE IF NOT EXISTS deal_close_dismissed (
     deal_id TEXT NOT NULL,
     quote_hash TEXT NOT NULL,
     PRIMARY KEY (deal_id, quote_hash)
   )`,
  {
    addColumn: ["pending", "answered_with"],
    sql: "ALTER TABLE pending ADD COLUMN answered_with INTEGER NOT NULL DEFAULT 0",
  },
];

// v23：會後草稿估的成交日按場次存（票 #412 第二段）；`seq` 讓「你動手之後才估的」分得出先後。
const V23: readonly MigrationStep[] = [
  `CREATE TABLE IF NOT EXISTS draft_close_estimate (
     draft_id TEXT PRIMARY KEY,
     seq INTEGER NOT NULL,
     date TEXT NOT NULL,
     quote TEXT NOT NULL,
     quote_hash TEXT NOT NULL,
     occurred_at TEXT NOT NULL,
     expires_at TEXT NOT NULL,
     created_at TEXT NOT NULL,
     closed_deal_id TEXT
   )`,
  ...addColumn("deal_expected_close", "set_seq", "ALTER TABLE deal_expected_close ADD COLUMN set_seq INTEGER NOT NULL DEFAULT 0"),
  ...addColumn("deal_expected_close", "basis_draft_id", "ALTER TABLE deal_expected_close ADD COLUMN basis_draft_id TEXT"),
  ...addColumn("deal_expected_close", "basis_expires_at", "ALTER TABLE deal_expected_close ADD COLUMN basis_expires_at TEXT"),
];

// v24（票 #413）：推進清單你勾的與填的，逐項帶版本；整個商機另記版本與忽略過的階段建議。
const V24: readonly MigrationStep[] = [
  `CREATE TABLE IF NOT EXISTS deal_progress (
     deal_id TEXT NOT NULL,
     item_id TEXT NOT NULL,
     done INTEGER NOT NULL,
     note TEXT NOT NULL,
     value_json TEXT,
     revision INTEGER NOT NULL,
     recorded_at TEXT NOT NULL,
     PRIMARY KEY (deal_id, item_id)
   )`,
  `CREATE TABLE IF NOT EXISTS deal_progress_state (
     deal_id TEXT PRIMARY KEY,
     revision INTEGER NOT NULL,
     dismissed_json TEXT NOT NULL
   )`,
];

/** 會後草稿建議勾推進清單（票 #413）：一場同一項一筆。 */
const V25: readonly MigrationStep[] = [
  `CREATE TABLE IF NOT EXISTS draft_progress_candidate (
     draft_id TEXT NOT NULL,
     item_id TEXT NOT NULL,
     value_json TEXT,
     quote TEXT NOT NULL,
     occurred_at TEXT NOT NULL,
     expires_at TEXT NOT NULL,
     state INTEGER NOT NULL,
     previous_json TEXT,
     confirmed_revision INTEGER NOT NULL,
     PRIMARY KEY (draft_id, item_id)
   )`,
];

/** 首頁「今天先追」（票 #431）：排程狀態一列，今天整理出的最多 3 張。 */
const V26: readonly MigrationStep[] = [
  `CREATE TABLE IF NOT EXISTS morning_brief_run (
     id INTEGER PRIMARY KEY CHECK (id = 1),
     day TEXT NOT NULL,
     attempts INTEGER NOT NULL,
     next_at INTEGER NOT NULL
   )`,
  `CREATE TABLE IF NOT EXISTS morning_brief_item (
     item_id TEXT PRIMARY KEY,
     day TEXT NOT NULL,
     rank INTEGER NOT NULL,
     deal_id TEXT NOT NULL,
     reason TEXT NOT NULL,
     next_step TEXT NOT NULL,
     todo_id TEXT NOT NULL,
     basis_json TEXT NOT NULL,
     state TEXT NOT NULL
   )`,
  // 哪些移除紀錄是「今天先追」產生的：文字是模型寫的，標私人時要能跟著刪。
  `CREATE TABLE IF NOT EXISTS morning_brief_removed (todo_id TEXT PRIMARY KEY)`,
];

/** 背景讀信（票 #433）：讀到哪裡、讀過哪幾封（只有編號）、記成往來的、等使用者選品牌的。 */
const V27: readonly MigrationStep[] = [
  `CREATE TABLE IF NOT EXISTS mail_sync (
     id INTEGER PRIMARY KEY CHECK (id = 1),
     cursor_ms INTEGER NOT NULL,
     from_ms INTEGER NOT NULL,
     to_ms INTEGER NOT NULL,
     page_token TEXT NOT NULL,
     next_at INTEGER NOT NULL,
     quiet_before_ms INTEGER NOT NULL
   )`,
  `CREATE TABLE IF NOT EXISTS mail_seen (message_id TEXT PRIMARY KEY, received_ms INTEGER NOT NULL)`,
  `CREATE TABLE IF NOT EXISTS mail_record (
     message_id TEXT PRIMARY KEY,
     brand_id TEXT NOT NULL,
     deal_id TEXT NOT NULL,
     sender_email TEXT NOT NULL,
     sender_name TEXT NOT NULL,
     received_ms INTEGER NOT NULL,
     day TEXT NOT NULL,
     excerpt TEXT NOT NULL
   )`,
  `CREATE INDEX IF NOT EXISTS mail_record_deal ON mail_record (deal_id)`,
  `CREATE TABLE IF NOT EXISTS mail_pending (
     message_id TEXT PRIMARY KEY,
     sender_email TEXT NOT NULL,
     sender_name TEXT NOT NULL,
     received_ms INTEGER NOT NULL,
     day TEXT NOT NULL,
     excerpt TEXT NOT NULL,
     brand_ids_json TEXT NOT NULL
   )`,
];

/** 票 #433 第二段：兩步分開（先列編號進待處理清單、再逐封處理）、兩圈讀信進度、寄過信的人／串、模型判斷結果。 */
const V28: readonly MigrationStep[] = [
  { addColumn: ["mail_sync", "failures"], sql: "ALTER TABLE mail_sync ADD COLUMN failures INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["mail_sync", "early_cursor_ms"], sql: "ALTER TABLE mail_sync ADD COLUMN early_cursor_ms INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["mail_sync", "sent_cursor_ms"], sql: "ALTER TABLE mail_sync ADD COLUMN sent_cursor_ms INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["mail_sync", "sent_from_ms"], sql: "ALTER TABLE mail_sync ADD COLUMN sent_from_ms INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["mail_sync", "sent_to_ms"], sql: "ALTER TABLE mail_sync ADD COLUMN sent_to_ms INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["mail_sync", "sent_page_token"], sql: "ALTER TABLE mail_sync ADD COLUMN sent_page_token TEXT NOT NULL DEFAULT ''" },
  { addColumn: ["mail_sync", "next_slot_at"], sql: "ALTER TABLE mail_sync ADD COLUMN next_slot_at INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["mail_record", "waiting"], sql: "ALTER TABLE mail_record ADD COLUMN waiting INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["mail_record", "thread_id"], sql: "ALTER TABLE mail_record ADD COLUMN thread_id TEXT NOT NULL DEFAULT ''" },
  { addColumn: ["mail_record", "summary"], sql: "ALTER TABLE mail_record ADD COLUMN summary TEXT NOT NULL DEFAULT ''" },
  `CREATE INDEX IF NOT EXISTS mail_record_thread ON mail_record (thread_id)`,
  { addColumn: ["mail_pending", "kind"], sql: "ALTER TABLE mail_pending ADD COLUMN kind TEXT NOT NULL DEFAULT 'ambiguous'" },
  { addColumn: ["mail_pending", "thread_id"], sql: "ALTER TABLE mail_pending ADD COLUMN thread_id TEXT NOT NULL DEFAULT ''" },
  { addColumn: ["mail_pending", "summary"], sql: "ALTER TABLE mail_pending ADD COLUMN summary TEXT NOT NULL DEFAULT ''" },
  { addColumn: ["mail_pending", "waiting"], sql: "ALTER TABLE mail_pending ADD COLUMN waiting INTEGER NOT NULL DEFAULT 0" },
  `CREATE TABLE IF NOT EXISTS mail_known_sender (
     email TEXT PRIMARY KEY,
     name TEXT NOT NULL DEFAULT '',
     seen_ms INTEGER NOT NULL
   )`,
  `CREATE TABLE IF NOT EXISTS mail_sent_thread (
     thread_id TEXT PRIMARY KEY,
     last_sent_ms INTEGER NOT NULL
   )`,
  // 待處理清單：只存編號、哪種信、討論串、早報前旗標、試過幾次、下次時間；不存寄件人與內容。
  `CREATE TABLE IF NOT EXISTS mail_queue (
     message_id TEXT NOT NULL,
     kind TEXT NOT NULL,
     thread_id TEXT NOT NULL DEFAULT '',
     scan_all INTEGER NOT NULL DEFAULT 0,
     attempts INTEGER NOT NULL DEFAULT 0,
     next_at INTEGER NOT NULL DEFAULT 0,
     enqueued_ms INTEGER NOT NULL,
     PRIMARY KEY (message_id, kind)
   )`,
  `CREATE INDEX IF NOT EXISTS mail_queue_next ON mail_queue (next_at, kind)`,
];

/** 票 #433 PR 2：待處理清單補記信件收到時間（整數毫秒，不含寄件人或內容），供「寄過信但沒存聯絡人」滿 3 天放棄用。 */
const V29: readonly MigrationStep[] = [
  { addColumn: ["mail_queue", "received_ms"], sql: "ALTER TABLE mail_queue ADD COLUMN received_ms INTEGER NOT NULL DEFAULT 0" },
];

/** 匯入名單的「近期有機會」建議、移除原因與早報隔離表（票 #444；不改動舊的 deal／todo 表結構）。 */
const V30: readonly MigrationStep[] = [
  `CREATE TABLE IF NOT EXISTS imported_deal (
     deal_id TEXT PRIMARY KEY,
     imported_at TEXT NOT NULL
   )`,
  `CREATE TABLE IF NOT EXISTS imported_todo (
     todo_id TEXT PRIMARY KEY
   )`,
  `CREATE TABLE IF NOT EXISTS import_opportunity_batch (
     batch_id TEXT PRIMARY KEY,
     created_at TEXT NOT NULL
   )`,
  `CREATE TABLE IF NOT EXISTS import_opportunity (
     opportunity_id TEXT PRIMARY KEY,
     batch_id TEXT NOT NULL,
     deal_id TEXT NOT NULL,
     brand_id TEXT NOT NULL,
     rank INTEGER NOT NULL,
     suggested_stage INTEGER NOT NULL,
     next_step TEXT NOT NULL,
     due_date TEXT NOT NULL,
     quote TEXT NOT NULL,
     state TEXT NOT NULL,
     snoozed_until_day TEXT NOT NULL,
     created_at TEXT NOT NULL,
     expires_at TEXT NOT NULL
   )`,
  `CREATE INDEX IF NOT EXISTS import_opportunity_deal ON import_opportunity (deal_id)`,
  `CREATE INDEX IF NOT EXISTS import_opportunity_expires ON import_opportunity (expires_at)`,
  // 移除建議的紀錄與原因獨立存放：不算使用者動過商機、不擋整批復原，且不跟著 7 天建議過期刪掉。
  `CREATE TABLE IF NOT EXISTS import_opportunity_removed (
     opportunity_id TEXT PRIMARY KEY,
     deal_id TEXT NOT NULL,
     text TEXT NOT NULL,
     removal_reason INTEGER,
     removed_at TEXT NOT NULL
   )`,
  `CREATE INDEX IF NOT EXISTS import_opportunity_removed_deal ON import_opportunity_removed (deal_id)`,
];

/** 票 #433 PR 3：授權過期刪資料計時、單次提醒記號，與陌生寄件人記住選擇。 */
const V31: readonly MigrationStep[] = [
  { addColumn: ["gmail_connection", "expired_at_ms"], sql: "ALTER TABLE gmail_connection ADD COLUMN expired_at_ms INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["gmail_connection", "expiry_reminded_ms"], sql: "ALTER TABLE gmail_connection ADD COLUMN expiry_reminded_ms INTEGER NOT NULL DEFAULT 0" },
  `CREATE TABLE IF NOT EXISTS mail_sender_choice (
     email TEXT PRIMARY KEY,
     choice TEXT NOT NULL,
     brand_id TEXT NOT NULL DEFAULT '',
     chosen_ms INTEGER NOT NULL
   )`,
];
/** 票 #434：幫我盯著（watch_rule）。條件成立由程式算，不為了盯而定時叫模型。 */
const V32: readonly MigrationStep[] = [
  `CREATE TABLE IF NOT EXISTS watch_rule (watch_id TEXT PRIMARY KEY, brand_id TEXT NOT NULL, deal_id TEXT NOT NULL DEFAULT '', kind INTEGER NOT NULL, state INTEGER NOT NULL, quiet_days INTEGER NOT NULL DEFAULT 0, target_date TEXT NOT NULL DEFAULT '', time_of_day TEXT NOT NULL DEFAULT '', contact_label TEXT NOT NULL DEFAULT '', contact_id TEXT NOT NULL DEFAULT '', any_sender INTEGER NOT NULL DEFAULT 0, reminder_text TEXT NOT NULL DEFAULT '', expires_on TEXT NOT NULL, revision INTEGER NOT NULL, created_at TEXT NOT NULL, updated_at TEXT NOT NULL, triggered_at_ms INTEGER NOT NULL DEFAULT 0, trigger_title TEXT NOT NULL DEFAULT '', trigger_body TEXT NOT NULL DEFAULT '', trigger_mail_id TEXT NOT NULL DEFAULT '', fallback_from_mail INTEGER NOT NULL DEFAULT 0, moved_to_morning INTEGER NOT NULL DEFAULT 0, settled_day TEXT NOT NULL DEFAULT '', previous_json TEXT NOT NULL DEFAULT '')`,
  `CREATE INDEX IF NOT EXISTS watch_rule_state ON watch_rule (state)`,
  `CREATE INDEX IF NOT EXISTS watch_rule_brand ON watch_rule (brand_id)`,
  `CREATE INDEX IF NOT EXISTS watch_rule_deal ON watch_rule (deal_id)`,
];
/** 票 #473（V33）：自動跟進只看真正回過我信的人。 */
const V33: readonly MigrationStep[] = [
  // 舊版沒有寄出收件人／回信資格表：清掉舊 mail_seen 並重列寄件備份，才接得住升級後的首封回信。
  `DELETE FROM mail_seen`,
  `UPDATE mail_sync SET sent_cursor_ms = 0, sent_from_ms = 0, sent_to_ms = 0, sent_page_token = '', failures = 0, next_at = 0, next_slot_at = 0`,
  { addColumn: ["mail_record", "pre_upgrade"], sql: "ALTER TABLE mail_record ADD COLUMN pre_upgrade INTEGER NOT NULL DEFAULT 0" },
  `UPDATE mail_record SET pre_upgrade = 1`,
  `CREATE TABLE IF NOT EXISTS mail_sent_recipient (sent_message_id TEXT NOT NULL, thread_id TEXT NOT NULL, recipient_email TEXT NOT NULL, sent_ms INTEGER NOT NULL, PRIMARY KEY (sent_message_id, recipient_email))`,
  `CREATE INDEX IF NOT EXISTS mail_sent_recipient_thread ON mail_sent_recipient (thread_id, recipient_email)`,
  `CREATE INDEX IF NOT EXISTS mail_sent_recipient_email ON mail_sent_recipient (recipient_email, sent_ms)`,
  `CREATE TABLE IF NOT EXISTS mail_replied_sender (email TEXT PRIMARY KEY, first_reply_ms INTEGER NOT NULL, first_reply_message_id TEXT NOT NULL, sent_message_id TEXT NOT NULL, thread_id TEXT NOT NULL)`,
  `CREATE TABLE IF NOT EXISTS mail_unverified (message_id TEXT PRIMARY KEY, thread_id TEXT NOT NULL, sender_email TEXT NOT NULL DEFAULT '', received_ms INTEGER NOT NULL, last_round INTEGER NOT NULL DEFAULT 0)`,
  `CREATE INDEX IF NOT EXISTS mail_unverified_received ON mail_unverified (received_ms)`,
  `CREATE INDEX IF NOT EXISTS mail_unverified_sender ON mail_unverified (sender_email)`,
  `CREATE TABLE IF NOT EXISTS mail_backfill_state (id INTEGER PRIMARY KEY CHECK (id = 1), round INTEGER NOT NULL DEFAULT 0)`,
];

/** 票 #474（V34）：客戶回信後輪到誰跟進的約定日與下一步（只存短句，不存信件全文）。 */
const V34: readonly MigrationStep[] = [
  { addColumn: ["todo", "done_ms"], sql: "ALTER TABLE todo ADD COLUMN done_ms INTEGER NOT NULL DEFAULT 0" },
  `CREATE TABLE IF NOT EXISTS mail_followup (deal_id TEXT PRIMARY KEY, brand_id TEXT NOT NULL, thread_id TEXT NOT NULL DEFAULT '', source_message_id TEXT NOT NULL, source_ms INTEGER NOT NULL, action TEXT NOT NULL, due_date TEXT NOT NULL, next_step TEXT NOT NULL, basis TEXT NOT NULL, updated_ms INTEGER NOT NULL, context_hash TEXT NOT NULL DEFAULT '', sources_json TEXT NOT NULL DEFAULT '[]')`,
  `CREATE TABLE IF NOT EXISTS followup_eval_state (deal_id TEXT PRIMARY KEY, brand_id TEXT NOT NULL, context_hash TEXT NOT NULL, updated_ms INTEGER NOT NULL)`,
];

import { V35 } from "./migrationV35";
import { V36 } from "./migrationV36";
import { V37 } from "./migrationV37";
import { V38 } from "./migrationV38";
import { V39 } from "./migrationV39"; import { V40 } from "./migrationV40"; import { V41 } from "./migrationV41"; import { V42 } from "./migrationV42"; import { V43 } from "./migrationV43"; import { V44 } from "./migrationV44"; import { V45 } from "./migrationV45"; import { V46 } from "./migrationV46"; import { V47 } from "./migrationV47"; import { V48 } from "./migrationV48";

const MIGRATIONS: readonly Migration[] = [
  { version: 1, statements: V1 },
  { version: 2, statements: V2 },
  { version: 3, statements: V3 },
  { version: 4, statements: V4 },
  { version: 5, statements: V5 },
  { version: 6, statements: V6 },
  { version: 7, statements: V7 },
  { version: 8, statements: V8 },
  { version: 9, statements: V9 },
  { version: 10, statements: V10 },
  { version: 11, statements: V11 },
  { version: 12, statements: V12 },
  { version: 13, statements: V13 },
  { version: 14, statements: V14 },
  { version: 15, statements: V15 },
  { version: 16, statements: V16 },
  { version: 17, statements: V17 },
  { version: 18, statements: V18 },
  { version: 19, statements: V19 },
  { version: 20, statements: V20 },
  { version: 21, statements: V21 },
  { version: 22, statements: V22 },
  { version: 23, statements: V23 },
  { version: 24, statements: V24 },
  { version: 25, statements: V25 },
  { version: 26, statements: V26 },
  { version: 27, statements: V27 },
  { version: 28, statements: V28 },
  { version: 29, statements: V29 },
  { version: 30, statements: V30 },
  { version: 31, statements: V31 },
  { version: 32, statements: V32 },
  { version: 33, statements: V33 },
  { version: 34, statements: V34 },
  { version: 35, statements: V35 },
  { version: 36, statements: V36 },
  { version: 37, statements: V37 },
  { version: 38, statements: V38 },
  { version: 39, statements: V39 },
  { version: 40, statements: V40 },
  { version: 41, statements: V41 },
  { version: 42, statements: V42 }, { version: 43, statements: V43 }, { version: 44, statements: V44 }, { version: 45, statements: V45 }, { version: 46, statements: V46 }, { version: 47, statements: V47 }, { version: 48, statements: V48 },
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
 * 冪等地把資料庫推到 `target` 版：每版逐句執行，版本號最後才寫入。
 *
 * DDL 全部帶 `IF NOT EXISTS`、`ADD COLUMN` 先查欄位，所以「已套用但版本號沒落帳」
 * （中斷在最後一步）重跑也會收斂，不會因表已存在而永久醒不來。整版原子性由呼叫端
 * 的 `transactionSync` 包住（DO 內不允許 SQL 的 BEGIN／COMMIT）。
 */
export function migrate(sql: SqlExecutor, target: number = SCHEMA_VERSION): number {
  let version = currentVersion(sql);
  for (const migration of MIGRATIONS) {
    if (migration.version <= version || migration.version > target) continue;
    for (const step of migration.statements) {
      if (typeof step === "string") {
        sql.exec(step);
        continue;
      }
      if (!hasColumn(sql, step.addColumn[0], step.addColumn[1])) sql.exec(step.sql);
    }
    sql.exec("INSERT INTO schema_migration (version) VALUES (?)", migration.version);
    version = migration.version;
  }
  return version;
}

/** 欄位在不在：拿 `pragma_table_info` 的結果，不靠字串比對 CREATE TABLE 的 SQL。 */
function hasColumn(sql: SqlExecutor, table: string, column: string): boolean {
  const rows = sql.exec("SELECT name FROM pragma_table_info(?) WHERE name = ?", table, column).toArray();
  return rows.length > 0;
}

export function migrationVersions(): readonly number[] {
  return MIGRATIONS.map((migration) => migration.version);
}
