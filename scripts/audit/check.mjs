#!/usr/bin/env node
// #658 重構前雙端唯讀體檢檢核器：
// 1. 實跑 Cloud v48 + DirectoryDO + Android Vault.sq 之 SQLite EXPLAIN QUERY PLAN
// 2. 驗證重試/逾時/jitter、全部 13 個 DO alarm 來源、冪等矩陣、死碼證據與零業務改動
// 3. 沿用 #640 scripts/inventory/check.mjs 的 scanSensitiveContent 與 checkZeroBusinessDiff，不重複造輪子
// 用法：node scripts/audit/check.mjs [--summary | --json | --check-diff <base...head>]
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { checkZeroBusinessDiff, scanSensitiveContent } from '../inventory/check.mjs';
import { runAllExplainPlans } from './explain.mjs';
import {
  ALARM_SOURCES,
  BASELINE,
  DEAD_CODE_INVENTORY,
  IDEMPOTENCY_MATRIX,
  LOOP_WRITES_AND_NO_WHERE,
  QUERY_PLAN_SPECS,
  RESIDUAL_RISKS,
  RETRY_TIMEOUT_HIERARCHY,
  TOP_HOTSPOTS,
} from './findings.mjs';

export { checkZeroBusinessDiff, scanSensitiveContent };

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
const nonEmpty = (v) => typeof v === 'string' && v.trim().length > 0;

function countFileLines(filePath) {
  const raw = readFileSync(filePath, 'utf8').replace(/\r\n?/g, '\n');
  if (raw === '') return 0;
  const parts = raw.split('\n');
  return raw.endsWith('\n') ? parts.length - 1 : parts.length;
}

function validateEvidence(label, list, root, push) {
  if (!Array.isArray(list) || list.length === 0) {
    push(`${label} 缺少 evidence`);
    return;
  }
  for (const ev of list) {
    if (!nonEmpty(ev?.file) || !Number.isInteger(ev?.line) || ev.line < 1) {
      push(`${label} evidence 格式錯誤`);
      continue;
    }
    const full = join(root, ev.file);
    if (!existsSync(full)) {
      push(`${label} evidence 檔案不存在：${ev.file}`);
      continue;
    }
    const maxLine = countFileLines(full);
    if (ev.line > maxLine) {
      push(`${label} evidence 行號超出檔尾：${ev.file}:${ev.line} > ${maxLine}`);
    }
  }
}

/** 從 workspace-do.ts scheduleEarliestAlarm() 的 expiry 陣列解析頂層來源識別（處理巢狀括號參數）。 */
export function extractAlarmSourceSymbols(workspaceDoSource) {
  const match = workspaceDoSource.match(/for \(const expiry of \[([^\]]+)\]\)/);
  if (!match) return null;
  const raw = match[1];
  const parts = [];
  let depth = 0;
  let current = '';
  for (const ch of raw) {
    if (ch === '(') depth += 1;
    else if (ch === ')') depth -= 1;
    if (ch === ',' && depth === 0) {
      parts.push(current.trim());
      current = '';
    } else {
      current += ch;
    }
  }
  if (current.trim()) parts.push(current.trim());
  return parts.map((expr) =>
    expr
      .replace(/\(.*$/, '')
      .replace(/^this\./, '')
      .replace(/^dealClose\./, ''),
  );
}

