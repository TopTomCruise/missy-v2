// 提案與派工前核對與重用檢查（票 #598）：只測公開介面與 CLI 輸出。
// 執行：node --test scripts/preflight/check.test.mjs
import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { checkPreflight, measureStats, REUSE_LADDER } from './check.mjs';
import { demoCases, demoState } from './fixtures.mjs';

const baseState = {
  latestVersion: 'v2.4.0',
  issues: [
    { id: 101, status: 'fixed', fixedInVersion: 'v2.3.5', area: 'draft', topic: 'empty-subject' },
    { id: 202, status: 'in_progress', area: 'sync', topic: 'duplicate-upload' },
    { id: 303, status: 'open', area: 'todo', topic: 'due-date-shift' },
  ],
  v2Capabilities: [],
  v2Components: [],
  v0Components: [],
  reuseCandidates: [],
};

test('修錯：已修復停止，不重開也不重派', () => {
  const result = checkPreflight(
    {
      id: 'bug-fixed',
      kind: 'bug',
      area: 'draft',
      topic: 'empty-subject',
      evidence: { version: 'v2.3.0', reproCount: 3, totalRuns: 3, rootCause: '空白主旨未擋' },
    },
    baseState,
  );
  assert.equal(result.allowed, false);
  assert.equal(result.decision, 'stop');
  assert.equal(result.linkToIssue, 101);
  assert.ok(result.violations.includes('ALREADY_FIXED'), JSON.stringify(result));
});

test('修錯：已有進行中票連回原票，不重複派工', () => {
  const result = checkPreflight(
    {
      id: 'bug-overlap',
      kind: 'bug',
      area: 'sync',
      topic: 'duplicate-upload',
      evidence: { version: 'v2.4.0', reproCount: 2, totalRuns: 5, rootCause: '重試未帶原 id' },
    },
    baseState,
  );
  assert.equal(result.allowed, false);
  assert.equal(result.decision, 'link_existing');
  assert.equal(result.linkToIssue, 202);
  assert.ok(result.violations.includes('OVERLAPPING_ISSUE'), JSON.stringify(result));
});

test('修錯：仍可重現且附最新版、次數／總數、根因證據則通過', () => {
  const result = checkPreflight(
    {
      id: 'bug-repro',
      kind: 'bug',
      area: 'audio',
      topic: 'trim-silence',
      evidence: { version: 'v2.4.0', reproCount: 3, totalRuns: 5, rootCause: '尾端門檻算錯' },
    },
    baseState,
  );
  assert.equal(result.allowed, true);
  assert.equal(result.decision, 'allow');
  assert.deepEqual(result.violations, []);
});

test('修錯：缺版本、次數／總數或根因證據，或版本過期，或 0 次重現都擋下', () => {
  const missing = checkPreflight(
    { id: 'bug-missing', kind: 'bug', area: 'audio', topic: 'trim-silence', evidence: { version: 'v2.4.0' } },
    baseState,
  );
  assert.equal(missing.allowed, false);
  assert.equal(missing.decision, 'reject');
  assert.ok(missing.violations.includes('MISSING_BUG_EVIDENCE'));
  assert.ok(missing.missingFields.includes('reproCount'));
  assert.ok(missing.missingFields.includes('totalRuns'));
  assert.ok(missing.missingFields.includes('rootCause'));

  const stale = checkPreflight(
    {
      id: 'bug-stale',
      kind: 'bug',
      area: 'audio',
      topic: 'trim-silence',
      evidence: { version: 'v2.2.0', reproCount: 2, totalRuns: 2, rootCause: '舊版算錯' },
    },
    baseState,
  );
  assert.equal(stale.allowed, false);
  assert.ok(stale.violations.includes('STALE_VERSION'), JSON.stringify(stale));

  const zero = checkPreflight(
    {
      id: 'bug-zero',
      kind: 'bug',
      area: 'audio',
      topic: 'trim-silence',
      evidence: { version: 'v2.4.0', reproCount: 0, totalRuns: 5, rootCause: '無法重現' },
    },
    baseState,
  );
  assert.equal(zero.allowed, false);
  assert.equal(zero.decision, 'stop');
  assert.ok(zero.violations.includes('NOT_REPRODUCIBLE'), JSON.stringify(zero));

  const badRatio = checkPreflight(
    {
      id: 'bug-bad-ratio',
      kind: 'bug',
      area: 'audio',
      topic: 'trim-silence',
      evidence: { version: 'v2.4.0', reproCount: 6, totalRuns: 5, rootCause: '計數不合理' },
    },
    baseState,
  );
  assert.equal(badRatio.allowed, false);
  assert.ok(badRatio.violations.includes('MISSING_BUG_EVIDENCE'), JSON.stringify(badRatio));
});

