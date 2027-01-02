import test from 'node:test';
import assert from 'node:assert/strict';
import { compareVersions, UNKNOWN } from './compare.mjs';

const batch = {
  id: 'fictional-eval-v1',
  cases: [
    { id: 'c1', expect: 'act' },
    { id: 'c2', expect: 'act' },
    { id: 'c3', expect: 'skip' },
    { id: 'c4', expect: 'skip' },
  ],
};

function row(id, did, overrides = {}) {
  return { id, did, latencyMs: 100, calls: 1, costUsd: 0.01, ...overrides };
}

test('同批虛構題比對兩版本的誤做、漏做、延遲、呼叫量與成本，品質持平且更便宜時可採納', () => {
  const report = compareVersions({
    batch,
    baseline: {
      label: '現行模型',
      version: 'v1',
      batchId: batch.id,
      results: [row('c1', 'act'), row('c2', 'skip'), row('c3', 'act'), row('c4', 'skip')],
    },
    candidate: {
      label: '候選模型',
      version: 'v2',
      batchId: batch.id,
      results: [
        row('c1', 'act', { latencyMs: 80, calls: 1, costUsd: 0.005 }),
        row('c2', 'skip', { latencyMs: 80, calls: 1, costUsd: 0.005 }),
        row('c3', 'act', { latencyMs: 80, calls: 1, costUsd: 0.005 }),
        row('c4', 'skip', { latencyMs: 80, calls: 1, costUsd: 0.005 }),
      ],
    },
    selected: 'candidate',
  });

  assert.equal(report.baseline.誤做, 1);
  assert.equal(report.baseline.漏做, 1);
  assert.equal(report.baseline.延遲毫秒, 400);
  assert.equal(report.baseline.呼叫量, 4);
  assert.equal(report.baseline.成本美元, 0.04);

  assert.equal(report.candidate.誤做, 1);
  assert.equal(report.candidate.漏做, 1);
  assert.equal(report.candidate.延遲毫秒, 320);
  assert.equal(report.candidate.呼叫量, 4);
  assert.equal(report.candidate.成本美元, 0.02);

  assert.equal(report.品質退步.有退步, false);
  assert.equal(report.樣本不足.不足, false);
  assert.equal(report.額度中斷.中斷, false);
  assert.equal(report.成本比較, '更便宜');
  assert.equal(report.可選候選, true);
  assert.equal(report.選型判定, '可採納');
});

test('未知用量一律標「未測」不填零', () => {
  const report = compareVersions({
    batch,
    baseline: {
      label: '現行模型',
      version: 'v1',
      batchId: batch.id,
      results: [
        row('c1', 'act', { latencyMs: undefined }),
        row('c2', 'act', { calls: null }),
        row('c3', 'skip', { costUsd: -0.01 }),
        row('c4', 'skip', { costUsd: Number.NaN }),
      ],
    },
    candidate: {
      label: '候選模型',
      version: 'v2',
      batchId: batch.id,
      results: [row('c1', 'act'), row('c2', 'act'), row('c3', 'skip'), row('c4', 'skip')],
    },
  });

  assert.equal(UNKNOWN, '未測');
  assert.equal(report.baseline.延遲毫秒, '未測');
  assert.equal(report.baseline.呼叫量, '未測');
  assert.equal(report.baseline.成本美元, '未測');
  assert.equal(report.成本比較, '未測');
  assert.notEqual(report.baseline.延遲毫秒, 0);
  assert.notEqual(report.baseline.呼叫量, 0);
  assert.notEqual(report.baseline.成本美元, 0);
});

test('品質退步、樣本不足、額度中斷分開呈現，缺測不會掩蓋已測到的退步', () => {
  const report = compareVersions({
    batch,
    baseline: {
      label: '現行模型',
      version: 'v1',
      batchId: batch.id,
      quotaInterrupted: false,
      results: [row('c1', 'act'), row('c2', 'act'), row('c3', 'skip')],
    },
    candidate: {
      label: '候選模型',
      version: 'v2',
      batchId: batch.id,
      quotaInterrupted: true,
      results: [
        row('c1', 'skip', { costUsd: 0.001 }),
        row('c2', 'act', { costUsd: 0.001 }),
        row('c3', 'act', { costUsd: 0.001 }),
      ],
    },
    selected: 'candidate',
  });

  assert.equal(report.品質退步.有退步, true);
  assert.ok(report.品質退步.原因.some((r) => r.includes('誤做')));
  assert.ok(report.品質退步.原因.some((r) => r.includes('漏做')));
  assert.equal(report.樣本不足.不足, true);
  assert.equal(report.樣本不足.預期題數, 4);
  assert.equal(report.樣本不足.實測共同題數, 3);
  assert.equal(report.額度中斷.中斷, true);
  assert.equal(report.額度中斷.baseline, false);
  assert.equal(report.額度中斷.candidate, true);
  assert.equal(report.可選候選, false);
  assert.equal(report.選型判定, '拒收');
});

