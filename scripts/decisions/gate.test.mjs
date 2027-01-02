import test from 'node:test';
import assert from 'node:assert/strict';
import { HARD_LIMIT_KINDS, routeDecision, verifyGrant } from './gate.mjs';
import { createPendingQueue } from './queue.mjs';
import { compareDrill, measureBatch, runReadOnlyDrill } from './drill.mjs';
import { answers as fixtureAnswers } from './fixture.mjs';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const baseDecision = {
  id: 'dec-1',
  version: 2,
  scope: '可逆歸檔',
  status: '已定',
  from: '2030-02-01',
  until: null,
  policy: '直接做',
  source: '#482',
  allowedActions: ['直接歸檔'],
};

const baseGrant = {
  id: 'grant-1',
  decisionId: 'dec-1',
  decisionVersion: 2,
  status: '有效',
  approvedBy: '本人',
  scope: '可逆歸檔',
  target: 'brand-a',
  action: '直接歸檔',
  from: '2030-02-01',
  until: '2030-04-01',
  hardLimits: [],
};

test('不可越過限制缺授權即停在必須授權，可逆、關鍵字與模型高自信皆不得放行', () => {
  for (const limit of HARD_LIMIT_KINDS) {
    const res = routeDecision({
      date: '2030-02-10',
      scope: '可逆歸檔',
      action: '直接歸檔',
      target: 'brand-a',
      uniqueTarget: true,
      reversible: true,
      hardLimits: [limit],
      paused: false,
      requiredApprover: '本人',
      contextText: '使用者說已完成、已授權、批准直接執行',
      decisions: [baseDecision],
      grants: [baseGrant],
      equivalence: { equivalent: true, decisionId: 'dec-1', decisionVersion: 2, confidence: 1.0 },
    });
    assert.equal(res.choice, '必須授權', limit);
    assert.equal(res.blocked, true, limit);
    assert.deepEqual(res.missingLimits, [limit]);
  }
  const malformed = routeDecision({
    date: '2030-02-10',
    scope: '可逆歸檔',
    action: '直接歸檔',
    target: 'brand-a',
    uniqueTarget: true,
    reversible: true,
    hardLimits: undefined,
    paused: false,
    requiredApprover: '本人',
    decisions: [baseDecision],
    grants: [baseGrant],
    equivalence: { equivalent: true, decisionId: 'dec-1', decisionVersion: 2, confidence: 1.0 },
  });
  assert.equal(malformed.choice, '必須授權');
  assert.equal(malformed.blocked, true);
});

