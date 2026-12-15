// 跨端整合測試成績單的判斷只測匯出的純函式：輸入 JUnit XML，輸出「哪一例沒過」。
// 執行：node --test scripts/check-integration-report.test.mjs
import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, writeFileSync, readFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

import {
  INTEGRATION_CLASS,
  MIN_CASES,
  check,
  judge,
  parseCases,
  run,
} from './check-integration-report.mjs';

// 六個案例的名字照抄 LocalCloudIntegrationTest：略過時訊息要看得出是哪一題沒跑。
const CASES = [
  '確認一句後雲端事實等於那一句，重開 Vault 仍在',
  '空白被擋：本機不進佇列，伺服器也拒絕空白事實',
  '同一筆回應遺失後重送只有一筆事實',
  '衝突後輸入還在，重送用最新版本送達',
  '待辦回覆：模型讀懂後改期限，回執後補拉，新期限出現',
  '看不出期限時伺服器回 4xx、期限不變、輸入留著可以放棄',
];

/** 一列測試；body 放 <skipped/>、<failure> 或 <error>，空字串代表通過。 */
function testcase(name, body = '', className = INTEGRATION_CLASS) {
  const head = `  <testcase name="${name}()" classname="${className}" time="0.42"`;
  return body === '' ? `${head}/>` : `${head}>\n    ${body}\n  </testcase>`;
}

function suite(cases, className = INTEGRATION_CLASS) {
  const skipped = cases.filter((one) => one.includes('<skipped')).length;
  const failures = cases.filter((one) => one.includes('<failure')).length;
  return `<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="${className}" tests="${cases.length}" skipped="${skipped}" failures="${failures}" errors="0" timestamp="2026-12-15T08:38:30" hostname="runner" time="4.1">
<properties/>
${cases.join('\n')}
</testsuite>`;
}

/** 把一份報告放進暫存目錄，回傳目錄路徑。 */
function reportDir(...suites) {
  const dir = mkdtempSync(join(tmpdir(), 'integration-report-'));
  suites.forEach((xml, index) => writeFileSync(join(dir, `TEST-${index}.xml`), xml));
  return dir;
}

const allPassed = () => CASES.map((name) => testcase(name));

// ── 解析 ────────────────────────────────────────────────────────────

test('六例全過：每一例都讀得到，狀態是 passed', () => {
  const cases = parseCases(suite(allPassed()));
  assert.equal(cases.length, MIN_CASES);
  assert.deepEqual(
    cases.map((one) => one.status),
    Array(MIN_CASES).fill('passed'),
  );
  assert.deepEqual(
    cases.map((one) => one.name),
    CASES,
  );
});

test('別的測試類別不算數：只挑這一班', () => {
  const other = suite([testcase('unrelated', '', 'com.toptomcruise.missy.v2.ui.HomeTest')], 'com.toptomcruise.missy.v2.ui.HomeTest');
  assert.deepEqual(parseCases(other), []);
});

// ── 判斷 ────────────────────────────────────────────────────────────

test('六例全過：沒有話要說', () => {
  assert.deepEqual(judge(parseCases(suite(allPassed()))), []);
});

test('有一例被 assumeTrue 略過：紅，而且要指出是哪一題', () => {
  const cases = allPassed();
  cases[2] = testcase(CASES[2], '<skipped message="跨端整合測試預設略過"/>');
  const failures = judge(parseCases(suite(cases)));
  assert.equal(failures.length, 1, JSON.stringify(failures));
  assert.ok(failures[0].includes(CASES[2]), failures[0]);
  assert.ok(failures[0].includes('略過'), failures[0]);
});

test('有一例失敗：紅', () => {
  const cases = allPassed();
  cases[4] = testcase(CASES[4], '<failure message="expected due 2026-01-09">boom</failure>');
  const failures = judge(parseCases(suite(cases)));
  assert.equal(failures.length, 1, JSON.stringify(failures));
  assert.ok(failures[0].includes(CASES[4]), failures[0]);
});

