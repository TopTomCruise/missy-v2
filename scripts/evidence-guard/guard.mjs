#!/usr/bin/env node
// 派工與退修證據檢核器（票 #587）：
// 只檢查可確定的結構化證據與動作分類，絕不掃描任務書自由文字關鍵字猜好壞。
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { performance } from 'node:perf_hooks';
import { fileURLToPath } from 'node:url';

import { UNKNOWN } from '../eval/compare.mjs';

export const STAGES = Object.freeze(['dispatch', 'reject']);

export const ISSUE_KINDS = Object.freeze([
  '語意誤判',
  '執行錯誤',
  '權限外洩',
]);

export const EVIDENCE_TYPES = Object.freeze([
  'real_model_case',
  'simulated_model_case',
  'reproducible_test',
  'oracle_counterexample',
  'static_evidence',
  'guess',
  'hypothesis',
  'none',
]);

export const REQUIRED_EVIDENCE_BY_ISSUE = Object.freeze({
  語意誤判: Object.freeze(['real_model_case']),
  執行錯誤: Object.freeze(['reproducible_test', 'oracle_counterexample']),
  權限外洩: Object.freeze(['static_evidence']),
});

export const RULE_MECHANISMS = Object.freeze([
  'keyword_match',
  'regex_match',
  'punctuation_split',
  'phrase_list',
  'deterministic_validation',
  'model_judgment',
  'outcome_case',
]);

export const ALLOWED_DETERMINISTIC_PURPOSES = Object.freeze([
  'format_validation',
  'masking',
  'permission_check',
]);

export const SEMANTIC_PURPOSES = Object.freeze([
  'business_meaning',
  'intent_classification',
  'status_inference',
]);

const GUESS_TYPES = new Set(['guess', 'hypothesis', 'none']);
const DETERMINISTIC_MECHANISMS = new Set([
  'keyword_match',
  'regex_match',
  'punctuation_split',
  'phrase_list',
  'deterministic_validation',
]);
const ALLOWED_DETERMINISTIC_SET = new Set(ALLOWED_DETERMINISTIC_PURPOSES);
const KNOWN_MECHANISMS = new Set(RULE_MECHANISMS);

export const REJECTION_CODES = Object.freeze({
  INVALID_ITEM: 'INVALID_ITEM',
  INVALID_STAGE: 'INVALID_STAGE',
  INVALID_ISSUE_KIND: 'INVALID_ISSUE_KIND',
  MISSING_EVIDENCE: 'MISSING_EVIDENCE',
  UNVERIFIED_GUESS: 'UNVERIFIED_GUESS',
  MISMATCHED_EVIDENCE_TYPE: 'MISMATCHED_EVIDENCE_TYPE',
  INCOMPLETE_EVIDENCE: 'INCOMPLETE_EVIDENCE',
  KEYWORD_FOR_SEMANTICS: 'KEYWORD_FOR_SEMANTICS',
  INVALID_RULE: 'INVALID_RULE',
  INCOMPLETE_RULE: 'INCOMPLETE_RULE',
  SHARED_FIX_MISSED_OLD_FAULT: 'SHARED_FIX_MISSED_OLD_FAULT',
  SHARED_FIX_FALSE_POSITIVE: 'SHARED_FIX_FALSE_POSITIVE',
});

function nonEmptyText(value) {
  return typeof value === 'string' && value.trim().length > 0;
}

function stableEquals(a, b, seen = new WeakSet()) {
  if (Object.is(a, b)) return true;
  if (a === null || b === null || typeof a !== 'object' || typeof b !== 'object') return false;
  if (seen.has(a) || seen.has(b)) return false;
  if (Array.isArray(a) !== Array.isArray(b)) return false;
  seen.add(a);
  seen.add(b);
  if (Array.isArray(a)) {
    if (a.length !== b.length) return false;
    return a.every((item, idx) => stableEquals(item, b[idx], seen));
  }
  const keysA = Object.keys(a).sort();
  const keysB = Object.keys(b).sort();
  if (keysA.length !== keysB.length) return false;
  return keysA.every((key, idx) => key === keysB[idx] && stableEquals(a[key], b[key], seen));
}

