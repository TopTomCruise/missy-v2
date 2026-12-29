#!/usr/bin/env node
// 重跑：node design/industry-deal-458/check.mjs
// 檢查三種產業商機頁的資料是否自洽：同一件事的推進／判斷答案一致、日期順序正確、待辦接著目前階段。
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const HTML_PATH = path.join(HERE, 'index.html');
const html = fs.readFileSync(HTML_PATH, 'utf8');

const TODAY = { y: 2026, m: 12, d: 29 };
const TODAY_UTC = new Date(Date.UTC(TODAY.y, TODAY.m - 1, TODAY.d));
const WD = '日一二三四五六';

function loadModel(source) {
  // 公開模型：優先讀 index.html 內的 model-script；舊版沒有時退回解析 DATA 常值。
  const tagged = source.match(/<script[^>]*id=["']model-script["'][^>]*>([\s\S]*?)<\/script>/);
  let code;
  if (tagged) {
    code = tagged[1];
  } else {
    const start = source.indexOf('const DATA = ');
    if (start < 0) throw new Error('找不到 DATA');
    const braceStart = source.indexOf('{', start);
    let depth = 0, quote = null, escaped = false, end = -1;
    for (let i = braceStart; i < source.length; i++) {
      const ch = source[i];
      if (quote) {
        if (escaped) escaped = false;
        else if (ch === '\\') escaped = true;
        else if (ch === quote) quote = null;
        continue;
      }
      if (ch === "'" || ch === '"' || ch === '`') { quote = ch; continue; }
      if (ch === '{') depth++;
      else if (ch === '}') { depth--; if (depth === 0) { end = i + 1; break; } }
    }
    if (end < 0) throw new Error('無法解析 DATA');
    code = `${source.slice(start, end)};\nconst clone = o => JSON.parse(JSON.stringify(o));\nfunction judgmentFor(d, entries) { return JSON.parse(JSON.stringify(d.judgment.questions)); }`;
  }
  const context = { console };
  vm.createContext(context);
  vm.runInContext(code + '\n;globalThis.__MODEL = { DATA, judgmentFor, clone };', context);
  return context.__MODEL;
}

const { DATA, judgmentFor, clone } = loadModel(html);
const failures = [];
const fail = (id, msg) => failures.push(`${id}: ${msg}`);
const ok = (cond, id, msg) => { if (!cond) fail(id, msg); };

function expectedWeekday(date) {
  return WD[date.getUTCDay()];
}
function makeDate(y, m, d) {
  const dt = new Date(Date.UTC(y, m - 1, d));
  if (dt.getUTCFullYear() !== y || dt.getUTCMonth() !== m - 1 || dt.getUTCDate() !== d) return null;
  return dt;
}
function yearFor(month) {
  return month >= 11 ? TODAY.y : TODAY.y + 1;
}
function parseTwDate(text, id) {
  if (typeof text !== 'string') return null;
  const m = text.match(/(\d{1,2})月(\d{1,2})日(?:（([日一二三四五六])）)?/);
  if (!m) { fail(id, `無法解析日期「${text}」`); return null; }
  const month = Number(m[1]), day = Number(m[2]);
  const y = yearFor(month);
  const dt = makeDate(y, month, day);
  if (!dt) { fail(id, `不存在的日期「${text}」`); return null; }
  if (m[3] && m[3] !== expectedWeekday(dt)) fail(id, `星期寫錯「${text}」應為（${expectedWeekday(dt)}）`);
  return dt;
}
function parseSlashDate(text, id) {
  if (typeof text !== 'string') return null;
  const m = text.match(/^(\d{1,2})\/(\d{1,2})$/);
  if (!m) { fail(id, `無法解析日期「${text}」`); return null; }
  const month = Number(m[1]), day = Number(m[2]);
  const dt = makeDate(yearFor(month), month, day);
  if (!dt) fail(id, `不存在的日期「${text}」`);
  return dt;
}
function parseIsoDate(text, id) {
  if (typeof text !== 'string') return null;
  const m = text.match(/^(\d{4})-(\d{2})-(\d{2})$/);
  if (!m) { fail(id, `無法解析日期「${text}」`); return null; }
  const dt = makeDate(Number(m[1]), Number(m[2]), Number(m[3]));
  if (!dt) fail(id, `不存在的日期「${text}」`);
  return dt;
}
const dayMs = 86400000;
const within = (dt, start, end) => (!start || dt >= start) && (!end || dt <= end);

function itemDoneInEntries(d, entries, itemId) {
  const item = d.items.find(x => x.id === itemId);
  if (!item) return false;
  if (item.kind === 'meeting') return true;
  const e = entries && entries[itemId];
  if (!e) return false;
  if (item.kind === 'action') return e.done === true;
  if (item.kind === 'term') {
    const v = e.value;
    if (!v) return false;
    if (v.type === 'TEXT') return String(v.text || '').trim().length > 0;
    if (v.type === 'DATE') return Boolean(v.date);
    if (v.type === 'PAYMENT_TERMS') return Boolean(v.option);
    if (v.type === 'PAYMENT_METHOD') return Boolean(v.method);
  }
  return false;
}
function setLinkedItems(entries, d, itemIds, done) {
  for (const id of itemIds) {
    const item = d.items.find(x => x.id === id);
    if (!item) continue;
    if (item.kind === 'meeting') continue;
    if (item.kind === 'action') {
      const e = entries[id] || {};
      e.done = done;
      if (done) e.doneAt = '12月29日（二）';
      entries[id] = e;
    } else if (item.kind === 'term') {
      if (done) {
        const cur = entries[id] && entries[id].value;
        if (!cur) {
          const val = item.term === 'DATE' ? { type: 'DATE', date: '2026-12-30' }
            : item.term === 'PAYMENT_TERMS' ? { type: 'PAYMENT_TERMS', option: 'prepaid', days: '', other: '' }
            : item.term === 'PAYMENT_METHOD' ? { type: 'PAYMENT_METHOD', method: 'bank' }
            : { type: 'TEXT', text: '6 萬以內' };
          entries[id] = { value: val };
        }
      } else {
        if (entries[id]) delete entries[id].value;
      }
    }
  }
}

// 推進項目與判斷問題講同一件事時的對照（規格，獨立於畫面實作）。
// mode=all 表示列表中的項目全部完成才算同一件事完成。
const LINKS = {
  sales: [],
  gpu: [
    { q: 'g1', name: '現在怎麼用、何時到期', items: ['gpu_current_setup', 'gpu_contract_end'], mode: 'all' },
    { q: 'g3', name: '預算誰核', items: ['gpu_approver', 'gpu_approval_reply'], mode: 'all' },
    { q: 'g5', name: '採購與資安要過什麼', items: ['gpu_legal_security'], mode: 'all' }
  ],
  life: [
    { q: 'l1', name: '家庭與責任', items: ['life_dependents', 'life_mortgage'], mode: 'all' },
    { q: 'l2', name: '現有保障與缺口', items: ['life_review_policy'], mode: 'all' },
    { q: 'l3', name: '預算', items: ['life_budget'], mode: 'all' },
    { q: 'l4', name: '誰繳、誰簽、誰受益', items: ['life_who_pays'], mode: 'all' },
    { q: 'l5', name: '健康狀況', items: ['life_health_disclosure'], mode: 'all' }
  ]
};
const DOCUMENTED = new Set(['confirmed', 'evidence', 'manual']);

for (const [id, d] of Object.entries(DATA)) {
  const todayStr = `${TODAY.y}-${String(TODAY.m).padStart(2, '0')}-${String(TODAY.d).padStart(2, '0')}`;
  const stages = d.stages;

  // ---- 全部文字裡的「M月D日（週）」星期檢查 ----
  const allText = JSON.stringify(d);
  for (const m of allText.matchAll(/(\d{1,2})月(\d{1,2})日（([日一二三四五六])）/g)) {
    const dt = makeDate(yearFor(Number(m[1])), Number(m[1]), Number(m[2]));
    if (!dt) fail(id, `不存在的日期「${m[0]}」`);
    else if (m[3] !== expectedWeekday(dt)) fail(id, `星期寫錯「${m[0]}」應為（${expectedWeekday(dt)}）`);
  }
  // ISO 日期本身有效
  for (const m of allText.matchAll(/\d{4}-\d{2}-\d{2}/g)) parseIsoDate(m[0], id);

  // ---- 階段紀錄順序 ----
  const chrono = [...d.initialHistory].reverse();
  let prevIdx = 0;
  let prevDate = null;
  const entered = new Map();
  chrono.forEach((h, i) => {
    const dt = parseSlashDate(h.date, id);
    ok(dt, id, `階段紀錄日期格式「${h.date}」`);
    if (dt && prevDate) ok(dt >= prevDate, id, `階段紀錄日期倒序：${h.date}`);
    if (dt) prevDate = dt;
    const from = stages.indexOf(h.from);
    const to = stages.indexOf(h.to);
    if (from !== prevIdx) fail(id, `階段紀錄 ${h.date} 從「${h.from}」接不上前一階`);
    if (to !== from + 1) fail(id, `階段紀錄 ${h.date} 應往下一階，卻是「${h.to}」`);
    if (dt && to >= 0) entered.set(to, dt);
    prevIdx = to;
  });
  ok(prevIdx === d.initialStage, id, `最後階段紀錄「${stages[prevIdx]}」與目前階段「${stages[d.initialStage]}」不同`);

  const exited = new Map();
  for (let i = 0; i <= d.initialStage; i++) {
    if (i < d.initialStage) exited.set(i, entered.get(i + 1));
    else exited.set(i, TODAY_UTC);
  }
  const stageWindow = idx => ({ start: idx === 0 ? null : entered.get(idx), end: exited.get(idx) });

  // ---- 目前階段留 1～2 項未完成 ----
  const currentItems = d.items.filter(it => it.stage === d.initialStage && it.kind !== 'meddic');
  const unfinished = currentItems.filter(it => !itemDoneInEntries(d, d.initialEntries, it.id));
  ok(unfinished.length >= 1 && unfinished.length <= 2, id,
    `起始階段「${stages[d.initialStage]}」應留 1～2 項未完成，現在未完成 ${unfinished.length} 項（共 ${currentItems.length} 項）`);

  // ---- 初始填寫的項目：不可填未來階段；完成日要在該階段期間內 ----
  for (const [itemId, entry] of Object.entries(d.initialEntries)) {
    const item = d.items.find(x => x.id === itemId);
    if (!item) { fail(id, `initialEntries 有未知項目 ${itemId}`); continue; }
    if (item.stage > d.initialStage) fail(id, `「${item.label}」屬未來階段，初始狀態不應先填`);
    if (item.kind === 'action' && entry.done === true) {
      const dt = parseTwDate(entry.doneAt, id);
      const w = stageWindow(item.stage);
      if (dt) ok(within(dt, w.start, w.end), id,
        `「${item.label}」完成日 ${entry.doneAt} 不在階段「${stages[item.stage]}」期間內`);
    }
    if (item.kind === 'term' && entry.value && entry.value.type === 'DATE') {
      const dt = parseIsoDate(entry.value.date, id);
      if (dt && dt <= TODAY_UTC) {
        const w = stageWindow(item.stage);
        ok(within(dt, w.start, w.end), id,
          `「${item.label}」日期 ${entry.value.date} 不在階段「${stages[item.stage]}」期間內`);
      }
    }
  }

  // ---- 判斷問題來源日期 <= 今天；連動問題的來源不可晚於該階段結束 ----
  for (const q of d.judgment.questions) {
    for (const src of q.sources || []) {
      if (!src.date) continue;
      const dt = parseTwDate(src.date, id);
      if (!dt) continue;
      ok(dt <= TODAY_UTC, id, `判斷「${q.name}」來源日期 ${src.date} 晚於今天`);
      const link = (LINKS[id] || []).find(l => l.q === q.key);
      if (link) {
        const maxStage = Math.max(...link.items.map(itemId => d.items.find(x => x.id === itemId).stage));
        const w = stageWindow(maxStage);
        if (w.end) ok(dt <= w.end, id, `判斷「${q.name}」來源日期 ${src.date} 晚於所屬階段結束`);
      }
    }
  }

  // ---- 往來日期：需有階段、遞增、不晚於今天、落在該階段期間 ----
  let prevTl = null;
  const timelineDates = new Set();
  for (const t of d.timeline) {
    const dt = parseSlashDate(t.date, id);
    if (!dt) continue;
    ok(dt <= TODAY_UTC, id, `往來 ${t.date} 晚於今天`);
    if (prevTl) ok(dt >= prevTl, id, `往來日期倒序：${t.date}`);
    prevTl = dt;
    ok(typeof t.stage === 'number', id, `往來「${t.title}」缺少所屬階段`);
    if (typeof t.stage === 'number') {
      const w = stageWindow(t.stage);
      ok(within(dt, w.start, w.end), id, `往來「${t.title}」${t.date} 不在階段「${stages[t.stage]}」期間內`);
    }
    timelineDates.add(dt.getTime());
  }

  // ---- 事實來源日期：不晚於今天，且對得上往來 ----
  for (const f of d.facts) {
    const m = f.meta.match(/(\d{1,2})月(\d{1,2})日（([日一二三四五六])）/);
    if (!m) { fail(id, `事實「${f.text}」來源日期無法解析`); continue; }
    const dt = makeDate(yearFor(Number(m[1])), Number(m[1]), Number(m[2]));
    if (dt) {
      ok(dt <= TODAY_UTC, id, `事實「${f.text}」來源日期晚於今天`);
      ok(timelineDates.has(dt.getTime()), id, `事實「${f.text}」來源 ${m[1]}/${m[2]} 不在往來裡`);
    }
  }

  // ---- 待辦：要有階段、不可落後目前階段、至少一項屬於目前階段、到期日遞增且不早於今天 ----
  ok(Array.isArray(d.todos) && d.todos.length > 0, id, '沒有待辦');
  let prevDue = null;
  let hasCurrentTodo = false;
  for (const todo of d.todos) {
    const due = parseTwDate(todo.due, id);
    if (due) {
      ok(due >= TODAY_UTC, id, `待辦「${todo.text}」到期日 ${todo.due} 早於今天`);
      if (prevDue) ok(due >= prevDue, id, `待辦到期日倒序：「${todo.text}」`);
      prevDue = due;
    }
    ok(typeof todo.stage === 'number', id, `待辦「${todo.text}」缺少階段`);
    if (typeof todo.stage === 'number') {
      ok(todo.stage >= d.initialStage, id, `待辦「${todo.text}」落在目前階段之前（階段 ${todo.stage} < ${d.initialStage}）`);
      if (todo.stage === d.initialStage) hasCurrentTodo = true;
    }
  }
  ok(hasCurrentTodo, id, '待辦沒有任何一項接著目前階段');

  // ---- 預期成交日 & Missy 自動更新 ----
  const closeDate = parseTwDate(d.expectedClose.date, id);
  if (closeDate) ok(closeDate >= TODAY_UTC, id, `預期成交日 ${d.expectedClose.date} 早於今天`);
  const autoDate = parseTwDate(d.auto.source, id);
  if (autoDate) {
    ok(autoDate.getTime() === TODAY_UTC.getTime(), id, `Missy 更新來源日 ${d.auto.source} 不是今天`);
    const lastHist = prevDate;
    if (lastHist) ok(autoDate >= lastHist, id, 'Missy 更新日期早於最後一次階段紀錄');
    if (prevTl) ok(autoDate >= prevTl, id, 'Missy 更新日期早於最後一筆往來');
  }
  ok(d.auto.target === d.initialStage + 1, id, `Missy 更新目標階段應是目前下一階，卻是「${stages[d.auto.target]}」`);
  ok(Array.isArray(d.auto.keywords) && d.auto.keywords.length > 0, id, 'Missy 更新缺少判斷關鍵字');

  // ---- 判斷問題與推進項目：初始狀態一致 + 切換後一起變 ----
  for (const link of LINKS[id] || []) {
    const q = d.judgment.questions.find(x => x.key === link.q);
    if (!q) { fail(id, `找不到判斷問題 ${link.q}`); continue; }
    const states = link.items.map(itemId => itemDoneInEntries(d, d.initialEntries, itemId));
    const allDone = link.mode === 'all' ? states.every(Boolean) : states.some(Boolean);
    const documented = DOCUMENTED.has(q.state);
    if (allDone && !documented) fail(id, `「${q.name}」推進項目已完成，判斷問題卻還是「${q.state}」`);
    if (!allDone && documented) fail(id, `「${q.name}」推進項目未完成，判斷問題卻已是「${q.state}」`);
    if (documented) ok((q.sources || []).length > 0, id, `「${q.name}」已確認但沒有來源`);

    // 模擬把同一件事完成／取消，檢查畫面使用的 judgmentFor 會兩邊一起變。
    const entriesDone = clone(d.initialEntries);
    setLinkedItems(entriesDone, d, link.items, true);
    const qDone = judgmentFor(d, entriesDone).find(x => x.key === link.q);
    ok(qDone && DOCUMENTED.has(qDone.state), id, `把「${q.name}」推進項目打勾後，判斷問題沒有變成有依據`);
    const entriesUndone = clone(d.initialEntries);
    setLinkedItems(entriesUndone, d, link.items, false);
    const qUndone = judgmentFor(d, entriesUndone).find(x => x.key === link.q);
    ok(qUndone && !DOCUMENTED.has(qUndone.state), id, `把「${q.name}」推進項目取消後，判斷問題仍有依據`);
  }
}

// ---- GPU：核價人要同一人 ----
if (DATA.gpu) {
  const gpuText = JSON.stringify(DATA.gpu);
  if (gpuText.includes('財務長')) fail('gpu', '核價人前後不一致：仍出現「財務長」，應統一為「財務部陳協理」');
  const approver = DATA.gpu.initialEntries.gpu_approver?.value?.text || '';
  if (!approver.includes('陳協理')) fail('gpu', '「誰核價」沒有填財務部陳協理');
  const g3 = DATA.gpu.judgment.questions.find(q => q.key === 'g3');
  if (!JSON.stringify(g3).includes('陳協理')) fail('gpu', '判斷問題「預算誰核」沒有寫財務部陳協理');
  if (!DATA.gpu.todos.some(t => t.text.includes('陳協理'))) fail('gpu', '待辦沒有跟著追財務部陳協理');
}

if (failures.length) {
  console.error(`FAIL ${failures.length} 項`);
  for (const f of failures) console.error('  - ' + f);
  process.exit(1);
}
console.log(`OK ${Object.keys(DATA).length} 種產業資料一致、日期順序正確`);