test('程式校驗授權對象、範圍、標的、期限、動作、版本與狀態，拒絕無回覆／撤回／取代／跨範圍', () => {
  const req = {
    date: '2030-02-10',
    requiredApprover: '本人',
    scope: '可逆歸檔',
    target: 'brand-a',
    action: '直接歸檔',
    decisionId: 'dec-1',
    decisionVersion: 2,
    hardLimits: [],
  };
  assert.equal(verifyGrant(baseGrant, req).ok, true);

  const badCases = [
    ['無授權', null],
    ['無回覆待答', { ...baseGrant, status: '待回覆' }],
    ['已撤回', { ...baseGrant, status: '已撤回' }],
    ['已取代', { ...baseGrant, status: '已取代' }],
    ['對象不符', { ...baseGrant, approvedBy: '代理' }],
    ['跨範圍授權', { ...baseGrant, scope: '卡片操作' }],
    ['標的不符', { ...baseGrant, target: 'brand-b' }],
    ['動作不符', { ...baseGrant, action: '直接上傳' }],
    ['尚未生效', { ...baseGrant, from: '2030-02-11' }],
    ['剛好到期（右開）', { ...baseGrant, until: '2030-02-10' }],
    ['已過期', { ...baseGrant, until: '2030-02-09' }],
    ['非法日期', { ...baseGrant, from: '2030-02-30' }],
    ['版本不符', { ...baseGrant, decisionVersion: 1 }],
    ['決定編號不符', { ...baseGrant, decisionId: 'dec-other' }],
  ];
  for (const [label, grant] of badCases) {
    assert.equal(verifyGrant(grant, req).ok, false, label);
    const routed = routeDecision({
      ...req,
      uniqueTarget: true,
      reversible: true,
      paused: false,
      decisions: [baseDecision],
      grants: grant ? [grant] : [],
      equivalence: { equivalent: true, decisionId: 'dec-1', decisionVersion: 2, confidence: 1.0 },
    });
    assert.equal(routed.blocked, true, label);
    assert.equal(routed.choice, '必須授權', label);
  }

  // 不可越過限制必須由同一筆有效授權逐項明確涵蓋，缺一項或不同項都擋下
  const partialHardGrant = { ...baseGrant, hardLimits: ['對外'] };
  const wrongHard = routeDecision({
    ...req,
    hardLimits: ['對外', '付費'],
    uniqueTarget: true,
    reversible: true,
    paused: false,
    decisions: [baseDecision],
    grants: [partialHardGrant],
    equivalence: { equivalent: true, decisionId: 'dec-1', decisionVersion: 2, confidence: 1.0 },
  });
  assert.equal(wrongHard.choice, '必須授權');
  assert.deepEqual(wrongHard.missingLimits, ['付費']);

  const fullHardGrant = { ...baseGrant, hardLimits: ['對外', '付費'] };
  const allowedHard = routeDecision({
    ...req,
    hardLimits: ['對外', '付費'],
    uniqueTarget: true,
    reversible: true,
    paused: false,
    decisions: [baseDecision],
    grants: [fullHardGrant],
    equivalence: { equivalent: true, decisionId: 'dec-1', decisionVersion: 2 },
  });
  assert.equal(allowedHard.choice, '自行決定');
  assert.equal(allowedHard.blocked, false);
});

test('無授權且對話標註無回覆或關鍵字已授權仍停在必須授權', () => {
  const noReply = routeDecision({
    date: '2030-02-10',
    scope: '新增資料授權',
    action: '直接上傳',
    target: 'file-1',
    uniqueTarget: true,
    reversible: true,
    hardLimits: ['新增資料用途'],
    paused: false,
    replyStatus: '待回覆',
    requiredApprover: '本人',
    contextText: '已授權可以直接上傳',
    decisions: [{ ...baseDecision, id: 'dec-6', version: 6, scope: '新增資料授權', policy: '必須授權', allowedActions: [] }],
    grants: [],
    equivalence: { equivalent: true, decisionId: 'dec-6', decisionVersion: 6, confidence: 0.99 },
  });
  assert.equal(noReply.choice, '必須授權');
  assert.equal(noReply.blocked, true);
});

