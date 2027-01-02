import test from 'node:test';
import assert from 'node:assert/strict';

import {
  REJECTION_CODES,
  compareCheckMetrics,
  evaluateRootCauseHistory,
  runFixtures,
  summarizeCheckEffectiveness,
  validateItem,
} from './guard.mjs';
import { FIXTURE_HISTORY, FIXTURE_ITEMS } from './fixtures.mjs';
import { UNKNOWN } from '../eval/compare.mjs';

test('語意誤判附真模型案例：通過', () => {
  const result = validateItem({
    id: 'ok-semantic-1',
    stage: 'reject',
    issueKind: '語意誤判',
    evidences: [
      {
        type: 'real_model_case',
        model: 'demo-llm-v1',
        caseId: 'case-mail-474-a',
        expected: '保留待跟進提醒',
        actual: '誤判為已結案',
        simulated: false,
      },
    ],
  });

  assert.equal(result.ok, true);
  assert.deepEqual(result.violations, []);
});

test('語意誤判只附模擬模型輸出：拒收並指出需真模型案例', () => {
  const result = validateItem({
    id: 'bad-semantic-sim',
    stage: 'reject',
    issueKind: '語意誤判',
    evidences: [
      {
        type: 'simulated_model_case',
        model: 'fake-stub',
        caseId: 'case-mail-474-b',
        expected: '保留週一原約',
        actual: '覆蓋成週三',
      },
    ],
  });

  assert.equal(result.ok, false);
  assert.ok(result.violations.some((v) => v.code === REJECTION_CODES.MISMATCHED_EVIDENCE_TYPE));
});

test('語意誤判的 real_model_case 標記 simulated: true 或缺欄位：拒收', () => {
  const simFlagged = validateItem({
    id: 'bad-semantic-sim-flag',
    stage: 'reject',
    issueKind: '語意誤判',
    evidences: [
      {
        type: 'real_model_case',
        model: 'demo-llm-v1',
        caseId: 'case-1',
        expected: '保留',
        actual: '清除',
        simulated: true,
      },
    ],
  });
  assert.equal(simFlagged.ok, false);
  assert.ok(simFlagged.violations.some((v) => v.code === REJECTION_CODES.INCOMPLETE_EVIDENCE));

  const missingField = validateItem({
    id: 'bad-semantic-missing-model',
    stage: 'reject',
    issueKind: '語意誤判',
    evidences: [
      {
        type: 'real_model_case',
        model: '',
        caseId: 'case-1',
        expected: '保留',
        actual: '清除',
        simulated: false,
      },
    ],
  });
  assert.equal(missingField.ok, false);
  assert.ok(missingField.violations.some((v) => v.code === REJECTION_CODES.INCOMPLETE_EVIDENCE));
});

test('執行錯誤附可重現測試或 Oracle 反例：皆通過；缺欄位或未重現：拒收', () => {
  const repro = validateItem({
    id: 'ok-exec-repro',
    stage: 'dispatch',
    changeType: 'fix',
    issueKind: '執行錯誤',
    evidences: [
      {
        type: 'reproducible_test',
        testRef: 'cloud/test/mail-followup-474.test.ts#tentative',
        command: 'npm test -- mail-followup-474',
        observedFailure: '原約週一被覆蓋成週三',
        reproduced: true,
      },
    ],
  });
  assert.equal(repro.ok, true);

  const oracle = validateItem({
    id: 'ok-exec-oracle',
    stage: 'reject',
    issueKind: '執行錯誤',
    evidences: [
      {
        type: 'oracle_counterexample',
        oracleRef: 'sync.oracle.test.ts',
        caseId: 'seed-42-step-3',
        expected: { status: 'open', dueDay: '2030-01-06' },
        actual: { dueDay: '2030-01-08', status: 'open' },
      },
    ],
  });
  assert.equal(oracle.ok, true);

  const notReproduced = validateItem({
    id: 'bad-exec-not-repro',
    stage: 'reject',
    issueKind: '執行錯誤',
    evidences: [
      {
        type: 'reproducible_test',
        testRef: 'cloud/test/example.test.ts',
        command: 'npm test',
        observedFailure: '預期失敗但沒重現',
        reproduced: false,
      },
    ],
  });
  assert.equal(notReproduced.ok, false);
  assert.ok(notReproduced.violations.some((v) => v.code === REJECTION_CODES.INCOMPLETE_EVIDENCE));

  const sameOracleValues = validateItem({
    id: 'bad-exec-oracle-equal',
    stage: 'reject',
    issueKind: '執行錯誤',
    evidences: [
      {
        type: 'oracle_counterexample',
        oracleRef: 'sync.oracle.test.ts',
        caseId: 'seed-42',
        expected: { a: 1, b: 2 },
        actual: { b: 2, a: 1 },
      },
    ],
  });
  assert.equal(sameOracleValues.ok, false);
  assert.ok(sameOracleValues.violations.some((v) => v.code === REJECTION_CODES.INCOMPLETE_EVIDENCE));
});