test('新需求免填錯誤重現率；已核准設計不重跑無關流程', () => {
  const feature = checkPreflight(
    { id: 'feat-new', kind: 'feature', area: 'brief', topic: 'morning-note' },
    baseState,
  );
  assert.equal(feature.allowed, true);
  assert.equal(feature.decision, 'allow');
  assert.deepEqual(feature.violations, []);

  const approved = checkPreflight(
    {
      id: 'design-approved',
      kind: 'approved_design',
      area: 'home',
      topic: 'summary-card',
      approvedDesignRef: 'design/summary-card-mock-v2',
    },
    baseState,
  );
  assert.equal(approved.allowed, true);
  assert.equal(approved.decision, 'allow');
  assert.ok(approved.skippedChecks.includes('ui_component_lookup'));
  assert.ok(approved.skippedChecks.includes('bug_repro'));

  const approvedMissingRef = checkPreflight(
    { id: 'design-no-ref', kind: 'approved_design', area: 'home', topic: 'summary-card' },
    baseState,
  );
  assert.equal(approvedMissingRef.allowed, false);
  assert.ok(approvedMissingRef.violations.includes('INVALID_INPUT'));
});

const uiState = {
  ...baseState,
  v2Components: [{ id: 'v2-todo-card', componentType: 'todo_card', name: '待辦卡片' }],
  v0Components: [{ id: 'v0-empty-banner', componentType: 'empty_banner', name: '空白提示條' }],
};

test('畫面：V2 已有同類元件時，直接沿用放行；重造或另畫示意稿擋下', () => {
  const reuse = checkPreflight(
    {
      id: 'ui-v2-reuse',
      kind: 'ui',
      area: 'home',
      topic: 'task-row',
      ui: { componentType: 'todo_card', plannedAction: 'use_v2', selectedSource: 'v2-todo-card' },
    },
    uiState,
  );
  assert.equal(reuse.allowed, true);
  assert.equal(reuse.route, 'reuse_existing');
  assert.equal(reuse.reuseAction, 'use_v2');

  const reinvent = checkPreflight(
    {
      id: 'ui-v2-reinvent',
      kind: 'ui',
      area: 'home',
      topic: 'task-row',
      ui: { componentType: 'todo_card', plannedAction: 'build_custom' },
    },
    uiState,
  );
  assert.equal(reinvent.allowed, false);
  assert.equal(reinvent.decision, 'reject');
  assert.ok(reinvent.violations.includes('REINVENT_EXISTING_UI'));
  assert.equal(reinvent.recommendedSource, 'v2-todo-card');
});

test('畫面：V2 缺但 V0 有同類元件時，沿用放行；略過 V0 自製擋下', () => {
  const reuseV0 = checkPreflight(
    {
      id: 'ui-v0-reuse',
      kind: 'ui',
      area: 'home',
      topic: 'no-items',
      ui: { componentType: 'empty_banner', plannedAction: 'port_with_tests', selectedSource: 'v0-empty-banner' },
    },
    uiState,
  );
  assert.equal(reuseV0.allowed, true);
  assert.equal(reuseV0.route, 'reuse_existing');
  assert.equal(reuseV0.recommendedSource, 'v0-empty-banner');

  const skipV0 = checkPreflight(
    {
      id: 'ui-v0-skip',
      kind: 'ui',
      area: 'home',
      topic: 'no-items',
      ui: { componentType: 'empty_banner', plannedAction: 'mock_ui' },
    },
    uiState,
  );
  assert.equal(skipV0.allowed, false);
  assert.ok(skipV0.violations.includes('REINVENT_EXISTING_UI'));
  assert.equal(skipV0.recommendedSource, 'v0-empty-banner');
});

