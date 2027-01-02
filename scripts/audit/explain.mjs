// #658 雙端 SQLite 實跑 EXPLAIN QUERY PLAN 執行器（使用 Node 24 內建 node:sqlite，零外部相依）。
// 直接載入 cloud/src/migrations.ts（v48）、cloud/src/directory-do.ts 與 android/.../Vault.sq 的真實 DDL。
import { readFileSync } from 'node:fs';
import { registerHooks } from 'node:module';
import { extname, resolve } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { performance } from 'node:perf_hooks';
import { pathToFileURL } from 'node:url';

let hooksInstalled = false;
function ensureTsExtensionHook() {
  if (hooksInstalled) return;
  hooksInstalled = true;
  registerHooks({
    resolve(specifier, context, nextResolve) {
      if (specifier.startsWith('.') && context.parentURL?.endsWith('.ts') && !extname(specifier)) {
        return nextResolve(`${specifier}.ts`, context);
      }
      return nextResolve(specifier, context);
    },
  });
}

function makeSqlExecutor(db) {
  return {
    exec(query, ...bindings) {
      const stmt = db.prepare(query);
      if (/^\s*(SELECT|PRAGMA|EXPLAIN)\b/i.test(query)) {
        const rows = stmt.all(...bindings);
        return { rowsWritten: 0, toArray: () => rows, one: () => rows[0] };
      }
      const res = stmt.run(...bindings);
      return { rowsWritten: Number(res.changes ?? 0), toArray: () => [], one: () => undefined };
    },
  };
}

function listSchema(db) {
  const tables = db
    .prepare("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name")
    .all()
    .map((r) => r.name);
  const indexes = db
    .prepare("SELECT name, tbl_name, sql FROM sqlite_master WHERE type = 'index' AND name NOT LIKE 'sqlite_%' ORDER BY name")
    .all()
    .map((r) => ({ name: r.name, table: r.tbl_name, sql: r.sql }));
  return { tableCount: tables.length, tables, indexCount: indexes.length, indexes };
}

function createCloudDb(root) {
  ensureTsExtensionHook();
  return import(pathToFileURL(resolve(root, 'cloud/src/migrations.ts')).href).then((mod) => {
    const db = new DatabaseSync(':memory:');
    const version = mod.migrate(makeSqlExecutor(db));
    return { db, version, schema: listSchema(db) };
  });
}

function createDirectoryDb(root) {
  const src = readFileSync(resolve(root, 'cloud/src/directory-do.ts'), 'utf8');
  const ddl = [...src.matchAll(/`(CREATE TABLE IF NOT EXISTS[\s\S]*?)`/g)].map((m) => m[1]);
  const db = new DatabaseSync(':memory:');
  for (const stmt of ddl) db.exec(stmt);
  return { db, schema: listSchema(db) };
}

function createAndroidDb(root) {
  const sq = readFileSync(
    resolve(root, 'android/app/src/main/sqldelight/com/toptomcruise/missy/v2/data/db/Vault.sq'),
    'utf8',
  );
  const ddl = [...sq.matchAll(/CREATE\s+(?:UNIQUE\s+)?(?:TABLE|INDEX)[\s\S]*?;/g)].map((m) => m[0]);
  const db = new DatabaseSync(':memory:');
  for (const stmt of ddl) db.exec(stmt);
  return { db, schema: listSchema(db) };
}