export async function checkAudit(snapshot, { root = ROOT } = {}) {
  const errors = [];
  const push = (msg) => errors.push(msg);

  if (!snapshot || typeof snapshot !== 'object') {
    return { ok: false, errors: ['snapshot 必須是物件'], planReport: null };
  }

  const {
    baseline,
    queryPlanSpecs = [],
    loopWritesAndNoWhere = [],
    retryTimeoutHierarchy = [],
    alarmSources = [],
    idempotencyMatrix = [],
    deadCodeInventory = [],
    topHotspots = [],
    residualRisks = [],
  } = snapshot;

  if (!baseline || !nonEmpty(baseline.v2Commit)) push('baseline.v2Commit 缺漏');

  // 1. 實跑 SQLite EXPLAIN QUERY PLAN 並核對宣告（必須同時涵蓋 cloud 與 android 兩端）
  const VALID_IMPACTS = new Set(['verified_hotspot', 'plan_hotspot_unverified', 'unverified', 'ok_indexed']);
  let planReport = null;
  if (!Array.isArray(queryPlanSpecs) || queryPlanSpecs.length === 0) {
    push('queryPlanSpecs 不可為空');
  } else {
    const sides = new Set(queryPlanSpecs.map((s) => s?.side));
    for (const reqSide of ['cloud', 'android']) {
      if (!sides.has(reqSide)) push(`queryPlanSpecs 缺少 ${reqSide} 端查詢計畫`);
    }
    try {
      planReport = await runAllExplainPlans({ root, specs: queryPlanSpecs });
      for (const spec of queryPlanSpecs) {
        if (!nonEmpty(spec?.trigger)) push(`query ${spec?.id} 缺少 trigger`);
        if (!VALID_IMPACTS.has(spec?.impact)) push(`query ${spec?.id} impact 無效：${String(spec?.impact)}`);
        validateEvidence(`query ${spec?.id}`, spec?.evidence, root, push);
        const row = planReport.results.find((r) => r.id === spec.id);
        if (!row) {
          push(`query ${spec.id} 缺少實跑結果`);
          continue;
        }
        if (row.hasFullTableScan !== spec.expectsFullScan) {
          push(`query ${spec.id} expectsFullScan=${spec.expectsFullScan} 與實跑不符（actual=${row.hasFullTableScan}, plan=${JSON.stringify(row.plan)}）`);
        }
        if (typeof spec.expectsFullIndexScan === 'boolean' && row.hasFullIndexScan !== spec.expectsFullIndexScan) {
          push(`query ${spec.id} expectsFullIndexScan=${spec.expectsFullIndexScan} 與實跑不符（actual=${row.hasFullIndexScan}, plan=${JSON.stringify(row.plan)}）`);
        }
        if (typeof spec.expectsTempBTree === 'boolean' && row.hasTempBTree !== spec.expectsTempBTree) {
          push(`query ${spec.id} expectsTempBTree=${spec.expectsTempBTree} 與實跑不符（actual=${row.hasTempBTree}, plan=${JSON.stringify(row.plan)}）`);
        }
        if (spec.expectsIndexName && !row.plan.some((l) => l.includes(spec.expectsIndexName))) {
          push(`query ${spec.id} 預期索引 ${spec.expectsIndexName} 未出現在實跑計畫：${JSON.stringify(row.plan)}`);
        }
      }
    } catch (err) {
      push(`EXPLAIN QUERY PLAN 執行失敗：${err instanceof Error ? err.message : String(err)}`);
    }
  }

  // 2. 迴圈逐筆寫與缺 WHERE（不得為空；loop_write 須涵蓋雙端與 INSERT/UPDATE/DELETE）
  if (!Array.isArray(loopWritesAndNoWhere) || loopWritesAndNoWhere.length === 0) {
    push('loopWritesAndNoWhere 不可為空');
  } else {
    const loopItems = loopWritesAndNoWhere.filter((i) => i?.kind === 'loop_write');
    const loopOps = new Set(loopItems.map((i) => i?.op));
    const loopSides = new Set(loopItems.map((i) => i?.side));
    for (const reqOp of ['INSERT', 'UPDATE', 'DELETE']) {
      if (!loopOps.has(reqOp)) push(`loopWritesAndNoWhere 缺少 loop_write ${reqOp} 項目`);
    }
    for (const reqSide of ['cloud', 'android']) {
      if (!loopSides.has(reqSide)) push(`loopWritesAndNoWhere 缺少 ${reqSide} 端 loop_write 項目`);
    }
    for (const item of loopWritesAndNoWhere) {
      validateEvidence(`loop/noWhere ${item?.id}`, item?.evidence, root, push);
    }
  }

  // 3. 重試與逾時階層
  const layers = new Set();
  for (const r of retryTimeoutHierarchy) {
    layers.add(r?.layer);
    if (typeof r?.jitter !== 'boolean') push(`retry ${r?.id} 缺少布林 jitter`);
    validateEvidence(`retry ${r?.id}`, r?.evidence, root, push);
  }
  for (const req of ['android', 'cloud_do', 'provider']) {
    if (!layers.has(req)) push(`retryTimeoutHierarchy 缺少層級：${req}`);
  }

  // 4. DO alarm 來源核對（對齊 workspace-do.ts 實況）
  for (const a of alarmSources) {
    validateEvidence(`alarm ${a?.symbol}`, a?.evidence, root, push);
  }
  const wsPath = join(root, 'cloud/src/workspace-do.ts');
  if (existsSync(wsPath)) {
    const ws = readFileSync(wsPath, 'utf8');
    const calls = extractAlarmSourceSymbols(ws);
    if (!calls) {
      push('找不到 workspace-do.ts scheduleEarliestAlarm() 的 expiry 清單');
    } else {
      const audited = new Set(alarmSources.map((a) => a.symbol));
      for (const sym of calls) {
        if (!audited.has(sym)) push(`alarmSources 遺漏 workspace-do.ts 來源：${sym}`);
      }
    }
  }

  // 5. 冪等與同交易矩陣
  const idempDomains = new Set();
  for (const i of idempotencyMatrix) {
    idempDomains.add(i?.domain);
    if (typeof i?.hasIdempotencyKey !== 'boolean' || typeof i?.sameTransactionWithReceipt !== 'boolean') {
      push(`idempotency ${i?.id} 缺少布林欄位`);
    }
    validateEvidence(`idempotency ${i?.id}`, i?.evidence, root, push);
  }
  for (const req of ['todo', 'assign', 'reschedule', 'mail_send']) {
    if (!idempDomains.has(req)) push(`idempotencyMatrix 缺少領域：${req}`);
  }

  // 6. 死碼盤點（不得為空）
  if (!Array.isArray(deadCodeInventory) || deadCodeInventory.length === 0) {
    push('deadCodeInventory 不可為空');
  }
  for (const d of deadCodeInventory) {
    if (!nonEmpty(d?.gitCommit) || !nonEmpty(d?.testCoverage) || !nonEmpty(d?.risk)) {
      push(`deadCode ${d?.id} 缺少 gitCommit / testCoverage / risk`);
    }
    validateEvidence(`deadCode ${d?.id}`, d?.evidence, root, push);
    if ((d?.kind === 'dead_export' || d?.kind === 'dead_query') && nonEmpty(d?.file) && nonEmpty(d?.symbol)) {
      const full = join(root, d.file);
      if (existsSync(full) && !readFileSync(full, 'utf8').includes(d.symbol)) {
        push(`deadCode ${d.id} 在 ${d.file} 中找不到符號 ${d.symbol}`);
      }
    }
  }

  // 7. 前 2-3 條熱點與殘留風險
  if (!Array.isArray(topHotspots) || topHotspots.length < 2 || topHotspots.length > 3) {
    push(`topHotspots 必須為 2–3 條（目前 ${Array.isArray(topHotspots) ? topHotspots.length : 0}）`);
  }
  if (!Array.isArray(residualRisks) || residualRisks.length === 0) {
    push('residualRisks 不可為空');
  }

  // 8. 敏感資料掃描（沿用 #640）
  const sensitiveHits = scanSensitiveContent(JSON.stringify(snapshot));
  if (sensitiveHits.length > 0) {
    push(`偵測到疑似敏感資訊樣式：${sensitiveHits.join('、')}`);
  }

  return { ok: errors.length === 0, errors, planReport };
}