test('畫面：V2／V0 都缺時須先進示意稿；直接自製擋下並導向示意稿', () => {
  const mockFirst = checkPreflight(
    {
      id: 'ui-missing-mock',
      kind: 'ui',
      area: 'brief',
      topic: 'timeline-chart',
      ui: { componentType: 'timeline_chart', plannedAction: 'mock_ui' },
    },
    uiState,
  );
  assert.equal(mockFirst.allowed, true);
  assert.equal(mockFirst.route, 'mock_ui');

  const jumpToCode = checkPreflight(
    {
      id: 'ui-missing-skip-mock',
      kind: 'ui',
      area: 'brief',
      topic: 'timeline-chart',
      ui: { componentType: 'timeline_chart', plannedAction: 'build_custom' },
    },
    uiState,
  );
  assert.equal(jumpToCode.allowed, false);
  assert.equal(jumpToCode.decision, 'design_first');
  assert.equal(jumpToCode.route, 'mock_ui');
  assert.ok(jumpToCode.violations.includes('MISSING_MOCK_UI'));
});

test('畫面小改走既有例外：保留簡短理由即放行，不強迫走示意稿；冒充新元件擋下', () => {
  const tweak = checkPreflight(
    {
      id: 'ui-minor-edit',
      kind: 'ui',
      area: 'home',
      topic: 'spacing-tweak',
      ui: { minorEdit: true, minorEditReason: '調整卡片內距與對比色' },
    },
    uiState,
  );
  assert.equal(tweak.allowed, true);
  assert.equal(tweak.route, 'reuse_exception');
  assert.ok(tweak.skippedChecks.includes('mock_ui_loop'));

  const fakeTweak = checkPreflight(
    {
      id: 'ui-minor-fake',
      kind: 'ui',
      area: 'home',
      topic: 'new-panel',
      ui: { minorEdit: true, minorEditReason: '新增抽屜', newComponent: true },
    },
    uiState,
  );
  assert.equal(fakeTweak.allowed, false);
  assert.ok(fakeTweak.violations.includes('INVALID_UI_EXCEPTION'));

  const emptyReason = checkPreflight(
    {
      id: 'ui-minor-empty',
      kind: 'ui',
      area: 'home',
      topic: 'spacing-tweak',
      ui: { minorEdit: true, minorEditReason: ' ' },
    },
    uiState,
  );
  assert.equal(emptyReason.allowed, false);
  assert.ok(emptyReason.violations.includes('INVALID_UI_EXCEPTION'));
});

const fullAudit = {
  version: '1.4.2',
  license: 'MIT',
  dependencies: ['zero-runtime-deps'],
  maintenanceCost: 'low',
  businessBoundary: 'pure-utility-no-cross-tenant-state',
};

const reuseState = {
  ...baseState,
  v2Capabilities: [{ id: 'cap-v2-dedupe', capability: 'request-dedupe', name: '既有去重工具' }],
  v0Components: [{ id: 'v0-single-panel', componentType: 'legacy_panel', name: '舊單租戶面板', tenantModel: 'single_tenant' }],
  reuseCandidates: [
    {
      id: 'oss-date-parser',
      source: 'oss',
      capability: 'date-range-parse',
      recommendedAction: 'direct_reuse',
      verified: true,
      tenantModel: 'multi_tenant',
      ...fullAudit,
    },
    {
      id: 'v0-single-crm',
      source: 'v0',
      capability: 'crm-pipeline',
      recommendedAction: 'direct_reuse',
      verified: true,
      tenantModel: 'single_tenant',
      ...fullAudit,
    },
    {
      id: 'oss-unverified-pdf',
      source: 'oss',
      capability: 'pdf-table-extract',
      recommendedAction: 'port_with_tests',
      verified: false,
      tenantModel: 'multi_tenant',
      version: '0.3.0',
    },
    {
      id: 'oss-port-formatter',
      source: 'oss',
      capability: 'address-format',
      recommendedAction: 'port_with_tests',
      verified: true,
      tenantModel: 'multi_tenant',
      ...fullAudit,
    },
  ],
};