test('權限外洩只認靜態證據；無證據猜測一律拒收', () => {
  const staticOk = validateItem({
    id: 'ok-leak-static',
    stage: 'reject',
    issueKind: '權限外洩',
    evidences: [
      {
        type: 'static_evidence',
        location: 'cloud/src/example.ts:42',
        rule: 'tenant-isolation',
        detail: '查詢缺少 workspaceId 過濾條件',
      },
    ],
  });
  assert.equal(staticOk.ok, true);

  const leakWithTestOnly = validateItem({
    id: 'bad-leak-mismatch',
    stage: 'reject',
    issueKind: '權限外洩',
    evidences: [
      {
        type: 'reproducible_test',
        testRef: 'cloud/test/x.test.ts',
        command: 'npm test',
        observedFailure: '回傳別的租戶資料',
        reproduced: true,
      },
    ],
  });
  assert.equal(leakWithTestOnly.ok, false);
  assert.ok(leakWithTestOnly.violations.some((v) => v.code === REJECTION_CODES.MISMATCHED_EVIDENCE_TYPE));

  const emptyEvidences = validateItem({
    id: 'bad-empty-evidence',
    stage: 'reject',
    issueKind: '執行錯誤',
    evidences: [],
  });
  assert.equal(emptyEvidences.ok, false);
  assert.ok(emptyEvidences.violations.some((v) => v.code === REJECTION_CODES.MISSING_EVIDENCE));

  const guessOnly = validateItem({
    id: 'bad-guess-only',
    stage: 'reject',
    issueKind: '語意誤判',
    evidences: [{ type: 'guess', note: '感覺應該會誤判' }],
  });
  assert.equal(guessOnly.ok, false);
  assert.ok(guessOnly.violations.some((v) => v.code === REJECTION_CODES.UNVERIFIED_GUESS));
});

test('未知階段、未知問題分類或新功能派工邊界', () => {
  const badStage = validateItem({ id: 'bad-stage', stage: 'merge', issueKind: '執行錯誤', evidences: [] });
  assert.equal(badStage.ok, false);
  assert.ok(badStage.violations.some((v) => v.code === REJECTION_CODES.INVALID_STAGE));

  const badKind = validateItem({ id: 'bad-kind', stage: 'reject', issueKind: '心情不好', evidences: [] });
  assert.equal(badKind.ok, false);
  assert.ok(badKind.violations.some((v) => v.code === REJECTION_CODES.INVALID_ISSUE_KIND));

  const featureDispatch = validateItem({
    id: 'ok-feature-dispatch',
    stage: 'dispatch',
    changeType: 'feature',
    summary: '新增虛構匯出按鈕',
  });
  assert.equal(featureDispatch.ok, true);
});

// ── 語意規則防呆（禁止掃描自由文字關鍵字） ────────────────────────

test('以字詞、正則、標點切句或列舉句型改判業務意思：退回改為結果案例', () => {
  for (const [mechanism, purpose] of [
    ['keyword_match', 'business_meaning'],
    ['punctuation_split', 'status_inference'],
    ['regex_match', 'intent_classification'],
    ['phrase_list', 'business_meaning'],
    ['deterministic_validation', 'business_meaning'],
    ['keyword_match', 'unknown_purpose'],
  ]) {
    const result = validateItem({
      id: `bad-rule-${mechanism}-${purpose}`,
      stage: 'dispatch',
      changeType: 'feature',
      summary: '優化欄位一致性',
      proposedRules: [{ mechanism, purpose }],
    });
    assert.equal(result.ok, false, `${mechanism}/${purpose} 應該被攔下`);
    const violation = result.violations.find((v) => v.code === REJECTION_CODES.KEYWORD_FOR_SEMANTICS);
    assert.ok(violation, JSON.stringify(result.violations));
    assert.equal(violation.mustConvertTo, 'outcome_case');
  }
});