function checkEvidenceEntry(evidence) {
  if (!evidence || typeof evidence !== 'object') {
    return { valid: false, reason: '證據項目不是有效物件' };
  }
  switch (evidence.type) {
    case 'real_model_case': {
      if (evidence.simulated !== false) {
        return { valid: false, reason: '真模型案例必須明確標記 simulated: false' };
      }
      if (!nonEmptyText(evidence.model) || !nonEmptyText(evidence.caseId)
        || !nonEmptyText(evidence.expected) || !nonEmptyText(evidence.actual)) {
        return { valid: false, reason: '真模型案例缺少 model、caseId、expected 或 actual' };
      }
      if (stableEquals(evidence.expected, evidence.actual)) {
        return { valid: false, reason: '真模型案例的 expected 與 actual 相同，未構成語意誤判' };
      }
      return { valid: true };
    }
    case 'reproducible_test': {
      if (evidence.reproduced !== true) {
        return { valid: false, reason: '可重現測試必須明確標記 reproduced: true' };
      }
      if (!nonEmptyText(evidence.testRef) || !nonEmptyText(evidence.command)
        || !nonEmptyText(evidence.observedFailure)) {
        return { valid: false, reason: '可重現測試缺少 testRef、command 或 observedFailure' };
      }
      return { valid: true };
    }
    case 'oracle_counterexample': {
      if (!nonEmptyText(evidence.oracleRef) || !nonEmptyText(evidence.caseId)) {
        return { valid: false, reason: 'Oracle 反例缺少 oracleRef 或 caseId' };
      }
      if (evidence.expected === undefined || evidence.actual === undefined) {
        return { valid: false, reason: 'Oracle 反例缺少 expected 或 actual' };
      }
      if (stableEquals(evidence.expected, evidence.actual)) {
        return { valid: false, reason: 'Oracle 反例的 expected 與 actual 相同，未構成反例' };
      }
      return { valid: true };
    }
    case 'static_evidence': {
      if (!nonEmptyText(evidence.location) || !nonEmptyText(evidence.rule)
        || !nonEmptyText(evidence.detail)) {
        return { valid: false, reason: '靜態證據缺少 location、rule 或 detail' };
      }
      return { valid: true };
    }
    default:
      return { valid: false, reason: `不支援的證據類型：${String(evidence.type)}` };
  }
}

function validateEvidence(item, violations) {
  const isNewFeatureDispatch = item.stage === 'dispatch'
    && item.changeType === 'feature'
    && item.issueKind === undefined;
  if (isNewFeatureDispatch) return;

  const allowedTypes = Object.hasOwn(REQUIRED_EVIDENCE_BY_ISSUE, item.issueKind)
    ? REQUIRED_EVIDENCE_BY_ISSUE[item.issueKind]
    : null;
  if (!allowedTypes) {
    violations.push({
      code: REJECTION_CODES.INVALID_ISSUE_KIND,
      reason: `未知或缺失的問題分類：${String(item.issueKind)}（須為 ${ISSUE_KINDS.join('、')}）`,
    });
    return;
  }

  if (!Array.isArray(item.evidences) || item.evidences.length === 0) {
    violations.push({
      code: REJECTION_CODES.MISSING_EVIDENCE,
      requiredEvidence: [...allowedTypes],
      reason: `${item.issueKind}缺少驗證證據（須附 ${allowedTypes.join(' 或 ')}）`,
    });
    return;
  }

  const matching = [];
  let hasNonGuess = false;
  for (const entry of item.evidences) {
    if (entry && typeof entry === 'object' && !GUESS_TYPES.has(entry.type)) {
      hasNonGuess = true;
    }
    if (entry && typeof entry === 'object' && allowedTypes.includes(entry.type)) {
      matching.push({ entry, check: checkEvidenceEntry(entry) });
    }
  }

  if (matching.some(({ check }) => check.valid)) return;

  if (!hasNonGuess) {
    violations.push({
      code: REJECTION_CODES.UNVERIFIED_GUESS,
      requiredEvidence: [...allowedTypes],
      reason: `無證據猜測不可作為${item.stage === 'reject' ? '退修' : '修正派工'}理由（須附 ${allowedTypes.join(' 或 ')}）`,
    });
    return;
  }

  if (matching.length > 0) {
    violations.push({
      code: REJECTION_CODES.INCOMPLETE_EVIDENCE,
      requiredEvidence: [...allowedTypes],
      reason: matching.map(({ check }) => check.reason).join('；'),
    });
    return;
  }

  violations.push({
    code: REJECTION_CODES.MISMATCHED_EVIDENCE_TYPE,
    requiredEvidence: [...allowedTypes],
    reason: `${item.issueKind}須附 ${allowedTypes.join(' 或 ')}，目前證據類型不符`,
  });
}

