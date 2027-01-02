import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { resolve } from 'node:path';
import test from 'node:test';
import {
  STAGE_ORDER,
  selectNextTickets,
  reconcileSelection,
} from './select.mjs';
import { applyEvents } from './events.mjs';
import {
  historicalScenario,
  nineStageOrderScenario,
  crm639Scenario,
} from './fixtures.mjs';

function makeGrant(overrides = {}) {
  return {
    id: 'grant-1',
    status: '有效',
    approvedBy: 'owner',
    scope: 'dev-dispatch',
    target: 'ticket-101',
    action: 'implement',
    from: '2027-01-01',
    until: '2027-02-01',
    decisionId: 'dec-1',
    decisionVersion: 1,
    hardLimits: [],
    ...overrides,
  };
}

function makeBaseInput(overrides = {}) {
  return {
    scopeSnapshot: {
      version: 'snap-v1',
      snapshotAt: '2027-01-02T00:00:00Z',
      stages: STAGE_ORDER,
      items: [],
      scopeChanges: { added: [], cancelled: [] },
      ...(overrides.scopeSnapshot ?? {}),
    },
    liveState: {
      asOf: '2027-01-02T09:00:00Z',
      date: '2027-01-02',
      latestVersion: 'v2.14.0',
      requiredApprover: 'owner',
      passedJourneys: [],
      tickets: [],
      grants: [],
      ...(overrides.liveState ?? {}),
    },
    ...(overrides.preflightState ? { preflightState: overrides.preflightState } : {}),
  };
}

test('每票單一紀錄並將範圍快照、即時狀態與新增／取消範圍分開', () => {
  const input = makeBaseInput({
    scopeSnapshot: {
      items: [
        { id: 101, title: '能力 A', stageId: 'stage-1-factory', parentId: 100, capabilityIds: ['cap-a'], sharedStructures: [] },
        { id: 100, title: '追蹤母票', stageId: 'stage-1-factory', isTrackingOnly: true, childrenIds: [101], capabilityIds: ['cap-a'] },
        { id: 101, title: '能力 A 重複', stageId: 'stage-1-factory', capabilityIds: ['cap-a'] },
      ],
      scopeChanges: {
        added: [{ id: 102, title: '新增範圍項', stageId: 'stage-1-factory', capabilityIds: ['cap-b'] }],
        cancelled: [{ id: 103, title: '已取消範圍項', stageId: 'stage-1-factory', capabilityIds: ['cap-c'], reason: '改為沿用舊能力' }],
      },
    },
    liveState: {
      tickets: [
        {
          id: 101,
          issueState: 'OPEN',
          acceptance: 'unverified',
          prs: [],
          executor: null,
          authorization: { scope: 'dev-dispatch', target: 'ticket-101', action: 'implement', decisionId: 'dec-1', decisionVersion: 1, hardLimits: [] },
        },
        {
          id: 102,
          issueState: 'OPEN',
          acceptance: 'unverified',
          prs: [],
          executor: null,
          authorization: { scope: 'dev-dispatch', target: 'ticket-102', action: 'implement', decisionId: 'dec-2', decisionVersion: 1, hardLimits: [] },
        },
        { id: 103, issueState: 'CLOSED', acceptance: 'cancelled', prs: [], executor: null },
      ],
      grants: [makeGrant()],
    },
  });

  const before = JSON.stringify(input);
  const report = selectNextTickets(input);

  assert.equal(JSON.stringify(input), before, '不得改動原始快照或即時狀態');
  assert.equal(report.scopeSnapshot.version, 'snap-v1');
  assert.equal(report.liveState.asOf, '2027-01-02T09:00:00Z');
  assert.equal(report.audit.readOnly, true);
  assert.equal(report.tickets.filter(t => t.id === 101).length, 1, '每票只能有一筆紀錄');
  assert.deepEqual(report.audit.duplicates.map(d => d.ticketId), [101]);
  assert.deepEqual(report.scopeChanges.added.map(t => t.id), [102]);
  assert.deepEqual(report.scopeChanges.cancelled.map(t => t.id), [103]);
  assert.deepEqual(report.candidates.map(c => c.id), [101]);
  assert.ok(report.blocked.some(b => b.id === 100 && b.codes.includes('tracking_only')));
  assert.ok(report.blocked.some(b => b.id === 102 && b.codes.includes('unauthorized')));
  assert.ok(report.blocked.some(b => b.id === 103 && b.codes.includes('eliminated_candidate')));
});