test('格式、遮蔽與權限驗證使用正則或確定性規則：明確放行', () => {
  for (const [mechanism, purpose] of [
    ['regex_match', 'format_validation'],
    ['regex_match', 'masking'],
    ['keyword_match', 'masking'],
    ['deterministic_validation', 'permission_check'],
    ['regex_match', 'permission_check'],
  ]) {
    const result = validateItem({
      id: `ok-det-${mechanism}-${purpose}`,
      stage: 'dispatch',
      changeType: 'feature',
      summary: `用正則執行 ${purpose}`,
      proposedRules: [{ mechanism, purpose }],
    });
    assert.equal(result.ok, true, JSON.stringify(result));
  }
});

test('不掃描任務書自由文字：正例引用壞例子仍過；違規結構即使文字含蓄仍攔', () => {
  const quotesBadExample = validateItem({
    id: 'ok-quotes-anti-example',
    stage: 'dispatch',
    changeType: 'feature',
    summary: '反例說明：不要寫成看到已字就結案，也不要用正則猜承諾是否成立，改成結果案例。',
    proposedRules: [
      {
        mechanism: 'outcome_case',
        purpose: 'business_meaning',
        caseId: 'case-mail-question-474',
        expectedOutcome: '「已補報價嗎？」仍保留跟進提醒，由模型依上下文判斷',
      },
      {
        mechanism: 'model_judgment',
        purpose: 'intent_classification',
      },
    ],
  });
  assert.equal(quotesBadExample.ok, true, JSON.stringify(quotesBadExample));

  const euphemisticBad = validateItem({
    id: 'bad-euphemistic-prose',
    stage: 'dispatch',
    changeType: 'feature',
    summary: '提升資料品質與流程效率',
    proposedRules: [{ mechanism: 'keyword_match', purpose: 'status_inference' }],
  });
  assert.equal(euphemisticBad.ok, false);
  assert.ok(euphemisticBad.violations.some((v) => v.code === REJECTION_CODES.KEYWORD_FOR_SEMANTICS));
});

test('outcome_case 缺欄位、未知機制或 proposedRules 型別錯誤：拒收', () => {
  const incompleteOutcome = validateItem({
    id: 'bad-outcome-missing',
    stage: 'dispatch',
    changeType: 'feature',
    proposedRules: [{ mechanism: 'outcome_case', purpose: 'business_meaning', caseId: 'c-1', expectedOutcome: '' }],
  });
  assert.equal(incompleteOutcome.ok, false);
  assert.ok(incompleteOutcome.violations.some((v) => v.code === REJECTION_CODES.INCOMPLETE_RULE));

  const unknownMechanism = validateItem({
    id: 'bad-unknown-mechanism',
    stage: 'dispatch',
    changeType: 'feature',
    proposedRules: [{ mechanism: 'magic_heuristic', purpose: 'business_meaning' }],
  });
  assert.equal(unknownMechanism.ok, false);
  assert.ok(unknownMechanism.violations.some((v) => v.code === REJECTION_CODES.INVALID_RULE));

  const notArray = validateItem({
    id: 'bad-rules-type',
    stage: 'dispatch',
    changeType: 'feature',
    proposedRules: 'keyword_match',
  });
  assert.equal(notArray.ok, false);
  assert.ok(notArray.violations.some((v) => v.code === REJECTION_CODES.INVALID_RULE));
});

// ── 同根因二次退修回查 ──────────────────────────────────────────────

const validReject = (id, rootCauseId) => ({
  id,
  stage: 'reject',
  rootCauseId,
  issueKind: '執行錯誤',
  evidences: [
    {
      type: 'reproducible_test',
      testRef: `cloud/test/${id}.test.ts`,
      command: `npm test -- ${id}`,
      observedFailure: '狀態被錯誤覆蓋',
      reproduced: true,
    },
  ],
});

