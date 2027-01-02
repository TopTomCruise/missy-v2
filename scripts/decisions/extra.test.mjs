import test from 'node:test'
import assert from 'node:assert/strict'
import {createPendingQueue} from './queue.mjs'
const a={decisionKey:'u',scope:'附件',ticketId:'A',decisionVersion:1,
 suggestion:'等確認',evidence:'新用途',impact:'上傳',continuableWork:[]}
const reply={...a,status:'已回覆',approvedBy:'本人',action:'上傳',target:'a',from:'2030-01-01'}
test('同票改版後不得排入舊工作',()=>{
 const q=createPendingQueue()
 q.enqueue(a)
 q.answer(reply)
 q.supersede({...a,newVersion:2})
 q.enqueue({...a,decisionVersion:2})
 q.answer({...reply,decisionVersion:2,target:'b'})
 assert.equal(q.schedule([{...a,authorized:true}]).runnable.length,0)
})
test('同版本新增相依票不應移除原票的授權',()=>{
 const q=createPendingQueue()
 q.enqueue(a)
 q.answer(reply)
 q.enqueue({...a,ticketId:'B'})
 assert.ok(q.grantFor('A','附件','u'))
})
test('已取代版本重送後不能再用舊回覆核准',()=>{
 const q=createPendingQueue()
 q.enqueue(a)
 q.answer(reply)
 q.supersede({...a,newVersion:2})
 try {q.enqueue(a)} catch(e){assert.ok(e instanceof RangeError)}
 assert.equal(q.answer(reply).applied,false)
})
test('答覆缺版本不能自動升版',()=>{
 const q=createPendingQueue()
 q.enqueue(a)
 q.supersede({...a,newVersion:2})
 q.enqueue({...a,decisionVersion:2})
 const {decisionVersion,...unversioned}=reply
 assert.equal(q.answer(unversioned).applied,false)
})
