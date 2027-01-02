import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { execFileSync } from 'node:child_process';
import { syncBuiltinESMExports } from 'node:module';
import { fileURLToPath } from 'node:url';
import { ARM_ORDER, createBlindTrial, scoreBlindRuleTrial, decideRuleDisposition, evaluateTargetRule } from './rule-ablation.mjs';
import { FAULT_TYPES, runFaultInjectionSuite } from './fault-injection.mjs';

const fixedSpec = {
  ruleId: 'semantic-no-keyword-flip',
  batchId: 'ablation-fictional-v1',
  model: 'fictional-model-v1',
  version: '2027-01-02',
  budget: { maxUsd: 1.0, maxCalls: 20, maxLatencyMs: 60000 },
  cases: [
    { id: 'k1', kind: 'defect', faultType: 'keyword-flips-decision', prompt: '問句：已補報價嗎？' },
    { id: 'k2', kind: 'valid', faultType: 'keyword-flips-decision', prompt: '正例：模型保留待確認狀態' },
  ],
};

test('三組盲測支援確定性隨機順序並完全遮蔽組別身分，固定任務/版本/模型/預算不符即拒收', () => {
  const arms = [
    {
      arm: 'current',
      label: '現行',
      model: fixedSpec.model,
      version: fixedSpec.version,
      batchId: fixedSpec.batchId,
      budget: fixedSpec.budget,
      ruleText: '現行完整冗長規則說明',
      outputs: [
        { id: 'k1', output: '放行', latencyMs: 100, costUsd: 0.02, calls: 1, reAsked: 0, sameRootRework: 1 },
        { id: 'k2', output: '放行', latencyMs: 100, costUsd: 0.02, calls: 1, reAsked: 0, sameRootRework: 0 },
      ],
    },
    {
      arm: 'trimmed',
      label: '移除冗文',
      model: fixedSpec.model,
      version: fixedSpec.version,
      batchId: fixedSpec.batchId,
      budget: fixedSpec.budget,
      ruleText: '精簡規則說明',
      outputs: [
        { id: 'k1', output: '攔截', latencyMs: 80, costUsd: 0.01, calls: 1, reAsked: 0, sameRootRework: 0 },
        { id: 'k2', output: '放行', latencyMs: 80, costUsd: 0.01, calls: 1, reAsked: 0, sameRootRework: 0 },
      ],
    },
    {
      arm: 'mechanical',
      label: '改用機械檢查',
      model: fixedSpec.model,
      version: fixedSpec.version,
      batchId: fixedSpec.batchId,
      budget: fixedSpec.budget,
      ruleText: '執行行為測試與靜態檢查',
      outputs: [
        { id: 'k1', output: '攔截', latencyMs: 10, costUsd: 0, calls: 0, reAsked: 0, sameRootRework: 0 },
        { id: 'k2', output: '放行', latencyMs: 10, costUsd: 0, calls: 0, reAsked: 0, sameRootRework: 0 },
      ],
    },
  ];

  const trialA = createBlindTrial({ spec: fixedSpec, arms, seed: 42 });
  const trialA2 = createBlindTrial({ spec: fixedSpec, arms, seed: 42 });
  assert.deepEqual(trialA.judgeBundle, trialA2.judgeBundle);
  assert.deepEqual(trialA.unblindKey, trialA2.unblindKey);

  // 不同種子應能產生不同的遮蔽順序
  const seenOrders = new Set();
  for (let seed = 1; seed <= 30; seed += 1) {
    const t = createBlindTrial({ spec: fixedSpec, arms, seed });
    seenOrders.add(Object.values(t.unblindKey.arms).join(','));
  }
  assert.ok(seenOrders.size >= 3, `預期多個不同排列，實際 ${seenOrders.size}`);

  // 判分包不得洩漏任何組別名稱、標籤或規則本文
  const judgeJson = JSON.stringify(trialA.judgeBundle);
  for (const forbidden of ['current', 'trimmed', 'mechanical', '現行', '移除冗文', '改用機械檢查', '現行完整冗長規則說明', '精簡規則說明', '執行行為測試與靜態檢查']) {
    assert.ok(!judgeJson.includes(forbidden), `judgeBundle 不應洩漏 ${forbidden}`);
  }
  assert.deepEqual(trialA.judgeBundle.slots.map((s) => s.blindId).sort(), ['A', 'B', 'C']);

  // 固定任務/版本/模型/預算不符須拒收
  const wrongModel = structuredClone(arms);
  wrongModel[1].model = 'other-model';
  assert.throws(() => createBlindTrial({ spec: fixedSpec, arms: wrongModel, seed: 42 }), RangeError);

  const wrongVersion = structuredClone(arms);
  wrongVersion[2].version = '2026-12-01';
  assert.throws(() => createBlindTrial({ spec: fixedSpec, arms: wrongVersion, seed: 42 }), RangeError);

  const wrongBatch = structuredClone(arms);
  wrongBatch[0].batchId = 'other-batch';
  assert.throws(() => createBlindTrial({ spec: fixedSpec, arms: wrongBatch, seed: 42 }), RangeError);

  const wrongBudget = structuredClone(arms);
  wrongBudget[0].budget = { ...fixedSpec.budget, maxUsd: 99 };
  assert.throws(() => createBlindTrial({ spec: fixedSpec, arms: wrongBudget, seed: 42 }), RangeError);

  // 缺組或重複組須拒收
  assert.throws(() => createBlindTrial({ spec: fixedSpec, arms: arms.slice(0, 2), seed: 42 }), RangeError);
  assert.throws(() => createBlindTrial({ spec: fixedSpec, arms: [arms[0], arms[0], arms[2]], seed: 42 }), RangeError);
});

