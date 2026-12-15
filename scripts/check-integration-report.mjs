#!/usr/bin/env node
// 跨端整合測試的成績單：LocalCloudIntegrationTest 的 6 例要真的跑完，略過不算過。
// 票 #48：以前 CI 沒給位址，6 例全被 assumeTrue 略過，Android 檢查照樣綠。
// 用法：node scripts/check-integration-report.mjs [test-results 目錄]
// CI 會把最後幾行寫進 $GITHUB_STEP_SUMMARY，run 頁面就看得到哪一例沒過。
import { existsSync, readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

/** 要盯的那一班（Kotlin 的 FQN，Gradle 寫進 JUnit XML 的 classname）。 */
export const INTEGRATION_CLASS = 'com.toptomcruise.missy.v2.data.LocalCloudIntegrationTest';

/** 至少要有這麼多例真的跑過：少一例就代表有人刪掉而不是修好。 */
export const MIN_CASES = 6;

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

/** 把讀到的案例轉成「該紅的原因」清單；空的代表這 6 例真的全過。 */
export function judge(cases) {
  if (cases.length === 0) {
    return [
      `沒有任何 ${INTEGRATION_CLASS} 的結果：這 6 例沒跑（位址沒給、本機雲端沒起，或補拉成績單的步驟壞了）`,
    ];
  }
  const failures = [];
  for (const one of cases) {
    if (one.status === 'skipped') failures.push(`${one.name}：略過不算通過，跨端整合測試要真的打本機雲端`);
    if (one.status === 'failed') failures.push(`${one.name}：失敗或錯誤`);
  }
  if (cases.length < MIN_CASES) {
    failures.push(`只跑了 ${cases.length} 例，少於 ${MIN_CASES} 例：少掉的那幾例等於沒人守`);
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