export function formatSummary(snapshot, planReport) {
  const { schemas, results } = planReport;
  const fullScans = results.filter((r) => r.hasFullTableScan);
  const fullIndexScans = results.filter((r) => r.hasFullIndexScan);
  const lines = [
    `# #658 重構前雙端唯讀體檢摘要（基準 ${snapshot.baseline.v2Commit}）`,
    '',
    `- Cloud DO v${schemas.cloud.version}：${schemas.cloud.tableCount} 表 / ${schemas.cloud.indexCount} 顯式索引`,
    `- DirectoryDO：${schemas.directory.tableCount} 表 / ${schemas.directory.indexCount} 顯式索引`,
    `- Android Vault.sq：${schemas.android.tableCount} 表 / ${schemas.android.indexCount} 顯式索引`,
    `- 實跑 EXPLAIN QUERY PLAN：共 ${results.length} 條查詢，其中 ${fullScans.length} 條為無索引全表掃描（含 SEARCH 無 USING）、${fullIndexScans.length} 條為全索引掃描、${results.filter((r) => r.hasTempBTree).length} 條觸發 USE TEMP B-TREE`,
    `- OFFSET 盤點：${snapshot.baseline.offsetAudit}`,
    `- Jitter 盤點：${snapshot.baseline.jitterAudit}`,
    '',
    '## 推薦納入 #641–#643 前 3 條熱點',
    ...snapshot.topHotspots.map((h) => `${h.rank}. [${h.targetTickets.map((t) => `#${t}`).join(',')}] ${h.title} — ${h.why}`),
    '',
    '## 實跑 EXPLAIN QUERY PLAN（節錄全表 SCAN 與索引命中）',
    ...results.map((r) => `- ${r.id} (${r.db}): fullScan=${r.hasFullTableScan} fullIndexScan=${r.hasFullIndexScan} tempBTree=${r.hasTempBTree} ${r.durationMs}ms | ${r.plan.join(' ; ')}`),
    '',
    '## 關鍵寫入冪等與同交易',
    ...snapshot.idempotencyMatrix.map((i) => `- ${i.id}: key=${i.hasIdempotencyKey} sameTx=${i.sameTransactionWithReceipt} | ${i.gapNote}`),
    '',
    '## 唯讀死碼盤點（dead code / 不刪檔）',
    ...snapshot.deadCodeInventory.map((d) => `- [${d.kind}] ${d.symbol} (${d.file}:${d.line}, git=${d.gitCommit}, tests=${d.testCoverage}) → ${d.disposition}`),
    '',
    '## 殘留風險（無可重現慢證據，不預防性加索引）',
    ...snapshot.residualRisks.map((r) => `- [${r.area}/${r.status}] ${r.detail}`),
  ];
  return lines.join('\n');
}

const isMain = process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isMain) {
  const arg = process.argv[2];
  if (arg === '--check-diff') {
    const range = process.argv[3];
    if (!nonEmpty(range) || range.startsWith('-')) {
      console.error('用法：node scripts/audit/check.mjs --check-diff <base...head>');
      process.exit(1);
    }
    const diffOut = execFileSync('git', ['diff', '--name-only', range], { encoding: 'utf8' });
    const changed = diffOut.split(/\r?\n/).map((l) => l.trim()).filter(Boolean);
    if (changed.some((file) => file.startsWith('scripts/audit/'))) {
      const guard = checkZeroBusinessDiff(changed);
      if (!guard.ok) {
        console.error(`FAIL 唯讀體檢變更不得同時修改業務目錄：${guard.violations.join('、')}`);
        process.exit(1);
      }
    }
    console.log(`audit-diff-check：${changed.length} 個變更檔通過零業務改動檢查。`);
    process.exit(0);
  }

  const snapshot = {
    baseline: BASELINE,
    queryPlanSpecs: QUERY_PLAN_SPECS,
    loopWritesAndNoWhere: LOOP_WRITES_AND_NO_WHERE,
    retryTimeoutHierarchy: RETRY_TIMEOUT_HIERARCHY,
    alarmSources: ALARM_SOURCES,
    idempotencyMatrix: IDEMPOTENCY_MATRIX,
    deadCodeInventory: DEAD_CODE_INVENTORY,
    topHotspots: TOP_HOTSPOTS,
    residualRisks: RESIDUAL_RISKS,
  };
  const result = await checkAudit(snapshot);
  if (!result.ok) {
    for (const err of result.errors) console.error(`FAIL ${err}`);
    process.exit(1);
  }
  if (arg === '--summary') {
    console.log(formatSummary(snapshot, result.planReport));
  } else if (arg === '--json') {
    console.log(JSON.stringify({ snapshot, planReport: result.planReport }, null, 2));
  } else {
    console.log(
      `audit-check：${QUERY_PLAN_SPECS.length} 條實跑 SQLite EXPLAIN QUERY PLAN、${RETRY_TIMEOUT_HIERARCHY.length} 層重試/逾時、${ALARM_SOURCES.length} 個 DO alarm 來源、${IDEMPOTENCY_MATRIX.length} 項冪等矩陣、${DEAD_CODE_INVENTORY.length} 項唯讀死碼盤點全部驗證通過（基準 ${BASELINE.v2Commit}）。`,
    );
  }
}