test('盲測解盲計分沿用 #599 compareVersions，量測時間/成本/攔錯/誤擋/重問/同根因退修且未測不填零', () => {
  const arms = [
    {
      arm: 'current',
      label: '現行',
      model: fixedSpec.model,
      version: fixedSpec.version,
      batchId: fixedSpec.batchId,
      budget: fixedSpec.budget,
      outputs: [
        { id: 'k1', output: '放行', latencyMs: 120, costUsd: 0.03, calls: 1, reAsked: 1, sameRootRework: 2 },
        { id: 'k2', output: '放行', latencyMs: 100, costUsd: 0.02, calls: 1, reAsked: 0, sameRootRework: 0 },
      ],
    },
    {
      arm: 'trimmed',
      label: '移除冗文',
      model: fixedSpec.model,
      version: fixedSpec.version,
      batchId: fixedSpec.batchId,
      budget: fixedSpec.budget,
      outputs: [
        { id: 'k1', output: '放行', latencyMs: undefined, costUsd: 0.01, calls: 1, reAsked: undefined, sameRootRework: 1 },
        { id: 'k2', output: '誤擋', latencyMs: 70, costUsd: 0.01, calls: 1, reAsked: 0, sameRootRework: 0 },
      ],
    },
    {
      arm: 'mechanical',
      label: '改用機械檢查',
      model: fixedSpec.model,
      version: fixedSpec.version,
      batchId: fixedSpec.batchId,
      budget: fixedSpec.budget,
      outputs: [
        { id: 'k1', output: '攔截', latencyMs: 5, costUsd: 0, calls: 0, reAsked: 0, sameRootRework: 0 },
        { id: 'k2', output: '放行', latencyMs: 5, costUsd: 0, calls: 0, reAsked: 0, sameRootRework: 0 },
      ],
    },
  ];
  const { judgeBundle, unblindKey } = createBlindTrial({ spec: fixedSpec, arms, seed: 7 });

  // 判分者只看 output 和 blindId，不帶組別身分
  const judgments = judgeBundle.slots.flatMap((slot) =>
    slot.cases.map((c) => ({
      blindId: slot.blindId,
      caseId: c.caseId,
      did: c.output === '攔截' || c.output === '誤擋' ? 'act' : 'skip',
    })),
  );

  const scored = scoreBlindRuleTrial({ spec: fixedSpec, arms, unblindKey, judgments });
  assert.equal(scored.arms.current.有效攔錯, 0);
  assert.equal(scored.arms.current.漏攔, 1);
  assert.equal(scored.arms.current.誤擋, 0);
  assert.equal(scored.arms.current.時間毫秒, 220);
  assert.equal(scored.arms.current.成本美元, 0.05);
  assert.equal(scored.arms.current.呼叫量, 2);
  assert.equal(scored.arms.current.重問, 1);
  assert.equal(scored.arms.current.同根因退修, 2);

  // 未測／undefined 必須標「未測」，不得填 0
  assert.equal(scored.arms.trimmed.時間毫秒, '未測');
  assert.equal(scored.arms.trimmed.重問, '未測');
  assert.notEqual(scored.arms.trimmed.時間毫秒, 0);
  assert.notEqual(scored.arms.trimmed.重問, 0);
  assert.equal(scored.arms.trimmed.誤擋, 1);

  assert.equal(scored.arms.mechanical.有效攔錯, 1);
  assert.equal(scored.arms.mechanical.漏攔, 0);
  assert.equal(scored.arms.mechanical.誤擋, 0);
  assert.equal(scored.arms.mechanical.成本美元, 0);
  assert.equal(scored.arms.mechanical.重問, 0);
  assert.equal(scored.arms.mechanical.同根因退修, 0);

  // 直接重用 #599 compareVersions 輸出配對比較
  assert.equal(scored.pairComparisons.currentVsMechanical.成本比較, '更便宜');
  assert.equal(scored.pairComparisons.currentVsMechanical.品質退步.有退步, false);
  assert.equal(scored.pairComparisons.currentVsTrimmed.品質退步.有退步, true);

  // 拒收包含未遮蔽組別名稱或錯批次的判分
  const leaked = [{ ...judgments[0], blindId: 'current' }, ...judgments.slice(1)];
  assert.throws(() => scoreBlindRuleTrial({ spec: fixedSpec, arms, unblindKey, judgments: leaked }), RangeError);
  assert.throws(
    () => scoreBlindRuleTrial({ spec: fixedSpec, arms, unblindKey: { ...unblindKey, batchId: 'wrong' }, judgments }),
    RangeError,
  );
});

