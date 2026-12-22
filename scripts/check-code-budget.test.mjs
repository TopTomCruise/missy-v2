// 程式檔行數預算的判斷只測公開介面：給定暫存目錄裡的檔案與預算檔，輸出紅燈或提醒。
// 執行：node --test scripts/check-code-budget.test.mjs
import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';

import { checkCodeBudget, checkBudgetRaise } from './check-code-budget.mjs';

const BIG_TS = 'cloud/src/workspace-do.ts';

/** 開一個暫存 repo 根目錄，需要時寫入 code-budget.json。 */
function tempRoot(budget) {
  const root = mkdtempSync(join(tmpdir(), 'code-budget-'));
  if (budget !== undefined) writeFileSync(join(root, 'code-budget.json'), JSON.stringify(budget));
  return root;
}

/** 在暫存根目錄建立指定行數的檔案。 */
function writeLines(root, path, count) {
  const full = join(root, path);
  mkdirSync(dirname(full), { recursive: true });
  const lines = Array.from({ length: count }, (_, index) => `// line ${index + 1}`);
  writeFileSync(full, `${lines.join('\n')}\n`);
}

// ── 行數預算 ────────────────────────────────────────────────────────

test('新檔 801 行：紅，訊息說哪支、幾行、上限 800 行', () => {
  const root = tempRoot({});
  const path = 'cloud/src/newFeature.ts';
  writeLines(root, path, 801);

  const { failures } = checkCodeBudget({ root });
  assert.equal(failures.length, 1, JSON.stringify(failures));
  assert.ok(failures[0].includes(path), failures[0]);
  assert.ok(failures[0].includes('801'), failures[0]);
  assert.ok(failures[0].includes('800'), failures[0]);
});

test('大檔在 +300 額度內多 1 行：過；超過預算才紅', () => {
  const within = tempRoot({ [BIG_TS]: 1300 });
  writeLines(within, BIG_TS, 1001);
  const ok = checkCodeBudget({ root: within });
  assert.deepEqual(ok.failures, []);
  assert.deepEqual(ok.notices, []);

  const over = tempRoot({ [BIG_TS]: 1300 });
  writeLines(over, BIG_TS, 1301);
  const { failures } = checkCodeBudget({ root: over });
  assert.equal(failures.length, 1, JSON.stringify(failures));
  assert.ok(failures[0].includes(BIG_TS), failures[0]);
  assert.ok(failures[0].includes('1301'), failures[0]);
  assert.ok(failures[0].includes('1300'), failures[0]);
});

test('大檔比 main 少 50 行：過（不強迫改預算檔，可順手下調）', () => {
  const root = tempRoot({ [BIG_TS]: 1300 });
  writeLines(root, BIG_TS, 950);

  const result = checkCodeBudget({ root });
  assert.deepEqual(result.failures, []);
  assert.ok(result.notices.some((notice) => notice.includes(BIG_TS) && notice.includes('下調')), JSON.stringify(result.notices));
});

test('生成碼、測試檔與 fixture 再大都不算', () => {
  const root = tempRoot({});
  const ignored = [
    'contract/gen/ts/big.ts',
    'cloud/test/fixtures/big.ts',
    'cloud/src/fixtures/big.ts',
    'cloud/src/big.fixture.ts',
    'cloud/src/big.test.ts',
    'android/app/src/test/kotlin/BigTest.kt',
    'android/app/src/androidTest/kotlin/BigTest.kt',
    'android/app/src/main/kotlin/Big.test.kt',
  ];
  for (const path of ignored) writeLines(root, path, 5000);
  const real = 'cloud/src/real.ts';
  writeLines(root, real, 801);

  const { failures } = checkCodeBudget({ root });
  assert.equal(failures.length, 1, JSON.stringify(failures));
  assert.ok(failures[0].includes(real), failures[0]);
  for (const path of ignored) assert.ok(!failures[0].includes(path), failures[0]);
});

test('檔案被刪或改名：預算檔裡的舊名不會讓 CI 紅，提醒清掉', () => {
  const root = tempRoot({ 'cloud/src/oldName.ts': 1200, 'cloud/src/kept.ts': 900 });
  writeLines(root, 'cloud/src/kept.ts', 900);

  const { failures, warnings } = checkCodeBudget({ root });
  assert.deepEqual(failures, []);
  assert.ok(
    warnings.some((warning) => warning.includes('cloud/src/oldName.ts') && warning.includes('清掉')),
    JSON.stringify(warnings),
  );
});

// ── 調高預算要核准 ──────────────────────────────────────────────────

test('調高預算沒貼 code-budget-approved 標籤：紅', () => {
  const failures = checkBudgetRaise({
    baseBudget: { [BIG_TS]: 1000 },
    headBudget: { [BIG_TS]: 1001 },
    labels: [],
  });
  assert.equal(failures.length, 1, JSON.stringify(failures));
  assert.ok(failures[0].includes('code-budget-approved'), failures[0]);
  assert.ok(failures[0].includes(BIG_TS), failures[0]);
  assert.ok(failures[0].includes('1000') && failures[0].includes('1001'), failures[0]);
});

test('調高預算有 code-budget-approved 標籤：過', () => {
  const failures = checkBudgetRaise({
    baseBudget: { [BIG_TS]: 1000 },
    headBudget: { [BIG_TS]: 1001 },
    labels: ['code-budget-approved'],
  });
  assert.deepEqual(failures, []);
});

test('新增的預算條目高於預設 800 行也要標籤', () => {
  const failures = checkBudgetRaise({
    baseBudget: {},
    headBudget: { 'cloud/src/newBig.ts': 900 },
    labels: [],
  });
  assert.equal(failures.length, 1, JSON.stringify(failures));
  assert.ok(failures[0].includes('cloud/src/newBig.ts'), failures[0]);
});

test('下調或刪掉預算條目不用標籤', () => {
  const failures = checkBudgetRaise({
    baseBudget: { [BIG_TS]: 1000, 'cloud/src/deleted.ts': 1200 },
    headBudget: { [BIG_TS]: 900 },
    labels: [],
  });
  assert.deepEqual(failures, []);
});
