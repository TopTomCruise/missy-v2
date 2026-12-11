#!/usr/bin/env node
// 文件只能變少：禁 ADR／規格目錄、.md byte ratchet、ARCHITECTURE.md 每條限 150 code points。
// 用法：node scripts/check-docs.mjs [--update]
// --update 只會下調 docs-budget.json；新增檔案或放寬預算一律手改該檔，讓改動留在 diff。
import { readFileSync, writeFileSync, readdirSync } from 'node:fs';
import { dirname, join, relative, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const BUDGET_FILE = join(ROOT, 'docs-budget.json');
const ARCHITECTURE = join(ROOT, 'ARCHITECTURE.md');
const LIMIT = 150;
const UPDATE = process.argv.includes('--update');
// 產物目錄不列入預算，來源文件才受管。
const ARTIFACTS = new Set([
  '.git', '.gradle', '.idea', '.kotlin', '.wrangler',
  'build', 'captures', 'coverage', 'dist', 'node_modules', 'out',
]);
const failures = [];

const rel = (path) => relative(ROOT, path).split(sep).join('/');

/** 以 LF 計 byte，Windows 的 CRLF checkout 不會讓同一份內容超出預算。 */
function bytes(path) {
  const buffer = readFileSync(path);
  let crlf = 0;
  for (let i = 1; i < buffer.length; i++) if (buffer[i] === 10 && buffer[i - 1] === 13) crlf++;
  return buffer.length - crlf;
}

function walk(dir, files = [], dirs = []) {
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    if (entry.isDirectory()) {
      if (ARTIFACTS.has(entry.name)) continue;
      dirs.push(join(dir, entry.name));
      walk(join(dir, entry.name), files, dirs);
    } else if (entry.isFile()) {
      files.push(join(dir, entry.name));
    }
  }
  return { files, dirs };
}

const { files, dirs } = walk(ROOT);

for (const dir of dirs) {
  const path = rel(dir);
  const segments = path.split('/');
  if (segments.at(-2) === 'docs' && segments.at(-1) === 'adr') {
    failures.push(`禁止路徑 ${path}/：架構取捨只寫 ARCHITECTURE.md 一行。`);
  }
  if (segments.at(-1) === 'specs') failures.push(`禁止路徑 ${path}/：不建 specs 目錄。`);
}
for (const file of files) {
  const path = rel(file);
  if (path.toLowerCase().endsWith('.adr.md')) failures.push(`禁止檔案 ${path}：不建 *.adr.md。`);
}

// `.agents/skills/` 是 vendored 的第三方技能（由 skills-lock.json 以 ref ＋ hash pin 住），不是 repo 散文，不列入預算。
const VENDORED_SKILL_PREFIX = '.agents/skills/';
const markdown = files
  .map(rel)
  .filter((path) => path.toLowerCase().endsWith('.md') && !path.startsWith(VENDORED_SKILL_PREFIX))
  .sort();
const actual = new Map(markdown.map((path) => [path, bytes(join(ROOT, path))]));

let budget;
try {
  budget = JSON.parse(readFileSync(BUDGET_FILE, 'utf8'));
} catch (error) {
  failures.push(`讀不到 ${rel(BUDGET_FILE)}：${error.message}`);
  budget = {};
}
if (budget === null || typeof budget !== 'object' || Array.isArray(budget)) {
  failures.push(`${rel(BUDGET_FILE)} 必須是 { "路徑": byte 數 } 物件。`);
  budget = {};
}
for (const [path, size] of Object.entries(budget)) {
  if (!Number.isInteger(size) || size < 0) failures.push(`${rel(BUDGET_FILE)} 的 ${path} 不是非負整數。`);
}

for (const [path, size] of actual) {
  if (!(path in budget)) {
    failures.push(`${path} 未列入 docs-budget.json（${size} bytes）：新文件要手動列入，或刪掉。`);
  } else if (size > budget[path]) {
    failures.push(`${path} 長大了：${size} bytes > 預算 ${budget[path]}（+${size - budget[path]}）。`);
  }
}

const architecture = readFileSync(ARCHITECTURE, 'utf8').split(/\r?\n/);
architecture.forEach((line, index) => {
  if (!/^\s*(?:[-*+]|\d+[.)])\s+/.test(line)) return;
  const codePoints = [...line.trim()].length;
  if (codePoints > LIMIT) failures.push(`ARCHITECTURE.md:${index + 1} 條列 ${codePoints} code points > ${LIMIT}。`);
});

if (failures.length) {
  for (const failure of failures) console.error(`FAIL ${failure}`);
  if (UPDATE) console.error('未寫入 docs-budget.json：先修正以上問題，放寬預算請手改該檔。');
  process.exit(1);
}

if (!UPDATE) {
  console.log(`docs-check：${actual.size} 個 .md 都在預算內，ARCHITECTURE.md 條列皆 ≤ ${LIMIT} code points，無禁止路徑。`);
  process.exit(0);
}

const next = {};
let lowered = 0;
for (const [path, size] of [...actual].sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0))) {
  next[path] = Math.min(budget[path], size);
  if (next[path] < budget[path]) lowered++;
}
for (const path of Object.keys(budget)) if (!actual.has(path)) lowered++;

writeFileSync(BUDGET_FILE, `${JSON.stringify(next, null, 2)}\n`);
console.log(`docs-budget.json 已下調 ${lowered} 筆（只會變小）；共 ${actual.size} 個 .md。`);
