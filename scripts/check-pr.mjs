#!/usr/bin/env node
// PR 說明要有票與技能，漏寫只提醒、不擋合併：票對到需求，技能對到動手前真的打開過。
// 用法：PR_BODY=... BASE_SHA=... HEAD_SHA=... node scripts/check-pr.mjs
// 說明一律從環境變數讀，不進 shell 指令；改說明會由 CI 的 pull_request[edited] 重跑。
// 只改文件、設定或生成碼的 PR 直接通過。
// 離線寫入佇列已刪（票 #112）：正式程式再出現入列入口或離線動作清單就擋合併，除非貼 offline-approved。
// 程式檔行數預算調高也要核准（票 #283）：code-budget.json 任何數字變大都要貼 code-budget-approved。
// 新增資料表要在說明寫「為什麼現有的表不能用」（票 #543：提問做成兩套就是少了這一步），沒寫就擋合併。
import { execFileSync } from 'node:child_process';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import { BUDGET_FILE, checkBudgetRaise } from './check-code-budget.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');

// 動到這些副檔名就算動到程式；.md、.json、.yml 這類設定不算。
const CODE_EXTENSIONS = ['.kt', '.kts', '.ts', '.mjs', '.sq', '.proto'];
// 生成碼是工具產物，改它不用寫票；路徑相對 repo 根。
const GENERATED = [/^contract\/gen\//];

// 離線佇列的動作種類（票 #85）：列舉本身，與凍結它的那份清單。
const MUTATION_KINDS_FILE = 'android/app/src/main/kotlin/com/toptomcruise/missy/v2/data/draft/Mutations.kt';
const MUTATION_KINDS_LIST_FILE = 'android/app/src/test/kotlin/com/toptomcruise/missy/v2/data/draft/MutationKindsTest.kt';
// Tom／Andrj 貼這個標籤，代表核准新動作真的要走離線佇列。
const OFFLINE_LABEL = 'offline-approved';
// 和 MutationKindsTest 的失敗訊息同一句：動作變了就是這個結論。
const OFFLINE_REFUSAL =
  '離線寫入佇列已刪（票 #112）：正式程式不能再有 INSERT INTO legacy_write 或 `enum class MutationKind`；動作一律連網送出。確定要恢復離線，要在 PR 貼 `offline-approved` 標籤。';
// 這一條會擋合併，所以檢查自己壞掉時要 fail closed：讀不到 diff 就不知道清單有沒有被動。
const OFFLINE_UNREADABLE = '讀不到改動清單（git diff）：無法確認離線動作清單有沒有被改，這一條不放行；先讓 check-pr 讀得到 git 事件資料（BASE_SHA／HEAD_SHA）再合併。';

// 雲端與手機正式程式裡建表的地方，兩邊是兩個資料庫、各比各的；測試裡建的表不算。
const SCHEMA_ROOTS = ['cloud/src', 'android/app/src/main'];
const SCHEMA_EXTENSIONS = ['ts', 'kt', 'java', 'sq', 'sqm', 'sql'];
const TABLE_REASON = '為什麼現有的表不能用';
const TABLE_REASON_LINE = new RegExp(`^[\\s#>*-]*${TABLE_REASON}[\\s*]*[？?]?[\\s*]*[：:]?[\\s*]*(.*)$`);
// 空白原因的下一行是這些，就不能拿來當原因：標題、分隔線、票／技能欄、工具署名。
const NOT_A_REASON = /^\s*(#|-{3,}\s*$|🤖|[\s>*-]*(票|技能)\**[：:])/;

const TICKET_LINE = /^[ \t]*票[：:][ \t]*(#\d+\b|無[，,][ \t]*\S.*)$/gm;
const SKILL_LINE = /^[ \t]*技能[：:][ \t]*(.+)$/gm;
// 「技能：無，原因」是合法的交代：小改不必讀技能，不必再提醒缺哪幾份。
const SKILL_NONE_LINE = /^[ \t]*技能[：:][ \t]*無[，,][ \t]*\S.*$/gm;
const SKILL_NAME = /^[a-z][a-z0-9]*(?:-[a-z0-9]+)*$/;

const SKILL_PATH = (name) => `.agents/skills/${name}/SKILL.md`;

/** 離線佇列守門會看內容的檔案：動作清單本身與資料層（舊列只讀、送、刪）。 */
const isOfflineGuardFile = (path) =>
  path === MUTATION_KINDS_FILE || path.endsWith('Vault.sq') || path.endsWith('Vault.kt');

/** `git diff --name-status -z` 的「狀態\t路徑」或裸路徑都能吃，回傳 repo 相對路徑。 */
function pathOf(entry) {
  const tab = entry.lastIndexOf('\t');
  const path = tab === -1 ? entry : entry.slice(tab + 1);
  return path.trim().split('\\').join('/').replace(/^\.\//, '');
}

function isCode(path) {
  if (GENERATED.some((pattern) => pattern.test(path))) return false;
  return CODE_EXTENSIONS.some((extension) => path.toLowerCase().endsWith(extension));
}

/** 「技能：」後面的名稱：頓號、逗號、空白、反引號都算分隔，句號這類尾巴去掉。 */
function skillsOf(body) {
  const names = new Set();
  for (const [, list] of body.matchAll(SKILL_LINE)) {
    for (const token of list.replace(/`/g, ' ').split(/[\s、,，;；]+/)) {
      const name = token.replace(/^[^a-z0-9-]+/i, '').replace(/[^a-z0-9-]+$/i, '');
      if (name && SKILL_NAME.test(name)) names.add(name);
    }
  }
  return names;
}

/**
 * Mutations.kt 裡 `enum class MutationKind` 的常數名，照宣告順序。
 * 註解與 `;` 之後的宣告都不算動作；找不到這個列舉回 null，交給呼叫端當「證明不了」。
 * @param {string | null} source 檔案全文
 * @returns {string[] | null}
 */
function mutationKindsIn(source) {
  const text = String(source ?? '').replace(/\r\n?/g, '\n');
  const start = text.search(/\benum\s+class\s+MutationKind\b/);
  if (start === -1) return null;
  const open = text.indexOf('{', start);
  if (open === -1) return null;
  let depth = 0;
  let body = null;
  for (let index = open; index < text.length; index += 1) {
    if (text[index] === '{') depth += 1;
    else if (text[index] === '}') {
      depth -= 1;
      if (depth === 0) {
        body = text.slice(open + 1, index);
        break;
      }
    }
  }
  if (body === null) return null;
  const declarations = body.replace(/\/\*[\s\S]*?\*\//g, ' ').replace(/\/\/.*$/gm, ' ').split(';')[0];
  return declarations
    .split(',')
    .map((entry) => (/^([A-Z][A-Z0-9_]*)/.exec(entry.trim()) ?? [])[1])
    .filter(Boolean);
}

/**
 * 正式程式裡還有沒有「寫進舊離線佇列」的入口（票 #112）。
 * 現在只剩升級前留下的 `legacy_write` 舊列可讀、送、刪；任何 INSERT 或離線動作清單都算回來。
 * @param {string | null} source Vault.sq 或 Mutations.kt 全文
 * @returns {boolean} 讀不到就當有：這一條擋合併，不放行。
 */
export function offlineWritesIn(source) {
  const text = String(source ?? '').replace(/\s+/g, ' ').toLowerCase();
  if (text.trim() === '') return false;
  // 入列入口：任何寫 legacy_write 的 INSERT（含 INSERT OR REPLACE）都算離線佇列回來。
  if (text.includes('into legacy_write') && text.includes('insert')) return true;
  if (text.includes('enum class mutationkind')) return true;
  return text.includes('fun insertlegacywrite') || text.includes('fun insertmutation') || text.includes('fun enqueuemutation');
}

/**
 * 這次 PR 有沒有動到「離線寫入的入口」：Vault.sq、Mutations.kt 或 Vault.kt。
 * 讀不到就當動了。
 */
export function offlineKindsTouched({ files = [], sourceBefore = null, sourceAtHead = null, sources = null } = {}) {
  const changed = files.map(pathOf).filter(Boolean);
  if (changed.includes(MUTATION_KINDS_LIST_FILE)) return true;
  const guards = changed.filter(isOfflineGuardFile);
  if (!guards.length) return false;
  // 看這張 PR 真的改到的每一個守門檔案改完的內容（只改 Vault 的 PR 也要拿到 Vault 的內容，
  // 不能拿 Mutations.kt 那一份去比，更不可以把「沒讀」當成「有寫」）。
  const texts = guards.map((file) => (sources ? sources[file] : sourceAtHead));
  if (texts.some((text) => text == null)) {
    // 讀不到改完的內容：證明不了沒有入列入口，照樣當有（fail closed），空檔案也一樣。
    return true;
  }
  const joined = texts.join('\n');
  return offlineWritesIn(joined) || joined.trim() === '';
}

/**
 * 純函式：離線佇列的動作種類有沒有在沒有核准的情況下被改動。
 * @param {{ files?: string[], labels?: string[], sourceBefore?: string|null, sourceAtHead?: string|null, readFailed?: boolean }} input
 *   改動檔案清單（可帶 git 狀態前綴）、PR 標籤、改動前後的 Mutations.kt 全文，以及 diff 是否讀不到
 * @returns {string[]} 擋下來的理由；空陣列代表通過
 */
export function checkOfflineKinds({ files = [], labels = [], sourceBefore = null, sourceAtHead = null, sources = null, readFailed = false } = {}) {
  // 讀不到改動清單就不知道清單有沒有被動；這一條擋合併，所以不放行（有標籤也一樣：先修好檢查）。
  if (readFailed) return [OFFLINE_UNREADABLE];
  // 有標籤就是 Tom／Andrj 核准了：不再看動到哪裡。
  if (labels.some((label) => String(label).trim() === OFFLINE_LABEL)) return [];
  return offlineKindsTouched({ files, sourceBefore, sourceAtHead, sources }) ? [OFFLINE_REFUSAL] : [];
}

/** 拿掉註解：整段的區塊註解，與行首或行尾的 `//`、`--`。 */
function withoutComments(source) {
  return String(source)
    // 區塊註解只認行首開始的：字串裡的 "image/*" 不能吃掉後面整段。
    .replace(/^[ \t]*\/\*[\s\S]*?\*\//gm, '')
    .replace(/^[ \t]*\*.*$/gm, '')
    .replace(/(^|[^:])\/\/.*$/gm, '$1')
    .replace(/(^|[\s;,()'"`])--.*$/gm, '$1');
}

/** 原始碼裡建了哪些表（註解與 TEMP 表不算）。 */
function tableNames(source) {
  const created = /\bCREATE\s+(?:VIRTUAL\s+)?TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?["`[]?([A-Za-z_]\w*)/gi;
  return new Set([...withoutComments(source).matchAll(created)].map(([, name]) => name.toLowerCase()));
}

/**
 * 純函式：改完才出現的資料表。建暫存名稱再改回舊表名的重建不算。
 * @param {{ before: string, after: string }} schema 改動前後建表與改名的程式內容
 */
export function newTables({ before = '', after = '' } = {}) {
  const old = tableNames(before);
  const renames = /\bALTER\s+TABLE\s+["`[]?(\w+)["`\]]?\s+RENAME\s+TO\s+["`[]?(\w+)/gi;
  const known = new Set(old);
  for (const [, from, to] of withoutComments(after).matchAll(renames)) {
    // 兩邊有一邊本來就在：是重建或改名，不是多一張表。
    const pair = [from.toLowerCase(), to.toLowerCase()];
    if (pair.some((name) => old.has(name))) for (const name of pair) known.add(name);
  }
  return [...tableNames(after)].filter((name) => !known.has(name)).sort();
}

/** 「為什麼現有的表不能用」後面（同一行，或下一段）真的有寫字。 */
function explainsNewTable(body) {
  const lines = String(body).replace(/\r\n?/g, '\n').replace(/<!--[\s\S]*?-->/g, '').split('\n');
  return lines.some((line, index) => {
    const match = TABLE_REASON_LINE.exec(line);
    if (!match) return false;
    if (match[1].trim() !== '') return true;
    const next = lines.slice(index + 1).find((candidate) => candidate.trim() !== '');
    if (next === undefined || NOT_A_REASON.test(next)) return false;
    // 標題本身是清單項目時，原因要縮在它底下；同一層的下一項是別的欄位。
    const bullet = /^(\s*)[-*+]\s/.exec(line);
    return !bullet || /^\s*/.exec(next)[0].length > bullet[1].length;
  });
}

/**
 * 純函式：新增了資料表卻沒交代原因。
 * @param {{ tables?: string[], body?: string }} input
 * @returns {string[]} 擋下來的理由；空陣列代表通過
 */
export function checkNewTables({ tables = [], body = '' } = {}) {
  if (tables.length === 0 || explainsNewTable(body)) return [];
  return [`這次新增資料表（${tables.join('、')}）：PR 說明要寫「${TABLE_REASON}：原因」。`];
}

/** 某個 commit 裡某一端的正式程式全文（建表與改名可能跨行，要整份看）。 */
function schemaAt(commit, root) {
  const paths = SCHEMA_EXTENSIONS.map((extension) => `${root}/*.${extension}`);
  try {
    return execFileSync('git', ['grep', '-h', '-I', '-e', '', commit, '--', ...paths], {
      cwd: ROOT,
      encoding: 'utf8',
      maxBuffer: 128 * 1024 * 1024,
    });
  } catch (error) {
    if (error.status === 1) return ''; // git grep：這一端一個檔案都沒有
    throw error;
  }
}

/** 這張 PR 有沒有漏交代新資料表。會擋合併，所以讀不到就不放行。 */
function newTableFailures({ files, base, head, body }) {
  if (!files.map(pathOf).some((path) => SCHEMA_ROOTS.some((root) => path.startsWith(`${root}/`)))) return [];
  try {
    const from = execFileSync('git', ['merge-base', base, head], { cwd: ROOT, encoding: 'utf8' }).trim();
    const tables = SCHEMA_ROOTS.flatMap((root) => newTables({ before: schemaAt(from, root), after: schemaAt(head, root) }));
    return checkNewTables({ tables: [...new Set(tables)].sort(), body });
  } catch (error) {
    return [`讀不到資料表定義（git）：無法確認有沒有新增資料表，這一條不放行。${error.message.replace(/\s+/g, ' ').trim()}`];
  }
}

/** 讀基准與 HEAD 的 code-budget.json，統一交给純函式判斷有沒有調高預算。 */
export function budgetApproval({ base = 'HEAD', head = 'HEAD', labels = [], read = sourceFileAt } = {}) {
  const baseText = read(base, BUDGET_FILE);
  const headText = read(head, BUDGET_FILE);
  if (headText == null) return [`讀不到 ${BUDGET_FILE}（HEAD）：無法確認程式行數預算有沒有被調高，這一條不放行。`];
  let headBudget;
  try {
    headBudget = JSON.parse(headText);
  } catch (error) {
    return [`讀不到 ${BUDGET_FILE}：${error.message}`];
  }
  if (headBudget === null || typeof headBudget !== 'object' || Array.isArray(headBudget)) {
    return [`${BUDGET_FILE} 必須是 { "路徑": 行數 } 物件。`];
  }
  // 第一次加入預算檔：沒有舊數字可以調高。
  if (baseText == null) return [];
  let baseBudget;
  try {
    baseBudget = JSON.parse(baseText);
  } catch (error) {
    return [`讀不到基準 commit 的 ${BUDGET_FILE}：${error.message}，無法確認有沒有調高預算。`];
  }
  if (baseBudget === null || typeof baseBudget !== 'object' || Array.isArray(baseBudget)) {
    return [`基準 commit 的 ${BUDGET_FILE} 格式不對，無法確認有沒有調高預算。`];
  }
  return checkBudgetRaise({ baseBudget, headBudget, labels });
}

/**
 * 純函式：判斷 PR 說明缺什麼。
 * @param {{ body?: string, files?: string[] }} input 說明文字與改動檔案清單（可帶 git 狀態前綴）
 * @returns {string[]} 缺項；空陣列代表通過
 */
export function checkPr({ body = '', files = [] } = {}) {
  // CRLF 一律先正規化，後面只看邏輯行。
  const text = String(body).replace(/\r\n?/g, '\n');
  const changed = files.map(pathOf).filter(Boolean);
  const code = changed.filter(isCode);
  if (code.length === 0) return [];

  // 空說明先講最直接的兩行，不一開始就列三份技能。
  if (text.trim() === '') {
    return [
      'PR 說明是空的：缺少「票：#號碼」或「票：無，原因」一行（格式見 AGENTS.md 第 7 條）。',
      'PR 說明是空的：缺少「技能：讀過的名稱」一行（格式見 AGENTS.md 第 7 條）。',
    ];
  }

  const failures = [];
  const ticket = [...text.matchAll(TICKET_LINE)].some(([, value]) => !/^無[，,][ \t]*$/.test(value));
  if (!ticket) {
    failures.push(
      text.includes('票')
        ? '「票：」那一行不合格：要寫「票：#號碼」或「票：無，原因」（AGENTS.md 第 7 條）。'
        : 'PR 說明缺少「票：#號碼」或「票：無，原因」一行（格式見 AGENTS.md 第 7 條）。',
    );
  }

  const skills = skillsOf(text);
  const skillsMissing = [
    {
      ok: skills.has('tdd') || skills.has('diagnosing-bugs'),
      message: `技能：要有 tdd 或 diagnosing-bugs 其中一個（開 ${SKILL_PATH('tdd')} 或 ${SKILL_PATH('diagnosing-bugs')}）。`,
    },
    {
      ok: skills.has('principle-test-behavior-not-implementation'),
      message: `技能：要有 principle-test-behavior-not-implementation（開 ${SKILL_PATH('principle-test-behavior-not-implementation')}）。`,
    },
    {
      ok: skills.has('principle-prove-it-works'),
      message: `技能：要有 principle-prove-it-works（開 ${SKILL_PATH('principle-prove-it-works')}）。`,
    },
    {
      ok: !code.some((path) => path.toLowerCase().endsWith('.ts')) || skills.has('typescript-best-practices'),
      message: `技能：這次動到 .ts，要有 typescript-best-practices（開 ${SKILL_PATH('typescript-best-practices')}）。`,
    },
  ];
  if (![...text.matchAll(SKILL_NONE_LINE)].length) {
    for (const { ok, message } of skillsMissing) if (!ok) failures.push(message);
  }

  return failures;
}

/** 這次要比對的兩個 commit：CI 由事件帶進來，本機跑就用 origin/main 與 HEAD。 */
function revisions() {
  return {
    base: (process.env.BASE_SHA || '').trim() || 'origin/main',
    head: (process.env.HEAD_SHA || '').trim() || 'HEAD',
  };
}

/** 標籤由 CI 用 toJSON 帶進來；格式壞掉就當沒有標籤（擋下來比放行安全）。 */
function labelsFromEnv() {
  try {
    const parsed = JSON.parse(process.env.PR_LABELS || '[]');
    return Array.isArray(parsed) ? parsed.map(String) : [];
  } catch {
    return [];
  }
}

/** 某一個 commit 的某一個檔案；檔案不存在或讀不到回 null（呼叫端照 fail closed 處理）。 */
function sourceFileAt(commit, file) {
  try {
    return execFileSync('git', ['show', `${commit}:${file}`], {
      cwd: ROOT,
      encoding: 'utf8',
      maxBuffer: 8 * 1024 * 1024,
      stdio: ['ignore', 'pipe', 'ignore'],
    });
  } catch {
    return null;
  }
}

/**
 * 這張 PR 真的改到的守門檔案，在 head 那一版的內容（路徑 → 全文；讀不到是 null）。
 * 逐檔讀：只改 Vault 的 PR 拿到的是 Vault 的內容，不是 Mutations.kt。
 */
export function guardSources({ files = [], head = 'HEAD', read = sourceFileAt } = {}) {
  const guards = files.map(pathOf).filter(isOfflineGuardFile);
  if (!guards.length) return null;
  const sources = {};
  for (const file of guards) sources[file] = read(head, file);
  return sources;
}

/** 用 git 取這次 PR 動到的檔案，不經過 shell。 */
function changedFiles() {
  const { base, head } = revisions();
  const output = execFileSync(
    'git',
    ['-c', 'core.quotepath=false', 'diff', '--name-status', '-z', `${base}...${head}`],
    { cwd: ROOT, encoding: 'utf8', maxBuffer: 32 * 1024 * 1024 },
  );
  const tokens = output.split('\0').filter(Boolean);
  const entries = [];
  for (let index = 0; index < tokens.length; ) {
    const status = tokens[index++];
    if (!/^[A-Z]\d*$/.test(status)) {
      entries.push(status);
      continue;
    }
    const first = tokens[index++];
    // 改名與複製多一個舊路徑，新路徑才代表這次的檔案。
    const second = status.startsWith('R') || status.startsWith('C') ? tokens[index++] : undefined;
    entries.push(`${status}\t${second ?? first}`);
  }
  return entries;
}

const isMain = process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isMain) {
  let files = [];
  let readFailed = false;
  try {
    files = changedFiles();
  } catch (error) {
    // 讀不到改動清單就無從判斷：票與技能只提醒，離線清單那條由 checkOfflineKinds fail closed。
    // 訊息壓成一行，GitHub 的 log 才讀得完。
    console.log(`check-pr 讀不到改動清單（git diff）：${error.message.replace(/\s+/g, ' ').trim()}`);
    readFailed = true;
  }
  const warnings = readFailed ? [] : checkPr({ body: process.env.PR_BODY ?? '', files });
  for (const warning of warnings) console.log(`::warning::${warning}`);
  if (warnings.length) console.log('以上只是提醒，不影響合併。');

  // 離線佇列的動作清單：這一條會擋合併。只真的動到 Mutations.kt 時才去撈前後兩版。
  const { base, head } = revisions();
  const labels = labelsFromEnv();
  const sources = readFailed ? null : guardSources({ files, head });
  const offlineTouched = !readFailed && offlineKindsTouched({ files, sources });
  const offlineFailures = checkOfflineKinds({ files, labels, sources, readFailed });
  // 行數預算：PR 調高 code-budget.json 任何一個數字都要 code-budget-approved。
  const budgetTouched = !readFailed && files.map(pathOf).includes(BUDGET_FILE);
  const budgetFailures = budgetTouched ? budgetApproval({ base, head, labels }) : [];
  const tableFailures = readFailed ? [] : newTableFailures({ files, base, head, body: process.env.PR_BODY ?? '' });
  const blockingFailures = [...offlineFailures, ...budgetFailures, ...tableFailures];
  if (blockingFailures.length) {
    for (const failure of blockingFailures) console.log(`::error::${failure}`);
    console.log(readFailed
      ? '這個檢查會擋合併：git 讀得到改動清單之前，check-pr 都算失敗。'
      : '這個檢查會擋合併：補上 PR 說明、貼上或拿掉 offline-approved／code-budget-approved 標籤、或推新的 commit 都會重跑。');
    process.exitCode = 1;
  } else if (!readFailed && warnings.length === 0) {
    console.log(`check-pr：改動 ${files.length} 個檔案，票與技能都寫了。`);
  }
  // 清單或其列舉有動時說清楚是標籤放行的，不然 log 會像「沒檢查」。
  if (offlineTouched && offlineFailures.length === 0) console.log('離線動作清單有動：offline-approved 標籤已核准。');
}
