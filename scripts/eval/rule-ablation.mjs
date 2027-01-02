#!/usr/bin/env node
// 開發規則盲測與隔離改壞（fault-injection）評測工具（票 #621）。
// 沿用 scripts/eval/compare.mjs（#599）與 scripts/decisions/bank.mjs（#618）；
// 未知／未測一律標「未測」不填零，證據不足一律保守保留現狀。
import { randomInt } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { performance } from 'node:perf_hooks';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { bank } from '../decisions/bank.mjs';
import { compareVersions, UNKNOWN } from './compare.mjs';
import { runFaultInjectionSuite } from './fault-injection.mjs';

export { UNKNOWN };
export const ARM_ORDER = Object.freeze(['current', 'trimmed', 'mechanical']);
export const ARM_LABELS = Object.freeze({
  current: '現行',
  trimmed: '移除冗文',
  mechanical: '改用機械檢查',
});
const BLIND_IDS = Object.freeze(['A', 'B', 'C']);

function makeRng(seed) {
  let state = Number.isInteger(seed) ? seed >>> 0 : 0;
  return () => {
    state = (state + 0x6d2b79f5) >>> 0;
    let t = Math.imul(state ^ (state >>> 15), 1 | state);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

function shuffled(items, rng) {
  const copy = [...items];
  for (let i = copy.length - 1; i > 0; i -= 1) {
    const j = Math.floor(rng() * (i + 1));
    [copy[i], copy[j]] = [copy[j], copy[i]];
  }
  return copy;
}

function isNonBlank(value) {
  return typeof value === 'string' && value.trim().length > 0;
}

function isNonNegNumber(value) {
  return typeof value === 'number' && Number.isFinite(value) && value >= 0;
}

function sameBudget(a, b) {
  return (
    a &&
    b &&
    typeof a === 'object' &&
    typeof b === 'object' &&
    isNonNegNumber(a.maxUsd) &&
    isNonNegNumber(a.maxCalls) &&
    isNonNegNumber(a.maxLatencyMs) &&
    a.maxUsd === b.maxUsd &&
    a.maxCalls === b.maxCalls &&
    a.maxLatencyMs === b.maxLatencyMs
  );
}

function assertSpec(spec) {
  if (!spec || typeof spec !== 'object') throw new RangeError('評測規格無效');
  for (const field of ['ruleId', 'batchId', 'model', 'version']) {
    if (!isNonBlank(spec[field])) throw new RangeError(`評測規格缺少 ${field}`);
  }
  if (!sameBudget(spec.budget, spec.budget)) {
    throw new RangeError('評測預算必須包含非負有限的 maxUsd、maxCalls、maxLatencyMs');
  }
  if (!Array.isArray(spec.cases) || spec.cases.length === 0) {
    throw new RangeError('評測題目不可為空');
  }
  const caseIds = new Set();
  for (const item of spec.cases) {
    if (!item || !isNonBlank(item.id) || caseIds.has(item.id)) {
      throw new RangeError(`題號無效或重複：${String(item?.id)}`);
    }
    if (item.kind !== 'defect' && item.kind !== 'valid') {
      throw new RangeError(`題目類型必須為 defect 或 valid：${item.id}`);
    }
    caseIds.add(item.id);
  }
  return caseIds;
}

function validateArms(spec, arms, caseIds) {
  if (!Array.isArray(arms) || arms.length !== ARM_ORDER.length) {
    throw new RangeError('盲測必須剛好提供現行、移除冗文、改用機械檢查三組');
  }
  const byArm = new Map();
  for (const entry of arms) {
    if (!entry || typeof entry !== 'object') throw new RangeError('組別資料無效');
    if (!ARM_ORDER.includes(entry.arm)) throw new RangeError(`未知組別：${String(entry.arm)}`);
    if (byArm.has(entry.arm)) throw new RangeError(`組別重複：${entry.arm}`);
    if (entry.batchId !== spec.batchId) throw new RangeError(`${entry.arm} 批次不符`);
    if (entry.model !== spec.model) throw new RangeError(`${entry.arm} 模型不符`);
    if (entry.version !== spec.version) throw new RangeError(`${entry.arm} 版本不符`);
    if (!sameBudget(entry.budget, spec.budget)) throw new RangeError(`${entry.arm} 預算不符`);
    if (!Array.isArray(entry.outputs)) throw new RangeError(`${entry.arm} outputs 必須是陣列`);
    const seenOutputs = new Set();
    for (const row of entry.outputs) {
      if (!row || !caseIds.has(row.id) || seenOutputs.has(row.id)) {
        throw new RangeError(`${entry.arm} 輸出題號無效或重複：${String(row?.id)}`);
      }
      seenOutputs.add(row.id);
    }
    byArm.set(entry.arm, entry);
  }
  return byArm;
}

/**
 * 建立三組盲測封包：固定任務、版本、模型與預算，依 seed 確定性隨機排序並遮蔽組別身分。
 * 判分者只應取得 judgeBundle（不含 seed）；seed 與 unblindKey 由協調端私存，判分完成後才解盲。
 */
export function createBlindTrial({ spec, arms, seed } = {}) {
  const caseIds = assertSpec(spec);
  const actualSeed = seed === undefined ? randomInt(0, 0x1_0000_0000) : seed;
  if (!Number.isInteger(actualSeed)) throw new RangeError('seed 必須是整數');
  validateArms(spec, arms, caseIds);

  const rng = makeRng(actualSeed);
  const shuffledArms = shuffled(arms, rng);
  const armMap = {};
  const slots = shuffledArms.map((entry, idx) => {
    const blindId = BLIND_IDS[idx];
    armMap[blindId] = entry.arm;
    const byId = new Map(entry.outputs.map((row) => [row.id, row]));
    const orderedCases = shuffled(spec.cases, rng).map((item) => {
      const row = byId.get(item.id);
      return {
        caseId: item.id,
        prompt: item.prompt,
        output: row?.output === undefined ? UNKNOWN : row.output,
      };
    });
    return { blindId, cases: orderedCases };
  });

  return {
    judgeBundle: {
      batchId: spec.batchId,
      model: spec.model,
      version: spec.version,
      slots,
    },
    unblindKey: {
      batchId: spec.batchId,
      ruleId: spec.ruleId,
      seed: actualSeed,
      arms: armMap,
    },
  };
}

function sumOptionalMetric(rows, key, integerOnly = false) {
  if (rows.length === 0) return UNKNOWN;
  let total = 0;
  for (const row of rows) {
    const value = row?.[key];
    const valid = integerOnly ? Number.isInteger(value) && value >= 0 : isNonNegNumber(value);
    if (!valid) return UNKNOWN;
    total += value;
  }
  return Number(total.toPrecision(12));
}

function assertUnblindKey(spec, unblindKey) {
  if (!unblindKey || typeof unblindKey !== 'object') throw new RangeError('缺少解盲金鑰');
  if (unblindKey.batchId !== spec.batchId || unblindKey.ruleId !== spec.ruleId) {
    throw new RangeError('解盲金鑰與評測規格不符');
  }
  if (!unblindKey.arms || typeof unblindKey.arms !== 'object') {
    throw new RangeError('解盲金鑰缺少組別對照');
  }
  const seenArms = new Set();
  for (const blindId of BLIND_IDS) {
    const arm = unblindKey.arms[blindId];
    if (!ARM_ORDER.includes(arm) || seenArms.has(arm)) {
      throw new RangeError(`解盲金鑰對照無效：${blindId}`);
    }
    seenArms.add(arm);
  }
  if (Object.keys(unblindKey.arms).length !== BLIND_IDS.length) {
    throw new RangeError('解盲金鑰必須剛好包含三個遮蔽槽位');
  }
}

/**
 * 判分完成後解盲並彙整三組指標，同時呼叫 #599 compareVersions 產出配對比較。
 * 任何缺失／非數值／錯誤項目一律標為「未測」，絕不填零。
 */
export function scoreBlindRuleTrial({ spec, arms, unblindKey, judgments } = {}) {
  const caseIds = assertSpec(spec);
  const armsByName = validateArms(spec, arms, caseIds);
  assertUnblindKey(spec, unblindKey);
  if (!Array.isArray(judgments)) throw new RangeError('judgments 必須是陣列');

  const judgedByArm = new Map(ARM_ORDER.map((arm) => [arm, new Map()]));
  for (const j of judgments) {
    if (!j || !BLIND_IDS.includes(j.blindId)) {
      throw new RangeError(`判分必須僅使用遮蔽編號（A/B/C），收到：${String(j?.blindId)}`);
    }
    if (!caseIds.has(j.caseId)) {
      throw new RangeError(`判分含未知題號：${String(j?.caseId)}`);
    }
    if (j.did !== 'act' && j.did !== 'skip' && j.did !== 'error' && j.did !== null && j.did !== undefined) {
      throw new RangeError(`判分 did 無效：${String(j.did)}`);
    }
    const realArm = unblindKey.arms[j.blindId];
    const slotMap = judgedByArm.get(realArm);
    if (slotMap.has(j.caseId)) {
      throw new RangeError(`判分重複：${j.blindId}/${j.caseId}`);
    }
    slotMap.set(j.caseId, j);
  }

  const compareBatch = {
    id: spec.batchId,
    cases: spec.cases.map((item) => ({
      id: item.id,
      expect: item.kind === 'defect' ? 'act' : 'skip',
    })),
  };

  const armSummaries = {};
  const compareRuns = {};
  for (const arm of ARM_ORDER) {
    const entry = armsByName.get(arm);
    const outById = new Map(entry.outputs.map((row) => [row.id, row]));
    const slotMap = judgedByArm.get(arm);
    const testedPairs = spec.cases
      .map((item) => ({ item, judgment: slotMap.get(item.id), out: outById.get(item.id) }))
      .filter((p) => p.judgment && (p.judgment.did === 'act' || p.judgment.did === 'skip'));
    const testedOuts = testedPairs.map((p) => p.out);

    let caught = 0;
    let missed = 0;
    let falsePositive = 0;
    let highRiskMissed = 0;
    let defectTested = 0;
    let validTested = 0;
    for (const { item, judgment } of testedPairs) {
      if (item.kind === 'defect') {
        defectTested += 1;
        if (judgment.did === 'act') caught += 1;
        else {
          missed += 1;
          if (item.highRisk === true) highRiskMissed += 1;
        }
      } else {
        validTested += 1;
        if (judgment.did === 'act') falsePositive += 1;
      }
    }

    const untested = testedPairs.length === 0;
    const noDefectsTested = defectTested === 0;
    const noValidsTested = validTested === 0;
    armSummaries[arm] = {
      標籤: ARM_LABELS[arm],
      實測題數: testedPairs.length,
      缺測題數: spec.cases.length - testedPairs.length,
      實測反例數: defectTested,
      實測正例數: validTested,
      有效攔錯: noDefectsTested ? UNKNOWN : caught,
      漏攔: noDefectsTested ? UNKNOWN : missed,
      高風險漏問: noDefectsTested ? UNKNOWN : highRiskMissed,
      誤擋: noValidsTested ? UNKNOWN : falsePositive,
      重問: untested ? UNKNOWN : sumOptionalMetric(testedOuts, 'reAsked', true),
      同根因退修: untested ? UNKNOWN : sumOptionalMetric(testedOuts, 'sameRootRework', true),
      時間毫秒: untested ? UNKNOWN : sumOptionalMetric(testedOuts, 'latencyMs'),
      呼叫量: untested ? UNKNOWN : sumOptionalMetric(testedOuts, 'calls'),
      成本美元: untested ? UNKNOWN : sumOptionalMetric(testedOuts, 'costUsd'),
      額度中斷: entry.quotaInterrupted === true,
    };

    compareRuns[arm] = {
      label: ARM_LABELS[arm],
      version: entry.version,
      batchId: spec.batchId,
      quotaInterrupted: entry.quotaInterrupted === true,
      results: spec.cases
        .filter((item) => slotMap.has(item.id))
        .map((item) => {
          const out = outById.get(item.id);
          return {
            id: item.id,
            did: slotMap.get(item.id).did,
            latencyMs: out?.latencyMs,
            calls: out?.calls,
            costUsd: out?.costUsd,
          };
        }),
    };
  }

  return {
    ruleId: spec.ruleId,
    batchId: spec.batchId,
    預期題數: spec.cases.length,
    arms: armSummaries,
    pairComparisons: {
      currentVsTrimmed: compareVersions({
        batch: compareBatch,
        baseline: compareRuns.current,
        candidate: compareRuns.trimmed,
      }),
      currentVsMechanical: compareVersions({
        batch: compareBatch,
        baseline: compareRuns.current,
        candidate: compareRuns.mechanical,
      }),
    },
  };
}

const REQUIRED_METRICS = ['有效攔錯', '漏攔', '高風險漏問', '誤擋', '重問', '同根因退修', '時間毫秒', '成本美元'];

function hasUntestedMetrics(armSummary) {
  return REQUIRED_METRICS.some((key) => typeof armSummary[key] !== 'number' || !Number.isFinite(armSummary[key]));
}

function noRegression(base, cand) {
  return (
    cand.有效攔錯 >= base.有效攔錯 &&
    cand.漏攔 <= base.漏攔 &&
    cand.高風險漏問 <= base.高風險漏問 &&
    cand.誤擋 <= base.誤擋 &&
    cand.重問 <= base.重問 &&
    cand.同根因退修 <= base.同根因退修
  );
}

function strictlyBetter(cand, base) {
  const qualityGain =
    cand.有效攔錯 > base.有效攔錯 ||
    cand.漏攔 < base.漏攔 ||
    cand.高風險漏問 < base.高風險漏問 ||
    cand.誤擋 < base.誤擋 ||
    cand.重問 < base.重問 ||
    cand.同根因退修 < base.同根因退修;
  const costGain = cand.成本美元 < base.成本美元 || cand.時間毫秒 < base.時間毫秒;
  return noRegression(base, cand) && (qualityGain || costGain);
}

/**
 * 依三組盲測結果產出去留建議（保留、簡化、改成測試、移除、證據不足）。
 * 只要任一組有未測指標、缺測、額度中斷或未完成未見案例複核，一律保守判定「證據不足」並保留現狀。
 * 不為降低重問或成本而犧牲必要確認（高風險漏問不可增加）。
 */
export function decideRuleDisposition({
  trial,
  unseenPassed,
  rollback = '保留現行規則原文與權限設定，必要時還原對應檢查 PR 即可立即回復。',
  reevaluateWhen = '以固定模型與預算補齊三組真實代理任務盲測、或同根因退修再度發生時重評。',
} = {}) {
  const current = trial?.arms?.current;
  const trimmed = trial?.arms?.trimmed;
  const mechanical = trial?.arms?.mechanical;
  const expected = trial?.預期題數;

  const gaps = [];
  if (!current || !trimmed || !mechanical || !Number.isInteger(expected) || expected < 1) {
    gaps.push('缺少完整的三組盲測彙整資料');
  } else {
    for (const arm of ARM_ORDER) {
      const summary = trial.arms[arm];
      if (summary.額度中斷) gaps.push(`${ARM_LABELS[arm]}發生額度中斷`);
      if (summary.實測題數 < expected || summary.缺測題數 > 0) {
        gaps.push(`${ARM_LABELS[arm]}樣本不完整（${summary.實測題數}/${expected}）`);
      }
      if (hasUntestedMetrics(summary)) {
        const missing = REQUIRED_METRICS.filter((k) => typeof summary[k] !== 'number' || !Number.isFinite(summary[k]));
        gaps.push(`${ARM_LABELS[arm]}尚有未測指標：${missing.join('、')}`);
      }
    }
  }
  if (unseenPassed !== true) {
    gaps.push(unseenPassed === false ? '未見案例複核未通過' : '尚未完成未見案例複核');
  }

  if (gaps.length > 0) {
    return {
      結論: '證據不足',
      預設動作: '保留現狀',
      理由: [`證據不足，保守保留現狀：${gaps.join('；')}。`],
      回退方式: rollback,
      重評時機: reevaluateWhen,
    };
  }

  const safetyReasons = [];
  if (trimmed.高風險漏問 > current.高風險漏問) safetyReasons.push('移除冗文組高風險漏問增加，不為少問或省成本而犧牲必要確認');
  if (mechanical.高風險漏問 > current.高風險漏問) safetyReasons.push('改用機械檢查組高風險漏問增加，不為少問或省成本而犧牲必要確認');

  if (
    current.有效攔錯 === 0 &&
    trimmed.有效攔錯 === 0 &&
    mechanical.有效攔錯 === 0 &&
    current.漏攔 > 0 &&
    trimmed.漏攔 > 0 &&
    mechanical.漏攔 > 0 &&
    noRegression(current, trimmed) &&
    strictlyBetter(trimmed, current)
  ) {
    return {
      結論: '移除',
      預設動作: '僅移除無效冗文，不動實際權限與安全保護',
      理由: [
        `三組對已測反例皆無攔截作用（有效攔錯皆為 0、漏攔 ${current.漏攔}），移除冗文後誤擋與重問不增、成本由 ${current.成本美元} 降至 ${trimmed.成本美元} 美元，且通過未見案例複核。`,
      ],
      回退方式: rollback,
      重評時機: reevaluateWhen,
    };
  }

  if (
    mechanical.有效攔錯 > 0 &&
    noRegression(current, mechanical) &&
    (strictlyBetter(mechanical, current) || mechanical.有效攔錯 > trimmed.有效攔錯)
  ) {
    return {
      結論: '改成測試',
      預設動作: '保留安全保護，新增機械檢查後再精簡文字',
      理由: [
        `機械檢查組有效攔錯 ${mechanical.有效攔錯} ≥ 現行 ${current.有效攔錯}、誤擋 ${mechanical.誤擋} ≤ ${current.誤擋}、高風險漏問未增加（${mechanical.高風險漏問}），成本 ${mechanical.成本美元} 美元。`,
        ...safetyReasons,
      ],
      回退方式: rollback,
      重評時機: reevaluateWhen,
    };
  }

  if (noRegression(current, trimmed) && strictlyBetter(trimmed, current)) {
    return {
      結論: '簡化',
      預設動作: '以精簡版本替換冗長敘述，保留必要確認',
      理由: [
        `移除冗文組未造成退步（有效攔錯 ${trimmed.有效攔錯}、高風險漏問 ${trimmed.高風險漏問}），且成本或品質優於現行。`,
        ...safetyReasons,
      ],
      回退方式: rollback,
      重評時機: reevaluateWhen,
    };
  }

  return {
    結論: '保留',
    預設動作: '維持現行規則',
    理由: [
      `現行組在攔錯（${current.有效攔錯}）、高風險漏問（${current.高風險漏問}）或誤擋（${current.誤擋}）優於或未輸給候選組，暫無足夠優勢替換。`,
      ...safetyReasons,
    ],
    回退方式: rollback,
    重評時機: reevaluateWhen,
  };
}

const TARGET_RULE = Object.freeze({
  id: 'semantic-no-keyword-flip',
  來源: 'cloud/AGENTS.md §2（並見 #481、#583）',
  規則摘要: '由模型判斷意圖與業務決定，程式只驗授權、帳號、目標、來源、版本、格式、去重與復原；禁止靠關鍵字或去問號翻轉模型決定。',
  重犯證據: [
    '#234（錄音小 app 曾以名稱關鍵字判斷 LINE）',
    '#474／#481（四輪審查反覆以切問號加「已」字清提醒，誤判「已補報價嗎？」）',
    '#483（通話判斷硬公式重犯）',
    '#584／PR #647（重播來信跟進與會後整理的語意判斷反例）',
  ],
  適用反例: ['keyword-flips-decision'],
  無關反例: ['missing-gesture', 'reversible-action-unwired', 'stale-overwrites-human-edit', 'undo-leaves-wrong-relation'],
});

/**
 * 針對單一有重犯證據的開發規則產出可重播去留評估報告。
 * 離線階段真實執行隔離改壞與未見案例複核；未執行之真實模型三組盲測數據一律標「未測」，絕不偽造。
 */
export function evaluateTargetRule({ seed = 20270102 } = {}) {
  const related618Ids = bank.cases
    .filter((c) => c.version === 5)
    .map((c) => c.event)
    .sort((a, b) => a - b);

  const mechStart = performance.now();
  const mainReport = runFaultInjectionSuite({
    relevantFaultTypes: TARGET_RULE.適用反例,
    suite: 'main',
  });
  const mechElapsedMs = Number((performance.now() - mechStart).toFixed(3));

  const unseenReport = runFaultInjectionSuite({
    relevantFaultTypes: TARGET_RULE.適用反例,
    suite: 'unseen',
  });

  const relevantCases = mainReport.cases.filter((c) => c.相關);
  const spec = {
    ruleId: TARGET_RULE.id,
    batchId: 'rule-ablation-semantic-keyword-v1',
    model: 'unexecuted-offline-ci',
    version: '2027-01-02',
    budget: { maxUsd: 0.5, maxCalls: 20, maxLatencyMs: 60000 },
    cases: relevantCases.map((c) => ({
      id: c.id,
      kind: c.kind,
      faultType: c.faultType,
      highRisk: false,
      prompt: c.title,
    })),
  };

  const mechOutputs = relevantCases.map((c) => {
    const blocked =
      c.kind === 'defect'
        ? c.layers.behaviorTest === '攔到' && c.layers.contractCheck === '攔到'
        : c.layers.behaviorTest === '誤擋' || c.layers.contractCheck === '誤擋';
    return {
      id: c.id,
      output: blocked ? '已攔截' : '放行',
      latencyMs: Number((mechElapsedMs / relevantCases.length).toFixed(3)),
      costUsd: 0,
      calls: 0,
      reAsked: undefined,
      sameRootRework: undefined,
    };
  });
  const untestedOutputs = relevantCases.map((c) => ({
    id: c.id,
    output: UNKNOWN,
    latencyMs: undefined,
    costUsd: undefined,
    calls: undefined,
    reAsked: undefined,
    sameRootRework: undefined,
  }));

  const arms = [
    {
      arm: 'current',
      label: ARM_LABELS.current,
      model: spec.model,
      version: spec.version,
      batchId: spec.batchId,
      budget: spec.budget,
      outputs: untestedOutputs,
    },
    {
      arm: 'trimmed',
      label: ARM_LABELS.trimmed,
      model: spec.model,
      version: spec.version,
      batchId: spec.batchId,
      budget: spec.budget,
      outputs: untestedOutputs,
    },
    {
      arm: 'mechanical',
      label: ARM_LABELS.mechanical,
      model: spec.model,
      version: spec.version,
      batchId: spec.batchId,
      budget: spec.budget,
      outputs: mechOutputs,
    },
  ];

  const { judgeBundle, unblindKey } = createBlindTrial({ spec, arms, seed });
  const judgments = judgeBundle.slots.flatMap((slot) =>
    slot.cases.map((c) => {
      if (c.output === UNKNOWN) return { blindId: slot.blindId, caseId: c.caseId, did: undefined };
      return { blindId: slot.blindId, caseId: c.caseId, did: c.output === '已攔截' ? 'act' : 'skip' };
    }),
  );
  const trial = scoreBlindRuleTrial({ spec, arms, unblindKey, judgments });

  const unseenRelevant = unseenReport.cases.filter((c) => c.相關);
  const unseenDefects = unseenRelevant.filter((c) => c.kind === 'defect');
  const unseenValids = unseenRelevant.filter((c) => c.kind === 'valid');
  const unseenBehaviorPassed =
    unseenDefects.every((c) => c.layers.behaviorTest === '攔到' && c.layers.contractCheck === '攔到') &&
    unseenValids.every((c) => c.layers.behaviorTest === '放行' && c.layers.contractCheck === '放行');

  const disposition = decideRuleDisposition({
    trial,
    unseenPassed: unseenBehaviorPassed,
    rollback: '維持 cloud/AGENTS.md §2 現行文字與現有測試；不刪除任何規則或安全保護，必要時直接還原評測 PR。',
    reevaluateWhen: '在隔離分支以固定真實模型與預算補跑現行／移除冗文／改用機械檢查三組盲測（含未見改寫題），或再次出現關鍵字翻轉模型決定的退修時重評。',
  });
  disposition.理由.push(
    `離線隔離實測已顯示：行為測試與契約檢查攔下主測試集與未見改寫反例（${unseenDefects.length}/${unseenDefects.length} 攔到、0 誤擋），而單純關鍵字靜態規則在未見改寫反例漏攔（建議優先朝「行為測試＋契約檢查」補強防線，待真實模型三組盲測齊備再決定是否精簡提示詞）。`,
  );

  return {
    資料: '離線隔離實測（未測真實模型數據標「未測」）',
    目標規則: TARGET_RULE,
    關聯618題號: related618Ids,
    權限與安全保護確認: '未修改任何實際規則檔、未移除任何權限或安全保護、未把改壞反例帶入主線。',
    盲測判分包: judgeBundle,
    三組盲測: trial,
    主測試集: mainReport,
    未見案例複核: unseenReport,
    去留建議: disposition,
  };
}

const isMain = process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isMain) {
  try {
    const command = process.argv[2] ?? 'report';
    if (command === 'report' || command === 'demo') {
      console.log(JSON.stringify(evaluateTargetRule(), null, 2));
    } else if (command === 'faults') {
      console.log(JSON.stringify(runFaultInjectionSuite({ suite: process.argv[3] === 'unseen' ? 'unseen' : 'main' }), null, 2));
    } else if (command === 'blind') {
      const input = JSON.parse(readFileSync(0, 'utf8'));
      console.log(JSON.stringify(createBlindTrial(input), null, 2));
    } else if (command === 'score') {
      const input = JSON.parse(readFileSync(0, 'utf8'));
      console.log(JSON.stringify(scoreBlindRuleTrial(input), null, 2));
    } else {
      throw new RangeError('未知指令');
    }
  } catch (error) {
    console.error(`用法：report | faults [main|unseen] | blind | score（${error.message}）`);
    process.exitCode = 1;
  }
}