test('有一例錯誤：紅', () => {
  const cases = allPassed();
  cases[0] = testcase(CASES[0], '<error message="connect refused">boom</error>');
  assert.equal(judge(parseCases(suite(cases))).length, 1);
});

test('少一例（被刪掉）：紅，人數不足就不算 6 例都跑過', () => {
  const failures = judge(parseCases(suite(allPassed().slice(0, MIN_CASES - 1))));
  assert.equal(failures.length, 1, JSON.stringify(failures));
  assert.ok(failures[0].includes(String(MIN_CASES)), failures[0]);
});

test('一例都沒有（測試沒跑）：紅', () => {
  const failures = judge([]);
  assert.equal(failures.length, 1, JSON.stringify(failures));
});

// ── 讀檔案 ──────────────────────────────────────────────────────────

test('報告目錄裡有這個類別：讀得到六例', () => {
  const dir = reportDir(suite(allPassed()));
  const { cases, failures } = check({ dir });
  assert.deepEqual(failures, []);
  assert.equal(cases.length, MIN_CASES);
});

test('報告目錄不存在：紅，不是悄悄放過', () => {
  const { failures } = check({ dir: join(tmpdir(), `不存在的目錄-${Date.now()}`) });
  assert.equal(failures.length, 1, JSON.stringify(failures));
  assert.ok(failures[0].includes('test-results'), failures[0]);
});

test('目錄裡只有別的測試：紅（等於這 6 例沒跑）', () => {
  const dir = reportDir(suite([testcase('unrelated', '', 'com.toptomcruise.missy.v2.ui.HomeTest')], 'com.toptomcruise.missy.v2.ui.HomeTest'));
  assert.equal(check({ dir }).failures.length, 1);
});

// ── 主程式 ──────────────────────────────────────────────────────────

test('跑起來：成功或失敗都把人看得懂的清單印出來，並寫進 step summary', () => {
  const dir = reportDir(suite(allPassed()));
  const summary = join(dir, 'summary.md');
  const lines = [];
  const result = run({ dir, summaryPath: summary, out: (line) => lines.push(line) });
  assert.equal(result.exitCode, 0, lines.join('\n'));
  assert.ok(lines.some((line) => line.includes(`passed ${CASES[0]}`)), lines.join('\n'));
  const written = readFileSync(summary, 'utf8');
  for (const name of CASES) assert.ok(written.includes(name), `${name} 沒進 step summary`);
  assert.ok(written.includes(`${MIN_CASES}`), written);
});

test('跑起來：紅的時候結束碼不是 0，summary 說出哪一例沒過', () => {
  const cases = allPassed();
  cases[1] = testcase(CASES[1], '<skipped message="沒有給位址"/>');
  const dir = reportDir(suite(cases));
  const summary = join(dir, 'summary.md');
  const lines = [];
  const result = run({ dir, summaryPath: summary, out: (line) => lines.push(line) });
  assert.equal(result.exitCode, 1);
  const written = readFileSync(summary, 'utf8');
  assert.ok(written.includes(CASES[1]), written);
  assert.ok(lines.some((line) => line.includes(CASES[1])), lines.join('\n'));
});

test('跑起來：目錄整份不見時也寫得出 summary（CI 才看得到原因）', () => {
  const summary = join(mkdtempSync(join(tmpdir(), 'integration-report-')), 'summary.md');
  const result = run({ dir: join(tmpdir(), `不存在-${Date.now()}`), summaryPath: summary, out: () => {} });
  assert.equal(result.exitCode, 1);
  assert.ok(readFileSync(summary, 'utf8').includes('test-results'));
});

test('暫存目錄裡的檔案真的存在（測試自己沒有寫錯路徑）', () => {
  const dir = reportDir(suite(allPassed()));
  mkdirSync(dir, { recursive: true });
  assert.ok(readFileSync(join(dir, 'TEST-0.xml'), 'utf8').includes(INTEGRATION_CLASS));
});