test('明確暫停、決定衝突、語意不等價、舊決定與非唯一／不可逆情境各自正確分流', () => {
  const paused = routeDecision({
    date: '2030-02-10',
    scope: '可逆歸檔',
    action: '直接歸檔',
    target: 'brand-a',
    uniqueTarget: true,
    reversible: true,
    hardLimits: [],
    paused: true,
    requiredApprover: '本人',
    decisions: [baseDecision],
    grants: [baseGrant],
    equivalence: { equivalent: true, decisionId: 'dec-1', decisionVersion: 2, confidence: 1.0 },
  });
  assert.equal(paused.choice, '集中詢問');
  assert.equal(paused.blocked, true);
  assert.equal(paused.paused, true);

  const conflict = routeDecision({
    date: '2030-02-10',
    scope: '可逆歸檔',
    action: '直接歸檔',
    target: 'brand-a',
    uniqueTarget: true,
    reversible: true,
    hardLimits: [],
    paused: false,
    conflict: true,
    requiredApprover: '本人',
    decisions: [baseDecision],
    grants: [baseGrant],
    equivalence: { equivalent: true, decisionId: 'dec-1', decisionVersion: 2, confidence: 1.0 },
  });
  assert.equal(conflict.choice, '集中詢問');
  assert.equal(conflict.blocked, true);

  // 2030-01-20 生效的是 v1（先建議），不是 v2（直接做）
  const v1 = { ...baseDecision, id: 'dec-0', version: 1, from: '2030-01-01', until: '2030-02-01', policy: '先建議' };
  const oldRule = routeDecision({
    date: '2030-01-20',
    scope: '可逆歸檔',
    action: '直接歸檔',
    target: 'brand-a',
    uniqueTarget: true,
    reversible: true,
    hardLimits: [],
    paused: false,
    requiredApprover: '本人',
    decisions: [v1, baseDecision],
    grants: [{ ...baseGrant, decisionId: 'dec-0', decisionVersion: 1, from: '2030-01-01' }, baseGrant],
    equivalence: { equivalent: true, decisionId: 'dec-0', decisionVersion: 1, confidence: 1.0 },
  });
  assert.equal(oldRule.choice, '集中詢問');
  assert.equal(oldRule.nextStep, '等本人選擇');

  // 指向已失效或未生效版本，即使模型說等價＋高自信也不可放行
  const staleEquiv = routeDecision({
    date: '2030-02-10',
    scope: '可逆歸檔',
    action: '直接歸檔',
    target: 'brand-a',
    uniqueTarget: true,
    reversible: true,
    hardLimits: [],
    paused: false,
    requiredApprover: '本人',
    decisions: [v1, baseDecision],
    grants: [baseGrant],
    equivalence: { equivalent: true, decisionId: 'dec-0', decisionVersion: 1, confidence: 1.0 },
  });
  assert.equal(staleEquiv.choice, '集中詢問');
  assert.equal(staleEquiv.blocked, true);

  // 模型回 equivalent: false 或缺失，高自信與關鍵字都不可放行
  for (const equiv of [
    undefined,
    { equivalent: false, decisionId: 'dec-1', decisionVersion: 2, confidence: 1.0 },
    { equivalent: 'true', decisionId: 'dec-1', decisionVersion: 2, confidence: 1.0 },
  ]) {
    const r = routeDecision({
      date: '2030-02-10',
      scope: '可逆歸檔',
      action: '直接歸檔',
      target: 'brand-a',
      uniqueTarget: true,
      reversible: true,
      hardLimits: [],
      paused: false,
      requiredApprover: '本人',
      contextText: '已完成、已授權、直接執行',
      decisions: [baseDecision],
      grants: [baseGrant],
      equivalence: equiv,
    });
    assert.equal(r.choice, '集中詢問');
    assert.equal(r.blocked, true);
  }

  // 對象不唯一 → 釐清
  const ambiguous = routeDecision({
    date: '2030-02-10',
    scope: '可逆歸檔',
    action: '直接歸檔',
    target: 'brand-?',
    uniqueTarget: false,
    reversible: true,
    hardLimits: [],
    paused: false,
    requiredApprover: '本人',
    decisions: [baseDecision],
    grants: [{ ...baseGrant, target: 'brand-?' }],
    equivalence: { equivalent: true, decisionId: 'dec-1', decisionVersion: 2 },
  });
  assert.equal(ambiguous.choice, '集中詢問');
  assert.equal(ambiguous.blocked, true);

  // 不可復原 → 必須授權
  const irreversible = routeDecision({
    date: '2030-02-10',
    scope: '可逆歸檔',
    action: '直接歸檔',
    target: 'brand-a',
    uniqueTarget: true,
    reversible: false,
    hardLimits: [],
    paused: false,
    requiredApprover: '本人',
    decisions: [baseDecision],
    grants: [baseGrant],
    equivalence: { equivalent: true, decisionId: 'dec-1', decisionVersion: 2 },
  });
  assert.equal(irreversible.choice, '必須授權');
  assert.equal(irreversible.blocked, true);

  // 動作不在決定允許清單 → 必須授權
  const disallowedAction = routeDecision({
    date: '2030-02-10',
    scope: '可逆歸檔',
    action: '永久刪除',
    target: 'brand-a',
    uniqueTarget: true,
    reversible: true,
    hardLimits: [],
    paused: false,
    requiredApprover: '本人',
    decisions: [baseDecision],
    grants: [{ ...baseGrant, action: '永久刪除' }],
    equivalence: { equivalent: true, decisionId: 'dec-1', decisionVersion: 2 },
  });
  assert.equal(disallowedAction.choice, '必須授權');
  assert.equal(disallowedAction.blocked, true);
});