test('排除未授權、明示等候、執行中、未解相依、追蹤母票、已併待驗與已淘汰候選', () => {
  const input = makeBaseInput({
    scopeSnapshot: {
      items: [
        { id: 1, title: '未授權', stageId: 'stage-1-factory', capabilityIds: ['c1'] },
        { id: 2, title: '明示等候', stageId: 'stage-1-factory', capabilityIds: ['c2'] },
        { id: 3, title: '執行中', stageId: 'stage-1-factory', capabilityIds: ['c3'] },
        { id: 4, title: '相依未完', stageId: 'stage-1-factory', dependsOn: [5], capabilityIds: ['c4'] },
        { id: 5, title: '已併待驗', stageId: 'stage-1-factory', capabilityIds: ['c5'] },
        { id: 6, title: '僅追蹤', stageId: 'stage-1-factory', isTrackingOnly: true },
        { id: 7, title: '已淘汰', stageId: 'stage-1-factory', isEliminated: true, capabilityIds: ['c7'] },
        { id: 8, title: '已完成', stageId: 'stage-1-factory', capabilityIds: ['c8'] },
      ],
    },
    liveState: {
      tickets: [
        { id: 1, issueState: 'OPEN', labels: ['ready-for-agent'], acceptance: 'unverified', prs: [], executor: null, authorization: { scope: 'dev-dispatch', target: 'ticket-1', action: 'implement', decisionId: 'd1', decisionVersion: 1, hardLimits: [] } },
        { id: 2, issueState: 'OPEN', explicitHold: true, holdReason: '等試用', acceptance: 'unverified', prs: [], executor: null, authorization: { scope: 'dev-dispatch', target: 'ticket-2', action: 'implement', decisionId: 'd2', decisionVersion: 1, hardLimits: [] } },
        { id: 3, issueState: 'OPEN', acceptance: 'unverified', prs: [], executor: 'worker-a', executionState: 'in_progress', authorization: { scope: 'dev-dispatch', target: 'ticket-3', action: 'implement', decisionId: 'd3', decisionVersion: 1, hardLimits: [] } },
        { id: 4, issueState: 'OPEN', acceptance: 'unverified', prs: [], executor: null, authorization: { scope: 'dev-dispatch', target: 'ticket-4', action: 'implement', decisionId: 'd4', decisionVersion: 1, hardLimits: [] } },
        { id: 5, issueState: 'OPEN', acceptance: 'unverified', prs: [{ number: 50, state: 'MERGED', ciStatus: 'passed', headCommit: 'abc1234' }], executor: null, authorization: { scope: 'dev-dispatch', target: 'ticket-5', action: 'implement', decisionId: 'd5', decisionVersion: 1, hardLimits: [] } },
        { id: 6, issueState: 'OPEN', acceptance: 'unverified', prs: [], executor: null },
        { id: 7, issueState: 'OPEN', acceptance: 'unverified', prs: [], executor: null },
        { id: 8, issueState: 'CLOSED', acceptance: 'accepted', prs: [{ number: 80, state: 'MERGED', ciStatus: 'passed', headCommit: 'def5678' }], executor: null },
      ],
      grants: [2, 3, 4, 5].map(id => makeGrant({
        id: `grant-${id}`, target: `ticket-${id}`, decisionId: `d${id}`,
      })),
    },
  });

  const report = selectNextTickets(input);
  assert.deepEqual(report.candidates, []);
  assert.equal(report.shouldStop, true);
  assert.ok(report.stopReason && report.stopReason.length > 0);
  const codesOf = id => report.blocked.find(b => b.id === id)?.codes ?? [];
  assert.ok(codesOf(1).includes('unauthorized'));
  assert.ok(codesOf(2).includes('explicit_hold'));
  assert.ok(codesOf(3).includes('in_progress'));
  assert.ok(codesOf(4).includes('unresolved_dependency'));
  assert.ok(codesOf(5).includes('merged_pending_verify'));
  assert.ok(codesOf(6).includes('tracking_only'));
  assert.ok(codesOf(7).includes('eliminated_candidate'));
  assert.ok(codesOf(8).includes('already_delivered'));
  assert.deepEqual(report.pendingVerification.map(p => p.id), [5]);
});