// 合理虛構資料量（全虛構 ID，無任何真實個資／對話）。
function seedCloud(db) {
  const nowMs = Date.UTC(2027, 0, 2, 12, 0, 0);
  const iso = (offsetDays = 0) => new Date(nowMs + offsetDays * 86_400_000).toISOString();
  db.exec('BEGIN');
  const insBrand = db.prepare('INSERT INTO brand (brand_id, display_name, revision, created_at, updated_at, listed) VALUES (?, ?, 1, ?, ?, 1)');
  const insDeal = db.prepare('INSERT INTO deal (deal_id, brand_id, short_name, revision, created_at, updated_at, stage) VALUES (?, ?, ?, 1, ?, ?, ?)');
  const insDraft = db.prepare('INSERT INTO draft (draft_id, recording_id, brand_id, deal_id, revision, state, created_at, framework_json, name_fixes_json) VALUES (?, ?, ?, ?, 1, 1, ?, ?, ?)');
  const insTodo = db.prepare('INSERT INTO todo (todo_id, draft_id, deal_id, text, due_state, due_date, due_source, state, accepts_input, quick_replies_json, revision, done_ms, ask_json, close_source_json) VALUES (?, ?, ?, ?, 1, ?, 1, ?, 0, ?, 1, ?, ?, ?)');
  const insLetter = db.prepare('INSERT INTO letter (letter_id, draft_id, channel, subject, revision, to_json, cc_json, bcc_json, paragraphs_json, attachments_json) VALUES (?, ?, 1, ?, 1, ?, ?, ?, ?, ?)');
  const insSuggestion = db.prepare('INSERT INTO suggestion (suggestion_id, letter_id, field, paragraph_index, original_text, proposed_text, proposed_attachments_json, proposed_recipients_json, state, origin, ask, base_revision) VALUES (?, ?, 1, 0, ?, ?, ?, ?, 1, 1, 0, 1)');
  const insSuppression = db.prepare('INSERT INTO suppression (brand_id, question_key, created_at) VALUES (?, ?, ?)');
  const insJob = db.prepare('INSERT INTO transcription_job (recording_id, device_id, started_at, draft_context_json, expected_segment_count, expired, job_failure) VALUES (?, ?, ?, ?, 3, 0, 0)');
  const insSeg = db.prepare('INSERT INTO segment (recording_id, idx, device_id, start_ms, end_ms, local_digest, state, attempts) VALUES (?, ?, ?, ?, ?, ?, 2, 1)');
  const insAsync = db.prepare('INSERT INTO async_transcription_job (recording_id, idx, state, next_poll_at, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?)');
  const insCleanup = db.prepare('INSERT INTO pending_cleanup (resource, external_id, created_at, attempts) VALUES (?, ?, ?, 0)');
  const insUpdate = db.prepare('INSERT INTO deal_update_suggestion (suggestion_id, client_mutation_id, deal_id, status, source, items_json, created_at, expires_at) VALUES (?, ?, ?, ?, 1, ?, ?, ?)');
  const insCloseEst = db.prepare('INSERT INTO draft_close_estimate (draft_id, seq, date, quote, quote_hash, occurred_at, expires_at, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)');
  const insDealClose = db.prepare('INSERT INTO deal_expected_close (deal_id, date, origin, basis_quote, basis_expires_at, revision) VALUES (?, ?, 1, ?, ?, 1)');
  const insStageCand = db.prepare('INSERT INTO draft_stage_candidate (draft_id, stage, quote, occurred_at, expires_at) VALUES (?, 2, ?, ?, ?)');
  const insStageChg = db.prepare('INSERT INTO deal_stage_change (deal_id, from_stage, to_stage, changed_at, actor, quote, expires_at) VALUES (?, 1, 2, ?, 1, ?, ?)');
  const insMailQueue = db.prepare('INSERT INTO mail_queue (message_id, kind, thread_id, scan_all, attempts, next_at, enqueued_ms) VALUES (?, ?, ?, 0, 0, ?, ?)');
  const insMailRecord = db.prepare('INSERT INTO mail_record (message_id, brand_id, deal_id, sender_email, sender_name, received_ms, day, excerpt, thread_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)');
  const insReplied = db.prepare('INSERT INTO mail_replied_sender (email, first_reply_ms, first_reply_message_id, sent_message_id, thread_id) VALUES (?, ?, ?, ?, ?)');
  const insCompany = db.prepare('INSERT INTO company_info (info_id, category, content, original_content, content_hash, original_hash, source_kind, source_label, source_date, state, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, 1, ?, ?, ?, ?, ?)');
  const insWatch = db.prepare('INSERT INTO watch_rule (watch_id, brand_id, deal_id, kind, state, expires_on, revision, created_at, updated_at) VALUES (?, ?, ?, 1, ?, ?, 1, ?, ?)');

  for (let b = 0; b < 50; b++) {
    insBrand.run(`brand_${b}`, `Brand-${b}`, iso(-90), iso(-b));
    for (let s = 0; s < 10; s++) insSuppression.run(`brand_${b}`, `q_${b}_${s}`, iso(-s));
    for (let d = 0; d < 4; d++) {
      const idx = b * 4 + d;
      insDeal.run(`deal_${idx}`, `brand_${b}`, `Deal-${idx}`, iso(-60), iso(-d), (d % 4) + 1);
      if (idx % 2 === 0) insDealClose.run(`deal_${idx}`, '2027-02-15', 'fixture quote', iso(14));
      insStageChg.run(`deal_${idx}`, iso(-d), idx % 3 === 0 ? 'stage quote' : '', iso(20));
      insWatch.run(`watch_${idx}`, `brand_${b}`, `deal_${idx}`, idx % 4 === 0 ? 1 : 2, '2027-02-01', iso(-10), iso(-1));
    }
  }
  for (let i = 0; i < 400; i++) {
    const b = i % 50;
    const d = i % 200;
    const nameFixes = i % 20 === 0 ? '{"job":{"brandId":"brand_0","until":9999999999999}}' : '';
    insDraft.run(`draft_${i}`, `rec_${i}`, `brand_${b}`, `deal_${d}`, iso(-i % 30), '{}', nameFixes);
    insLetter.run(`letter_${i}`, `draft_${i}`, `Subject ${i}`, '[]', '[]', '[]', '[]', '[]');
    if (i < 120) insCloseEst.run(`draft_${i}`, i + 1, '2027-02-20', 'est quote', `h_${i}`, iso(-1), iso(15), iso(-1));
    if (i < 120) insStageCand.run(`draft_${i}`, 'cand quote', iso(-1), iso(15));
    for (let j = 0; j < 3; j++) {
      const t = i * 3 + j;
      const ask = t % 15 === 0 ? `{"quote":"q","quoteExpiresAt":"${iso(10)}"}` : null;
      const closeSrc = t % 20 === 0 ? '{"suggestionId":"missy:1","quote":"q"}' : null;
      insTodo.run(`todo_${t}`, `draft_${i}`, `deal_${d}`, `Todo ${t}`, '2027-01-10', (j % 3) + 1, '[]', t % 20 === 0 ? nowMs - 86_400_000 : 0, ask, closeSrc);
      insSuggestion.run(`sug_${t}`, `letter_${i}`, 'orig', 'prop', '[]', '[]');
    }
    if (i < 80) {
      insJob.run(`rec_${i}`, 'dev_0', iso(-2), '{}');
      for (let k = 0; k < 3; k++) insSeg.run(`rec_${i}`, k, 'dev_0', k * 60_000, (k + 1) * 60_000, `dig_${i}_${k}`);
      if (i < 10) insAsync.run(`rec_${i}`, 0, 'active', nowMs + i * 5000, iso(0), iso(0));
    }
  }
  for (let i = 0; i < 40; i++) insCleanup.run(i % 2 === 0 ? 'file' : 'transcription', `ext_${i}`, iso(-1));
  for (let i = 0; i < 200; i++) insUpdate.run(`dus_${i}`, `cm_${i}`, `deal_${i % 200}`, i % 3 === 0 ? 1 : 2, '[]', iso(-2), iso(28));
  for (let i = 0; i < 600; i++) insMailQueue.run(`msg_${i}`, i % 4 === 0 ? 'sent' : 'inbox', `thr_${i % 100}`, nowMs + i * 1000, nowMs - i * 1000);
  for (let i = 0; i < 1500; i++) {
    const sender = `sender_${i % 120}.invalid`;
    insMailRecord.run(`mrec_${i}`, `brand_${i % 50}`, `deal_${i % 200}`, sender, `Sender ${i % 120}`, nowMs - i * 60_000, '2027-01-01', 'excerpt', `thr_${i % 200}`);
    if (i < 80) insReplied.run(`sender_${i}.invalid`, nowMs - 86_400_000 * 10, `first_${i}`, `sent_${i}`, `thr_${i}`);
  }
  for (let i = 0; i < 300; i++) {
    insCompany.run(`ci_${i}`, 'product', `Content ${i}`, `Original ${i}`, `ch_${i}`, `oh_${i}`, 'manual', '2027-01-01', i % 5 === 0 ? 2 : 1, iso(-10), iso(-i % 10));
  }
  db.exec('COMMIT');
  db.exec('ANALYZE');
}

