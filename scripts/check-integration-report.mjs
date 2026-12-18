#!/usr/bin/env node
// 跨端整合測試的成績單：LocalCloudIntegrationTest 的必要情境要各自真的跑完，略過不算過。
// 票 #48：以前 CI 沒給位址，6 例全被 assumeTrue 略過，Android 檢查照樣綠。
// 票 #148：只數「幾例」時，同名重複或無關案例可以頂替缺掉的那一例。現在每個必要情境
// 有一個穩定 id，寫在 Kotlin 測試名的開頭（`<id> · <顯示名稱>`）；判讀只認 id，
// 顯示名稱可以改，多出來的新案例也不影響。
// 用法：node scripts/check-integration-report.mjs [test-results 目錄]
// CI 會把最後幾行寫進 $GITHUB_STEP_SUMMARY，run 頁面就看得到哪一例沒過。
import { existsSync, readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

/** 要盯的那一班（Kotlin 的 FQN，Gradle 寫進 JUnit XML 的 classname）。 */
export const INTEGRATION_CLASS = 'com.toptomcruise.missy.v2.data.LocalCloudIntegrationTest';

/**
 * 必要情境清單：只有這一處。判讀只認 id，所以顯示名稱改了也不會紅；同名重複、被換成無關
 * 案例、少一例，都因為對不到 id 而紅。
 * 要加一個必要情境（票 #149）：在 LocalCloudIntegrationTest 的測試名前寫一個新 id，再往
 * 下面加一行，兩邊的 id 一樣就好。
 */
export const REQUIRED_SCENARIOS = [
  { id: 'it-confirm-fact', what: '確認一句後雲端事實等於那一句，重開本機金庫仍在' },
  { id: 'it-blank-rejected', what: '空白被擋：本機不收空白文字，伺服器也拒絕' },
  { id: 'it-resend-dedupe', what: '回應遺失後重送只有一筆事實' },
  { id: 'it-conflict-retry', what: '版本衝突後輸入還在，重送用最新版本送達' },
  { id: 'it-todo-reply-due', what: '待辦回覆後模型改期限，回執後補拉，新期限出現' },
  { id: 'it-todo-reply-invalid', what: '看不出期限時伺服器回 4xx、期限不變、輸入留著可以放棄' },
  { id: 'it-todo-online-due', what: '連網改期限 4 秒內復原不送、逾時只送一次，回執補拉後日期一致' },
  { id: 'it-todo-online-invalid', what: '連網改期限看不懂時期限不變、原文留著可以放棄' },
  { id: 'it-legacy-lost', what: '帶舊列升級：套用後回應遺失，重開讀原字，同一個 id 重送只生效一次' },
  { id: 'it-legacy-conflict', what: '帶舊列升級：雲端先改過，衝突後按重試換新 id 才送得達' },
  { id: 'it-call-handoff', what: '助手交接進來的分段照常上傳，草稿也產得出來' },
];

/** 至少要看到這麼多必要情境各自通過；少一個就代表有人刪掉而不是修好。 */
export const MIN_CASES = REQUIRED_SCENARIOS.length;

const DEFAULT_DIR = join('android', 'app', 'build', 'test-results', 'testDebugUnitTest');

const ENTITIES = { '&lt;': '<', '&gt;': '>', '&quot;': '"', '&apos;': "'", '&amp;': '&' };

const decode = (text) => text.replace(/&(?:lt|gt|quot|apos|amp);/g, (entity) => ENTITIES[entity]);

function attributes(raw) {
  const found = {};
  for (const match of raw.matchAll(/([\w:-]+)\s*=\s*"([^"]*)"/g)) found[match[1]] = decode(match[2]);
  return found;
}

/**
 * 一份 JUnit XML 裡屬於這一班的每一列測試。只讀 Gradle 實際寫出來的欄位：
 * testcase 的 classname／name，身體裡有沒有 skipped、failure、error 三個子元素。
 */
export function parseCases(xml, className = INTEGRATION_CLASS) {
  const cases = [];
  for (const match of xml.matchAll(/<testcase\b([^>]*?)(?:\/>|>([\s\S]*?)<\/testcase>)/g)) {
    const attrs = attributes(match[1]);
    if (attrs.classname !== className) continue;
    const body = match[2] ?? '';
    const status = /<skipped\b/.test(body) ? 'skipped' : /<(?:failure|error)\b/.test(body) ? 'failed' : 'passed';
    // Kotlin 的方法名到 XML 會多一組括號；摘要給人看的，去掉它。
    cases.push({ name: (attrs.name ?? '(沒有名字)').replace(/\(\)$/, ''), status });
  }
  return cases;
}

/** 測試名開頭的穩定識別：`<id> · <顯示名稱>`（只有 id 沒有顯示名稱也收）。 */
const SCENARIO_ID = /^([a-z0-9]+(?:-[a-z0-9]+)*)(?:\s*·\s*|$)/;

function scenarioId(name) {
  const match = SCENARIO_ID.exec(name);
  return match ? match[1] : null;
}

/** 把讀到的案例轉成「該紅的原因」清單；空的代表每個必要情境都真的全過。 */
export function judge(cases) {
  if (cases.length === 0) {
    return [
      `沒有任何 ${INTEGRATION_CLASS} 的結果：這 ${MIN_CASES} 例沒跑（位址沒給、本機雲端沒起，或補拉成績單的步驟壞了）`,
    ];
  }
  const failures = [];
  // 同一個 id 出現在幾列：一列都不缺才算那一個情境通過，兩列以上就分不出哪一列是真的。
  const seen = new Map();
  for (const one of cases) {
    const id = scenarioId(one.name);
    if (id !== null) seen.set(id, [...(seen.get(id) ?? []), one.name]);
    if (one.status === 'skipped') failures.push(`${one.name}：略過不算通過，跨端整合測試要真的打本機雲端`);
    if (one.status === 'failed') failures.push(`${one.name}：失敗或錯誤`);
  }
  for (const [id, names] of seen) {
    if (names.length > 1) {
      const distinct = [...new Set(names)].join('、');
      failures.push(`${id}：同一個必要情境出現 ${names.length} 次（${distinct}），分不出哪一例才是真的`);
    }
  }
  for (const scenario of REQUIRED_SCENARIOS) {
    if (!seen.has(scenario.id)) {
      failures.push(`${scenario.id}（${scenario.what}）：這一個必要情境沒有結果，被刪掉或換成別的案例`);
    }
  }
  return failures;
}

/** 讀一個 test-results 目錄；目錄或檔案不見就當紅（fail closed，不悄悄放過）。 */
export function check({ dir = DEFAULT_DIR, className = INTEGRATION_CLASS } = {}) {
  if (!existsSync(dir) || !statSync(dir).isDirectory()) {
    return { cases: [], failures: [`找不到 test-results 目錄 ${dir}：測試沒跑，或補拉成績單的步驟被改壞了`] };
  }
  const cases = [];
  for (const file of readdirSync(dir).filter((name) => name.endsWith('.xml')).sort()) {
    cases.push(...parseCases(readFileSync(join(dir, file), 'utf8'), className));
  }
  return { cases, failures: judge(cases) };
}

/** 印出每一例、把結論寫進 step summary；回傳結束碼（有紅就是 1）。 */
export function run({ dir = DEFAULT_DIR, className = INTEGRATION_CLASS, summaryPath, out = console.log } = {}) {
  const { cases, failures } = check({ dir, className });
  for (const one of cases) out(`${one.status} ${one.name}`);
  for (const failure of failures) out(`✗ ${failure}`);

  const skipped = cases.filter((one) => one.status === 'skipped').length;
  const failed = cases.filter((one) => one.status === 'failed').length;
  const rows = [
    `### 跨端整合測試（${className.split('.').at(-1)}）：${cases.length} 例，${failed} 失敗，${skipped} 略過`,
    '',
    '| 結果 | 案例 |',
    '| --- | --- |',
    ...cases.map((one) => `| ${one.status} | ${one.name} |`),
  ];
  if (failures.length > 0) rows.push('', '**紅的原因**', ...failures.map((failure) => `- ${failure}`));
  const summary = `${rows.join('\n')}\n`;
  out(summary);
  if (summaryPath) writeFileSync(summaryPath, summary);
  return { exitCode: failures.length > 0 ? 1 : 0, cases, failures };
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const { exitCode } = run({ dir: process.argv[2] ?? DEFAULT_DIR, summaryPath: process.env.GITHUB_STEP_SUMMARY });
  process.exit(exitCode);
}