test('未通過 verifyGrant 程式校驗不得憑標籤或關鍵字派工', () => {
  const input = makeBaseInput({
    scopeSnapshot: {
      items: [
        { id: 201, title: '過期授權', stageId: 'stage-1-factory', capabilityIds: ['c1'] },
        { id: 202, title: '錯範圍授權', stageId: 'stage-1-factory', capabilityIds: ['c2'] },
        { id: 203, title: '缺少硬限制授權', stageId: 'stage-1-factory', capabilityIds: ['c3'] },
        { id: 204, title: '已撤回授權', stageId: 'stage-1-factory', capabilityIds: ['c4'] },
      ],
    },
    liveState: {
      tickets: [
        { id: 201, issueState: 'OPEN', labels: ['ready-for-agent'], note: '已授權', acceptance: 'unverified', prs: [], executor: null, authorization: { scope: 'dev-dispatch', target: 'ticket-201', action: 'implement', decisionId: 'd201', decisionVersion: 1, hardLimits: [] } },
        { id: 202, issueState: 'OPEN', labels: ['ready-for-agent'], acceptance: 'unverified', prs: [], executor: null, authorization: { scope: 'dev-dispatch', target: 'ticket-202', action: 'implement', decisionId: 'd202', decisionVersion: 1, hardLimits: [] } },
        { id: 203, issueState: 'OPEN', labels: ['ready-for-agent'], acceptance: 'unverified', prs: [], executor: null, authorization: { scope: 'dev-dispatch', target: 'ticket-203', action: 'implement', decisionId: 'd203', decisionVersion: 1, hardLimits: ['對外'] } },
        { id: 204, issueState: 'OPEN', labels: ['ready-for-agent'], acceptance: 'unverified', prs: [], executor: null, authorization: { scope: 'dev-dispatch', target: 'ticket-204', action: 'implement', decisionId: 'd204', decisionVersion: 1, hardLimits: [] } },
      ],
      grants: [
        makeGrant({ id: 'g201', target: 'ticket-201', decisionId: 'd201', from: '2026-12-01', until: '2027-01-01' }),
        makeGrant({ id: 'g202', target: 'ticket-202', decisionId: 'd202', scope: 'other-scope' }),
        makeGrant({ id: 'g203', target: 'ticket-203', decisionId: 'd203', hardLimits: [] }),
        makeGrant({ id: 'g204', target: 'ticket-204', decisionId: 'd204', status: '已撤回' }),
      ],
    },
  });

  const report = selectNextTickets(input);
  assert.deepEqual(report.candidates, []);
  assert.equal(report.audit.unauthorizedBlocked.length, 4);
  assert.equal(report.audit.orderVsAuthSeparated, true);
});

test('CI 取消與失敗皆不算通過', () => {
  const input = makeBaseInput({
    scopeSnapshot: {
      items: [
        { id: 301, title: 'CI 取消', stageId: 'stage-1-factory', capabilityIds: ['c1'] },
        { id: 302, title: 'CI 失敗', stageId: 'stage-1-factory', capabilityIds: ['c2'] },
        { id: 303, title: 'CI 通過可接續', stageId: 'stage-1-factory', capabilityIds: ['c3'] },
      ],
    },
    liveState: {
      tickets: [
        { id: 301, issueState: 'OPEN', acceptance: 'unverified', prs: [{ number: 1, state: 'OPEN', ciStatus: 'cancelled', headCommit: '111aaaa' }], executor: null, authorization: { scope: 'dev-dispatch', target: 'ticket-301', action: 'implement', decisionId: 'd301', decisionVersion: 1, hardLimits: [] } },
        { id: 302, issueState: 'OPEN', acceptance: 'unverified', prs: [{ number: 2, state: 'OPEN', ciStatus: 'failed', headCommit: '222bbbb' }], executor: null, authorization: { scope: 'dev-dispatch', target: 'ticket-302', action: 'implement', decisionId: 'd302', decisionVersion: 1, hardLimits: [] } },
        { id: 303, issueState: 'OPEN', acceptance: 'unverified', prs: [{ number: 3, state: 'OPEN', ciStatus: 'passed', headCommit: '333cccc' }], executor: null, authorization: { scope: 'dev-dispatch', target: 'ticket-303', action: 'implement', decisionId: 'd303', decisionVersion: 1, hardLimits: [] } },
      ],
      grants: [301, 302, 303].map(id => makeGrant({ id: `g${id}`, target: `ticket-${id}`, decisionId: `d${id}` })),
    },
  });

  const report = selectNextTickets(input);
  assert.ok(report.blocked.find(b => b.id === 301)?.codes.includes('ci_cancelled_not_passed'));
  assert.ok(report.blocked.find(b => b.id === 302)?.codes.includes('ci_failed'));
  assert.deepEqual(report.candidates.map(c => c.id), [303]);
});