function seedDirectory(db) {
  db.exec('BEGIN');
  const insQ = db.prepare('INSERT INTO quota_day (day, audio_ms, tokens) VALUES (?, ?, ?)');
  const insP = db.prepare('INSERT INTO push_token_owner (token, workspace_id, device_id, updated_at) VALUES (?, ?, ?, ?)');
  for (let i = 0; i < 90; i++) insQ.run(`2026-10-${String((i % 28) + 1).padStart(2, '0')}-${i}`, i * 1000, i * 100);
  for (let i = 0; i < 200; i++) insP.run(`tok_${i}`, `ws_${i % 40}`, `dev_${i % 5}`, '2027-01-02T00:00:00Z');
  db.exec('COMMIT');
  db.exec('ANALYZE');
}

function seedAndroid(db) {
  const nowMs = Date.UTC(2027, 0, 2, 12, 0, 0);
  db.exec('BEGIN');
  const insRec = db.prepare('INSERT INTO recording_session (recording_id, workspace_id, device_id, meeting_id, brand_id, started_at, duration_ms, segment_count, consent_version, audio_expires_at, transcript_expires_at) VALUES (?, ?, ?, ?, ?, ?, 600000, 3, 1, ?, ?)');
  const insLine = db.prepare('INSERT INTO transcript_line (recording_id, ordinal, segment_index, speaker_label, start_ms, end_ms, text, human_edited) VALUES (?, ?, ?, ?, ?, ?, ?, 0)');
  const insDraft = db.prepare('INSERT INTO draft (draft_id, workspace_id, recording_id, revision, state, summary_json, framework_json, evidence_json, transcript_meta_json, items_json, brand_facts_json, payload_json, fetched_at) VALUES (?, ?, ?, 1, ?, ?, ?, ?, ?, ?, ?, ?, ?)');
  const insDeal = db.prepare('INSERT INTO deal (deal_id, workspace_id, brand_id, short_name, revision, created_at, updated_at, sort_order) VALUES (?, ?, ?, ?, 1, ?, ?, ?)');
  const insLetter = db.prepare('INSERT INTO letter (letter_id, draft_id, channel, revision, human_fields, payload_json) VALUES (?, ?, ?, 1, ?, ?)');
  const insSug = db.prepare('INSERT INTO suggestion (suggestion_id, letter_id, draft_id, state, payload_json) VALUES (?, ?, ?, ?, ?)');
  const insTodo = db.prepare('INSERT INTO todo_card (todo_id, draft_id, state, revision, payload_json) VALUES (?, ?, ?, 1, ?)');
  const insSetting = db.prepare('INSERT INTO local_setting (key, value) VALUES (?, ?)');
  const insContact = db.prepare('INSERT INTO contact (contact_id, name, cloud_contact_id, cloud_revision) VALUES (?, ?, ?, 1)');
  const insContactBrand = db.prepare('INSERT INTO contact_brand (contact_id, brand_id) VALUES (?, ?)');
  const insDeleted = db.prepare('INSERT INTO deleted_draft (draft_id, recording_id, deleted_at, identifiers, cloud_state) VALUES (?, ?, ?, ?, ?)');
  const insChat = db.prepare('INSERT INTO chat_entry (entry_id, workspace_id, kind, text, state, created_at, expires_at) VALUES (?, ?, ?, ?, ?, ?, ?)');

  for (let i = 0; i < 200; i++) {
    insRec.run(`rec_${i}`, 'ws_0', 'dev_0', `mtg_${i}`, `brand_${i % 40}`, nowMs - i * 3600_000, nowMs + (i - 50) * 86_400_000, nowMs + (i + 20) * 86_400_000);
    insDeal.run(`deal_${i}`, 'ws_0', `brand_${i % 40}`, `Deal ${i}`, nowMs, nowMs, i);
    insDraft.run(`draft_${i}`, 'ws_0', `rec_${i}`, 'DRAFT_STATE_READY', '{}', '{}', '{}', '{}', '{}', '{}', '{}', nowMs - i * 1000);
    insLetter.run(`letter_${i}`, `draft_${i}`, 'EMAIL', '[]', '{}');
    for (let j = 0; j < 3; j++) {
      const idx = i * 3 + j;
      insSug.run(`sug_${idx}`, `letter_${i}`, `draft_${i}`, 'PENDING', '{}');
      insTodo.run(`todo_${idx}`, `draft_${i}`, j === 0 ? 'TODO_STATE_ADDED' : 'TODO_STATE_SUGGESTED', '{}');
    }
    if (i < 50) {
      for (let o = 0; o < 40; o++) insLine.run(`rec_${i}`, o, Math.floor(o / 10), `spk_${o % 2}`, o * 1000, (o + 1) * 1000, `Line ${o}`);
    }
    insSetting.run(i < 120 ? `draft_snooze:draft_${i}` : `other:${i}`, '1');
    insContact.run(`c_${i}`, `Contact ${i}`, `cloud_c_${i}`);
    insContactBrand.run(`c_${i}`, `brand_${i % 40}`);
    if (i < 30) insDeleted.run(`dd_${i}`, `rec_d_${i}`, nowMs - i * 1000, '', i % 3);
  }
  for (let i = 0; i < 600; i++) {
    insChat.run(`chat_${i}`, 'ws_0', 'user', `msg ${i}`, 'done', nowMs - i * 1000, nowMs + (i - 100) * 86_400_000);
  }
  db.exec('COMMIT');
  db.exec('ANALYZE');
}