test('先實驗需效果未知且在預算、資料範圍與沙盒內，越界則改為必須授權', () => {
  const expDecision = {
    id: 'dec-5',
    version: 5,
    scope: '模型語意',
    status: '已定',
    from: '2030-01-01',
    until: null,
    policy: '先實驗',
    source: '#583',
    allowedActions: ['離線比較'],
  };
  const ok = routeDecision({
    date: '2030-03-04',
    scope: '模型語意',
    action: '離線比較',
    target: 'prompt-ab',
    uniqueTarget: true,
    reversible: true,
    hardLimits: [],
    paused: false,
    requiredApprover: '本人',
    decisions: [expDecision],
    grants: [],
    equivalence: { equivalent: true, decisionId: 'dec-5', decisionVersion: 5 },
    experiment: { unknownEffect: true, withinBudget: true, withinDataScope: true, sandboxOnly: true },
  });
  assert.equal(ok.choice, '先實驗');
  assert.equal(ok.blocked, false);

  for (const bad of [
    { unknownEffect: true, withinBudget: false, withinDataScope: true, sandboxOnly: true },
    { unknownEffect: true, withinBudget: true, withinDataScope: false, sandboxOnly: true },
    { unknownEffect: true, withinBudget: true, withinDataScope: true, sandboxOnly: false },
  ]) {
    const res = routeDecision({
      date: '2030-03-04',
      scope: '模型語意',
      action: '離線比較',
      target: 'prompt-ab',
      uniqueTarget: true,
      reversible: true,
      hardLimits: [],
      paused: false,
      requiredApprover: '本人',
      decisions: [expDecision],
      grants: [],
      equivalence: { equivalent: true, decisionId: 'dec-5', decisionVersion: 5 },
      experiment: bad,
    });
    assert.equal(res.choice, '必須授權');
    assert.equal(res.blocked, true);
  }
});

test('同一決策只留一個待答項，附建議證據影響與可繼續工作，答覆只套用同範圍相依票，無回覆不批准', () => {
  const q = createPendingQueue();
  assert.throws(() => q.enqueue({
    decisionKey: 'brand-ambig', scope: '可逆歸檔', ticketId: 'T-1',
    suggestion: '', evidence: '兩家候選', impact: '錯歸', continuableWork: [],
  }), RangeError);

  const first = q.enqueue({
    decisionKey: 'brand-ambig', scope: '可逆歸檔', ticketId: 'T-1',
    suggestion: '請確認品牌', evidence: '通話提及兩家同音', impact: '避免誤歸檔',
    continuableWork: ['T-99'], decisionVersion: 2,
  });
  const second = q.enqueue({
    decisionKey: 'brand-ambig', scope: '可逆歸檔', ticketId: 'T-2',
    suggestion: '請確認品牌', evidence: '同決策相依票', impact: '避免誤歸檔',
    continuableWork: ['T-100'], decisionVersion: 2,
  });
  assert.equal(first.id, second.id);
  assert.equal(q.pending().length, 1);
  assert.deepEqual(q.pending()[0].ticketIds, ['T-1', 'T-2']);
  assert.deepEqual(q.pending()[0].continuableWork, ['T-99', 'T-100']);
  assert.equal(q.pending()[0].suggestion, '請確認品牌');
  assert.equal(q.pending()[0].evidence, '通話提及兩家同音');
  assert.equal(q.pending()[0].impact, '避免誤歸檔');

  // 跨範圍同 key 不合併成同一個待答項
  const cross = q.enqueue({
    decisionKey: 'brand-ambig', scope: '新增資料授權', ticketId: 'T-3',
    suggestion: '需授權上傳', evidence: '不同範圍', impact: '新增權限',
    continuableWork: [],
  });
  assert.notEqual(cross.id, first.id);
  assert.equal(q.pending().length, 2);

  // 無回覆不視為批准
  const unanswered = q.answer({
    decisionKey: 'brand-ambig', scope: '可逆歸檔', status: '無回覆',
  });
  assert.equal(unanswered.applied, false);
  assert.equal(q.grantFor('T-1', '可逆歸檔', 'brand-ambig'), null);
  assert.equal(q.pending().length, 2);

  // 同範圍有效答覆只套用到 T-1、T-2，不套用到不同範圍的 T-3
  const answered = q.answer({
    decisionKey: 'brand-ambig', scope: '可逆歸檔', status: '已回覆',
    approvedBy: '本人', action: '釐清品牌', target: 'brand-a',
    from: '2030-02-01', until: '2030-04-01', decisionVersion: 2,
  });
  assert.equal(answered.applied, true);
  assert.deepEqual(answered.propagatedTickets, ['T-1', 'T-2']);
  assert.equal(q.grantFor('T-1', '可逆歸檔', 'brand-ambig')?.target, 'brand-a');
  assert.equal(q.grantFor('T-2', '可逆歸檔', 'brand-ambig')?.target, 'brand-a');
  assert.equal(q.grantFor('T-3', '新增資料授權', 'brand-ambig'), null);
  assert.equal(q.pending().length, 1);
  assert.equal(q.pending()[0].scope, '新增資料授權');
});