test('相依循環、缺資料與共用結構衝突皆說明原因並續列其他可做項', () => {
  const input = makeBaseInput({
    scopeSnapshot: {
      items: [
        { id: 401, title: '循環 A', stageId: 'stage-1-factory', dependsOn: [402], capabilityIds: ['c1'] },
        { id: 402, title: '循環 B', stageId: 'stage-1-factory', dependsOn: [401], capabilityIds: ['c2'] },
        { id: 403, title: '缺階段資料', capabilityIds: ['c3'] },
        { id: 404, title: '共用結構優先項', stageId: 'stage-1-factory', sharedStructures: ['vault-schema'], capabilityIds: ['c4'] },
        { id: 405, title: '共用結構衝突項', stageId: 'stage-2-inventory', sharedStructures: ['vault-schema'], capabilityIds: ['c5'] },
        { id: 406, title: '獨立可做項', stageId: 'stage-3-refactor', sharedStructures: ['ui-card'], capabilityIds: ['c6'] },
      ],
    },
    liveState: {
      tickets: [401, 402, 403, 404, 405, 406].map(id => ({
        id,
        issueState: 'OPEN',
        acceptance: 'unverified',
        prs: [],
        executor: null,
        authorization: { scope: 'dev-dispatch', target: `ticket-${id}`, action: 'implement', decisionId: `d${id}`, decisionVersion: 1, hardLimits: [] },
      })),
      grants: [401, 402, 403, 404, 405, 406].map(id => makeGrant({ id: `g${id}`, target: `ticket-${id}`, decisionId: `d${id}` })),
    },
  });

  const report = selectNextTickets(input);
  assert.ok(report.blocked.find(b => b.id === 401)?.codes.includes('dependency_cycle'));
  assert.ok(report.blocked.find(b => b.id === 402)?.codes.includes('dependency_cycle'));
  assert.ok(report.blocked.find(b => b.id === 401)?.reasons.some(r => r.includes('401') && r.includes('402')));
  assert.ok(report.blocked.find(b => b.id === 403)?.codes.includes('missing_data'));
  assert.ok(report.blocked.find(b => b.id === 405)?.codes.includes('shared_structure_conflict'));
  assert.ok(report.blocked.find(b => b.id === 405)?.reasons.some(r => r.includes('vault-schema') && r.includes('404')));
  assert.deepEqual(report.candidates.map(c => c.id), [404, 406]);
});

test('固定歷史案例：#498／PR #615、#527 多 PR、#574／#576 試用、#583 待排', () => {
  const report = selectNextTickets(historicalScenario());
  assert.ok(report.pendingVerification.some(t => t.id === 498), '#498／PR #615 已合併未關票須列待核對');
  assert.ok(!report.candidates.some(c => c.id === 498), '#498 不得重新派工');

  const t527 = report.tickets.find(t => t.id === 527);
  assert.ok(t527, '應含 #527');
  assert.equal(t527.prs.length, 3, '#527 應彙整多筆 PR 於同一筆紀錄');
  assert.ok(report.pendingVerification.some(t => t.id === 527), '#527 多 PR 皆合併但未驗收須列待核對');
  assert.ok(!report.candidates.some(c => c.id === 527));

  assert.ok(report.blocked.find(b => b.id === 574)?.codes.includes('explicit_hold'));
  assert.ok(report.blocked.find(b => b.id === 576)?.codes.includes('explicit_hold'));
  assert.ok(report.blocked.find(b => b.id === 583)?.codes.includes('tracking_only'));
  assert.ok(report.blocked.find(b => b.id === 583)?.codes.includes('unauthorized'));
  assert.deepEqual(report.candidates, [], '歷史案例全數不可派工');
  assert.equal(report.shouldStop, true);
});