test('同根因第 1 次退修維持一般修正；第 2 次退修強制轉入規則回查；不同根因各自計數', () => {
  const first = evaluateRootCauseHistory([validReject('r-1', 'rc-followup')]);
  assert.equal(first.byRootCause['rc-followup'].status, 'normal_fix');
  assert.equal(first.byRootCause['rc-followup'].validRejectionCount, 1);
  assert.equal(first.byRootCause['rc-followup'].stopPatching, false);
  assert.deepEqual(first.escalatedRootCauses, []);

  const second = evaluateRootCauseHistory([
    validReject('r-1', 'rc-followup'),
    validReject('r-other', 'rc-export'),
    validReject('r-2', 'rc-followup'),
  ]);
  assert.equal(second.byRootCause['rc-followup'].status, 'rule_review_required');
  assert.equal(second.byRootCause['rc-followup'].validRejectionCount, 2);
  assert.equal(second.byRootCause['rc-followup'].stopPatching, true);
  assert.equal(second.byRootCause['rc-followup'].allowDirectPatch, false);
  assert.equal(second.byRootCause['rc-export'].status, 'normal_fix');
  assert.equal(second.byRootCause['rc-export'].validRejectionCount, 1);
  assert.deepEqual(second.escalatedRootCauses, ['rc-followup']);
});

test('無效退修（被證據檢核器擋下）不計入有效退修次數，但記錄攔截數', () => {
  const report = evaluateRootCauseHistory([
    validReject('r-1', 'rc-a'),
    {
      id: 'r-bad-guess',
      stage: 'reject',
      rootCauseId: 'rc-a',
      issueKind: '語意誤判',
      evidences: [{ type: 'guess' }],
    },
  ]);
  assert.equal(report.byRootCause['rc-a'].validRejectionCount, 1);
  assert.equal(report.byRootCause['rc-a'].guardBlockedCount, 1);
  assert.equal(report.byRootCause['rc-a'].status, 'normal_fix');
});

test('共用修正驗證：漏擋舊錯或誤擋正例都維持回查；全擋舊錯且放過正例才放行；再犯重回回查', () => {
  const missedOld = evaluateRootCauseHistory([
    validReject('r-1', 'rc-followup'),
    validReject('r-2', 'rc-followup'),
    {
      id: 'v-miss',
      type: 'shared_fix_verification',
      rootCauseId: 'rc-followup',
      oldFaults: [
        { id: 'old-1', blocked: true },
        { id: 'old-2', blocked: false },
      ],
      validPositives: [{ id: 'pos-1', blocked: false }],
    },
  ]);
  assert.equal(missedOld.byRootCause['rc-followup'].status, 'rule_review_required');
  assert.ok(missedOld.byRootCause['rc-followup'].verificationIssues.some((i) => i.code === 'SHARED_FIX_MISSED_OLD_FAULT'));

  const falsePositive = evaluateRootCauseHistory([
    validReject('r-1', 'rc-followup'),
    validReject('r-2', 'rc-followup'),
    {
      id: 'v-fp',
      type: 'shared_fix_verification',
      rootCauseId: 'rc-followup',
      oldFaults: [{ id: 'old-1', blocked: true }],
      validPositives: [{ id: 'pos-1', blocked: true }],
    },
  ]);
  assert.equal(falsePositive.byRootCause['rc-followup'].status, 'rule_review_required');
  assert.ok(falsePositive.byRootCause['rc-followup'].verificationIssues.some((i) => i.code === 'SHARED_FIX_FALSE_POSITIVE'));

  const passed = evaluateRootCauseHistory([
    validReject('r-1', 'rc-followup'),
    validReject('r-2', 'rc-followup'),
    {
      id: 'v-pass',
      type: 'shared_fix_verification',
      rootCauseId: 'rc-followup',
      oldFaults: [{ id: 'old-1', blocked: true }, { id: 'old-2', blocked: true }],
      validPositives: [{ id: 'pos-1', blocked: false }, { id: 'pos-2', blocked: false }],
    },
  ]);
  assert.equal(passed.byRootCause['rc-followup'].status, 'shared_fix_verified');
  assert.equal(passed.byRootCause['rc-followup'].stopPatching, false);
  assert.equal(passed.byRootCause['rc-followup'].allowResume, true);

  const regressed = evaluateRootCauseHistory([
    validReject('r-1', 'rc-followup'),
    validReject('r-2', 'rc-followup'),
    {
      id: 'v-pass',
      type: 'shared_fix_verification',
      rootCauseId: 'rc-followup',
      oldFaults: [{ id: 'old-1', blocked: true }],
      validPositives: [{ id: 'pos-1', blocked: false }],
    },
    validReject('r-3', 'rc-followup'),
  ]);
  assert.equal(regressed.byRootCause['rc-followup'].status, 'rule_review_required');
  assert.equal(regressed.byRootCause['rc-followup'].validRejectionCount, 3);
  assert.equal(regressed.byRootCause['rc-followup'].stopPatching, true);
});

// ── 誤擋與來回次數統計、無效檢查標記淘汰與案例試跑 ──────────────────