function validateProposedRules(item, violations) {
  if (item.proposedRules === undefined) return;
  if (!Array.isArray(item.proposedRules)) {
    violations.push({
      code: REJECTION_CODES.INVALID_RULE,
      reason: 'proposedRules 必須為陣列',
    });
    return;
  }
  item.proposedRules.forEach((rule, index) => {
    if (!rule || typeof rule !== 'object') {
      violations.push({
        code: REJECTION_CODES.INVALID_RULE,
        ruleIndex: index,
        reason: `proposedRules[${index}] 必須為物件`,
      });
      return;
    }
    if (!KNOWN_MECHANISMS.has(rule.mechanism)) {
      violations.push({
        code: REJECTION_CODES.INVALID_RULE,
        ruleIndex: index,
        reason: `未知的規則機制：${String(rule.mechanism)}`,
      });
      return;
    }
    if (DETERMINISTIC_MECHANISMS.has(rule.mechanism)) {
      if (!ALLOWED_DETERMINISTIC_SET.has(rule.purpose)) {
        violations.push({
          code: REJECTION_CODES.KEYWORD_FOR_SEMANTICS,
          ruleIndex: index,
          mechanism: rule.mechanism,
          purpose: rule.purpose ?? null,
          mustConvertTo: 'outcome_case',
          reason: `不得以 ${rule.mechanism} 判定 ${String(rule.purpose ?? '未指定用途')}；僅允許 ${ALLOWED_DETERMINISTIC_PURPOSES.join('、')}，其餘須改為結果案例`,
        });
      }
      return;
    }
    if (rule.mechanism === 'model_judgment') {
      if (!nonEmptyText(rule.purpose)) {
        violations.push({
          code: REJECTION_CODES.INCOMPLETE_RULE,
          ruleIndex: index,
          reason: 'model_judgment 規則缺少 purpose',
        });
      }
      return;
    }
    if (rule.mechanism === 'outcome_case') {
      if (!nonEmptyText(rule.caseId) || !nonEmptyText(rule.expectedOutcome)) {
        violations.push({
          code: REJECTION_CODES.INCOMPLETE_RULE,
          ruleIndex: index,
          reason: 'outcome_case 規則缺少 caseId 或 expectedOutcome',
        });
      }
    }
  });
}

/** 校驗單筆派工或退修要求（只檢查結構化欄位，不掃描自由文字）。 */
export function validateItem(item) {
  const violations = [];
  if (!item || typeof item !== 'object') {
    return {
      id: null,
      ok: false,
      violations: [{ code: REJECTION_CODES.INVALID_ITEM, reason: '輸入必須為物件' }],
    };
  }
  if (!STAGES.includes(item.stage)) {
    violations.push({
      code: REJECTION_CODES.INVALID_STAGE,
      reason: `未知或缺失的階段：${String(item.stage)}（須為 dispatch 或 reject）`,
    });
  } else {
    validateEvidence(item, violations);
    validateProposedRules(item, violations);
  }
  return {
    id: nonEmptyText(item.id) ? item.id : null,
    ok: violations.length === 0,
    violations,
  };
}

