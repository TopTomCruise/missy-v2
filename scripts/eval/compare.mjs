#!/usr/bin/env node
// 通用版本比較器：以同批虛構題比對兩版本的誤做、漏做、延遲、呼叫量與成本。
// 沿用 scripts/decisions/score.mjs 的「未知一律標『未測』不填零」原則；batchId 為外部傳入的批次識別字串（例如 scripts/decisions/replay.mjs 產出的雜湊），
// 並把品質退步、樣本不足、額度中斷分開呈現，拒收只按便宜選型。
// 用法：node scripts/eval/compare.mjs demo | compare < runs.json
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

export const UNKNOWN = '未測';
const VALID_EXPECT = new Set(['act', 'skip']);
const VALID_DID = new Set(['act', 'skip', 'error', null, undefined]);

function assertBatch(batch) {
  if (!batch || typeof batch.id !== 'string' || !batch.id.trim()) {
    throw new RangeError('批次缺少有效 id');
  }
  if (!Array.isArray(batch.cases) || batch.cases.length === 0) {
    throw new RangeError('批次題目不可為空');
  }
  const caseMap = new Map();
  for (const item of batch.cases) {
    if (!item || typeof item.id !== 'string' || !item.id.trim()) {
      throw new RangeError('題目缺少有效 id');
    }
    if (caseMap.has(item.id)) {
      throw new RangeError(`題號重複：${item.id}`);
    }
    if (!VALID_EXPECT.has(item.expect)) {
      throw new RangeError(`題目預期值無效：${item.id}`);
    }
    caseMap.set(item.id, item.expect);
  }
  return caseMap;
}

function normalizeRun(run, batchId, caseMap, role) {
  if (!run || typeof run !== 'object') throw new RangeError(`${role} 資料無效`);
  if (run.batchId !== batchId) {
    throw new RangeError(`${role} 批次不符（預期 ${batchId}，收到 ${String(run.batchId)}）`);
  }
  if (!Array.isArray(run.results)) throw new RangeError(`${role} results 必須是陣列`);
  const byId = new Map();
  for (const row of run.results) {
    if (!row || typeof row.id !== 'string' || !caseMap.has(row.id)) {
      throw new RangeError(`${role} 含未知題號：${String(row?.id)}`);
    }
    if (byId.has(row.id)) {
      throw new RangeError(`${role} 題號重複：${row.id}`);
    }
    if (!VALID_DID.has(row.did)) {
      throw new RangeError(`${role} 題目結果無效：${row.id}`);
    }
    byId.set(row.id, row);
  }
  return {
    label: typeof run.label === 'string' && run.label.trim() ? run.label.trim() : role,
    version: typeof run.version === 'string' && run.version.trim() ? run.version.trim() : UNKNOWN,
    quotaInterrupted: run.quotaInterrupted === true,
    byId,
  };
}

function isTested(row) {
  return row !== undefined && (row.did === 'act' || row.did === 'skip');
}

function sumMetric(rows, key) {
  if (rows.length === 0) return UNKNOWN;
  let total = 0;
  for (const row of rows) {
    const value = row[key];
    if (typeof value !== 'number' || !Number.isFinite(value) || value < 0) return UNKNOWN;
    total += value;
  }
  return Number(total.toPrecision(12));
}

function countMetrics(caseMap, byId, ids) {
  const testedIds = ids.filter((id) => isTested(byId.get(id)));
  const testedRows = testedIds.map((id) => byId.get(id));
  if (testedIds.length === 0) {
    return {
      tested: 0,
      missing: ids.length,
      答對: UNKNOWN,
      誤做: UNKNOWN,
      漏做: UNKNOWN,
      延遲毫秒: UNKNOWN,
      呼叫量: UNKNOWN,
      成本美元: UNKNOWN,
    };
  }
  let correct = 0;
  let falsePositive = 0;
  let falseNegative = 0;
  for (const id of testedIds) {
    const expected = caseMap.get(id);
    const actual = byId.get(id).did;
    if (actual === expected) correct += 1;
    else if (expected === 'skip' && actual === 'act') falsePositive += 1;
    else if (expected === 'act' && actual === 'skip') falseNegative += 1;
  }
  return {
    tested: testedIds.length,
    missing: ids.length - testedIds.length,
    答對: `${correct}/${testedIds.length}`,
    誤做: falsePositive,
    漏做: falseNegative,
    延遲毫秒: sumMetric(testedRows, 'latencyMs'),
    呼叫量: sumMetric(testedRows, 'calls'),
    成本美元: sumMetric(testedRows, 'costUsd'),
  };
}

function compareCost(baseCost, candCost) {
  if (typeof baseCost !== 'number' || typeof candCost !== 'number') return UNKNOWN;
  if (candCost < baseCost) return '更便宜';
  if (candCost > baseCost) return '更貴';
  return '持平';
}

