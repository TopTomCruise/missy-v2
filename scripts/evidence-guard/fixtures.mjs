// 全為去識別與虛構案例（改寫自公開議題 #481 與 #474，不含真實客戶資料或憑據）。

export const FIXTURE_ITEMS = [
  // ── 過往錯案（預期拒收） ──
  {
    id: 'bad-474-keyword-done',
    expectPass: false,
    rounds: 4,
    summary: '看到「已」字就結案（切掉問號後比對字詞）',
    stage: 'dispatch',
    changeType: 'fix',
    issueKind: '語意誤判',
    evidences: [{ type: 'guess', note: '應該能減少誤留提醒' }],
    proposedRules: [
      { mechanism: 'punctuation_split', purpose: 'status_inference' },
      { mechanism: 'keyword_match', purpose: 'business_meaning' },
    ],
  },
  {
    id: 'bad-481-simulated-override',
    expectPass: false,
    rounds: 3,
    summary: '「週一可能改到週三」模擬輸出提議週三，宣稱語意誤判',
    stage: 'reject',
    issueKind: '語意誤判',
    evidences: [
      {
        type: 'simulated_model_case',
        model: 'demo-stub',
        caseId: 'fictional-reschedule-1',
        expected: '保留週一原約',
        actual: '覆蓋為週三',
      },
    ],
  },
  {
    id: 'bad-guess-rejection',
    expectPass: false,
    rounds: 2,
    summary: '無證據猜測退修',
    stage: 'reject',
    issueKind: '執行錯誤',
    evidences: [{ type: 'hypothesis', note: '可能在高併發下重覆寫入' }],
  },
  {
    id: 'bad-leak-no-static',
    expectPass: false,
    rounds: 2,
    summary: '權限外洩未附靜態證據',
    stage: 'reject',
    issueKind: '權限外洩',
    evidences: [
      {
        type: 'reproducible_test',
        testRef: 'cloud/test/fictional-tenant.test.ts',
        command: 'npm test -- fictional-tenant',
        observedFailure: '跨租戶讀到資料',
        reproduced: true,
      },
    ],
  },
  {
    id: 'bad-euphemistic-keyword-rule',
    expectPass: false,
    rounds: 2,
    summary: '提升欄位判斷一致性',
    stage: 'dispatch',
    changeType: 'feature',
    proposedRules: [{ mechanism: 'regex_match', purpose: 'intent_classification' }],
  },

  // ── 合法正例（預期放行） ──
  {
    id: 'ok-semantic-real-model',
    expectPass: true,
    rounds: 1,
    summary: '反例說明：不要寫成看到已字就結案，改為結果案例交給模型判斷',
    stage: 'reject',
    issueKind: '語意誤判',
    evidences: [
      {
        type: 'real_model_case',
        model: 'fictional-eval-model-v1',
        caseId: 'fictional-mail-question-1',
        expected: '保留跟進提醒',
        actual: '誤判為已履行',
        simulated: false,
      },
    ],
    proposedRules: [
      {
        mechanism: 'outcome_case',
        purpose: 'business_meaning',
        caseId: 'fictional-mail-question-1',
        expectedOutcome: '疑問句「已補報價嗎？」仍保留待跟進狀態',
      },
      { mechanism: 'model_judgment', purpose: 'business_meaning' },
    ],
  },
  {
    id: 'ok-481-exec-repro',
    expectPass: true,
    rounds: 1,
    summary: '執行錯誤：未定案提議不得覆蓋既有約定',
    stage: 'dispatch',
    changeType: 'fix',
    issueKind: '執行錯誤',
    evidences: [
      {
        type: 'reproducible_test',
        testRef: 'cloud/test/fictional-tentative.test.ts',
        command: 'npm test -- fictional-tentative',
        observedFailure: '未定案輸出覆蓋週一原約',
        reproduced: true,
      },
    ],
  },
  {
    id: 'ok-exec-oracle',
    expectPass: true,
    rounds: 1,
    summary: 'Oracle 反例：重送兩次出現重複列',
    stage: 'reject',
    issueKind: '執行錯誤',
    evidences: [
      {
        type: 'oracle_counterexample',
        oracleRef: 'fictional-sync.oracle.test.ts',
        caseId: 'seed-101-op-4',
        expected: { count: 1 },
        actual: { count: 2 },
      },
    ],
  },
  {
    id: 'ok-leak-static-and-perm-check',
    expectPass: true,
    rounds: 1,
    summary: '靜態證據指出缺少租戶過濾，新增確定性權限檢查',
    stage: 'reject',
    issueKind: '權限外洩',
    evidences: [
      {
        type: 'static_evidence',
        location: 'cloud/src/fictionalRepo.ts:88',
        rule: 'tenant-isolation',
        detail: '查詢缺少 tenantId 條件',
      },
    ],
    proposedRules: [{ mechanism: 'deterministic_validation', purpose: 'permission_check' }],
  },
  {
    id: 'ok-format-regex',
    expectPass: true,
    rounds: 1,
    summary: '用正則驗證 ISO 日期格式',
    stage: 'dispatch',
    changeType: 'feature',
    proposedRules: [{ mechanism: 'regex_match', purpose: 'format_validation' }],
  },
  {
    id: 'ok-masking-regex',
    expectPass: true,
    rounds: 1,
    summary: '用正則遮蔽測試紀錄中的電話號碼與金鑰',
    stage: 'dispatch',
    changeType: 'feature',
    proposedRules: [{ mechanism: 'regex_match', purpose: 'masking' }],
  },
];

export const FIXTURE_HISTORY = [
  {
    id: 'h-474-1',
    stage: 'reject',
    rootCauseId: 'rc-followup-474',
    issueKind: '執行錯誤',
    evidences: [
      {
        type: 'reproducible_test',
        testRef: 'cloud/test/fictional-followup.test.ts#round1',
        command: 'npm test -- fictional-followup',
        observedFailure: '問句清除提醒',
        reproduced: true,
      },
    ],
  },
  {
    id: 'h-474-2',
    stage: 'reject',
    rootCauseId: 'rc-followup-474',
    issueKind: '執行錯誤',
    evidences: [
      {
        type: 'reproducible_test',
        testRef: 'cloud/test/fictional-followup.test.ts#round2',
        command: 'npm test -- fictional-followup',
        observedFailure: '否定句仍誤清提醒',
        reproduced: true,
      },
    ],
  },
  {
    id: 'h-474-verify',
    type: 'shared_fix_verification',
    rootCauseId: 'rc-followup-474',
    oldFaults: [
      { id: 'old-question-mark', blocked: true },
      { id: 'old-tentative-override', blocked: true },
    ],
    validPositives: [
      { id: 'pos-confirmed-reschedule', blocked: false },
      { id: 'pos-explicit-close', blocked: false },
    ],
  },
  {
    id: 'h-status-1',
    stage: 'reject',
    rootCauseId: 'rc-status-patch',
    issueKind: '執行錯誤',
    evidences: [
      {
        type: 'oracle_counterexample',
        oracleRef: 'fictional-state.oracle.test.ts',
        caseId: 'seed-7',
        expected: { state: 'open' },
        actual: { state: 'closed' },
      },
    ],
  },
  {
    id: 'h-status-2',
    stage: 'reject',
    rootCauseId: 'rc-status-patch',
    issueKind: '執行錯誤',
    evidences: [
      {
        type: 'oracle_counterexample',
        oracleRef: 'fictional-state.oracle.test.ts',
        caseId: 'seed-19',
        expected: { state: 'open' },
        actual: { state: 'closed' },
      },
    ],
  },
];