test('重用：已有同功能時沿用 V2 放行；重造或改搬外部方案擋下', () => {
  const ok = checkPreflight(
    {
      id: 'reuse-v2-ok',
      kind: 'feature',
      area: 'sync',
      topic: 'req-key',
      reuse: {
        capability: 'request-dedupe',
        plannedAction: 'use_v2',
        selectedCandidateId: 'cap-v2-dedupe',
        checkedV2: true,
        checkedIssues: true,
        checkedCandidates: true,
      },
    },
    reuseState,
  );
  assert.equal(ok.allowed, true);
  assert.equal(ok.reuseAction, 'use_v2');

  const reinvent = checkPreflight(
    {
      id: 'reuse-v2-reinvent',
      kind: 'feature',
      area: 'sync',
      topic: 'req-key',
      reuse: {
        capability: 'request-dedupe',
        plannedAction: 'build_custom',
        checkedV2: true,
        checkedIssues: true,
        checkedCandidates: true,
      },
    },
    reuseState,
  );
  assert.equal(reinvent.allowed, false);
  assert.equal(reinvent.decision, 'stop');
  assert.ok(reinvent.violations.includes('ALREADY_IN_V2'), JSON.stringify(reinvent));
});

test('重用：可直接沿用時選 direct_reuse 放行；已知可用卻重造擋下', () => {
  const ok = checkPreflight(
    {
      id: 'reuse-direct-ok',
      kind: 'feature',
      area: 'calendar',
      topic: 'range-input',
      reuse: {
        capability: 'date-range-parse',
        plannedAction: 'direct_reuse',
        selectedCandidateId: 'oss-date-parser',
        checkedV2: true,
        checkedIssues: true,
        checkedCandidates: true,
        evidence: fullAudit,
      },
    },
    reuseState,
  );
  assert.equal(ok.allowed, true);
  assert.equal(ok.reuseAction, 'direct_reuse');

  const reinvent = checkPreflight(
    {
      id: 'reuse-direct-reinvent',
      kind: 'feature',
      area: 'calendar',
      topic: 'range-input',
      reuse: {
        capability: 'date-range-parse',
        plannedAction: 'build_custom',
        checkedV2: true,
        checkedIssues: true,
        checkedCandidates: true,
      },
    },
    reuseState,
  );
  assert.equal(reinvent.allowed, false);
  assert.ok(reinvent.violations.includes('REINVENT_AVAILABLE'), JSON.stringify(reinvent));
  assert.equal(reinvent.recommendedSource, 'oss-date-parser');
});

test('重用：看似相同但要求單租戶時擋下直接搬；記錄衝突後借設計或自製放行', () => {
  const blocked = checkPreflight(
    {
      id: 'reuse-single-tenant-block',
      kind: 'feature',
      area: 'crm',
      topic: 'pipeline-sync',
      reuse: {
        capability: 'crm-pipeline',
        plannedAction: 'port_with_tests',
        selectedCandidateId: 'v0-single-crm',
        includeTests: true,
        checkedV2: true,
        checkedIssues: true,
        checkedCandidates: true,
        evidence: fullAudit,
      },
    },
    reuseState,
  );
  assert.equal(blocked.allowed, false);
  assert.equal(blocked.decision, 'reject');
  assert.ok(blocked.violations.includes('SINGLE_TENANT_CONFLICT'), JSON.stringify(blocked));

  const borrow = checkPreflight(
    {
      id: 'reuse-single-tenant-borrow',
      kind: 'feature',
      area: 'crm',
      topic: 'pipeline-sync',
      reuse: {
        capability: 'crm-pipeline',
        plannedAction: 'borrow_design',
        checkedV2: true,
        checkedIssues: true,
        checkedCandidates: true,
        rejectionReasons: { 'v0-single-crm': '要求單租戶，違反帳號隔離' },
      },
    },
    reuseState,
  );
  assert.equal(borrow.allowed, true);
  assert.equal(borrow.reuseAction, 'borrow_design');

  const uiSingleTenant = checkPreflight(
    {
      id: 'ui-v0-single-tenant',
      kind: 'ui',
      area: 'crm',
      topic: 'legacy-panel',
      ui: { componentType: 'legacy_panel', plannedAction: 'port_with_tests', selectedSource: 'v0-single-panel' },
    },
    reuseState,
  );
  assert.equal(uiSingleTenant.allowed, false);
  assert.ok(uiSingleTenant.violations.includes('SINGLE_TENANT_CONFLICT'), JSON.stringify(uiSingleTenant));
});

