// check-pr 的判斷只測匯出的純函式：輸入 PR 說明與改動檔案清單，輸出缺什麼。
// 執行：node --test scripts/check-pr.test.mjs
import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { copyFileSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { budgetApproval, checkNewTables, checkOfflineKinds, checkPr, guardSources, newTables, offlineKindsTouched } from './check-pr.mjs';

const KOTLIN = 'android/app/src/main/kotlin/com/toptomcruise/missy/v2/ui/HomeScreen.kt';
const TS = 'cloud/src/app.ts';
const MJS = 'scripts/checkRules.mjs';

const TICKET = '票：#24';
const PRINCIPLES = ['principle-test-behavior-not-implementation', 'principle-prove-it-works'];
const ALL = ['tdd', ...PRINCIPLES];

const skillLine = (...names) => `技能：${names.join('、')}`;

/** 通過：沒有任何缺項。 */
function passes(body, files) {
  assert.deepEqual(checkPr({ body, files }), []);
}

/** 失敗：至少一條訊息同時提到 needle 與要打開的檔案路徑。 */
function failsWith(body, files, needle, path) {
  const failures = checkPr({ body, files });
  assert.ok(failures.length > 0, '應該失敗，但通過了');
  const hit = failures.find((failure) => failure.includes(needle) && failure.includes(path));
  assert.ok(hit, `沒有指出「${needle}」與「${path}」，實際：${JSON.stringify(failures)}`);
}

// ── PR 說明本身的格式 ────────────────────────────────────────────────

test('空的 PR 說明：票與技能兩行都說少了什麼', () => {
  const failures = checkPr({ body: '', files: [MJS] });
  assert.equal(failures.length, 2, JSON.stringify(failures));
  assert.ok(failures.some((failure) => failure.includes('票')), JSON.stringify(failures));
  assert.ok(failures.some((failure) => failure.includes('技能')), JSON.stringify(failures));
});

test('只有空白的 PR 說明：和空的一樣失敗', () => {
  const failures = checkPr({ body: '  \r\n\t\r\n \r\n', files: [MJS] });
  assert.equal(failures.length, 2, JSON.stringify(failures));
});

test('CRLF 換行的說明照常判讀', () => {
  passes(`${TICKET}\r\n${skillLine(...ALL)}\r\n\r\n## 摘要\r\n改了東西。\r\n`, [MJS]);
});

test('引號、反引號與 $(...) 都當純文字', () => {
  passes(
    [
      '$(gh pr view --json body)',
      '`rm -rf /`',
      '"雙引號" 與 \'單引號\' 不是指令',
      TICKET,
      skillLine(...ALL),
    ].join('\r\n'),
    [MJS],
  );
});

test('說明裡有 $(...) 不會被當成票', () => {
  failsWith(`${skillLine(...ALL)}\n$(echo 票：#1)\n`, [MJS], '票', 'AGENTS.md');
});

// ── 技能名稱的分隔方式 ──────────────────────────────────────────────

test('技能名稱用頓號分開', () => {
  passes(`${TICKET}\n技能：tdd、principle-test-behavior-not-implementation、principle-prove-it-works\n`, [MJS]);
});

test('技能名稱用逗號分開', () => {
  passes(`${TICKET}\n技能：tdd, principle-test-behavior-not-implementation, principle-prove-it-works\n`, [MJS]);
});

test('技能名稱用空白分開', () => {
  passes(`${TICKET}\n技能：tdd principle-test-behavior-not-implementation principle-prove-it-works\n`, [MJS]);
});

test('技能名稱用反引號包起來', () => {
  passes(`${TICKET}\n技能：\`tdd\` \`principle-test-behavior-not-implementation\` \`principle-prove-it-works\`\n`, [MJS]);
});

// ── 技能：無，原因 ─────────────────────────────────────────────────

test('技能：無，小改 不再提醒缺技能', () => {
  passes(`${TICKET}\n技能：無，小改\n`, [MJS]);
});

test('技能：無 沒寫原因仍然提醒缺技能', () => {
  failsWith(`${TICKET}\n技能：無\n`, [MJS], '技能', '.agents/skills');
});

// ── 動到程式的判斷 ──────────────────────────────────────────────────

test('只刪程式檔的 PR 仍算動到程式', () => {
  const files = [`D\t${KOTLIN}`, 'D\tandroid/app/src/main/sqldelight/com/toptomcruise/missy/v2/data/db/App.sq'];
  const failures = checkPr({ body: '', files });
  assert.equal(failures.length, 2, JSON.stringify(failures));
});

test('改 .proto、.sq、.kts 也算動到程式', () => {
  failsWith('', ['A\tcontract/src/missy/v2/card.proto', 'M\tandroid/app/build.gradle.kts', 'A\tandroid/app/src/main/sqldelight/App.sq'], '票', 'AGENTS.md');
});

test('缺少票：訊息說要打開 AGENTS.md 第 7 條', () => {
  failsWith(skillLine(...ALL), [MJS], '票', 'AGENTS.md');
});

test('「票：無」沒寫原因不算', () => {
  failsWith(`票：無\n${skillLine(...ALL)}`, [MJS], '票', 'AGENTS.md');
});

test('「票：無，原因」可以', () => {
  passes(`票：無，這是開發流程的檢查\n${skillLine(...ALL)}`, [MJS]);
});

test('缺少技能行：訊息說要打開 SKILL.md', () => {
  failsWith(TICKET, [MJS], '技能', '.agents/skills');
});

test('技能只列 tdd 與一份 principle：指出缺的那份與檔案路徑', () => {
  failsWith(
    `${TICKET}\n${skillLine('tdd', 'principle-test-behavior-not-implementation')}`,
    [MJS],
    'principle-prove-it-works',
    '.agents/skills/principle-prove-it-works/SKILL.md',
  );
});

test('兩份 principle 都在但沒有 tdd 或 diagnosing-bugs：點名要開哪兩份', () => {
  failsWith(`${TICKET}\n${skillLine(...PRINCIPLES)}`, [MJS], 'tdd', '.agents/skills/tdd/SKILL.md');
});

test('diagnosing-bugs 可以代替 tdd', () => {
  passes(`${TICKET}\n${skillLine('diagnosing-bugs', ...PRINCIPLES)}`, [MJS]);
});

// ── 只改文件、設定、生成碼 ──────────────────────────────────────────

test('只改文件與設定：空的說明也通過', () => {
  passes('', ['AGENTS.md', '.github/workflows/check-docs.yml', 'skills-lock.json', 'docs-budget.json']);
});

test('contract/gen 的生成碼不算動到程式', () => {
  passes('', ['contract/gen/ts/missy/v2/card_pb.ts', 'contract/gen/kotlin/com/toptomcruise/missy/v2/CardProtoKt.proto.kt']);
});

test('沒有改動檔案也通過', () => {
  passes('', []);
});

// ── 動到 TypeScript 多要一份技能 ────────────────────────────────────

test('動到 .ts 要多列 typescript-best-practices', () => {
  failsWith(`${TICKET}\n${skillLine(...ALL)}`, [TS], 'typescript-best-practices', '.agents/skills/typescript-best-practices/SKILL.md');
});

test('動到 .ts 且四個技能都列就通過', () => {
  passes(`${TICKET}\n${skillLine(...ALL, 'typescript-best-practices')}`, [TS]);
});

test('只動 .mjs 不要求 typescript-best-practices', () => {
  passes(`${TICKET}\n${skillLine(...ALL)}`, [MJS]);
});

// ── 離線寫入佇列已刪（票 #112）：正式程式再出現入列入口就擋 ──────────────

const MUTATION_KINDS = 'android/app/src/main/kotlin/com/toptomcruise/missy/v2/data/draft/Mutations.kt';
const MUTATION_KINDS_LIST = 'android/app/src/test/kotlin/com/toptomcruise/missy/v2/data/draft/MutationKindsTest.kt';
const VAULT_SQ = 'android/app/src/main/sqldelight/com/toptomcruise/missy/v2/data/db/Vault.sq';

const CLEAN_MUTATIONS = [
  '/** 舊佇列只剩 LegacyWrite：升級前留下的列只讀、送、刪（票 #112）。 */',
  'data class PendingMutation(val clientMutationId: String)',
  '',
  'object Mutations {',
  '    fun withRef(row: LegacyWrite, baseRevision: Long): String = ""',
  '}',
].join('\n');

const CLEAN_VAULT_SQ = [
  'selectLegacyWrites:',
  'SELECT * FROM legacy_write ORDER BY rowid;',
  '',
  'deleteLegacyWrite:',
  'DELETE FROM legacy_write WHERE client_mutation_id = ?;',
].join('\n');

/** 至少一條訊息同時提到這句說明要講的兩件事。 */
function offlineFailsWith(input) {
  const failures = checkOfflineKinds(input);
  assert.equal(failures.length, 1, JSON.stringify(failures));
  assert.ok(failures[0].includes('offline-approved'), failures[0]);
  assert.ok(failures[0].includes('連網送出'), failures[0]);
}

function offlinePasses(input) {
  assert.deepEqual(checkOfflineKinds(input), []);
}

test('改到舊列清單又沒有 offline-approved 標籤：擋下來並說明要貼標籤', () => {
  offlineFailsWith({ files: [`M\t${MUTATION_KINDS_LIST}`], labels: [] });
});

test('改到舊列清單但有 offline-approved 標籤：通過', () => {
  offlinePasses({ files: [`M\t${MUTATION_KINDS_LIST}`], labels: ['offline-approved'] });
});

test('沒改到資料層：通過', () => {
  offlinePasses({ files: [`M\t${KOTLIN}`], labels: [], sourceBefore: CLEAN_MUTATIONS, sourceAtHead: CLEAN_MUTATIONS });
});

test('正式程式加回 INSERT INTO legacy_write：擋', () => {
  offlineFailsWith({
    files: [`M\t${VAULT_SQ}`],
    labels: [],
    sourceAtHead: `${CLEAN_VAULT_SQ}\n\nqueued:\nINSERT INTO legacy_write(client_mutation_id) VALUES (?);`,
  });
});

test('正式程式加回離線動作清單（enum class MutationKind）：擋', () => {
  offlineFailsWith({
    files: [`M\t${MUTATION_KINDS}`],
    labels: [],
    sourceAtHead: 'enum class MutationKind {\n    LETTER_EDIT,\n}',
  });
});

test('資料層只讀、送、刪：通過', () => {
  offlinePasses({ files: [`M\t${VAULT_SQ}`], labels: [], sourceBefore: CLEAN_VAULT_SQ, sourceAtHead: CLEAN_VAULT_SQ });
});

test('只改 Vault 檔、內容沒有新入口：不擋（讀的是這張 PR 真的改道的檔案，不是只看 Mutations.kt）', () => {
  offlinePasses({ files: [`M	${VAULT_SQ}`], labels: [], sources: { [VAULT_SQ]: CLEAN_VAULT_SQ } });
});

test('只改 Vault 檔、新增 INSERT INTO legacy_write：擋', () => {
  offlineFailsWith({
    files: [`M	${VAULT_SQ}`],
    labels: [],
    sources: { [VAULT_SQ]: `${CLEAN_VAULT_SQ}

queued:
INSERT INTO legacy_write(client_mutation_id) VALUES (?);` },
  });
});

test('只改 Vault 檔、讀不到那一版的內容：擋', () => {
  offlineFailsWith({ files: [`M	${VAULT_SQ}`], labels: [], sources: { [VAULT_SQ]: null } });
});

test('guardSources：逐檔讀這張 PR 改到的守門檔案，只改 Vault 時拿的是 Vault 的內容', () => {
  const seen = [];
  const read = (commit, file) => {
    seen.push(`${commit}:${file}`);
    return `contents of ${file}`;
  };
  assert.deepEqual(guardSources({ files: [`M	${VAULT_SQ}`], head: 'abc123', read }), {
    [VAULT_SQ]: `contents of ${VAULT_SQ}`,
  });
  assert.deepEqual(seen, [`abc123:${VAULT_SQ}`]);
});

test('guardSources：Mutations.kt 與 Vault 檔都改時兩個都讀（不是只掃 Mutations.kt）', () => {
  const sources = guardSources({
    files: [`M	${MUTATION_KINDS}`, `M	${VAULT_SQ}`],
    head: 'abc123',
    read: (commit, file) => file,
  });
  assert.deepEqual(Object.keys(sources).toSorted(), [MUTATION_KINDS, VAULT_SQ].toSorted());
});

test('offlineKindsTouched：只改 Vault、內容乾淨又沒有給內容時不誤判成「有寫」', () => {
  // 沒有 sources 也沒有 sourceAtHead（舊呼叫端）＝真的沒讀到：照 fail closed 當有。
  assert.equal(offlineKindsTouched({ files: [`M	${VAULT_SQ}`] }), true);
  assert.equal(offlineKindsTouched({ files: [`M	${VAULT_SQ}`], sources: { [VAULT_SQ]: CLEAN_VAULT_SQ } }), false);
});

test('讀不到改完的內容就不放行：證明不了沒有入列入口就當有', () => {
  offlineFailsWith({ files: [`M\t${MUTATION_KINDS}`], labels: [], sourceBefore: CLEAN_MUTATIONS, sourceAtHead: null });
});

test('舊列清單檔被刪掉：擋（要顯式貼標籤）', () => {
  offlineFailsWith({ files: [`D\t${MUTATION_KINDS_LIST}`], labels: [] });
});

test('讀不到改動清單就不放行：無法確認離線清單，有標籤也一樣擋', () => {
  // 這一道會擋合併，所以檢查自己壞掉時要 fail closed；票與技能的提醒才維持只提醒。
  for (const labels of [[], ['offline-approved']]) {
    const failures = checkOfflineKinds({ files: [], labels, readFailed: true });
    assert.equal(failures.length, 1, JSON.stringify(failures));
    assert.ok(failures[0].includes('讀不到改動清單'), failures[0]);
    assert.ok(failures[0].includes('無法確認'), failures[0]);
  }
});

// ── 程式檔行數預算調高要 code-budget-approved ─────────────────────────

const workspaceBudget = (lines) => JSON.stringify({ 'cloud/src/workspace-do.ts': lines });

/** 以假的 git 內容模擬基準與 HEAD 的 code-budget.json。 */
function budgetRead(baseText, headText) {
  return (commit) => (commit === 'base' ? baseText : headText);
}

test('PR 調高 code-budget.json 的數字又沒貼標籤：擋下來', () => {
  const failures = budgetApproval({
    base: 'base',
    head: 'head',
    labels: [],
    read: budgetRead(workspaceBudget(3679), workspaceBudget(3680)),
  });
  assert.equal(failures.length, 1, JSON.stringify(failures));
  assert.ok(failures[0].includes('code-budget-approved'), failures[0]);
  assert.ok(failures[0].includes('cloud/src/workspace-do.ts'), failures[0]);
});

test('PR 調高 code-budget.json 的數字有 code-budget-approved 標籤：通過', () => {
  const failures = budgetApproval({
    base: 'base',
    head: 'head',
    labels: ['code-budget-approved'],
    read: budgetRead(workspaceBudget(3679), workspaceBudget(3680)),
  });
  assert.deepEqual(failures, []);
});

test('第一次加入 code-budget.json 的大檔預算不算調高', () => {
  const failures = budgetApproval({
    base: 'base',
    head: 'head',
    labels: [],
    read: budgetRead(null, workspaceBudget(3679)),
  });
  assert.deepEqual(failures, []);
});

// ── 新增資料表要交代「為什麼現有的表不能用」 ───────────────────────────

const TODO_TABLE = 'CREATE TABLE IF NOT EXISTS todo (todo_id TEXT PRIMARY KEY)';
const ASK_TABLE = 'CREATE TABLE IF NOT EXISTS progress_ask (ask_id TEXT PRIMARY KEY)';
const ASKED = { before: TODO_TABLE, after: `${TODO_TABLE}\n${ASK_TABLE}` };

test('只認這次才出現的資料表', () => {
  assert.deepEqual(newTables(ASKED), ['progress_ask']);
  assert.deepEqual(newTables({ before: TODO_TABLE, after: TODO_TABLE }), []);
  // 換行、引號、虛擬表照樣認得。
  assert.deepEqual(newTables({ before: '', after: 'create virtual table\n  "note_fts" using fts5(text)' }), ['note_fts']);
});

test('重建既有的表、暫存表、註解裡提到的不算新表', () => {
  const rebuild = 'CREATE TABLE contact_v13 (id TEXT);\nDROP TABLE contact;\nALTER TABLE contact_v13 RENAME TO contact;';
  assert.deepEqual(newTables({ before: 'CREATE TABLE contact (id TEXT)', after: `CREATE TABLE contact (id TEXT)\n${rebuild}` }), []);
  assert.deepEqual(newTables({ before: '', after: 'CREATE TEMP TABLE scratch (id TEXT)' }), []);
  // 舊表改名（手機的 schema 檔會直接寫新名字）不是多一張表。
  const renamed = { before: 'CREATE TABLE mutation (id TEXT)', after: 'CREATE TABLE legacy_write (id TEXT)\nALTER TABLE mutation RENAME TO legacy_write;' };
  assert.deepEqual(newTables(renamed), []);
  assert.deepEqual(newTables({ before: '', after: '// CREATE TABLE later (id TEXT)\n -- create table old_idea\n * CREATE TABLE doc_only' }), []);
});

test('新表沒寫為什麼現有的表不能用：擋，並點名是哪張', () => {
  for (const body of [
    '',
    '票：#543',
    '為什麼現有的表不能用：',
    '## 為什麼現有的表不能用\n\n## 驗證\n跑過了',
    '## 為什麼現有的表不能用\n<!-- 這裡寫原因 -->\n',
    '為什麼現有的表不能用\n\n票：#543',
    '這次沒有交代為什麼現有的表不能用的問題',
    '- 為什麼現有的表不能用：\n- 驗證：跑過了',
  ]) {
    const failures = checkNewTables({ tables: ['progress_ask'], body });
    assert.equal(failures.length, 1, JSON.stringify({ body, failures }));
    assert.ok(failures[0].includes('progress_ask') && failures[0].includes('為什麼現有的表不能用'), failures[0]);
  }
});

test('寫了原因就過；沒有新表不要求', () => {
  for (const body of [
    '為什麼現有的表不能用：一筆待辦對多次提問，todo 表放不下。',
    '**為什麼現有的表不能用？** 一筆待辦對多次提問。',
    '## 為什麼現有的表不能用\r\n\r\n一筆待辦對多次提問，todo 表放不下。',
    '- 為什麼現有的表不能用:\n  - 一筆待辦對多次提問。',
  ]) {
    assert.deepEqual(checkNewTables({ tables: ['progress_ask'], body }), [], body);
  }
  assert.deepEqual(checkNewTables({ tables: [], body: '' }), []);
});

/** 在暫存 repo 裡照 CI 的方式跑一次腳本。 */
function runOnRepo(changes, body, existing = `${TODO_TABLE}\n`) {
  const repo = mkdtempSync(join(tmpdir(), 'check-pr-'));
  const git = (...args) => execFileSync('git', ['-c', 'user.name=t', '-c', 'user.email=t@t', ...args], { cwd: repo, encoding: 'utf8' }).trim();
  const write = (file, content) => {
    mkdirSync(dirname(join(repo, file)), { recursive: true });
    writeFileSync(join(repo, file), content);
  };
  try {
    git('init', '-q');
    mkdirSync(join(repo, 'scripts'));
    for (const name of ['check-pr.mjs', 'check-code-budget.mjs']) {
      copyFileSync(join(dirname(fileURLToPath(import.meta.url)), name), join(repo, 'scripts', name));
    }
    write('cloud/src/migrations.ts', existing);
    git('add', '-A');
    git('commit', '-qm', 'base');
    const base = git('rev-parse', 'HEAD');
    for (const [file, content] of Object.entries(changes)) write(file, content);
    git('add', '-A');
    git('commit', '-qm', 'head');
    return spawnSync(process.execPath, ['scripts/check-pr.mjs'], {
      cwd: repo,
      encoding: 'utf8',
      env: { ...process.env, PR_BODY: body, PR_LABELS: '[]', BASE_SHA: base, HEAD_SHA: git('rev-parse', 'HEAD') },
    });
  } finally {
    rmSync(repo, { recursive: true, force: true });
  }
}

test('CI 跑法：雲端或手機加了資料表沒交代就紅，寫了就綠', () => {
  const cloud = { 'cloud/src/migrationV99.ts': `export const SQL = \`${ASK_TABLE}\`;\n` };
  const phone = { 'android/app/src/main/sqldelight/x/Vault.sq': 'CREATE TABLE ask_log (id TEXT);\n' };
  for (const [changes, table] of [[cloud, 'progress_ask'], [phone, 'ask_log']]) {
    const red = runOnRepo(changes, '票：#543');
    assert.equal(red.status, 1, red.stdout);
    assert.ok(red.stdout.includes(`::error::`) && red.stdout.includes(table), red.stdout);
    const green = runOnRepo(changes, '票：#543\n為什麼現有的表不能用：欄位放不下。');
    assert.equal(green.status, 0, green.stdout);
  }
  // 測試裡建表、或只改既有表的檔案不算。
  const untouched = runOnRepo({ 'cloud/test/x.test.ts': ASK_TABLE, 'cloud/src/migrations.ts': `${TODO_TABLE}\n// more\n` }, '');
  assert.equal(untouched.status, 0, untouched.stdout);
  // 原本一張表都沒有的 repo 不能因此被擋。
  const empty = runOnRepo({ 'cloud/src/x.ts': 'export {};\n' }, '', 'export const none = 1;\n');
  assert.equal(empty.status, 0, empty.stdout);
});

test('雲端已有 progress_ask，手機第一次建同名表仍須說明', () => {
  const phone = { 'android/app/src/main/sqldelight/x/Vault.sq': ASK_TABLE + ';' };
  const result = runOnRepo(phone, '', 'export const sql = `' + ASK_TABLE + '`;');
  assert.equal(result.status, 1, result.stdout);
});

test('重建時 ALTER TABLE 和 RENAME TO 分行仍應放行', () => {
  const sql = 'CREATE TABLE todo_new (id TEXT);\nDROP TABLE todo;\nALTER TABLE todo_new\n  RENAME TO todo;';
  const result = runOnRepo({ 'cloud/src/v.ts': 'export const sql = `' + sql + '`;' }, '');
  assert.equal(result.status, 0, result.stdout);
});

test('空白原因後接下一個清單欄位仍應擋', () => {
  const result = runOnRepo({ 'cloud/src/v.ts': 'export const sql = `' + ASK_TABLE + '`;' },
    '- 為什麼現有的表不能用：\n- 技能：tdd');
  assert.equal(result.status, 1, result.stdout);
});

test('只改既有表的索引，行尾註解提到建表不應擋', () => {
  const sql = 'CREATE INDEX todo_idx ON todo(todo_id); -- CREATE TABLE progress_ask 延後';
  const result = runOnRepo({ 'cloud/src/v.ts': 'export const sql = `' + sql + '`;' }, '');
  assert.equal(result.status, 0, result.stdout);
});

test('建表修飾詞與表名各佔一行仍須說明', () => {
  const sql = 'CREATE TABLE\n  IF NOT EXISTS\n  progress_ask (id TEXT);';
  const result = runOnRepo({ 'cloud/src/v.ts': 'export const sql = `' + sql + '`;' }, '');
  assert.equal(result.status, 1, result.stdout);
  assert.match(result.stdout, /progress_ask/);
});