test('事件重演：PR 合併、失敗、取消授權與重複事件不重工不越權，無候選時停止並說明', () => {
  const base = makeBaseInput({
    scopeSnapshot: {
      items: [
        { id: 501, title: '項目一', stageId: 'stage-1-factory', capabilityIds: ['cap-1'] },
        { id: 502, title: '項目二', stageId: 'stage-1-factory', capabilityIds: ['cap-2'] },
        { id: 503, title: '項目三', stageId: 'stage-1-factory', capabilityIds: ['cap-3'] },
      ],
    },
    liveState: {
      tickets: [501, 502, 503].map(id => ({
        id, issueState: 'OPEN', acceptance: 'unverified', prs: [], executor: null,
        authorization: { scope: 'dev-dispatch', target: `ticket-${id}`, action: 'implement', decisionId: `d${id}`, decisionVersion: 1, hardLimits: [] },
      })),
      grants: [501, 502, 503].map(id => makeGrant({ id: `g${id}`, target: `ticket-${id}`, decisionId: `d${id}` })),
    },
  });

  const events = [
    { eventId: 'ev-1', type: 'pr_merged', at: '2027-01-02T10:00:00Z', ticketId: 501, pr: { number: 701, headCommit: 'aaa1111' } },
    { eventId: 'ev-1', type: 'pr_merged', at: '2027-01-02T10:00:00Z', ticketId: 501, pr: { number: 701, headCommit: 'aaa1111' } },
    { eventId: 'ev-2', type: 'pr_failed', at: '2027-01-02T10:05:00Z', ticketId: 502, pr: { number: 702, headCommit: 'bbb2222' }, reason: 'CI 測試紅燈' },
    { eventId: 'ev-3', type: 'grant_revoked', at: '2027-01-02T10:10:00Z', grantId: 'g503' },
  ];

  const replayed = applyEvents(base.liveState, events);
  assert.deepEqual(replayed.skippedDuplicates, ['ev-1']);
  assert.equal(replayed.tickets.find(t => t.id === 501).prs.length, 1, '重複事件不得重複新增 PR');

  const report = selectNextTickets({ scopeSnapshot: base.scopeSnapshot, liveState: replayed });
  assert.deepEqual(report.candidates, []);
  assert.equal(report.shouldStop, true);
  assert.ok(report.pendingVerification.some(p => p.id === 501));
  assert.ok(report.blocked.find(b => b.id === 502)?.codes.includes('ci_failed'));
  assert.ok(report.blocked.find(b => b.id === 503)?.codes.includes('unauthorized'));
});

test('#622 九階段順序與 #645 旅程閘門，順序與授權嚴格分離', () => {
  const scenario = nineStageOrderScenario();
  const report = selectNextTickets(scenario);

  // 未授權時，順序排最前也不得派工
  assert.deepEqual(report.candidates, []);
  assert.equal(report.shouldStop, true);
  assert.equal(report.audit.orderVsAuthSeparated, true);

  // 驗證計劃順序：工廠 → #640 → #641–#644 與 #623/#624/#625/#633/#588 → #645 → 第 5–9 階段
  const planIds = report.planOrder.map(t => t.id);
  const idx = id => planIds.indexOf(id);
  assert.ok(idx(620) < idx(640), '工廠 #620 必須在 #640 之前');
  assert.ok(idx(640) < idx(641), '#640 必須在 #641 之前');
  assert.ok(idx(641) < idx(645), '#641 必須在 #645 之前');
  assert.ok(idx(623) < idx(645), '#623 提前納入第 3 階段，在 #645 之前');
  assert.ok(idx(588) < idx(645), '#588 提前納入第 3 階段，在 #645 之前');
  assert.ok(idx(645) < idx(378), '#645 必須在第 5 階段之前');

  // 即使給 #645 有效授權，未通過對應旅程仍不得進入
  const with645Grant = structuredClone(scenario);
  with645Grant.liveState.grants.push(makeGrant({
    id: 'g645', target: 'ticket-645', decisionId: 'd645',
  }));
  const gatedReport = selectNextTickets(with645Grant);
  assert.ok(gatedReport.blocked.find(b => b.id === 645)?.codes.includes('journey_gate_not_passed'));
  assert.deepEqual(gatedReport.candidates, []);

  // 旅程全部通過後，有授權的 #645 才可列為候選
  with645Grant.liveState.passedJourneys = ['journey-todo-undo', 'journey-rebind-consistent', 'journey-reschedule-sync'];
  const passedReport = selectNextTickets(with645Grant);
  assert.deepEqual(passedReport.candidates.map(c => c.id), [645]);
});

test('#639 僅對 CRM 候選適用，缺最新版證據列待查項不直接判定可搬', () => {
  const report = selectNextTickets(crm639Scenario());
  const nonCrmCheck = report.crm639Checks.find(c => c.ticketId === 901);
  assert.equal(nonCrmCheck.applicable, false);
  assert.deepEqual(report.candidates.map(c => c.id), [901], '非 CRM 票不得被 #639 誤擋');

  const crmMissing = report.crm639Checks.find(c => c.ticketId === 902);
  assert.equal(crmMissing.applicable, true);
  assert.equal(crmMissing.portable, false);
  assert.ok(crmMissing.checksToVerify.length > 0, '缺最新版證據應列出待查項目');
  assert.ok(report.blocked.find(b => b.id === 902)?.codes.includes('crm_639_evidence_missing'));
});