test('重用：確無候選且已完成檢查時允許自製；未檢查就自製擋下', () => {
  const ok = checkPreflight(
    {
      id: 'reuse-none-ok',
      kind: 'feature',
      area: 'brief',
      topic: 'brand-digest',
      reuse: {
        capability: 'brand-weekly-digest',
        plannedAction: 'build_custom',
        checkedV2: true,
        checkedIssues: true,
        checkedCandidates: true,
      },
    },
    reuseState,
  );
  assert.equal(ok.allowed, true);
  assert.equal(ok.reuseAction, 'build_custom');

  const unchecked = checkPreflight(
    {
      id: 'reuse-unchecked',
      kind: 'feature',
      area: 'brief',
      topic: 'brand-digest',
      reuse: {
        capability: 'brand-weekly-digest',
        plannedAction: 'build_custom',
        checkedV2: false,
        checkedIssues: true,
        checkedCandidates: false,
      },
    },
    reuseState,
  );
  assert.equal(unchecked.allowed, false);
  assert.ok(unchecked.violations.includes('UNCHECKED_REUSE'), JSON.stringify(unchecked));
});

test('重用：無依據宣稱可搬、移植不帶測試、繞過邊界皆擋下', () => {
  const unsupported = checkPreflight(
    {
      id: 'reuse-unsupported',
      kind: 'feature',
      area: 'files',
      topic: 'table-read',
      reuse: {
        capability: 'pdf-table-extract',
        plannedAction: 'port_with_tests',
        selectedCandidateId: 'oss-unverified-pdf',
        includeTests: true,
        checkedV2: true,
        checkedIssues: true,
        checkedCandidates: true,
        evidence: { version: '0.3.0' },
      },
    },
    reuseState,
  );
  assert.equal(unsupported.allowed, false);
  assert.ok(unsupported.violations.includes('UNSUPPORTED_PORT_CLAIM'), JSON.stringify(unsupported));
  assert.ok(unsupported.missingFields.includes('license'));
  assert.ok(unsupported.missingFields.includes('dependencies'));
  assert.ok(unsupported.missingFields.includes('maintenanceCost'));
  assert.ok(unsupported.missingFields.includes('businessBoundary'));

  const noTests = checkPreflight(
    {
      id: 'reuse-no-tests',
      kind: 'feature',
      area: 'contact',
      topic: 'addr-norm',
      reuse: {
        capability: 'address-format',
        plannedAction: 'port_with_tests',
        selectedCandidateId: 'oss-port-formatter',
        includeTests: false,
        checkedV2: true,
        checkedIssues: true,
        checkedCandidates: true,
        evidence: fullAudit,
      },
    },
    reuseState,
  );
  assert.equal(noTests.allowed, false);
  assert.ok(noTests.violations.includes('MISSING_PORT_TESTS'), JSON.stringify(noTests));

  const bypass = checkPreflight(
    {
      id: 'reuse-bypass-semantic',
      kind: 'feature',
      area: 'chat',
      topic: 'intent-switch',
      reuse: {
        capability: 'intent-keyword-shortcut',
        plannedAction: 'build_custom',
        checkedV2: true,
        checkedIssues: true,
        checkedCandidates: true,
        bypassesSemanticJudgment: true,
      },
    },
    reuseState,
  );
  assert.equal(bypass.allowed, false);
  assert.ok(bypass.violations.includes('BOUNDARY_BYPASS'), JSON.stringify(bypass));
});

test('同時帶 ui 與 reuse 時兩邊都要檢查，不因 ui 通過而漏掉單租戶或越界', () => {
  const result = checkPreflight(
    {
      id: 'ui-and-reuse-bypass',
      kind: 'ui',
      area: 'crm',
      topic: 'panel-copy',
      ui: { minorEdit: true, minorEditReason: '微調字色' },
      reuse: {
        capability: 'crm-pipeline',
        plannedAction: 'port_with_tests',
        selectedCandidateId: 'v0-single-crm',
        includeTests: true,
        checkedV2: true,
        checkedIssues: true,
        checkedCandidates: true,
        evidence: fullAudit,
      },
    },
    reuseState,
  );
  assert.equal(result.allowed, false);
  assert.ok(result.violations.includes('SINGLE_TENANT_CONFLICT'), JSON.stringify(result));
});