export function compareVersions({ batch, baseline, candidate, minSamples, selected, basis } = {}) {
  const caseMap = assertBatch(batch);
  const allIds = [...caseMap.keys()];
  const baseRun = normalizeRun(baseline, batch.id, caseMap, 'baseline');
  const candRun = normalizeRun(candidate, batch.id, caseMap, 'candidate');

  const requiredSamples = minSamples === undefined ? allIds.length : minSamples;
  if (!Number.isInteger(requiredSamples) || requiredSamples < 1) {
    throw new RangeError('minSamples 必須是正整數');
  }

  const baseSummary = countMetrics(caseMap, baseRun.byId, allIds);
  const candSummary = countMetrics(caseMap, candRun.byId, allIds);

  const pairedIds = allIds.filter((id) => isTested(baseRun.byId.get(id)) && isTested(candRun.byId.get(id)));
  const pairedBase = countMetrics(caseMap, baseRun.byId, pairedIds);
  const pairedCand = countMetrics(caseMap, candRun.byId, pairedIds);

  const regressionReasons = [];
  if (pairedIds.length > 0) {
    if (pairedCand.誤做 > pairedBase.誤做) {
      regressionReasons.push(`誤做增加（${pairedBase.誤做} → ${pairedCand.誤做}）`);
    }
    if (pairedCand.漏做 > pairedBase.漏做) {
      regressionReasons.push(`漏做增加（${pairedBase.漏做} → ${pairedCand.漏做}）`);
    }
  }
  const hasRegression = regressionReasons.length > 0;
  const sampleInsufficient = pairedIds.length < requiredSamples;
  const quotaInterrupted = baseRun.quotaInterrupted || candRun.quotaInterrupted;
  const costDelta = compareCost(pairedBase.成本美元, pairedCand.成本美元);

  const rejectionReasons = [];
  if (hasRegression) rejectionReasons.push(`品質退步：${regressionReasons.join('、')}`);
  if (sampleInsufficient) {
    rejectionReasons.push(`樣本不足（共同實測 ${pairedIds.length}/${requiredSamples} 題）`);
  }
  if (quotaInterrupted) {
    const sides = [baseRun.quotaInterrupted ? 'baseline' : null, candRun.quotaInterrupted ? 'candidate' : null]
      .filter(Boolean)
      .join('、');
    rejectionReasons.push(`額度中斷（${sides}）`);
  }
  if (basis === 'cost-only') {
    rejectionReasons.push('拒絕只按便宜選型：未通過品質與樣本門檻');
  } else if (costDelta === '更便宜' && (hasRegression || sampleInsufficient || quotaInterrupted)) {
    rejectionReasons.push('拒絕只按便宜選型：候選雖更便宜，但未滿足品質與完整性門檻');
  }

  const canSelectCandidate = rejectionReasons.length === 0;
  let selectionVerdict = '未指定';
  if (selected === 'candidate') {
    selectionVerdict = canSelectCandidate ? '可採納' : '拒收';
  } else if (selected === 'baseline') {
    selectionVerdict = '保留現行';
  }

  return {
    batchId: batch.id,
    baseline: { label: baseRun.label, version: baseRun.version, ...baseSummary },
    candidate: { label: candRun.label, version: candRun.version, ...candSummary },
    品質退步: { 有退步: hasRegression, 原因: regressionReasons },
    樣本不足: {
      不足: sampleInsufficient,
      預期題數: allIds.length,
      門檻: requiredSamples,
      實測共同題數: pairedIds.length,
      baseline缺測: baseSummary.missing,
      candidate缺測: candSummary.missing,
    },
    額度中斷: {
      中斷: quotaInterrupted,
      baseline: baseRun.quotaInterrupted,
      candidate: candRun.quotaInterrupted,
    },
    成本比較: costDelta,
    可選候選: canSelectCandidate,
    選型判定: selectionVerdict,
    拒收原因: rejectionReasons,
  };
}

function demoReport() {
  const batch = {
    id: 'demo-fictional-eval-v1',
    cases: [
      { id: 'f1', expect: 'act' },
      { id: 'f2', expect: 'act' },
      { id: 'f3', expect: 'skip' },
      { id: 'f4', expect: 'skip' },
    ],
  };
  return {
    資料: '虛構固定輸出',
    ...compareVersions({
      batch,
      baseline: {
        label: '現行版本',
        version: 'v1',
        batchId: batch.id,
        results: [
          { id: 'f1', did: 'act', latencyMs: 120, calls: 1, costUsd: 0.02 },
          { id: 'f2', did: 'act', latencyMs: 130, calls: 1, costUsd: 0.02 },
          { id: 'f3', did: 'skip', latencyMs: 110, calls: 1, costUsd: 0.02 },
          { id: 'f4', did: 'skip', latencyMs: 100, calls: 1, costUsd: 0.02 },
        ],
      },
      candidate: {
        label: '便宜但退步的候選',
        version: 'v2',
        batchId: batch.id,
        results: [
          { id: 'f1', did: 'skip', latencyMs: 60, calls: 1, costUsd: 0.005 },
          { id: 'f2', did: 'act', latencyMs: 60, calls: 1, costUsd: 0.005 },
          { id: 'f3', did: 'skip', latencyMs: 60, calls: 1, costUsd: 0.005 },
          { id: 'f4', did: 'skip', latencyMs: 60, calls: 1, costUsd: 0.005 },
        ],
      },
      selected: 'candidate',
    }),
  };
}

const isMain = process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isMain) {
  try {
    const command = process.argv[2] ?? 'demo';
    if (command === 'demo') {
      console.log(JSON.stringify(demoReport(), null, 2));
    } else if (command === 'compare') {
      const input = JSON.parse(readFileSync(0, 'utf8'));
      console.log(JSON.stringify(compareVersions(input), null, 2));
    } else {
      throw new RangeError('未知指令');
    }
  } catch (error) {
    console.error(`用法：demo | compare（${error.message}）`);
    process.exitCode = 1;
  }
}