function runExplain(db, spec) {
  const bindings = Array.isArray(spec.bindings) ? spec.bindings : [];
  const planRows = db.prepare(`EXPLAIN QUERY PLAN ${spec.sql}`).all(...bindings);
  const plan = planRows.map((r) => String(r.detail ?? ''));
  // SQLite 3.53 對無索引的 MIN() 會輸出無 USING 子句的 `SEARCH <table>`，實際上仍是線性掃描。
  // 注意：含 `USING (COVERING) INDEX` 的 `SCAN <table>` 另列 hasFullIndexScan，不混為一談。
  const hasFullTableScan = plan.some((line) => {
    const trimmed = line.trim();
    if (/^SCAN\s+(?!\()/.test(trimmed) && !/\bUSING (?:COVERING )?INDEX\b/.test(trimmed)) return true;
    if (/^SEARCH\s+(?!\()\S+$/.test(trimmed)) return true;
    return false;
  });
  const hasFullIndexScan = plan.some((line) => {
    const trimmed = line.trim();
    return /^SCAN\s+(?!\()/.test(trimmed) && /\bUSING (?:COVERING )?INDEX\b/.test(trimmed);
  });
  const hasTempBTree = plan.some((line) => /\bUSE TEMP B-TREE\b/.test(line));

  let durationMs = 0;
  // 只讀 SELECT 才實際重複計時；寫入語句只取 EXPLAIN QUERY PLAN，避免變更基準資料量。
  if (/^\s*SELECT\b/i.test(spec.sql)) {
    const stmt = db.prepare(spec.sql);
    const start = performance.now();
    for (let i = 0; i < 5; i++) stmt.all(...bindings);
    durationMs = Number(((performance.now() - start) / 5).toFixed(3));
  }
  return { id: spec.id, side: spec.side, db: spec.db, category: spec.category, plan, hasFullTableScan, hasFullIndexScan, hasTempBTree, durationMs };
}

/** 對真實提取的 Cloud v48、DirectoryDO 與 Android Vault.sq 執行全部 EXPLAIN QUERY PLAN。 */
export async function runAllExplainPlans({ root, specs }) {
  const [cloud, directory, android] = await Promise.all([
    createCloudDb(root),
    Promise.resolve(createDirectoryDb(root)),
    Promise.resolve(createAndroidDb(root)),
  ]);
  try {
    seedCloud(cloud.db);
    seedDirectory(directory.db);
    seedAndroid(android.db);
    const dbs = { cloud: cloud.db, directory: directory.db, android: android.db };
    const results = [];
    for (const spec of specs) {
      const target = dbs[spec.db];
      if (!target) throw new Error(`未知 db 目標：${spec.db}`);
      results.push(runExplain(target, spec));
    }
    return {
      schemas: {
        cloud: { version: cloud.version, tableCount: cloud.schema.tableCount, indexCount: cloud.schema.indexCount, indexes: cloud.schema.indexes },
        directory: { tableCount: directory.schema.tableCount, indexCount: directory.schema.indexCount, indexes: directory.schema.indexes },
        android: { tableCount: android.schema.tableCount, indexCount: android.schema.indexCount, indexes: android.schema.indexes },
      },
      results,
    };
  } finally {
    cloud.db.close();
    directory.db.close();
    android.db.close();
  }
}