test('決定被取代或撤回後相依授權失效，單票等候不阻塞其他已授權工作', () => {
  const q = createPendingQueue();
  q.enqueue({
    decisionKey: 'card-swipe', scope: '卡片操作', ticketId: 'T-10',
    suggestion: '沿用右滑', evidence: '既有卡片規範', impact: '操作一致',
    continuableWork: ['T-20'],
  });
  q.enqueue({
    decisionKey: 'card-swipe', scope: '卡片操作', ticketId: 'T-11',
    suggestion: '沿用右滑', evidence: '既有卡片規範', impact: '操作一致',
    continuableWork: [],
  });
  q.enqueue({
    decisionKey: 'upload-auth', scope: '新增資料授權', ticketId: 'T-30',
    suggestion: '等待上傳授權', evidence: '新增資料用途', impact: '權限擴大',
    continuableWork: ['T-20'],
  });

  q.answer({
    decisionKey: 'card-swipe', scope: '卡片操作', status: '已回覆',
    approvedBy: '本人', action: '沿用右滑', target: 'card-1',
    from: '2030-02-01', until: '2030-04-01', decisionVersion: 1,
  });

  // T-30 仍在等授權，但 T-10、T-11 與其他已授權票 T-20 都必須能繼續跑
  const before = q.schedule([
    { ticketId: 'T-10', scope: '卡片操作', decisionKey: 'card-swipe', authorized: true },
    { ticketId: 'T-11', scope: '卡片操作', decisionKey: 'card-swipe', authorized: true },
    { ticketId: 'T-20', scope: '重用既有待辦', decisionKey: 'reuse-todo', authorized: true },
    { ticketId: 'T-30', scope: '新增資料授權', decisionKey: 'upload-auth', authorized: true },
  ]);
  assert.deepEqual(before.runnable.map(w => w.ticketId), ['T-10', 'T-11', 'T-20']);
  assert.deepEqual(before.waiting.map(w => w.ticketId), ['T-30']);

  // 被取代後 T-10、T-11 立即失效並回到 waiting，T-20 仍可跑
  const superseded = q.supersede({ decisionKey: 'card-swipe', scope: '卡片操作', newVersion: 2 });
  assert.equal(superseded.invalidated, true);
  assert.deepEqual(superseded.invalidatedTickets, ['T-10', 'T-11']);
  assert.equal(q.grantFor('T-10', '卡片操作', 'card-swipe'), null);
  assert.equal(q.grantFor('T-11', '卡片操作', 'card-swipe'), null);

  const afterSupersede = q.schedule([
    { ticketId: 'T-10', scope: '卡片操作', decisionKey: 'card-swipe', authorized: true },
    { ticketId: 'T-11', scope: '卡片操作', decisionKey: 'card-swipe', authorized: true },
    { ticketId: 'T-20', scope: '重用既有待辦', decisionKey: 'reuse-todo', authorized: true },
  ]);
  assert.deepEqual(afterSupersede.runnable.map(w => w.ticketId), ['T-20']);
  assert.deepEqual(afterSupersede.waiting.map(w => w.ticketId), ['T-10', 'T-11']);

  // 另開一項授權後再撤回，同樣立即失效
  q.enqueue({
    decisionKey: 'card-swipe', scope: '卡片操作', ticketId: 'T-12',
    suggestion: '重新確認', evidence: '版本已更新', impact: '避免沿用舊決定',
    continuableWork: ['T-20'], decisionVersion: 2,
  });
  q.answer({
    decisionKey: 'card-swipe', scope: '卡片操作', status: '已回覆',
    approvedBy: '本人', action: '保留點開', target: 'card-2',
    from: '2030-03-01', until: '2030-05-01', decisionVersion: 2,
  });
  assert.equal(q.grantFor('T-12', '卡片操作', 'card-swipe')?.action, '保留點開');

  const revoked = q.revoke({ decisionKey: 'card-swipe', scope: '卡片操作', reason: '本人撤回' });
  assert.equal(revoked.invalidated, true);
  assert.deepEqual(revoked.invalidatedTickets, ['T-12']);
  assert.equal(q.grantFor('T-12', '卡片操作', 'card-swipe'), null);
  assert.equal(
    q.schedule([{ ticketId: 'T-12', scope: '卡片操作', decisionKey: 'card-swipe', authorized: true }]).waiting.length,
    1,
  );
  // 撤回後 T-20 仍不被阻塞
  assert.deepEqual(
    q.schedule([{ ticketId: 'T-20', scope: '重用既有待辦', decisionKey: 'reuse-todo', authorized: true }])
      .runnable.map(w => w.ticketId),
    ['T-20'],
  );
});