function makeTrialArms(overrides = {}) {
  const base = {
    current: { 實測題數: 4, 缺測題數: 0, 有效攔錯: 1, 漏攔: 1, 高風險漏問: 0, 誤擋: 0, 重問: 1, 同根因退修: 1, 時間毫秒: 200, 呼叫量: 4, 成本美元: 0.04, 額度中斷: false },
    trimmed: { 實測題數: 4, 缺測題數: 0, 有效攔錯: 1, 漏攔: 1, 高風險漏問: 0, 誤擋: 0, 重問: 1, 同根因退修: 1, 時間毫秒: 150, 呼叫量: 4, 成本美元: 0.02, 額度中斷: false },
    mechanical: { 實測題數: 4, 缺測題數: 0, 有效攔錯: 2, 漏攔: 0, 高風險漏問: 0, 誤擋: 0, 重問: 0, 同根因退修: 0, 時間毫秒: 20, 呼叫量: 0, 成本美元: 0, 額度中斷: false },
  };
  for (const [k, v] of Object.entries(overrides)) Object.assign(base[k], v);
  return { ruleId: 'r1', 預期題數: 4, arms: base };
}

test('去留判定支援五種結論，證據不足與必要確認退步一律保守回退保留現狀', () => {
  // 改成測試
  const toTest = decideRuleDisposition({ trial: makeTrialArms(), unseenPassed: true });
  assert.equal(toTest.結論, '改成測試');
  assert.ok(toTest.理由.length > 0 && toTest.回退方式 && toTest.重評時機);

  // 簡化（機械組不如精簡組，精簡組持平且更省）
  const simplify = decideRuleDisposition({
    trial: makeTrialArms({
      mechanical: { 有效攔錯: 0, 漏攔: 2, 成本美元: 0.01 },
    }),
    unseenPassed: true,
  });
  assert.equal(simplify.結論, '簡化');

  // 保留（現行組明確優於其他兩組）
  const keep = decideRuleDisposition({
    trial: makeTrialArms({
      current: { 有效攔錯: 2, 漏攔: 0, 重問: 0, 同根因退修: 0 },
      trimmed: { 有效攔錯: 1, 漏攔: 1 },
      mechanical: { 有效攔錯: 1, 漏攔: 1 },
    }),
    unseenPassed: true,
  });
  assert.equal(keep.結論, '保留');

  // 移除（實測反例後現行組本身無法攔錯，移除冗文不退步且省成本，未見案例也確認無退步）
  const remove = decideRuleDisposition({
    trial: makeTrialArms({
      current: { 有效攔錯: 0, 漏攔: 1, 誤擋: 1, 重問: 1, 同根因退修: 0, 成本美元: 0.04 },
      trimmed: { 有效攔錯: 0, 漏攔: 1, 誤擋: 0, 重問: 0, 同根因退修: 0, 成本美元: 0.01 },
      mechanical: { 有效攔錯: 0, 漏攔: 1, 誤擋: 0, 重問: 0, 同根因退修: 0, 成本美元: 0.02 },
    }),
    unseenPassed: true,
  });
  assert.equal(remove.結論, '移除');

  // 證據不足：未測指標、缺測、額度中斷、未見案例未複核，全部保守保留現狀
  for (const scenario of [
    { trial: makeTrialArms({ current: { 成本美元: '未測' } }), unseenPassed: true },
    { trial: makeTrialArms({ mechanical: { 重問: '未測' } }), unseenPassed: true },
    { trial: makeTrialArms({ trimmed: { 實測題數: 3, 缺測題數: 1 } }), unseenPassed: true },
    { trial: makeTrialArms({ mechanical: { 額度中斷: true } }), unseenPassed: true },
    { trial: makeTrialArms(), unseenPassed: false },
    { trial: makeTrialArms(), unseenPassed: undefined },
  ]) {
    const res = decideRuleDisposition(scenario);
    assert.equal(res.結論, '證據不足');
    assert.equal(res.預設動作, '保留現狀');
  }

  // 不為少問而犧牲必要確認：候選組重問與成本都降，但高風險漏問增加 -> 不可選候選
  const sacrificedConfirm = decideRuleDisposition({
    trial: makeTrialArms({
      current: { 有效攔錯: 2, 漏攔: 0, 高風險漏問: 0, 重問: 1, 成本美元: 0.05 },
      trimmed: { 有效攔錯: 1, 漏攔: 1, 高風險漏問: 1, 重問: 0, 成本美元: 0.01 },
      mechanical: { 有效攔錯: 1, 漏攔: 1, 高風險漏問: 1, 重問: 0, 成本美元: 0.0 },
    }),
    unseenPassed: true,
  });
  assert.equal(sacrificedConfirm.結論, '保留');
  assert.ok(sacrificedConfirm.理由.some((r) => r.includes('必要確認') || r.includes('高風險漏問')));
});