function verifySharedFix(event, requiredOldFaultIds, requiredPositiveIds) {
  const issues = [];
  const oldFaults = Array.isArray(event.oldFaults) ? event.oldFaults : [];
  const validPositives = Array.isArray(event.validPositives) ? event.validPositives : [];
  const seenOldIds = new Set();
  const seenPositiveIds = new Set();

  if (oldFaults.length === 0) {
    issues.push({
      code: REJECTION_CODES.SHARED_FIX_MISSED_OLD_FAULT,
      reason: '共用修正缺少舊錯驗證清單（oldFaults 不可為空）',
    });
  } else {
    for (const item of oldFaults) {
      if (item && nonEmptyText(item.id)) seenOldIds.add(item.id);
    }
    const missed = oldFaults.filter((item) => !item || !nonEmptyText(item.id) || item.blocked !== true);
    if (missed.length > 0) {
      issues.push({
        code: REJECTION_CODES.SHARED_FIX_MISSED_OLD_FAULT,
        reason: `共用修正未擋下所有舊錯：${missed.map((m) => String(m?.id ?? '無編號')).join('、')}`,
      });
    }
  }
  const omittedOld = [...requiredOldFaultIds].filter((id) => !seenOldIds.has(id));
  if (omittedOld.length > 0) {
    issues.push({
      code: REJECTION_CODES.SHARED_FIX_MISSED_OLD_FAULT,
      reason: `共用修正重驗漏掉已知舊錯：${omittedOld.join('、')}`,
    });
  }

  if (validPositives.length === 0) {
    issues.push({
      code: REJECTION_CODES.SHARED_FIX_FALSE_POSITIVE,
      reason: '共用修正缺少正例驗證清單（validPositives 不可為空）',
    });
  } else {
    for (const item of validPositives) {
      if (item && nonEmptyText(item.id)) seenPositiveIds.add(item.id);
    }
    const falselyBlocked = validPositives.filter((item) => !item || !nonEmptyText(item.id) || item.blocked !== false);
    if (falselyBlocked.length > 0) {
      issues.push({
        code: REJECTION_CODES.SHARED_FIX_FALSE_POSITIVE,
        reason: `共用修正誤擋正例：${falselyBlocked.map((p) => String(p?.id ?? '無編號')).join('、')}`,
      });
    }
  }
  const omittedPositives = [...requiredPositiveIds].filter((id) => !seenPositiveIds.has(id));
  if (omittedPositives.length > 0) {
    issues.push({
      code: REJECTION_CODES.SHARED_FIX_FALSE_POSITIVE,
      reason: `共用修正重驗漏掉已知正例：${omittedPositives.join('、')}`,
    });
  }

  for (const id of seenOldIds) requiredOldFaultIds.add(id);
  for (const id of seenPositiveIds) requiredPositiveIds.add(id);

  return issues;
}

