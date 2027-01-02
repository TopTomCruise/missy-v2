import test from 'node:test';
import assert from 'node:assert/strict';
import {selectNextTickets as select} from './select.mjs';
import {applyEvents} from './events.mjs';
import {historicalScenario, nineStageOrderScenario} from './fixtures.mjs';

function plan(id = 620) {
  const x = nineStageOrderScenario();
  const t = x.liveState.tickets.find(t => t.id === id);
  x.liveState.grants = [{...t.authorization, id:'g', status:'有效',
    approvedBy:'owner', from:'2027-01-01', until:'2027-01-03'}];
  return {x,t};
}
const ids = x => select(x).candidates.map(c => c.id);

test('A 跨票授權', () => {
  const {x,t} = plan();
  x.liveState.tickets.find(r => r.id === 640).authorization = {...t.authorization};
  assert.deepEqual(ids(x), [620]);
});
test('B 隔日重選', () => {
  const {x} = plan();
  assert.deepEqual(ids(x), [620]);
  x.liveState = applyEvents(x.liveState, [{eventId:'e', type:'ticket_accepted',
    ticketId:640, at:'2027-01-04T10:00:00Z'}]);
  assert.deepEqual(ids(x), []);
});
test('C 取消後合併', () => {
  const {x} = plan();
  const pr = {number:653, headCommit:'aaa1111'};
  x.liveState = applyEvents(x.liveState, ['ci_cancelled','pr_merged'].map(type =>
    ({type,eventId:type,ticketId:620,pr})));
  assert.equal(select(x).tickets.find(t => t.id === 620).prs[0].ciStatus,'cancelled');
});
test('D 執行中缺姓名', () => {
  const {x,t} = plan();
  t.executionState = 'in_progress';
  assert.deepEqual(ids(x), []);
});
test('E 取消票', () => {
  const {x,t} = plan();
  t.issueState = 'CLOSED';
  t.acceptance = 'cancelled';
  assert.deepEqual(ids(x), []);
});
test('F 已驗收仍開票', () => {
  const x = historicalScenario();
  x.liveState.tickets.find(t => t.id === 498).acceptance = 'accepted';
  assert.deepEqual(select(x).pendingVerification.map(t => t.id), [498,527]);
});
test('G 缺旅程定義', () => {
  const {x} = plan(645);
  delete x.scopeSnapshot.items.find(t => t.id === 645).requiredJourneys;
  assert.deepEqual(ids(x), []);
});
test('H 未證實必要', () => {
  const {x} = plan(641);
  assert.deepEqual(ids(x), []);
});
test('I 已取消的基準能力', () => {
  const {x} = plan();
  const baseline = select(x).totals.baselineTotalCapabilities;
  x.scopeSnapshot.scopeChanges.cancelled.push({...x.scopeSnapshot.items[0]});
  assert.equal(select(x).totals.baselineTotalCapabilities, baseline);
});
test('J 分批重演撤回', () => {
  const {x} = plan();
  x.liveState.pendingDecisions = [{decisionKey:'d620',scope:'dev-dispatch',ticketId:620}];
  const revoked = applyEvents(x.liveState, [{eventId:'r', type:'grant_revoked',
    decisionKey:'d620',scope:'dev-dispatch'}]);
  assert.equal(revoked.pendingDecisionCount,0);
  assert.equal(applyEvents(revoked, []).pendingDecisionCount,0);
});
test('K 合併的 PR 有已關閉的舊版', () => {
  const {x,t} = plan();
  t.prs = [{number:1,state:'CLOSED',ciStatus:'passed'},
           {number:2,state:'MERGED',ciStatus:'passed'}];
  assert.deepEqual(ids(x), []);
});