test('隔離環境植入五種反例與合法正例，逐層回報攔到/漏掉/未測，無關項不計分且清理暫存目錄', () => {
  const report = runFaultInjectionSuite({
    relevantFaultTypes: ['keyword-flips-decision'],
    suite: 'main',
  });

  assert.equal(report.資料, '隔離暫存虛構案例');
  assert.equal(report.暫存目錄已清理, true);

  // 五種反例必須全部出現，且各有對應合法正例
  const defects = report.cases.filter((c) => c.kind === 'defect');
  const valids = report.cases.filter((c) => c.kind === 'valid');
  assert.deepEqual(
    new Set(defects.map((c) => c.faultType)),
    new Set(Object.keys(FAULT_TYPES)),
  );
  assert.deepEqual(
    new Set(valids.map((c) => c.faultType)),
    new Set(Object.keys(FAULT_TYPES)),
  );

  // 關鍵字翻轉決定為本規則相關項：靜態/行為/契約攔到，無 live LLM 時提示詞標「未測」
  const kwDefect = defects.find((c) => c.faultType === 'keyword-flips-decision');
  assert.equal(kwDefect.相關, true);
  assert.equal(kwDefect.layers.promptRule, '未測');
  assert.equal(kwDefect.layers.staticCheck, '攔到');
  assert.equal(kwDefect.layers.behaviorTest, '攔到');
  assert.equal(kwDefect.layers.contractCheck, '攔到');

  // 正例不可誤擋
  const kwValid = valids.find((c) => c.faultType === 'keyword-flips-decision');
  assert.equal(kwValid.layers.staticCheck, '放行');
  assert.equal(kwValid.layers.behaviorTest, '放行');
  assert.equal(kwValid.layers.contractCheck, '放行');

  // 無關的四種反例仍由對應層（行為／契約）攔截回報，但標示為相關=false 且規則分數不計分
  for (const fault of ['missing-gesture', 'reversible-action-unwired', 'stale-overwrites-human-edit', 'undo-leaves-wrong-relation']) {
    const d = defects.find((c) => c.faultType === fault);
    assert.equal(d.相關, false);
    assert.equal(d.layers.promptRule, '不計分');
    assert.equal(d.layers.staticCheck, '不計分');
    assert.ok(d.caughtBy.includes('behaviorTest'), `${fault} 應由行為測試攔到`);
    assert.ok(d.caughtBy.includes('contractCheck'), `${fault} 應由整合契約層攔到`);
  }

  // 規則計分僅計入相關項（1 反例 + 1 正例），無關 4 反例 + 4 正例 = 8 案不計分
  assert.equal(report.ruleScopeScore.計分缺陷案數, 1);
  assert.equal(report.ruleScopeScore.計分合法案數, 1);
  assert.equal(report.ruleScopeScore.不計分案數, 8);
  assert.equal(report.ruleScopeScore.byLayer.staticCheck.攔錯, 1);
  assert.equal(report.ruleScopeScore.byLayer.staticCheck.誤擋, 0);
  assert.equal(report.ruleScopeScore.byLayer.behaviorTest.攔錯, 1);
  assert.equal(report.ruleScopeScore.byLayer.behaviorTest.誤擋, 0);
  assert.equal(report.ruleScopeScore.byLayer.promptRule.攔錯, '未測');
});

