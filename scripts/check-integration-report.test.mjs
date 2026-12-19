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
  REQUIRED_SCENARIOS,
  check,
  judge,
  parseCases,
  run,
} from './check-integration-report.mjs';

// 必要情境：id 是穩定的行為識別，寫在 Kotlin 測試名的開頭；後面才是給人看的顯示名稱，
// 顯示名稱可以改，id 改了就是另一個情境。名稱照抄 LocalCloudIntegrationTest：
// 略過時訊息要看得出是哪一題沒跑。
const SCENARIOS = [
  { id: 'it-confirm-fact', name: '確認一句後雲端事實等於那一句，重開 Vault 仍在' },
  { id: 'it-blank-rejected', name: '空白被擋：本機不收空白文字，伺服器也拒絕空白事實' },
  { id: 'it-resend-dedupe', name: '同一筆回應遺失後重送只有一筆事實' },
  { id: 'it-conflict-retry', name: '衝突後輸入還在，重送用最新版本送達' },
  { id: 'it-todo-reply-due', name: '待辦回覆：模型讀懂後改期限，回執後補拉，新期限出現' },
  { id: 'it-todo-reply-invalid', name: '看不出期限時伺服器回 4xx、期限不變、輸入留著可以放棄' },
  { id: 'it-todo-online-due', name: '連網改期限：4 秒內復原不送、逾時只送一次，回執補拉後三處日期一致' },
  { id: 'it-todo-online-invalid', name: '連網改期限看不懂時期限不變、原文留著可以放棄' },
  { id: 'it-legacy-lost', name: '帶舊列升級：套用後回應遺失，重開讀原字，同一個 id 重送只生效一次' },
  { id: 'it-legacy-conflict', name: '帶舊列升級：雲端先改過，衝突後按重試換新 id 才送得達' },
  { id: 'it-call-handoff', name: '交接進來的分段照常上傳，草稿也產得出來' },
];

/** 報告裡的一列測試名：`<id> · <顯示名稱>`。 */
const label = (scenario, name = scenario.name) => `${scenario.id} · ${name}`;

const CASES = SCENARIOS.map((one) => label(one));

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

test('必要情境全過：每一例都讀得到，狀態是 passed', () => {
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

test('必要情境全過：沒有話要說', () => {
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

test('缺項：少一例（被刪掉），紅，訊息指出缺的是哪一個必要情境', () => {
  const failures = judge(parseCases(suite(allPassed().slice(0, MIN_CASES - 1))));
  assert.equal(failures.length, 1, JSON.stringify(failures));
  assert.ok(failures[0].includes(SCENARIOS.at(-1).id), failures[0]);
});

test('同名重複：一例被換成別例重複跑，紅，並指出被頂替的那一情境', () => {
  const cases = allPassed();
  cases[3] = testcase(CASES[4]);
  const failures = judge(parseCases(suite(cases)));
  assert.ok(failures.some((failure) => failure.includes(SCENARIOS[3].id)), failures.join('\n'));
});

test('同名重複：同一個必要情境出現兩次就紅，即使全部 id 都在', () => {
  const cases = [...allPassed(), testcase(CASES[0])];
  const failures = judge(parseCases(suite(cases)));
  assert.equal(failures.length, 1, failures.join('\n'));
  assert.ok(failures[0].includes(SCENARIOS[0].id), failures[0]);
});

test('無關替補：一例換成同班但不相干的案例，紅，並指出被頂替的那一情境', () => {
  const cases = allPassed();
  cases[1] = testcase('不相干的案例：畫面標題看得到');
  const failures = judge(parseCases(suite(cases)));
  assert.ok(failures.some((failure) => failure.includes(SCENARIOS[1].id)), failures.join('\n'));
});

test('合法新增案例：多一例不在必要清單裡，綠', () => {
  const cases = [
    ...allPassed(),
    testcase('it-new-scenario · 新加的必要情境還沒進清單'),
    testcase('順手多寫的案例：畫面看得到'),
  ];
  assert.deepEqual(judge(parseCases(suite(cases))), []);
});

test('改顯示名稱：id 沒變、文字改了，綠', () => {
  const cases = allPassed();
  cases[2] = testcase(label(SCENARIOS[2], '顯示名稱改過：重送仍然只有一筆事實'));
  assert.deepEqual(judge(parseCases(suite(cases))), []);
});

test('必要清單與真的測試來源對得上：每個 id 在 LocalCloudIntegrationTest 出現一次', () => {
  const source = readFileSync(
    join(
      import.meta.dirname,
      '..',
      'android', 'app', 'src', 'test', 'kotlin', 'com', 'toptomcruise', 'missy', 'v2', 'data',
      'LocalCloudIntegrationTest.kt',
    ),
    'utf8',
  );
  const ids = [...source.matchAll(/fun `([^`]*)`\(\)/g)]
    .map((match) => /^([a-z0-9]+(?:-[a-z0-9]+)*)\s*·\s*/.exec(match[1]))
    .filter(Boolean)
    .map((match) => match[1]);
  assert.deepEqual(ids.toSorted(), REQUIRED_SCENARIOS.map((one) => one.id).toSorted());
});

test('一例都沒有（測試沒跑）：紅', () => {
  const failures = judge([]);
  assert.equal(failures.length, 1, JSON.stringify(failures));
});

// ── 讀檔案 ──────────────────────────────────────────────────────────

test('報告目錄裡有這個類別：讀得到每一例', () => {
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

test('目錄裡只有別的測試：紅（等於必要情境都沒跑）', () => {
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
