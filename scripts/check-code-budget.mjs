#!/usr/bin/env node
// 程式檔行數只能變少：正式程式新檔上限 800 行；已列管的大檔預算＝合併當下 main 行數 + 300 行。
// 預算寫在 code-budget.json，用完才需要拆檔或貼 code-budget-approved；用法：node scripts/check-code-budget.mjs
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, relative, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
export const BUDGET_FILE = 'code-budget.json';
export const DEFAULT_LIMIT = 800;
export const BIG_FILE_HEADROOM = 300;
export const APPROVED_LABEL = 'code-budget-approved';
const SOURCE_ROOTS = ['cloud/src', 'android/app/src/main'];

const rel = (root, path) => relative(root, path).split(sep).join('/');

const NON_SOURCE_SEGMENTS = new Set(['test', 'tests', '__tests__', 'fixture', 'fixtures', '__fixtures__']);
const TEST_OR_FIXTURE_FILE = /(?:\.(?:test|spec|fixture)\.(?:ts|kt)$)|(?:[^/]*(?:Test|Tests)\.kt$)/i;

/** 正式程式才算：只收 cloud/src 的 .ts 與 android/app/src/main 的 .kt，測試與 fixture 不算。 */
export function isCountedSource(path) {
  const normalized = String(path).replace(/\\/g, '/').replace(/^\.\//, '');
  const segments = normalized.split('/');
  if (segments.some((segment) => NON_SOURCE_SEGMENTS.has(segment))) return false;
  if (TEST_OR_FIXTURE_FILE.test(normalized)) return false;
  return (
    (normalized.startsWith('cloud/src/') && normalized.endsWith('.ts')) ||
    (normalized.startsWith('android/app/src/main/') && normalized.endsWith('.kt'))
  );
}

/** 行數以 LF 計；Windows 的 CRLF checkout 不會讓同一份內容多算行。 */
export function countLines(source) {
  const text = String(source).replace(/\r\n?/g, '\n');
  if (text === '') return 0;
  const lines = text.split('\n').length;
  return text.endsWith('\n') ? lines - 1 : lines;
}

function walk(dir, files = []) {
  if (!existsSync(dir)) return files;
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const full = join(dir, entry.name);
    if (entry.isDirectory()) walk(full, files);
    else if (entry.isFile()) files.push(full);
  }
  return files;
}

function scanSources(root) {
  const lines = new Map();
  for (const sourceRoot of SOURCE_ROOTS) {
    for (const file of walk(join(root, sourceRoot))) {
      const path = rel(root, file);
      if (!isCountedSource(path)) continue;
      lines.set(path, countLines(readFileSync(file, 'utf8')));
    }
  }
  return lines;
}

export function checkCodeBudget({ root = ROOT } = {}) {
  const failures = [];
  const warnings = [];
  const notices = [];
  let budget = {};
  try {
    budget = JSON.parse(readFileSync(join(root, BUDGET_FILE), 'utf8'));
  } catch (error) {
    failures.push(`讀不到 ${BUDGET_FILE}：${error.message}`);
    budget = {};
  }
  if (budget === null || typeof budget !== 'object' || Array.isArray(budget)) {
    failures.push(`${BUDGET_FILE} 必須是 { "路徑": 行數 } 物件。`);
    budget = {};
  }
  for (const [path, size] of Object.entries(budget)) {
    if (!Number.isInteger(size) || size < 0) failures.push(`${BUDGET_FILE} 的 ${path} 不是非負整數。`);
  }

  const actual = scanSources(root);
  for (const [path, lines] of [...actual].sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0))) {
    if (path in budget) {
      if (lines > budget[path]) {
        failures.push(`${path} 有 ${lines} 行 > 預算 ${budget[path]}（+${lines - budget[path]}）。`);
      } else if (lines < budget[path] - BIG_FILE_HEADROOM) {
        notices.push(
          `${path} 已降到 ${lines} 行（預算 ${budget[path]}，含 ${BIG_FILE_HEADROOM} 行餘裕），可順手把 ${BUDGET_FILE} 下調到 ${lines + BIG_FILE_HEADROOM}。`,
        );
      }
    } else if (lines > DEFAULT_LIMIT) {
      failures.push(`${path} 有 ${lines} 行，超過上限 ${DEFAULT_LIMIT} 行（未列入 ${BUDGET_FILE}）。`);
    }
  }
  for (const path of Object.keys(budget).sort()) {
    if (!actual.has(path)) {
      warnings.push(`${BUDGET_FILE} 還有已刪除或改名（或不算正式程式）的舊檔名 ${path}：不影響 CI，請順手清掉。`);
    }
  }
  return { failures, warnings, notices, checked: actual.size };
}

/** PR 有沒有調高任何一個預算數字；新增的條目拿預設 800 行當基準。 */
export function checkBudgetRaise({ baseBudget = {}, headBudget = {}, labels = [] } = {}) {
  if (labels.some((label) => String(label).trim() === APPROVED_LABEL)) return [];
  const raises = [];
  for (const [path, after] of Object.entries(headBudget)) {
    if (!Number.isInteger(after)) continue;
    const before = Object.hasOwn(baseBudget, path) ? baseBudget[path] : DEFAULT_LIMIT;
    if (Number.isInteger(before) && after > before) raises.push({ path, before, after });
  }
  if (!raises.length) return [];
  raises.sort((a, b) => (a.path < b.path ? -1 : a.path > b.path ? 1 : 0));
  const detail = raises.map(({ path, before, after }) => `${path} ${before} → ${after}`).join('、');
  return [`${BUDGET_FILE} 調高了預算（${detail}）：PR 要貼 ${APPROVED_LABEL} 標籤。`];
}

const isMain = process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isMain) {
  const { failures, warnings, notices, checked } = checkCodeBudget();
  for (const failure of failures) console.error(`FAIL ${failure}`);
  for (const warning of warnings) console.log(`::warning::${warning}`);
  for (const notice of notices) console.log(`::notice::${notice}`);
  if (failures.length) process.exit(1);
  console.log(`code-budget-check：${checked} 個正式程式檔都在預算內。`);
}