/** 追蹤同根因退修次數：第二次有效退修強制轉入規則回查，直到共用修正擋下所有舊錯且放過所有正例。 */
export function evaluateRootCauseHistory(events) {
  if (!Array.isArray(events)) {
    throw new RangeError('events 必須是陣列');
  }
  const byRootCause = {};
  const knownOldFaults = new Map();
  const knownPositives = new Map();
  const escalated = new Set();
  let escalationEventCount = 0;

  const ensureState = (rootCauseId) => {
    if (!Object.hasOwn(byRootCause, rootCauseId)) {
      byRootCause[rootCauseId] = {
        rootCauseId,
        status: 'normal_fix',
        validRejectionCount: 0,
        guardBlockedCount: 0,
        stopPatching: false,
        allowDirectPatch: true,
        allowResume: true,
        nextStep: '依證據修正後重送',
        verificationIssues: [],
      };
      knownOldFaults.set(rootCauseId, new Set());
      knownPositives.set(rootCauseId, new Set());
    }
    return byRootCause[rootCauseId];
  };

  for (const event of events) {
    if (!event || typeof event !== 'object' || !nonEmptyText(event.rootCauseId)) continue;
    const state = ensureState(event.rootCauseId);

    if (event.type === 'shared_fix_verification') {
      if (state.status !== 'rule_review_required') continue;
      const issues = verifySharedFix(
        event,
        knownOldFaults.get(event.rootCauseId),
        knownPositives.get(event.rootCauseId),
      );
      state.verificationIssues = issues;
      if (issues.length === 0) {
        state.status = 'shared_fix_verified';
        state.stopPatching = false;
        state.allowDirectPatch = false;
        state.allowResume = true;
        state.nextStep = '共用修正已驗證，可依新規定續行';
      } else {
        state.status = 'rule_review_required';
        state.stopPatching = true;
        state.allowDirectPatch = false;
        state.allowResume = false;
        state.nextStep = '停止補洞，回查共用規則';
      }
      continue;
    }

    if (event.stage !== 'reject') continue;
    const check = validateItem(event);
    if (!check.ok) {
      state.guardBlockedCount += 1;
      continue;
    }
    state.validRejectionCount += 1;
    if (state.validRejectionCount >= 2) {
      if (state.status !== 'rule_review_required') {
        escalationEventCount += 1;
      }
      state.status = 'rule_review_required';
      state.stopPatching = true;
      state.allowDirectPatch = false;
      state.allowResume = false;
      state.verificationIssues = [];
      state.nextStep = '停止補洞，回查共用規則';
      escalated.add(event.rootCauseId);
    }
  }

  return {
    byRootCause,
    escalatedRootCauses: [...escalated],
    escalatedCount: escalated.size,
    escalationEventCount,
  };
}

function roundRatio(numerator, denominator) {
  if (denominator === 0) return UNKNOWN;
  return Number((numerator / denominator).toFixed(4));
}

function isNonNegFinite(value) {
  return typeof value === 'number' && Number.isFinite(value) && value >= 0;
}

/**
 * 彙整誤擋、攔錯與來回次數統計（供 #621／#599 比較）。
 * 未知數值一律標「未測」不填零；零攔錯或誤擋不少於攔錯的無效檢查標記「淘汰」。
 */
export function summarizeCheckEffectiveness(evaluations, {
  checkId = 'evidence-guard',
  elapsedMs = UNKNOWN,
  escalatedRootCauses = UNKNOWN,
} = {}) {
  if (!Array.isArray(evaluations)) throw new RangeError('evaluations 必須是陣列');
  let 違規案數 = 0;
  let 合法案數 = 0;
  let 攔錯 = 0;
  let 漏攔 = 0;
  let 誤擋 = 0;

  for (const row of evaluations) {
    if (!row || typeof row.expectPass !== 'boolean' || typeof row.actualPass !== 'boolean') {
      throw new RangeError('evaluations 項目須含布林 expectPass 與 actualPass');
    }
    if (!row.expectPass) {
      違規案數 += 1;
      if (!row.actualPass) 攔錯 += 1;
      else 漏攔 += 1;
    } else {
      合法案數 += 1;
      if (!row.actualPass) 誤擋 += 1;
    }
  }

  const 總案數 = evaluations.length;
  const allHaveRounds = 總案數 > 0 && evaluations.every((row) => isNonNegFinite(row.rounds));
  const 來回次數 = allHaveRounds
    ? Number(evaluations.reduce((sum, row) => sum + row.rounds, 0).toPrecision(12))
    : UNKNOWN;
  const 平均來回次數 = 來回次數 === UNKNOWN ? UNKNOWN : Number((來回次數 / 總案數).toFixed(4));

  let 有效檢查 = null;
  let 建議 = '證據不足';
  if (總案數 > 0 && 違規案數 > 0 && 合法案數 > 0) {
    if (攔錯 === 0 || (誤擋 > 0 && 誤擋 >= 攔錯)) {
      有效檢查 = false;
      建議 = '淘汰';
    } else if (誤擋 > 0 || 漏攔 > 0) {
      有效檢查 = true;
      建議 = '調整';
    } else {
      有效檢查 = true;
      建議 = '保留';
    }
  }

  return {
    checkId,
    總案數,
    違規案數,
    合法案數,
    攔錯,
    漏攔,
    誤擋,
    攔截率: roundRatio(攔錯, 違規案數),
    誤擋率: roundRatio(誤擋, 合法案數),
    來回次數,
    平均來回次數,
    二次退修回查次數: isNonNegFinite(escalatedRootCauses) ? escalatedRootCauses : UNKNOWN,
    耗時毫秒: isNonNegFinite(elapsedMs) ? Number(elapsedMs.toFixed(3)) : UNKNOWN,
    有效檢查,
    建議,
  };
}

