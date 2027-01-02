#!/usr/bin/env node
// 流程檢查效益量測：以虛構暫存專案實測有無 scripts/check-code-budget.mjs 時的攔錯、誤擋與耗時，
// 並列出局部快速檢查與完整 CI 的分工。
// 用法：node scripts/eval/check-effectiveness.mjs
import { mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { performance } from 'node:perf_hooks';
import { fileURLToPath } from 'node:url';

import { APPROVED_LABEL, checkBudgetRaise, checkCodeBudget } from '../check-code-budget.mjs';

function makeTempProject(budget, files) {
  const root = mkdtempSync(join(tmpdir(), 'missy-check-eff-'));
  writeFileSync(join(root, 'code-budget.json'), JSON.stringify(budget));
  for (const [path, lineCount] of Object.entries(files)) {
    const full = join(root, path);
    mkdirSync(dirname(full), { recursive: true });
    writeFileSync(full, `${Array.from({ length: lineCount }, (_, i) => `// line ${i + 1}`).join('\n')}\n`);
  }
  return root;
}

function buildFixtures() {
  return [
    {
      name: '新檔超過 800 行（801 行）',
      isDefect: true,
      run: () => {
        const root = makeTempProject({}, { 'cloud/src/newBig.ts': 801 });
        try {
          return checkCodeBudget({ root }).failures.length > 0;
        } finally {
          rmSync(root, { recursive: true, force: true });
        }
      },
    },
    {
      name: '已列管大檔超出預算 1 行（1301 > 1300）',
      isDefect: true,
      run: () => {
        const root = makeTempProject({ 'cloud/src/big.ts': 1300 }, { 'cloud/src/big.ts': 1301 });
        try {
          return checkCodeBudget({ root }).failures.length > 0;
        } finally {
          rmSync(root, { recursive: true, force: true });
        }
      },
    },
    {
      name: '未貼核准標籤調高既有預算',
      isDefect: true,
      run: () => checkBudgetRaise({ baseBudget: { 'cloud/src/big.ts': 1000 }, headBudget: { 'cloud/src/big.ts': 1001 }, labels: [] }).length > 0,
    },
    {
      name: '未貼核准標籤新增高於 800 的預算條目',
      isDefect: true,
      run: () => checkBudgetRaise({ baseBudget: {}, headBudget: { 'cloud/src/newBig.ts': 900 }, labels: [] }).length > 0,
    },
    {
      name: '新檔剛好 800 行（邊界合法）',
      isDefect: false,
      run: () => {
        const root = makeTempProject({}, { 'cloud/src/ok.ts': 800 });
        try {
          return checkCodeBudget({ root }).failures.length > 0;
        } finally {
          rmSync(root, { recursive: true, force: true });
        }
      },
    },
    {
      name: '大檔在餘裕內多 1 行（1001 <= 1300）',
      isDefect: false,
      run: () => {
        const root = makeTempProject({ 'cloud/src/big.ts': 1300 }, { 'cloud/src/big.ts': 1001 });
        try {
          return checkCodeBudget({ root }).failures.length > 0;
        } finally {
          rmSync(root, { recursive: true, force: true });
        }
      },
    },
    {
      name: '測試檔、fixture 與生成碼超過 800 行不攔',
      isDefect: false,
      run: () => {
        const root = makeTempProject({}, {
          'contract/gen/ts/big.ts': 2000,
          'cloud/src/big.test.ts': 2000,
          'cloud/src/fixtures/big.ts': 2000,
          'android/app/src/test/kotlin/BigTest.kt': 2000,
        });
        try {
          return checkCodeBudget({ root }).failures.length > 0;
        } finally {
          rmSync(root, { recursive: true, force: true });
        }
      },
    },
    {
      name: '貼了核准標籤調高預算（合法）',
      isDefect: false,
      run: () =>
        checkBudgetRaise({
          baseBudget: { 'cloud/src/big.ts': 1000 },
          headBudget: { 'cloud/src/big.ts': 1001 },
          labels: [APPROVED_LABEL],
        }).length > 0,
    },
    {
      name: '下調或移除預算條目（合法）',
      isDefect: false,
      run: () =>
        checkBudgetRaise({
          baseBudget: { 'cloud/src/big.ts': 1000, 'cloud/src/old.ts': 1200 },
          headBudget: { 'cloud/src/big.ts': 900 },
          labels: [],
        }).length > 0,
    },
  ];
}

function tally(fixtures, decide) {
  const start = performance.now();
  let caught = 0;
  let missed = 0;
  let falsePositive = 0;
  const defectCount = fixtures.filter((f) => f.isDefect).length;
  const validCount = fixtures.length - defectCount;

  for (const fixture of fixtures) {
    const blocked = decide(fixture);
    if (fixture.isDefect) {
      if (blocked) caught += 1;
      else missed += 1;
    } else if (blocked) {
      falsePositive += 1;
    }
  }
  const elapsedMs = Number((performance.now() - start).toFixed(3));
  return {
    總案數: fixtures.length,
    缺陷案數: defectCount,
    合法案數: validCount,
    攔錯: caught,
    漏攔: missed,
    誤擋: falsePositive,
    耗時毫秒: elapsedMs,
  };
}

export function measureCodeBudgetCheck() {
  const fixtures = buildFixtures();
  const withoutCheck = tally(fixtures, () => false);
  const withCheck = tally(fixtures, (fixture) => fixture.run());
  const recommendation = withCheck.漏攔 === 0 && withCheck.誤擋 === 0 ? '保留' : '需檢討';

  return {
    資料: '虛構暫存專案',
    目標檢查: 'scripts/check-code-budget.mjs',
    有無檢查比較: {
      無檢查: withoutCheck,
      有檢查: withCheck,
    },
    局部與CI分工: {
      局部快速檢查: [
        'node scripts/check-docs.mjs（文件預算與禁用路徑，推送前秒級執行）',
        'node scripts/check-code-budget.mjs（正式程式檔行數上限，推送前秒級執行）',
        'node --test scripts/eval/*.test.mjs（本次改動相關的局部單元測試）',
      ],
      完整CI: [
        '.github/workflows/check-docs.yml（docs、code-budget、decisions 與 eval 測試；依改動區塊觸發 contract 與 cloud）',
        '.github/workflows/check-pr.yml（PR 票號、技能、離線佇列守門、預算調高標籤與新資料表原因）',
        '.github/workflows/android.yml／android-test-selected.yml（跨端整合與模擬器／選定 Android 測試，不在 8GB 本機全跑）',
      ],
    },
    建議: recommendation,
  };
}

const isMain = process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isMain) {
  console.log(JSON.stringify(measureCodeBudgetCheck(), null, 2));
}