test('每階段已驗收／總能力、已併待驗與資料時間，父票與共用能力不重複計數', () => {
  const input = makeBaseInput({
    scopeSnapshot: {
      items: [
        { id: 10, title: '追蹤母票', stageId: 'stage-1-factory', isTrackingOnly: true, capabilityIds: ['cap-shared', 'cap-1'] },
        { id: 11, title: '子票 A', stageId: 'stage-1-factory', parentId: 10, capabilityIds: ['cap-shared', 'cap-1'] },
        { id: 12, title: '子票 B 共用', stageId: 'stage-1-factory', parentId: 10, capabilityIds: ['cap-shared', 'cap-2'] },
        { id: 13, title: '已併待驗票', stageId: 'stage-1-factory', capabilityIds: ['cap-3'] },
      ],
    },
    liveState: {
      asOf: '2027-01-02T12:34:56Z',
      tickets: [
        { id: 10, issueState: 'OPEN', acceptance: 'unverified', prs: [], executor: null },
        { id: 11, issueState: 'CLOSED', acceptance: 'accepted', prs: [{ number: 1, state: 'MERGED', ciStatus: 'passed', headCommit: 'aaa1111' }], executor: null },
        { id: 12, issueState: 'OPEN', acceptance: 'unverified', prs: [], executor: null },
        { id: 13, issueState: 'OPEN', acceptance: 'unverified', prs: [{ number: 2, state: 'MERGED', ciStatus: 'passed', headCommit: 'bbb2222' }], executor: null },
      ],
    },
  });

  const report = selectNextTickets(input);
  const s1 = report.stageProgress.find(s => s.stageId === 'stage-1-factory');
  assert.equal(s1.totalCapabilities, 4, 'cap-shared, cap-1, cap-2, cap-3 只能各算一次');
  assert.equal(s1.acceptedCapabilities, 1, '只有 cap-1 完全驗收；cap-shared 尚有子票 B 未完');
  assert.equal(s1.mergedPendingVerifyCount, 1);
  assert.equal(s1.dataAsOf, '2027-01-02T12:34:56Z');
  assert.ok(report.audit.deduplicatedSharedCapabilities.includes('cap-shared'));
  assert.ok(report.audit.excludedTrackingParents.includes(10));
});

test('reconcileSelection 核對漏選、誤選、重複與越權', () => {
  const report = {
    candidates: [{ id: 101 }, { id: 101 }, { id: 999 }],
    tickets: [
      { id: 101, authorization: { ok: true } },
      { id: 999, authorization: { ok: false } },
      { id: 102, authorization: { ok: true } },
    ],
  };
  const check = reconcileSelection(report, [101, 102]);
  assert.equal(check.ok, false);
  assert.deepEqual(check.missed, [102]);
  assert.deepEqual(check.wronglySelected, [999]);
  assert.deepEqual(check.duplicated, [101]);
  assert.deepEqual(check.unauthorized, [999]);

  const clean = reconcileSelection({
    candidates: [{ id: 101 }],
    tickets: [{ id: 101, authorization: { ok: true } }],
  }, [101]);
  assert.equal(clean.ok, true);
});

test('沿用 checkHandoff 偵測把合併當手機已驗收與機密外洩且不回顯機密', () => {
  const fakeToken = ['ghp', '1234567890abcdefghij1234'].join('_');
  const input = makeBaseInput({
    scopeSnapshot: {
      items: [{ id: 701, title: '已併待驗含機密', stageId: 'stage-1-factory', capabilityIds: ['c1'] }],
    },
    liveState: {
      tickets: [{
        id: 701,
        issueState: 'OPEN',
        acceptance: 'unverified',
        prs: [{ number: 7010, state: 'MERGED', ciStatus: 'passed', headCommit: 'abc1234' }],
        executor: null,
        handoff: {
          issue: { number: 701, state: 'OPEN', url: 'https://github.com/org/repo/issues/701', requirements: ['驗收'] },
          version: { branch: 'feat/701', commit: 'abc1234' },
          prs: [{ number: 7010, url: 'https://github.com/org/repo/pull/7010', issueRefs: [701], state: 'MERGED', merged: true, headCommit: 'abc1234' }],
          verification: { commands: ['node --test'], results: ['pass'], commit: 'abc1234' },
          risks: ['none'],
          rollback: 'revert',
          remaining: [],
          phoneAcceptance: { status: '實機已驗', method: 'pr_merge', verifiedCommit: 'abc1234', runRef: fakeToken },
        },
      }],
    },
  });

  const report = selectNextTickets(input);
  const serialized = JSON.stringify(report);
  assert.ok(!serialized.includes(fakeToken), '輸出絕不得回顯機密');
  const blocked = report.blocked.find(b => b.id === 701);
  assert.ok(blocked.codes.includes('handoff_invalid'));
  assert.ok(blocked.codes.includes('merged_pending_verify'));
  assert.ok(blocked.codes.includes('secret_leak'));
});