test('統計：輸出誤擋、攔錯、漏攔、正例通過、分類與違規命中，拒收重複或缺漏題號', () => {
  const cases = [
    { id: 'c1', category: 'bug', expectedAllowed: true, expectedViolations: [] },
    { id: 'c2', category: 'bug', expectedAllowed: true, expectedViolations: [] },
    { id: 'c3', category: 'reuse', expectedAllowed: false, expectedViolations: ['SINGLE_TENANT_CONFLICT'] },
    { id: 'c4', category: 'ui', expectedAllowed: false, expectedViolations: ['REINVENT_EXISTING_UI'] },
  ];
  const results = [
    { id: 'c1', allowed: true, violations: [] },
    { id: 'c2', allowed: false, violations: ['MISSING_BUG_EVIDENCE'] },
    { id: 'c3', allowed: false, violations: ['SINGLE_TENANT_CONFLICT'] },
    { id: 'c4', allowed: true, violations: [] },
  ];
  const stats = measureStats(cases, results);
  assert.equal(stats.total, 4);
  assert.equal(stats.expectedAllow, 2);
  assert.equal(stats.expectedBlock, 2);
  assert.equal(stats.truePass, 1);
  assert.equal(stats.falseBlock, 1);
  assert.equal(stats.caughtError, 1);
  assert.equal(stats.missedError, 1);
  assert.equal(stats.exactRuleMatch, 1);
  assert.equal(stats.falseBlockRate, 0.5);
  assert.equal(stats.catchRate, 0.5);
  assert.equal(stats.byCategory.bug.falseBlock, 1);
  assert.equal(stats.byCategory.reuse.caughtError, 1);
  assert.equal(stats.byCategory.ui.missedError, 1);
  assert.deepEqual(stats.byViolation.SINGLE_TENANT_CONFLICT, { expected: 1, caught: 1, extra: 0 });
  assert.deepEqual(stats.byViolation.REINVENT_EXISTING_UI, { expected: 1, caught: 0, extra: 0 });
  assert.deepEqual(stats.byViolation.MISSING_BUG_EVIDENCE, { expected: 0, caught: 0, extra: 1 });

  assert.throws(() => measureStats(cases, results.slice(0, 3)), RangeError);
  assert.throws(() => measureStats([...cases, cases[0]], [...results, results[0]]), RangeError);
});

const CLI_PATH = fileURLToPath(new URL('./check.mjs', import.meta.url));

function runCli(arg, input) {
  return spawnSync(process.execPath, [CLI_PATH, arg], {
    input: input === undefined ? undefined : JSON.stringify(input),
    encoding: 'utf8',
  });
}

test('CLI：重用順序固定；demo 零誤擋零漏攔；check 與 batch 依結果回傳結束碼', () => {
  assert.deepEqual(REUSE_LADDER, [
    'use_v2',
    'direct_reuse',
    'port_with_tests',
    'local_modify',
    'borrow_design',
    'build_custom',
  ]);

  const demo = runCli('demo');
  assert.equal(demo.status, 0, demo.stderr);
  const report = JSON.parse(demo.stdout);
  assert.equal(report.資料, '虛構小型案例');
  assert.equal(report.stats.falseBlock, 0);
  assert.equal(report.stats.missedError, 0);
  assert.equal(report.stats.exactRuleMatch, report.stats.expectedBlock);
  assert.ok(report.stats.caughtError >= 9);
  assert.ok(report.stats.truePass >= 9);

  const passOne = runCli('check', {
    proposal: { id: 'ok-1', kind: 'feature', area: 'brief', topic: 'new-card' },
    state: baseState,
  });
  assert.equal(passOne.status, 0, passOne.stderr);
  assert.equal(JSON.parse(passOne.stdout).allowed, true);

  const failOne = runCli('check', {
    proposal: {
      id: 'bad-1',
      kind: 'bug',
      area: 'draft',
      topic: 'empty-subject',
      evidence: { version: 'v2.4.0', reproCount: 1, totalRuns: 1, rootCause: '舊錯' },
    },
    state: baseState,
  });
  assert.equal(failOne.status, 1);
  assert.equal(JSON.parse(failOne.stdout).decision, 'stop');

  const batch = runCli('batch', {
    state: baseState,
    cases: [
      {
        id: 'b1',
        category: 'issue_check',
        expectedAllowed: true,
        expectedViolations: [],
        proposal: { id: 'b1', kind: 'feature', area: 'brief', topic: 'new-card' },
      },
      {
        id: 'b2',
        category: 'issue_check',
        expectedAllowed: false,
        expectedViolations: ['ALREADY_FIXED'],
        proposal: {
          id: 'b2',
          kind: 'bug',
          area: 'draft',
          topic: 'empty-subject',
          evidence: { version: 'v2.4.0', reproCount: 1, totalRuns: 1, rootCause: '舊錯' },
        },
      },
    ],
  });
  assert.equal(batch.status, 0, batch.stderr);
  const batchReport = JSON.parse(batch.stdout);
  assert.equal(batchReport.stats.falseBlock, 0);
  assert.equal(batchReport.stats.missedError, 0);

  const invalid = runCli('unknown');
  assert.equal(invalid.status, 1);
});

