#!/usr/bin/env node
// 文件只能變少：禁 ADR／規格目錄、.md byte ratchet、ARCHITECTURE.md 每條限 150 code points。
// 用法：node scripts/check-docs.mjs [--update]
// --update 只會下調 docs-budget.json；新增檔案或放寬預算一律手改該檔，讓改動留在 diff。
import { existsSync, readFileSync, writeFileSync, readdirSync } from 'node:fs';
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

// 第 7 條點名的技能、skills-lock.json 的項目、.agents/skills/ 的資料夾必須三邊對得上：
// 點名了就要有檔案，lock 有就要有檔案，檔案在就要有 lock 的一筆，ref 與 hash 才 pin 得住。
const SKILLS_DIR = join(ROOT, '.agents', 'skills');
const SKILL_NAME = /^[a-z][a-z0-9]*(?:-[a-z0-9]+)*$/;
const skillFile = (name) => join(SKILLS_DIR, name, 'SKILL.md');

/** 取 AGENTS.md 第 7 條本文（到下一條編號或檔尾）。 */
function skillRuleText() {
  const lines = readFileSync(join(ROOT, 'AGENTS.md'), 'utf8').replace(/\r\n?/g, '\n').split('\n');
  const start = lines.findIndex((line) => /^7\.\s/.test(line) && line.includes('技能'));
  if (start === -1) return null;
  const rest = lines.slice(start + 1);
  const end = rest.findIndex((line) => /^\d+\.\s/.test(line));
  return lines.slice(start, end === -1 ? undefined : start + 1 + end).join('\n');
}

const namedSkills = new Set();
const ruleText = skillRuleText();
if (ruleText === null) {
  failures.push('AGENTS.md 找不到第 7 條技能清單：每個代理要知道動手前讀哪一份 SKILL.md。');
} else {
  // 只收純技能名稱；`.agents/skills/<名稱>/SKILL.md` 這種路徑不算。
  for (const [, token] of ruleText.matchAll(/`([^`]+)`/g)) if (SKILL_NAME.test(token)) namedSkills.add(token);
}

let lockSkills = new Map();
try {
  const lock = JSON.parse(readFileSync(join(ROOT, 'skills-lock.json'), 'utf8'));
  const entries = lock?.skills;
  if (entries === null || typeof entries !== 'object' || Array.isArray(entries)) throw new Error('skills 必須是物件');
  lockSkills = new Map(Object.entries(entries));
} catch (error) {
  failures.push(`讀不到 skills-lock.json 的 skills：${error.message}`);
}

const skillFolders = existsSync(SKILLS_DIR)
  ? readdirSync(SKILLS_DIR, { withFileTypes: true }).filter((entry) => entry.isDirectory()).map((entry) => entry.name)
  : [];
if (!existsSync(SKILLS_DIR)) failures.push('缺少 .agents/skills/：技能要複製進 repo 才驗得了版本。');

const sorted = (values) => [...values].sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
for (const name of sorted(namedSkills)) {
  if (!existsSync(skillFile(name))) {
    failures.push(`AGENTS.md 第 7 條點名 ${name}，但 .agents/skills/${name}/SKILL.md 不存在：照 skills-lock.json 的 ref 重新安裝。`);
  }
}
for (const name of sorted(lockSkills.keys())) {
  if (!existsSync(skillFile(name))) {
    failures.push(`skills-lock.json 有 ${name}，但 .agents/skills/${name}/SKILL.md 不存在：照 lock 的 ref 重新安裝。`);
  }
}
for (const name of sorted(skillFolders)) {
  if (!lockSkills.has(name)) {
    failures.push(`.agents/skills/${name}/ 沒有在 skills-lock.json：固定版本的技能要進 lock（ref 與 computedHash 才對得起來）。`);
  }
}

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
