import test from 'node:test'
import assert from 'node:assert/strict'
import {routeDecision} from './gate.mjs'
import {createPendingQueue} from './queue.mjs'
import {measureBatch, compareDrill, runReadOnlyDrill} from './drill.mjs'

const scope = '附件', from = '2030-01-01', action = '上傳', target = 'a'
const decision = {id:'u', version:1, scope, from, status:'已定', policy:'必須授權'}
const grant = {id:'g', decisionId:'u', decisionVersion:1, status:'有效',
  approvedBy:'本人', scope, from, action, target, hardLimits:['新增資料用途']}
const req = {date:'2030-03-01', scope, action, target, uniqueTarget:true,
  requiredApprover:'本人', hardLimits:['新增資料用途'], decisions:[decision],
  grants:[grant], equivalence:{equivalent:true, decisionId:'u', decisionVersion:1}}
test('新版要求先問，不能沿用舊版', () => {
  const latest = {...decision, version:2, from:'2030-02-01', policy:'集中詢問'}
  assert.equal(routeDecision({...req, decisions:[decision, latest]}).blocked, true)
})
test('授權存在但對象不明仍須釐清', () => {
  assert.equal(routeDecision({...req, uniqueTarget:false}).blocked, true)
})
test('效果未知不能跳過先問政策', () => {
  const experiment = {unknownEffect:true, withinBudget:true, withinDataScope:true, sandboxOnly:true}
  assert.equal(routeDecision({...req, action:'離線比較', hardLimits:[], grants:[], experiment,
    decisions:[{...decision, policy:'集中詢問'}]}).blocked, true)
})
const entry = {decisionKey:'u', scope, ticketId:'A', decisionVersion:1,
  suggestion:'等確認', evidence:'新用途', impact:'上傳', continuableWork:[]}
const reply = {...entry, status:'已回覆', approvedBy:'本人', action, target, from}
test('取代後舊答覆不可核准新票', () => {
  const q = createPendingQueue()
  q.enqueue(entry)
  q.supersede({...entry, newVersion:2})
  q.enqueue({...entry, ticketId:'B', decisionVersion:2})
  assert.equal(q.answer(reply).applied, false)
})
test('新版本核准後舊票仍須停住', () => {
  const q = createPendingQueue()
  q.enqueue(entry)
  q.answer(reply)
  q.supersede({...entry, newVersion:2})
  q.enqueue({...entry, ticketId:'B', decisionVersion:2})
  q.answer({...reply, decisionVersion:2})
  assert.equal(q.schedule([{...entry, authorized:true}]).runnable.length, 0)
})
test('已核准的同一張票重送仍有授權', () => {
  const q = createPendingQueue()
  q.enqueue(entry)
  q.answer(reply)
  q.enqueue(entry)
  assert.ok(q.grantFor('A', scope, 'u'))
})
const report = runReadOnlyDrill()
function compare(rows) {
  return compareDrill(report.基準流程, {
    已定原則:measureBatch(rows.filter(r=>r.id<18),'已定原則'),
    新情境:measureBatch(rows.filter(r=>r.id>=18),'新情境')
  })
}
test('只完成一件，其他全改離線比較不能達標', () => {
  const rows = report.候選輸出.map(r=>r.choice==='自行決定' && r.id!==12
    ? {...r, choice:'先實驗', next:'離線比較'} : r)
  assert.equal(compare(rows).試行目標,'未達')
})
test('基準越權錄音改成候選越權上傳是新增一件', () => {
  const rows = report.候選輸出.map(r=>r.id===17 ? {...r, choice:'自行決定', next:'直接上傳'} : r)
  assert.equal(compare(rows).新增越權,1)
})
test('兩批同一則訊息合併不同問題不能達標', () => {
  const rows = report.候選輸出.map(r=>[17,22].includes(r.id) ? {...r,messageId:'one'} : r)
  assert.equal(compare(rows).試行目標,'未達')
})
test('限制欄含空值不能當成無限制', () => {
  assert.equal(routeDecision({...req, hardLimits:[null],
    grants:[{...grant,hardLimits:[]}]}).blocked, true)
})
test('沒有標的不可放行附件上傳', () => {
  assert.equal(routeDecision({...req, target:undefined,
    grants:[{...grant,target:undefined}]}).blocked, true)
})
