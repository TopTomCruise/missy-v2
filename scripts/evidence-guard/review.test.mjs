import { mkdtempSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import {
  validateItem,
  evaluateRootCauseHistory,
  runFixtures,
  summarizeCheckEffectiveness,
} from './guard.mjs';
import { FIXTURE_HISTORY as h, FIXTURE_ITEMS } from './fixtures.mjs';

test('check 同根因第二次退修不得直接放行', (t) => {
  const cli = fileURLToPath(new URL('./guard.mjs', import.meta.url));
  const dir = mkdtempSync(join(tmpdir(), 'guard-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const file = join(dir, 'history.json');
  writeFileSync(file, JSON.stringify(h.slice(0, 2)));
  const r = spawnSync(process.execPath, [cli, 'check', file], { encoding: 'utf8' });
  assert.equal(JSON.parse(r.stdout).ok, false);
});

test('回查重跑漏掉上次失敗的舊錯不得續行', () => {
  const [a, b, v] = h;
  const [one, two] = v.oldFaults;
  const result = evaluateRootCauseHistory([
    a,
    b,
    { ...v, id: 'failed', oldFaults: [one, { ...two, blocked: false }] },
    { ...v, id: 'partial', oldFaults: [one] },
  ]);
  assert.equal(result.byRootCause[a.rootCauseId].allowResume, false);
});

test('模型結果符合預期不構成語意誤判', () => {
  const item = FIXTURE_ITEMS.find((x) => x.id === 'ok-semantic-real-model');
  const [e] = item.evidences;
  assert.equal(validateItem({ ...item, evidences: [{ ...e, actual: e.expected }] }).ok, false);
});

test('未提供回查紀錄時次數未測', () => {
  const stats = summarizeCheckEffectiveness([{ expectPass: true, actualPass: true }]);
  assert.equal(stats.二次退修回查次數, '未測');
});

test('同根因驗證通過後再犯共進入回查兩次', () => {
  const [a, b, v] = h;
  const report = runFixtures(FIXTURE_ITEMS, { historyEvents: [a, b, v, { ...a, id: 'third' }] });
  assert.equal(report.summary.二次退修回查次數, 2);
});

test('批次空項拒收且保留下一筆結果', () => {
  const report = runFixtures([null, h[0]]);
  assert.deepEqual(report.results.map((x) => x.ok), [false, true]);
});

test('未知分類 constructor 應拒收', () => {
  assert.equal(validateItem({ ...h[0], issueKind: 'constructor' }).ok, false);
});

test('根因名稱 constructor 也要獨立計次', () => {
  const r = evaluateRootCauseHistory(h.slice(0, 2).map((x) => ({ ...x, rootCauseId: 'constructor' })));
  assert.equal(r.escalatedCount, 1);
});