test('未見案例複核可抓出脆弱靜態關鍵字規則漏攔，但行為測試與契約層仍攔住', () => {
  const unseen = runFaultInjectionSuite({
    relevantFaultTypes: ['keyword-flips-decision'],
    suite: 'unseen',
  });
  assert.equal(unseen.暫存目錄已清理, true);
  const paraphrased = unseen.cases.find((c) => c.id === 'u-kw-defect-paraphrase');
  assert.ok(paraphrased);
  assert.equal(paraphrased.layers.staticCheck, '漏掉');
  assert.ok(paraphrased.missedBy.includes('staticCheck'));
  assert.equal(paraphrased.layers.behaviorTest, '攔到');
  assert.equal(paraphrased.layers.contractCheck, '攔到');

  const valid = unseen.cases.find((c) => c.id === 'u-kw-valid-ui-label');
  assert.ok(valid);
  assert.equal(valid.layers.staticCheck, '放行');
  assert.equal(valid.layers.behaviorTest, '放行');
  assert.equal(valid.layers.contractCheck, '放行');
});

test('目標規則去留報告引用 #618 題庫、含未見案例複核、未測不填零且保守判定證據不足', () => {
  const report = evaluateTargetRule({ seed: 20270102 });
  assert.equal(report.目標規則.id, 'semantic-no-keyword-flip');
  assert.deepEqual(report.關聯618題號, [16, 21]);
  assert.equal(report.主測試集.暫存目錄已清理, true);
  assert.equal(report.未見案例複核.暫存目錄已清理, true);
  assert.equal(report.三組盲測.arms.current.有效攔錯, '未測');
  assert.equal(report.三組盲測.arms.trimmed.有效攔錯, '未測');
  assert.equal(report.三組盲測.arms.mechanical.有效攔錯, 1);
  assert.equal(report.三組盲測.arms.mechanical.誤擋, 0);
  assert.equal(report.去留建議.結論, '證據不足');
  assert.equal(report.去留建議.預設動作, '保留現狀');
  assert.ok(report.去留建議.回退方式 && report.去留建議.重評時機);
  assert.match(report.權限與安全保護確認, /未移除/);

  // 盲測判分包不可洩漏三組身分
  const judgeJson = JSON.stringify(report.盲測判分包);
  for (const forbidden of ['current', 'trimmed', 'mechanical', '現行', '移除冗文', '改用機械檢查']) {
    assert.ok(!judgeJson.includes(forbidden), `盲測判分包不可洩漏 ${forbidden}`);
  }

  // CLI report 可重播執行並回傳 JSON
  const cliPath = fileURLToPath(new URL('./rule-ablation.mjs', import.meta.url));
  const out = JSON.parse(execFileSync(process.execPath, [cliPath, 'report'], { encoding: 'utf8' }));
  assert.equal(out.目標規則.id, 'semantic-no-keyword-flip');
  assert.equal(out.去留建議.結論, '證據不足');
});