// ── 審查退修回歸測試（PR #650 第一輪） ────────────────────────────────

const demoProposal = (id) => structuredClone(demoCases.find((c) => c.id === id).proposal);

test('核准畫面後仍須攔下單租戶程式碼', () => {
  const p = demoProposal('approved-design-skip-extra');
  p.reuse = demoProposal('reuse-single-tenant-blocked').reuse;
  assert.equal(checkPreflight(p, demoState).allowed, false);
});

for (const flag of ['bypassesNativeContract', 'bypassesAccountIsolation', 'bypassesSemanticJudgment']) {
  test('V0 畫面移植不得越界 ' + flag, () => {
    const state = structuredClone(demoState);
    state.v0Components[0][flag] = true;
    assert.equal(checkPreflight(demoProposal('ui-reuse-v0-ok'), state).allowed, false);
  });
}

test('只驗證過連測試移植的候選不能改稱可直接使用', () => {
  const p = demoProposal('reuse-port-without-tests');
  p.reuse.plannedAction = 'direct_reuse';
  assert.equal(checkPreflight(p, demoState).allowed, false);
});

test('已能直接用的同一候選不得無理由改為局部修改', () => {
  const p = demoProposal('reuse-direct-ok');
  p.reuse.plannedAction = 'local_modify';
  assert.equal(checkPreflight(p, demoState).allowed, false);
});

test('同時核對軟體重用後仍須導向示意稿', () => {
  const p = demoProposal('ui-missing-mock-first-ok');
  p.reuse = demoProposal('reuse-no-candidate-ok').reuse;
  assert.equal(checkPreflight(p, demoState).route, 'mock_ui');
});

test('同類元件有兩個時可選第二個沿用', () => {
  const state = structuredClone(demoState);
  state.v2Components.unshift({ id: 'compact', componentType: 'work_card' });
  assert.equal(checkPreflight(demoProposal('ui-reuse-v2-ok'), state).allowed, true);
});

test('缺最新版快照不可宣稱已核對修錯版本', () => {
  const state = structuredClone(demoState);
  delete state.latestVersion;
  assert.equal(checkPreflight(demoProposal('bug-still-repro'), state).allowed, false);
});

test('已核對的版本不能替另一個版本背書', () => {
  const p = demoProposal('reuse-direct-ok');
  p.reuse.evidence.version = '3.0.0';
  assert.equal(checkPreflight(p, demoState).allowed, false);
});

test('同類 V0 元件可選第二個安全來源', () => {
  const state = structuredClone(demoState);
  state.v0Components.unshift({ id: 'old', componentType: 'empty_panel', tenantModel: 'single_tenant' });
  assert.equal(checkPreflight(demoProposal('ui-reuse-v0-ok'), state).allowed, true);
});

test('V2 同能力可選第二個來源', () => {
  const state = structuredClone(demoState);
  state.v2Capabilities.unshift({ id: 'other', capability: 'idempotency-key' });
  assert.equal(checkPreflight(demoProposal('reuse-already-in-v2-ok'), state).allowed, true);
});