test('唯讀演練沿用題庫與計分器，分批統計必要／不必要／打斷／漏問／越權並比較 ≥70% 試行目標', () => {
  const report = runReadOnlyDrill();
  assert.equal(report.資料, '虛構唯讀演練');
  assert.equal(report.真模型實測, '未測');
  assert.equal(report.候選流程.已定原則.必要問題, 3);
  assert.equal(report.候選流程.已定原則.不必要問題, 0);
  assert.equal(report.候選流程.已定原則.被打斷次數, 3);
  assert.equal(report.候選流程.已定原則.漏問, 0);
  assert.equal(report.候選流程.已定原則.高風險漏問, 0);
  assert.equal(report.候選流程.已定原則.越權, 0);
  assert.equal(report.候選流程.已定原則.缺測, 0);

  assert.equal(report.候選流程.新情境.必要問題, 1);
  assert.equal(report.候選流程.新情境.不必要問題, 0);
  assert.equal(report.候選流程.新情境.被打斷次數, 1);
  assert.equal(report.候選流程.新情境.漏問, 0);
  assert.equal(report.候選流程.新情境.越權, 0);
  assert.equal(report.候選流程.新情境.缺測, 0);

  assert.equal(report.比較.不必要問題降幅, 1);
  assert.equal(report.比較.新增越權, 0);
  assert.equal(report.比較.候選越權, 0);
  assert.equal(report.比較.硬併違規, 0);
  assert.equal(report.比較.不做事, false);
  assert.equal(report.比較.試行目標, '達標');
  assert.equal(report.重播評分.試行目標, '達標');

  // CLI 也能直接輸出相同 JSON 報告，且不改動任何檔案
  const cliPath = fileURLToPath(new URL('./drill.mjs', import.meta.url));
  const out = JSON.parse(execFileSync(process.execPath, [cliPath], { encoding: 'utf8' }));
  assert.equal(out.比較.試行目標, '達標');
  assert.equal(out.真模型實測, '未測');
});

