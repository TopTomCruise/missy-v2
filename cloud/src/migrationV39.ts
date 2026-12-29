import type { MigrationStep } from "./migrations";

/** 票 #509：會後直接記到商機的推進、階段與預期成交日；事實表＋單一純函式投影。 */
export const V39: readonly MigrationStep[] = [
  { addColumn: ["deal", "stage_human"], sql: "ALTER TABLE deal ADD COLUMN stage_human INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["deal", "stage_revision"], sql: "ALTER TABLE deal ADD COLUMN stage_revision INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["deal_stage_change", "draft_id"], sql: "ALTER TABLE deal_stage_change ADD COLUMN draft_id TEXT" },
  { addColumn: ["deal_stage_change", "quote"], sql: "ALTER TABLE deal_stage_change ADD COLUMN quote TEXT" },
  { addColumn: ["deal_stage_change", "expires_at"], sql: "ALTER TABLE deal_stage_change ADD COLUMN expires_at TEXT" },
  `CREATE TABLE IF NOT EXISTS deal_stage_base (
     deal_id TEXT PRIMARY KEY,
     stage INTEGER NOT NULL
   )`,
  `CREATE TABLE IF NOT EXISTS deal_stage_human_change (
     seq INTEGER PRIMARY KEY,
     deal_id TEXT NOT NULL,
     from_stage INTEGER NOT NULL,
     to_stage INTEGER NOT NULL,
     changed_at TEXT NOT NULL
   )`,
  `CREATE TABLE IF NOT EXISTS draft_stage_candidate (
     draft_id TEXT PRIMARY KEY,
     stage INTEGER NOT NULL,
     quote TEXT NOT NULL,
     occurred_at TEXT NOT NULL,
     expires_at TEXT NOT NULL,
     fact_seq INTEGER NOT NULL DEFAULT 0
   )`,
  `CREATE TABLE IF NOT EXISTS draft_stage_decision (
     draft_id TEXT PRIMARY KEY,
     decision INTEGER NOT NULL,
     decided_at TEXT NOT NULL
   )`,
  `CREATE TABLE IF NOT EXISTS deal_progress_base (
     deal_id TEXT NOT NULL,
     item_id TEXT NOT NULL,
     done INTEGER NOT NULL,
     note TEXT NOT NULL,
     value_json TEXT,
     recorded_at TEXT,
     PRIMARY KEY (deal_id, item_id)
   )`,
  `CREATE TABLE IF NOT EXISTS deal_progress_human (
     seq INTEGER PRIMARY KEY,
     deal_id TEXT NOT NULL,
     item_id TEXT NOT NULL,
     done INTEGER NOT NULL,
     note TEXT NOT NULL,
     value_json TEXT,
     recorded_at TEXT,
     source TEXT NOT NULL DEFAULT 'manual'
   )`,
  { addColumn: ["draft_progress_candidate", "fact_seq"], sql: "ALTER TABLE draft_progress_candidate ADD COLUMN fact_seq INTEGER NOT NULL DEFAULT 0" },
  `CREATE TABLE IF NOT EXISTS draft_progress_decision (
     draft_id TEXT NOT NULL,
     item_id TEXT NOT NULL,
     decision INTEGER NOT NULL,
     decided_at TEXT NOT NULL,
     human_fact_seq INTEGER,
     PRIMARY KEY (draft_id, item_id)
   )`,
  { addColumn: ["draft_close_estimate", "auto_state"], sql: "ALTER TABLE draft_close_estimate ADD COLUMN auto_state INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["draft_close_estimate", "auto_revision"], sql: "ALTER TABLE draft_close_estimate ADD COLUMN auto_revision INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["deal_close_dismissed", "dismissed_after_seq"], sql: "ALTER TABLE deal_close_dismissed ADD COLUMN dismissed_after_seq INTEGER NOT NULL DEFAULT 0" },
  `UPDATE deal SET stage_human = 1
    WHERE stage NOT IN (0, 1)
       OR EXISTS (SELECT 1 FROM deal_stage_change c WHERE c.deal_id = deal.deal_id AND c.actor = 1)`,
  `INSERT OR IGNORE INTO deal_stage_base (deal_id, stage) SELECT deal_id, stage FROM deal`,
  `INSERT INTO deal_stage_human_change (seq, deal_id, from_stage, to_stage, changed_at)
   SELECT c.rowid, c.deal_id, c.from_stage, c.to_stage, c.changed_at
     FROM deal_stage_change c
    WHERE c.actor = 1
      AND NOT EXISTS (
        SELECT 1 FROM deal_stage_human_change h
         WHERE h.deal_id = c.deal_id AND h.from_stage = c.from_stage
           AND h.to_stage = c.to_stage AND h.changed_at = c.changed_at
      )`,
  `INSERT INTO deal_progress_human (seq, deal_id, item_id, done, note, value_json, recorded_at, source)
   SELECT p.rowid, p.deal_id, p.item_id, p.done, p.note, p.value_json, p.recorded_at, 'manual'
     FROM deal_progress p
    WHERE NOT EXISTS (
      SELECT 1 FROM deal_progress_human h WHERE h.deal_id = p.deal_id AND h.item_id = p.item_id
    )`,
  `INSERT OR IGNORE INTO deal_progress_human (seq, deal_id, item_id, done, note, value_json, recorded_at, source)
   SELECT -c.rowid, d.deal_id, c.item_id,
          COALESCE(json_extract(c.previous_json, '$.done'), 0),
          COALESCE(json_extract(c.previous_json, '$.note'), ''),
          json_extract(c.previous_json, '$.valueJson'),
          p.recorded_at, 'manual'
     FROM draft_progress_candidate c
     JOIN draft d ON d.draft_id = c.draft_id
     JOIN deal_progress p ON p.deal_id = d.deal_id AND p.item_id = c.item_id
    WHERE c.fact_seq = 0 AND c.state = 2
      AND c.confirmed_revision = p.revision
      AND c.previous_json IS NOT NULL
      AND (json_extract(c.previous_json, '$.done') = 1
           OR COALESCE(json_extract(c.previous_json, '$.note'), '') <> ''
           OR json_extract(c.previous_json, '$.valueJson') IS NOT NULL)`,
  `INSERT OR IGNORE INTO draft_progress_decision (draft_id, item_id, decision, decided_at, human_fact_seq)
   SELECT c.draft_id, c.item_id,
          CASE c.state WHEN 2 THEN 1 WHEN 3 THEN 3 WHEN 4 THEN 2 ELSE 0 END,
          '2026-01-01T00:00:00.000Z',
          CASE WHEN c.state = 2 THEN (
            SELECT h.seq
              FROM deal_progress_human h
              JOIN draft d ON d.deal_id = h.deal_id
              JOIN deal_progress p ON p.deal_id = h.deal_id AND p.item_id = h.item_id
             WHERE d.draft_id = c.draft_id AND h.item_id = c.item_id
               AND h.seq > 0 AND c.confirmed_revision = p.revision
             ORDER BY h.seq DESC LIMIT 1
          ) ELSE NULL END
     FROM draft_progress_candidate c
    WHERE c.fact_seq = 0 AND c.state IN (2, 3, 4)`,
];