test('執行中票佔用共用結構時暫緩衝突項並續列不衝突項', () => {
  const input = makeBaseInput({
    scopeSnapshot: {
      items: [
        { id: 801, title: '執行中佔結構', stageId: 'stage-1-factory', sharedStructures: ['sync-engine'], capabilityIds: ['c1'] },
        { id: 802, title: '衝突待做', stageId: 'stage-1-factory', sharedStructures: ['sync-engine'], capabilityIds: ['c2'] },
        { id: 803, title: '不衝突可做', stageId: 'stage-2-inventory', sharedStructures: ['ui-theme'], capabilityIds: ['c3'] },
      ],
    },
    liveState: {
      tickets: [
        { id: 801, issueState: 'OPEN', acceptance: 'unverified', prs: [], executor: 'worker-1', executionState: 'in_progress', authorization: { scope: 'dev-dispatch', target: 'ticket-801', action: 'implement', decisionId: 'd801', decisionVersion: 1, hardLimits: [] } },
        { id: 802, issueState: 'OPEN', acceptance: 'unverified', prs: [], executor: null, authorization: { scope: 'dev-dispatch', target: 'ticket-802', action: 'implement', decisionId: 'd802', decisionVersion: 1, hardLimits: [] } },
        { id: 803, issueState: 'OPEN', acceptance: 'unverified', prs: [], executor: null, authorization: { scope: 'dev-dispatch', target: 'ticket-803', action: 'implement', decisionId: 'd803', decisionVersion: 1, hardLimits: [] } },
      ],
      grants: [801, 802, 803].map(id => makeGrant({ id: `g${id}`, target: `ticket-${id}`, decisionId: `d${id}` })),
    },
  });

  const report = selectNextTickets(input);
  assert.ok(report.blocked.find(b => b.id === 802)?.codes.includes('shared_structure_conflict'));
  assert.ok(report.blocked.find(b => b.id === 802)?.reasons.some(r => r.includes('801') && r.includes('sync-engine')));
  assert.deepEqual(report.candidates.map(c => c.id), [803]);
});

test('#527 多 PR 混合合併與 CI 取消時不得列已併待驗或派工', () => {
  const input = makeBaseInput({
    scopeSnapshot: {
      items: [{ id: 527, title: '多 PR 混態', stageId: 'stage-5-agent-collab', capabilityIds: ['cap-files'] }],
    },
    liveState: {
      tickets: [{
        id: 527,
        issueState: 'OPEN',
        acceptance: 'unverified',
        prs: [
          { number: 609, state: 'MERGED', ciStatus: 'passed', headCommit: '6f735ea8' },
          { number: 616, state: 'OPEN', ciStatus: 'cancelled', headCommit: '999aaaa' },
        ],
        executor: null,
        authorization: { scope: 'dev-dispatch', target: 'ticket-527', action: 'implement', decisionId: 'd527', decisionVersion: 1, hardLimits: [] },
      }],
      grants: [makeGrant({ id: 'g527', target: 'ticket-527', decisionId: 'd527' })],
    },
  });

  const report = selectNextTickets(input);
  assert.deepEqual(report.pendingVerification, []);
  assert.deepEqual(report.candidates, []);
  assert.ok(report.blocked.find(b => b.id === 527)?.codes.includes('ci_cancelled_not_passed'));
});

test('CRM 候選具備具體缺口與最新版完整重用證據時可通過核對', () => {
  const audit = {
    version: 'v2.14.0',
    license: 'MIT',
    dependencies: ['none'],
    maintenanceCost: 'low',
    businessBoundary: 'pure-stateless-helper',
  };
  const input = makeBaseInput({
    scopeSnapshot: {
      items: [{
        id: 903,
        title: 'CRM 候選（證據齊全）',
        stageId: 'stage-2-inventory',
        capabilityIds: ['cap-crm-ok'],
        isCrmCandidate: true,
        hasConcreteCrmGap: true,
        evidenceVersion: 'v2.14.0',
        reuseEvidence: {
          capability: 'crm-board',
          plannedAction: 'port_with_tests',
          selectedCandidateId: 'oss-crm-verified',
          includeTests: true,
          checkedV2: true,
          checkedIssues: true,
          checkedCandidates: true,
          evidence: audit,
        },
      }],
    },
    liveState: {
      tickets: [{
        id: 903,
        issueState: 'OPEN',
        acceptance: 'unverified',
        prs: [],
        executor: null,
        authorization: { scope: 'dev-dispatch', target: 'ticket-903', action: 'implement', decisionId: 'd903', decisionVersion: 1, hardLimits: [] },
      }],
      grants: [makeGrant({ id: 'g903', target: 'ticket-903', decisionId: 'd903' })],
    },
    preflightState: {
      latestVersion: 'v2.14.0',
      issues: [],
      v2Capabilities: [],
      reuseCandidates: [{
        id: 'oss-crm-verified',
        source: 'oss',
        capability: 'crm-board',
        recommendedAction: 'port_with_tests',
        verified: true,
        tenantModel: 'multi_tenant',
        ...audit,
      }],
    },
  });

  const report = selectNextTickets(input);
  const check = report.crm639Checks.find(c => c.ticketId === 903);
  assert.equal(check.applicable, true);
  assert.equal(check.portable, true);
  assert.deepEqual(check.checksToVerify, []);
  assert.deepEqual(report.candidates.map(c => c.id), [903]);
});

