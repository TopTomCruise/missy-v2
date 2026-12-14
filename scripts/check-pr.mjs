#!/usr/bin/env node
// PR 說明要有票與技能，漏寫只提醒、不擋合併：票對到需求，技能對到動手前真的打開過。
// 用法：PR_BODY=... BASE_SHA=... HEAD_SHA=... node scripts/check-pr.mjs
// 說明一律從環境變數讀，不進 shell 指令；改說明會由 CI 的 pull_request[edited] 重跑。
// 只改文件、設定或生成碼的 PR 直接通過。
import { execFileSync } from 'node:child_process';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');

// 動到這些副檔名就算動到程式；.md、.json、.yml 這類設定不算。
const CODE_EXTENSIONS = ['.kt', '.kts', '.ts', '.mjs', '.sq', '.proto'];
// 生成碼是工具產物，改它不用寫票；路徑相對 repo 根。
const GENERATED = [/^contract\/gen\//];

const TICKET_LINE = /^[ \t]*票[：:][ \t]*(#\d+\b|無[，,][ \t]*\S.*)$/gm;
const SKILL_LINE = /^[ \t]*技能[：:][ \t]*(.+)$/gm;
// 「技能：無，原因」是合法的交代：小改不必讀技能，不必再提醒缺哪幾份。
const SKILL_NONE_LINE = /^[ \t]*技能[：:][ \t]*無[，,][ \t]*\S.*$/gm;
const SKILL_NAME = /^[a-z][a-z0-9]*(?:-[a-z0-9]+)*$/;

const SKILL_PATH = (name) => `.agents/skills/${name}/SKILL.md`;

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

/** 用 git 取這次 PR 動到的檔案，不經過 shell。 */
function changedFiles() {
  const base = (process.env.BASE_SHA || '').trim() || 'origin/main';
  const head = (process.env.HEAD_SHA || '').trim() || 'HEAD';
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
    // 讀不到改動清單就無從判斷；只提醒，不擋合併。訊息壓成一行，GitHub 的 ::warning:: 才讀得完。
    console.log(`::warning::check-pr 讀不到改動清單（git diff）：${error.message.replace(/\s+/g, ' ').trim()}`);
    readFailed = true;
  }
  const failures = readFailed ? [] : checkPr({ body: process.env.PR_BODY ?? '', files });
  if (readFailed || failures.length) {
    for (const failure of failures) console.log(`::warning::${failure}`);
    console.log('只是提醒，不影響合併。');
  } else {
    console.log(`check-pr：改動 ${files.length} 個檔案，票與技能都寫了。`);
  }
}