function deltaOrUnknown(after, before) {
  if (typeof after !== 'number' || typeof before !== 'number') return UNKNOWN;
  return Number((after - before).toPrecision(12));
}

/** 比對基準與候選檢查的攔錯、誤擋與來回次數差異；任一側未測則回傳未測不填零。 */
export function compareCheckMetrics(baseline, candidate) {
  return {
    攔錯變化: deltaOrUnknown(candidate?.攔錯, baseline?.攔錯),
    誤擋變化: deltaOrUnknown(candidate?.誤擋, baseline?.誤擋),
    來回次數變化: deltaOrUnknown(candidate?.來回次數, baseline?.來回次數),
  };
}

/** 執行整批帶預期結果的案例集並輸出統計與同根因回查狀態。 */
export function runFixtures(items, { historyEvents, checkId = 'evidence-guard' } = {}) {
  const start = performance.now();
  const results = items.map((item) => {
    const verdict = validateItem(item);
    const hasExpect = item && typeof item === 'object' && typeof item.expectPass === 'boolean';
    const expectPass = hasExpect ? item.expectPass : null;
    const matched = expectPass !== null ? verdict.ok === expectPass : null;
    const rounds = item && typeof item === 'object' ? item.rounds : undefined;
    return {
      ...verdict,
      expectPass,
      matched,
      rounds,
    };
  });
  const hasHistory = historyEvents !== undefined;
  const rootCauseHistory = hasHistory ? evaluateRootCauseHistory(historyEvents) : null;
  const elapsedMs = performance.now() - start;
  const labeled = results.filter((r) => r.expectPass !== null).map((r) => ({
    id: r.id,
    expectPass: r.expectPass,
    actualPass: r.ok,
    rounds: r.rounds,
  }));
  const summary = summarizeCheckEffectiveness(labeled, {
    checkId,
    elapsedMs,
    escalatedRootCauses: rootCauseHistory ? rootCauseHistory.escalationEventCount : UNKNOWN,
  });
  return { results, summary, rootCauseHistory };
}

const isMain = process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isMain) {
  const [command = 'demo', targetPath] = process.argv.slice(2);
  if (command === 'demo') {
    const { FIXTURE_HISTORY, FIXTURE_ITEMS } = await import('./fixtures.mjs');
    const report = runFixtures(FIXTURE_ITEMS, { historyEvents: FIXTURE_HISTORY });
    console.log(JSON.stringify(report, null, 2));
    process.exit(report.summary.漏攔 === 0 && report.summary.誤擋 === 0 ? 0 : 1);
  } else if (command === 'check' && targetPath) {
    const raw = JSON.parse(readFileSync(resolve(targetPath), 'utf8'));
    const items = Array.isArray(raw) ? raw : [raw];
    const results = items
      .filter((item) => item?.type !== 'shared_fix_verification')
      .map((item) => validateItem(item));
    const rootCauseHistory = evaluateRootCauseHistory(items);
    const hasActiveEscalation = Object.values(rootCauseHistory.byRootCause)
      .some((state) => state.status === 'rule_review_required');
    const ok = results.every((r) => r.ok) && !hasActiveEscalation;
    console.log(JSON.stringify({ ok, results, rootCauseHistory }, null, 2));
    process.exit(ok ? 0 : 1);
  } else {
    console.error('用法：node scripts/evidence-guard/guard.mjs [demo | check <jsonPath>]');
    process.exit(1);
  }
}