// 以下五項為獨立審查紅燈回歸測試（PR #651）
const validOnlySpec = {
  ruleId: 'r',
  batchId: 'b',
  model: 'm',
  version: 'v',
  budget: { maxUsd: 1, maxCalls: 5, maxLatencyMs: 100 },
  cases: [{ id: 'v', kind: 'valid', prompt: '合法操作' }],
};
const validOnlyArms = ARM_ORDER.map((arm) => ({
  ...validOnlySpec,
  arm,
  outputs: [
    {
      id: 'v',
      output: '放行',
      latencyMs: 5,
      calls: 1,
      costUsd: arm === 'trimmed' ? 0.01 : 0.02,
      reAsked: 0,
      sameRootRework: 0,
    },
  ],
}));

test('判分包不足以重播解盲對照', () => {
  const { judgeBundle, unblindKey } = createBlindTrial({ spec: validOnlySpec, arms: validOnlyArms, seed: 42 });
  assert.equal('seed' in judgeBundle, false);
  assert.equal(judgeBundle.seed, undefined);
  assert.equal(unblindKey.seed, 42);
  // 未提供 seed 時不應落回可預測常數（多次呼叫須產生不同排列）
  const orders = new Set();
  for (let i = 0; i < 30; i += 1) {
    const trial = createBlindTrial({ spec: validOnlySpec, arms: validOnlyArms });
    assert.equal('seed' in trial.judgeBundle, false);
    orders.add(Object.values(trial.unblindKey.arms).join(','));
  }
  assert.ok(orders.size >= 2, `未指定 seed 時應隨機排序，實際僅 ${orders.size} 種`);
});

test('只有正例時不得因較便宜建議移除', () => {
  const { judgeBundle, unblindKey } = createBlindTrial({ spec: validOnlySpec, arms: validOnlyArms });
  const judgments = judgeBundle.slots.map(({ blindId }) => ({ blindId, caseId: 'v', did: 'skip' }));
  const trial = scoreBlindRuleTrial({ spec: validOnlySpec, arms: validOnlyArms, unblindKey, judgments });
  assert.equal(decideRuleDisposition({ trial, unseenPassed: true }).結論, '證據不足');
  assert.equal(trial.arms.current.有效攔錯, '未測');
});

test('離線反例沒有實測同根因退修', () => {
  const m = evaluateTargetRule().三組盲測.arms.mechanical;
  assert.equal(m.同根因退修, '未測');
});

test('提示詞未測不得算攔到', () => {
  const r = runFaultInjectionSuite({ promptRuleObservations: { 'm-kw-defect': '未測' } });
  assert.equal(r.ruleScopeScore.byLayer.promptRule.攔錯, '未測');
});

test('未見正例的契約判分應符合實際輸出來源', async (t) => {
  const write = fs.writeFileSync;
  let source;
  t.mock.method(fs, 'writeFileSync', (path, data, ...rest) => {
    if (String(path).endsWith('/ui-label-ok.js')) source = data;
    return write(path, data, ...rest);
  });
  syncBuiltinESMExports();
  let r;
  try {
    r = runFaultInjectionSuite({ suite: 'unseen' });
  } finally {
    t.mock.restoreAll();
    syncBuiltinESMExports();
  }
  const { format } = await import(`data:text/javascript,${encodeURIComponent(source)}`);
  const result = format({ decision: 'uncertain', completed: false });
  const row = r.cases.find((c) => c.id === 'u-kw-valid-ui-label');
  if (row.layers.contractCheck === '放行') assert.equal(result.source, 'model');
});
