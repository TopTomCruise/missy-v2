import test from 'node:test';
import assert from 'node:assert/strict';
import { measureCodeBudgetCheck } from './check-effectiveness.mjs';

test('量測有無 check-code-budget 的攔錯、誤擋與耗時', () => {
  const report = measureCodeBudgetCheck();

  assert.equal(report.目標檢查, 'scripts/check-code-budget.mjs');
  assert.ok(report.有無檢查比較.無檢查.缺陷案數 >= 4);
  assert.ok(report.有無檢查比較.無檢查.合法案數 >= 4);

  // 無檢查基準：全部放行 -> 攔錯 0、漏攔全部、誤擋 0
  assert.equal(report.有無檢查比較.無檢查.攔錯, 0);
  assert.equal(report.有無檢查比較.無檢查.漏攔, report.有無檢查比較.無檢查.缺陷案數);
  assert.equal(report.有無檢查比較.無檢查.誤擋, 0);

  // 有檢查：攔下所有注入缺陷且不誤擋合法案，並記錄實測耗時
  assert.equal(report.有無檢查比較.有檢查.攔錯, report.有無檢查比較.有檢查.缺陷案數);
  assert.equal(report.有無檢查比較.有檢查.漏攔, 0);
  assert.equal(report.有無檢查比較.有檢查.誤擋, 0);
  assert.ok(Number.isFinite(report.有無檢查比較.有檢查.耗時毫秒));
  assert.ok(report.有無檢查比較.有檢查.耗時毫秒 >= 0);

  assert.equal(report.建議, '保留');
});

test('列出局部測試與完整 CI 分工', () => {
  const report = measureCodeBudgetCheck();
  assert.ok(Array.isArray(report.局部與CI分工.局部快速檢查));
  assert.ok(report.局部與CI分工.局部快速檢查.some((item) => item.includes('check-code-budget.mjs')));
  assert.ok(report.局部與CI分工.局部快速檢查.some((item) => item.includes('check-docs.mjs')));
  assert.ok(Array.isArray(report.局部與CI分工.完整CI));
  assert.ok(report.局部與CI分工.完整CI.some((item) => item.includes('check-docs.yml')));
  assert.ok(report.局部與CI分工.完整CI.some((item) => item.includes('android')));
});