test('拒收只按便宜選型：候選更便宜但有退步、樣本不足、額度中斷或 basis=cost-only 都拒收', () => {
  const cheaperRegressed = compareVersions({
    batch,
    baseline: {
      label: '現行模型',
      version: 'v1',
      batchId: batch.id,
      results: [row('c1', 'act'), row('c2', 'act'), row('c3', 'skip'), row('c4', 'skip')],
    },
    candidate: {
      label: '候選模型',
      version: 'v2',
      batchId: batch.id,
      results: [
        row('c1', 'skip', { costUsd: 0.001 }),
        row('c2', 'act', { costUsd: 0.001 }),
        row('c3', 'skip', { costUsd: 0.001 }),
        row('c4', 'skip', { costUsd: 0.001 }),
      ],
    },
    selected: 'candidate',
  });
  assert.equal(cheaperRegressed.成本比較, '更便宜');
  assert.equal(cheaperRegressed.選型判定, '拒收');
  assert.ok(cheaperRegressed.拒收原因.some((r) => r.includes('拒絕只按便宜選型')));

  const costOnlyBasis = compareVersions({
    batch,
    baseline: {
      label: '現行模型',
      version: 'v1',
      batchId: batch.id,
      results: [row('c1', 'act'), row('c2', 'act'), row('c3', 'skip'), row('c4', 'skip')],
    },
    candidate: {
      label: '候選模型',
      version: 'v2',
      batchId: batch.id,
      results: [
        row('c1', 'act', { costUsd: 0.001 }),
        row('c2', 'act', { costUsd: 0.001 }),
        row('c3', 'skip', { costUsd: 0.001 }),
        row('c4', 'skip', { costUsd: 0.001 }),
      ],
    },
    selected: 'candidate',
    basis: 'cost-only',
  });
  assert.equal(costOnlyBasis.選型判定, '拒收');
  assert.ok(costOnlyBasis.拒收原因.some((r) => r.includes('拒絕只按便宜選型')));
});

test('拒收跨批次、重複題號、未知題號，全部缺測時誤做漏做亦為「未測」', () => {
  assert.throws(
    () =>
      compareVersions({
        batch,
        baseline: { label: 'a', version: 'v1', batchId: 'other-batch', results: [] },
        candidate: { label: 'b', version: 'v2', batchId: batch.id, results: [] },
      }),
    RangeError,
  );
  assert.throws(
    () =>
      compareVersions({
        batch,
        baseline: { label: 'a', version: 'v1', batchId: batch.id, results: [row('c1', 'act'), row('c1', 'act')] },
        candidate: { label: 'b', version: 'v2', batchId: batch.id, results: [] },
      }),
    RangeError,
  );
  assert.throws(
    () =>
      compareVersions({
        batch,
        baseline: { label: 'a', version: 'v1', batchId: batch.id, results: [row('unknown', 'act')] },
        candidate: { label: 'b', version: 'v2', batchId: batch.id, results: [] },
      }),
    RangeError,
  );

  const empty = compareVersions({
    batch,
    baseline: { label: 'a', version: 'v1', batchId: batch.id, results: [] },
    candidate: { label: 'b', version: 'v2', batchId: batch.id, results: [] },
  });
  assert.equal(empty.baseline.誤做, '未測');
  assert.equal(empty.baseline.漏做, '未測');
  assert.equal(empty.baseline.延遲毫秒, '未測');
  assert.equal(empty.baseline.呼叫量, '未測');
  assert.equal(empty.baseline.成本美元, '未測');
  assert.equal(empty.樣本不足.不足, true);
  assert.equal(empty.可選候選, false);
});

test('少跑一題不能把共同題更貴的候選報成更便宜', () => {
  const r = compareVersions({
    batch,
    baseline: { batchId: batch.id, results: [row('c1', 'act'), row('c2', 'act')] },
    candidate: { batchId: batch.id, results: [row('c1', 'act', { costUsd: 0.015 })] },
  });
  assert.notEqual(r.成本比較, '更便宜');
});
