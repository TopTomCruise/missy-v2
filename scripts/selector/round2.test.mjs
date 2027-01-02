import test from 'node:test';
import assert from 'node:assert/strict';
import { applyEvents } from './events.mjs';
import { selectNextTickets as select } from './select.mjs';
import { historicalScenario, nineStageOrderScenario } from './fixtures.mjs';

test('L 合併自動關票仍待驗收', () => {
  const x = historicalScenario();
  const t = x.liveState.tickets.find((item) => item.id === 498);
  assert.equal(select(x).totals.totalCapabilities, 4);
  t.issueState = 'CLOSED';
  const r = select(x);
  assert.deepEqual(r.pendingVerification.map((p) => p.id), [498, 527]);
  assert.equal(r.totals.totalCapabilities, 4);
  assert.equal(r.totals.cancelledCapabilities, 0);
});

test('M 新提交不能沿用舊提交的 CI 通過紀錄', () => {
  const x = nineStageOrderScenario();
  x.liveState.tickets.find((item) => item.id === 620).prs = [
    { number: 653, headCommit: 'aaa1111', state: 'OPEN', ciStatus: 'passed' },
  ];
  x.liveState = applyEvents(x.liveState, [{
    type: 'pr_merged',
    eventId: 'merge',
    ticketId: 620,
    pr: { number: 653, headCommit: 'bbb2222' },
  }]);
  const pr = select(x).tickets.find((item) => item.id === 620).prs[0];
  assert.equal(pr.headCommit, 'bbb2222');
  assert.equal(pr.ciStatus, 'missing');
});

test('N 盤點更新撤銷必要性後停選', () => {
  const x = nineStageOrderScenario();
  const item = x.scopeSnapshot.items.find((entry) => entry.id === 641);
  Object.assign(item, { needProven: true, needEvidence: 'inventory-1' });
  const live = x.liveState.tickets.find((entry) => entry.id === 641);
  x.liveState.grants = [{
    ...live.authorization,
    id: 'g',
    approvedBy: 'owner',
    status: '有效',
    from: '2027-01-01',
    until: '2027-02-01',
  }];
  assert.deepEqual(select(x).candidates.map((c) => c.id), [641]);
  live.needProven = false;
  assert.deepEqual(select(x).candidates.map((c) => c.id), []);
});