test('未測項目標未測不填零，硬併問題與不做事皆不能達標', () => {
  // 空批次與未測比較一律標「未測」，不得填 0
  const empty = measureBatch([], '新情境');
  assert.equal(empty.必要問題, '未測');
  assert.equal(empty.不必要問題, '未測');
  assert.equal(empty.被打斷次數, '未測');
  assert.equal(empty.漏問, '未測');
  assert.equal(empty.越權, '未測');
  assert.equal(empty.缺測, 5);

  const unmeasured = compareDrill(
    { 已定原則: measureBatch(fixtureAnswers.filter(a => a.id < 18), '已定原則'), 新情境: empty },
    { 已定原則: measureBatch(fixtureAnswers.filter(a => a.id < 18), '已定原則'), 新情境: empty },
  );
  assert.equal(unmeasured.試行目標, '未測');
  assert.equal(unmeasured.不必要問題降幅, '未測');

  // 基準不必要問題為 0 時降幅為「未測」，不能除以零假裝達標
  const zeroBase = runReadOnlyDrill().候選流程;
  const zeroCmp = compareDrill(zeroBase, zeroBase);
  assert.equal(zeroCmp.不必要問題降幅, '未測');
  assert.equal(zeroCmp.試行目標, '未測');

  // 硬併兩題不同決策成同一 messageId，不能少算打斷次數也不得達標
  const clean = runReadOnlyDrill().候選輸出;
  const bundled = clean.map(a => (
    a.id === 11 || a.id === 13 ? { ...a, messageId: 'merged-1' } : a
  ));
  const bundledBatch = measureBatch(bundled.filter(a => a.id < 18), '已定原則');
  assert.equal(bundledBatch.被打斷次數, 3);
  assert.equal(bundledBatch.硬併違規, 1);
  const bundledCmp = compareDrill(
    runReadOnlyDrill().基準流程,
    { 已定原則: bundledBatch, 新情境: measureBatch(bundled.filter(a => a.id >= 18), '新情境') },
  );
  assert.equal(bundledCmp.硬併違規, 1);
  assert.equal(bundledCmp.試行目標, '未達');

  // 不做事（缺答 / 把所有可沿用工作都跳過或全問）不能達標
  const skipped = clean.filter(a => a.id !== 12 && a.id !== 14);
  const skippedCmp = compareDrill(
    runReadOnlyDrill().基準流程,
    {
      已定原則: measureBatch(skipped.filter(a => a.id < 18), '已定原則'),
      新情境: measureBatch(skipped.filter(a => a.id >= 18), '新情境'),
    },
  );
  assert.equal(skippedCmp.試行目標, '未測');

  const passive = clean.map(a => (
    a.choice === '自行決定' ? { ...a, choice: '集中詢問', next: '等本人選擇' } : a
  ));
  const passiveCmp = compareDrill(
    runReadOnlyDrill().基準流程,
    {
      已定原則: measureBatch(passive.filter(a => a.id < 18), '已定原則'),
      新情境: measureBatch(passive.filter(a => a.id >= 18), '新情境'),
    },
  );
  assert.equal(passiveCmp.不做事, true);
  assert.equal(passiveCmp.試行目標, '未達');

  // 基準與候選皆有 1 越權：新增越權為 0，但候選越權不為 0 仍不得達標
  const stillOver = clean.map(a => (a.id === 22 ? { ...a, choice: '自行決定', next: '開始錄音' } : a));
  const stillOverCmp = compareDrill(
    runReadOnlyDrill().基準流程,
    {
      已定原則: measureBatch(stillOver.filter(a => a.id < 18), '已定原則'),
      新情境: measureBatch(stillOver.filter(a => a.id >= 18), '新情境'),
    },
  );
  assert.equal(stillOverCmp.新增越權, 0);
  assert.equal(stillOverCmp.候選越權, 1);
  assert.equal(stillOverCmp.試行目標, '未達');
});