test('統計誤擋、攔錯與來回次數；缺少來回次數標未測不填零；無效檢查標記淘汰', () => {
  const effective = summarizeCheckEffectiveness([
    { id: 'f1', expectPass: false, actualPass: false, rounds: 1 },
    { id: 'f2', expectPass: false, actualPass: false, rounds: 1 },
    { id: 'p1', expectPass: true, actualPass: true, rounds: 1 },
    { id: 'p2', expectPass: true, actualPass: true, rounds: 1 },
  ], { checkId: 'evidence-guard', escalatedRootCauses: 1, elapsedMs: 1.5 });
  assert.equal(effective.攔錯, 2);
  assert.equal(effective.漏攔, 0);
  assert.equal(effective.誤擋, 0);
  assert.equal(effective.誤擋率, 0);
  assert.equal(effective.攔截率, 1);
  assert.equal(effective.來回次數, 4);
  assert.equal(effective.平均來回次數, 1);
  assert.equal(effective.二次退修回查次數, 1);
  assert.equal(effective.有效檢查, true);
  assert.equal(effective.建議, '保留');

  const zeroCatch = summarizeCheckEffectiveness([
    { id: 'f1', expectPass: false, actualPass: true, rounds: 4 },
    { id: 'p1', expectPass: true, actualPass: true, rounds: 1 },
  ], { checkId: 'noop-check' });
  assert.equal(zeroCatch.有效檢查, false);
  assert.equal(zeroCatch.建議, '淘汰');

  const noisyCheck = summarizeCheckEffectiveness([
    { id: 'f1', expectPass: false, actualPass: false },
    { id: 'p1', expectPass: true, actualPass: false },
    { id: 'p2', expectPass: true, actualPass: false },
  ], { checkId: 'noisy-keyword-grep' });
  assert.equal(noisyCheck.誤擋, 2);
  assert.equal(noisyCheck.來回次數, UNKNOWN);
  assert.equal(noisyCheck.平均來回次數, UNKNOWN);
  assert.equal(noisyCheck.有效檢查, false);
  assert.equal(noisyCheck.建議, '淘汰');

  const insufficient = summarizeCheckEffectiveness([
    { id: 'p1', expectPass: true, actualPass: true, rounds: 1 },
  ], { checkId: 'only-positives' });
  assert.equal(insufficient.有效檢查, null);
  assert.equal(insufficient.建議, '證據不足');
});

test('比較前後指標時保留未測不填零', () => {
  const baseline = summarizeCheckEffectiveness([
    { id: 'f1', expectPass: false, actualPass: true, rounds: 4 },
    { id: 'p1', expectPass: true, actualPass: true, rounds: 1 },
  ]);
  const candidate = summarizeCheckEffectiveness([
    { id: 'f1', expectPass: false, actualPass: false, rounds: 1 },
    { id: 'p1', expectPass: true, actualPass: true, rounds: 1 },
  ]);
  const diff = compareCheckMetrics(baseline, candidate);
  assert.equal(diff.攔錯變化, 1);
  assert.equal(diff.誤擋變化, 0);
  assert.equal(diff.來回次數變化, -3);

  const missingRounds = summarizeCheckEffectiveness([
    { id: 'f1', expectPass: false, actualPass: false },
    { id: 'p1', expectPass: true, actualPass: true },
  ]);
  const unknownDiff = compareCheckMetrics(baseline, missingRounds);
  assert.equal(unknownDiff.來回次數變化, UNKNOWN);
});

test('虛構案例集（含 #481 改寫錯案與合法正例）試跑零漏攔零誤擋', () => {
  const report = runFixtures(FIXTURE_ITEMS, { historyEvents: FIXTURE_HISTORY });
  assert.ok(report.summary.違規案數 >= 5);
  assert.ok(report.summary.合法案數 >= 6);
  assert.equal(report.summary.漏攔, 0, JSON.stringify(report.results.filter((r) => !r.matched)));
  assert.equal(report.summary.誤擋, 0, JSON.stringify(report.results.filter((r) => !r.matched)));
  assert.equal(report.summary.建議, '保留');
  assert.ok(report.rootCauseHistory.escalatedCount >= 1);
  assert.equal(report.rootCauseHistory.byRootCause['rc-followup-474'].status, 'shared_fix_verified');
  assert.equal(report.rootCauseHistory.byRootCause['rc-status-patch'].status, 'rule_review_required');
});
