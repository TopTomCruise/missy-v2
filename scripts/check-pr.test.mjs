// check-pr 的判斷只測匯出的純函式：輸入 PR 說明與改動檔案清單，輸出缺什麼。
// 執行：node --test scripts/check-pr.test.mjs
import test from 'node:test';
import assert from 'node:assert/strict';
import { checkPr } from './check-pr.mjs';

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