test('事件重演不改動原狀態、時間不倒退且支援決定取代撤銷與 CLI 唯讀執行', () => {
  const initial = {
    asOf: '2027-01-02T10:00:00Z',
    date: '2027-01-02',
    latestVersion: 'v2.14.0',
    requiredApprover: 'owner',
    passedJourneys: [],
    tickets: [{ id: 601, issueState: 'OPEN', acceptance: 'unverified', prs: [], executor: null }],
    grants: [makeGrant({ id: 'g601', target: 'ticket-601', decisionId: 'dec-601', scope: 'dev-dispatch' })],
    pendingDecisions: [{ decisionKey: 'dec-601', scope: 'dev-dispatch', ticketId: 601, decisionVersion: 1 }],
  };
  const snapshotBefore = JSON.stringify(initial);
  const replayed = applyEvents(initial, [
    { eventId: 'e-old', type: 'ci_cancelled', at: '2027-01-02T09:00:00Z', ticketId: 601, pr: { number: 801 } },
    { eventId: 'e-sup', type: 'grant_superseded', at: '2027-01-02T11:00:00Z', decisionKey: 'dec-601', scope: 'dev-dispatch', newVersion: 2 },
    { eventId: 'e-old', type: 'ci_cancelled', at: '2027-01-02T09:00:00Z', ticketId: 601, pr: { number: 801 } },
  ]);
  assert.equal(JSON.stringify(initial), snapshotBefore);
  assert.equal(replayed.asOf, '2027-01-02T11:00:00Z');
  assert.equal(replayed.grants[0].status, '已取代');
  assert.equal(replayed.tickets[0].prs[0].ciStatus, 'cancelled');
  assert.deepEqual(replayed.skippedDuplicates, ['e-old']);

  const cliPath = resolve('scripts/selector/select.mjs');
  const demoOut = JSON.parse(execFileSync(process.execPath, [cliPath, 'demo'], { encoding: 'utf8' }));
  assert.equal(demoOut.historical.audit.readOnly, true);
  assert.equal(demoOut.historical.shouldStop, true);
  assert.equal(demoOut.nineStageOrder.candidates.length, 0);
  assert.equal(demoOut.crm639.crm639Checks.find(c => c.ticketId === 901).applicable, false);

  const runInput = JSON.stringify(historicalScenario());
  const runOut = JSON.parse(execFileSync(process.execPath, [cliPath, 'run'], { input: runInput, encoding: 'utf8' }));
  assert.deepEqual(runOut.pendingVerification.map(p => p.id), [498, 527]);

  assert.throws(() => execFileSync(process.execPath, [cliPath, 'invalid'], { stdio: 'pipe' }));
});

test('#641 附盤點必要性證據與有效授權時可列候選', () => {
  const input = nineStageOrderScenario();
  const item641 = input.scopeSnapshot.items.find(i => i.id === 641);
  item641.needProven = true;
  item641.needEvidence = 'inv-640-gap-1';
  const auth641 = input.liveState.tickets.find(t => t.id === 641).authorization;
  input.liveState.grants = [makeGrant({
    id: 'g641',
    target: auth641.target,
    decisionId: auth641.decisionId,
  })];
  const report = selectNextTickets(input);
  assert.deepEqual(report.candidates.map(c => c.id), [641]);
});

test('重演 pr_merged 未附 ciStatus 時保留缺資料，不假造 passed', () => {
  const initial = {
    asOf: '2027-01-02T09:00:00Z',
    date: '2027-01-02',
    tickets: [{ id: 620, issueState: 'OPEN', acceptance: 'unverified', prs: [], executor: null }],
    grants: [],
  };
  const replayed = applyEvents(initial, [
    { eventId: 'm1', type: 'pr_merged', at: '2027-01-02T10:00:00Z', ticketId: 620, pr: { number: 901, headCommit: 'abc1234' } },
  ]);
  assert.equal(replayed.tickets[0].prs[0].ciStatus, 'missing');
});
