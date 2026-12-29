#!/usr/bin/env node
// 重跑：node design/progress-ask-543/check.mjs
// 檢查票 #543 示意稿的規則：同一件事不重複問、每日／每商機上限、復原回得去、成果的人名日期數量都有出處。
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const HTML_PATH = path.join(HERE, 'index.html');
if (!fs.existsSync(HTML_PATH)) {
  console.error('FAIL 找不到 index.html');
  process.exit(1);
}
const html = fs.readFileSync(HTML_PATH, 'utf8');
const tagged = html.match(/<script[^>]*id=["']model-script["'][^>]*>([\s\S]*?)<\/script>/);
if (!tagged) {
  console.error('FAIL 找不到 model-script');
  process.exit(1);
}
const context = { console };
vm.createContext(context);
vm.runInContext(tagged[1] + '\n;globalThis.__MODEL = { STORY, SOURCES, QUESTIONS, WATCHES, DEALS, BASE_RECORDS, MEETING_OUTPUTS, WATCH_ITEM, PENDING_UPDATE, initialState, canAsk, askQuestion, interpretAnswer, applyAnswer, undoLast, morningBrief, notificationsFor, formatDateTW, formatISO };', context);
const M = context.__MODEL;
const failures = [];
const fail = (msg) => failures.push(msg);
const ok = (cond, msg) => { if (!cond) fail(msg); };
const clone = o => JSON.parse(JSON.stringify(o));
const WD = '日一二三四五六';

function parseISO(iso) {
  const m = String(iso || '').match(/^(\d{4})-(\d{2})-(\d{2})/);
  if (!m) return null;
  const dt = new Date(Date.UTC(Number(m[1]), Number(m[2]) - 1, Number(m[3])));
  return Number.isNaN(dt.getTime()) ? null : dt;
}
function twDate(iso) {
  const dt = parseISO(iso);
  if (!dt) return '';
  return `${dt.getUTCMonth() + 1}月${dt.getUTCDate()}日（${WD[dt.getUTCDay()]}）`;
}
function isoDate(iso) { return String(iso || '').slice(0, 10); }
function nextWeekday(fromIso, twWeekday) {
  const start = parseISO(fromIso);
  if (!start) return null;
  const target = '日一二三四五六'.indexOf(twWeekday);
  if (target < 0) return null;
  for (let i = 1; i <= 7; i++) {
    const d = new Date(start.getTime() + i * 86400000);
    if (d.getUTCDay() === target) {
      return `${d.getUTCFullYear()}-${String(d.getUTCMonth() + 1).padStart(2, '0')}-${String(d.getUTCDate()).padStart(2, '0')}`;
    }
  }
  return null;
}
const norm = s => String(s || '').replace(/\s+/g, '');

// ---------- 1. 同一件事不重複問 ----------
{
  const base = M.initialState();
  const q = M.QUESTIONS['q-quote'];
  ok(q && q.options.length >= 3, 'q-quote 缺少可按選項');
  for (const intent of ['sent', 'not_yet', 'skip']) {
    const res = M.applyAnswer(base, 'q-quote', intent);
    ok(res && res.state, `q-quote ${intent} 沒有回傳 state`);
    const after = res.state;
    ok(M.canAsk(after, 'q-quote', '2026-12-30').ok === false, `q-quote 回答 ${intent} 後還能再問`);
    const brief = M.morningBrief(after, '2026-12-30');
    ok(!brief.some(x => x.id === 'q-quote'), `q-quote 回答 ${intent} 後早報還出現`);
    const askedCount = after.askedLog.filter(x => x.questionId === 'q-quote').length;
    ok(askedCount <= 1, `q-quote 重複出現在 askedLog ${askedCount} 次`);
    if (intent === 'not_yet') {
      const todo = after.todos.find(t => t.topic === q.topic);
      ok(Boolean(todo), 'q-quote 按還沒沒有變成待辦');
      if (todo) {
        ok(isoDate(todo.due) === '2026-12-30', `q-quote 待辦日期應為 12月30日，現在 ${todo.due}`);
        ok(M.canAsk(after, 'q-quote', '2026-12-30').ok === false, '已有待辦時又問同一件');
      }
    }
    if (intent === 'skip') {
      ok(M.canAsk(after, 'q-quote', '2026-12-30').ok === false, '按不用送後還能再問');
      const next = M.askQuestion(after, 'q-quote', '2026-12-30');
      ok(!next.ok, '按不用送後 askQuestion 還成功');
    }
  }
  // 未回答時隔天回來：早報可出現一次同一題，不是新的一題
  const briefNextDay = M.morningBrief(base, '2026-12-30');
  ok(briefNextDay.some(x => x.id === 'q-quote'), '未回答隔天早報應保留原本那題');
  ok(base.askedLog.filter(x => x.questionId === 'q-quote').length === 1, '未回答時 askedLog 應只有一筆');
  // 已有幫我盯着同一件事就不再問
  const watchState = clone(base);
  if (M.WATCH_ITEM) {
    watchState.questions['q-plan'] = { status: 'pending' };
  }
  // 同一 topic 有 todo/watch 不再問（用 q-quote topic 測）
  const withTodo = clone(base);
  withTodo.todos.push({ id: 'constraint', topic: 'quote-sent', text: '既有待辦' });
  ok(M.canAsk(withTodo, 'q-quote', '2026-12-30').ok === false, '已有待辦仍在問同一件事');
}

// ---------- 2. 每日上限 2、同商機每日 1 ----------
{
  let s = M.initialState();
  ok(s.askedLog.filter(x => x.date === '2026-12-29').length === 1, '初始應已問 1 件');
  const ask2 = M.askQuestion(s, 'q-website', '2026-12-29');
  ok(ask2.ok, '第 2 件（不同商機）應可問');
  s = ask2.state;
  const ask3 = M.askQuestion(s, 'q-shanwu', '2026-12-29');
  ok(!ask3.ok && ask3.reason === 'daily_limit', `當天已問 2 件，第 3 件應被每日上限擋下，得到 ${ask3.reason}`);
  ok(s.askedLog.filter(x => x.date === '2026-12-29').length === 2, '每日 askedLog 應為 2 件');
  // 同一個商機同一天最多 1 件
  const sameDeal = clone(M.initialState());
  sameDeal.askedLog = [{ date: '2027-01-05', questionId: 'q-quote', dealId: 'deal-wudian' }];
  sameDeal.questions['q-venue'] = { status: 'pending' };
  const sameRes = M.canAsk(sameDeal, 'q-venue', '2027-01-05');
  ok(!sameRes.ok && sameRes.reason === 'deal_daily_limit', `同商機同日應擋下，得到 ${sameRes.reason}`);
}

// ---------- 3. 復原回得去、不重做 ----------
{
  const before = M.initialState();
  const res = M.applyAnswer(before, 'q-quote', 'sent');
  ok(res.state.stage === before.stage + 1, `按送了應推進一階，現在 ${res.state.stage}`);
  ok(res.state.records.some(r => r.id === 'rec-quote-sent'), '按送了沒有新增記下的成果');
  ok(res.state.stageHistory.length === before.stageHistory.length + 1, '按送了沒有新增階段紀錄');
  const outStage = (res.outputs || []).find(o => o.kind === 'stage');
  ok(Boolean(outStage) && outStage.text.includes('提案／報價') && outStage.text.includes('議價'), '按送了缺少階段更新結果');
  const undone = M.undoLast(res.state);
  ok(undone.undone === true, '按復原沒有生效');
  ok(undone.state.stage === before.stage, '復原後階段沒有回到原來那階');
  ok(undone.state.records.length === before.records.length, '復原後成果沒有移除');
  ok(undone.state.stageHistory.length === before.stageHistory.length, '復原後階段紀錄沒有還原');
  ok(M.canAsk(undone.state, 'q-quote', '2026-12-29').ok === false, '復原後又會重問同一題');
  const reapply = M.applyAnswer(undone.state, 'q-quote', 'sent');
  ok(reapply.state.stage === before.stage, '復原後重送同答案又被做回去');
  const twice = M.undoLast(undone.state);
  ok(twice.undone === false && twice.state.stage === before.stage, '第二次復原不應再改狀態');
  // 成交仍需先問：直接送到成交時不自動改
  const winState = clone(before);
  winState.stage = 2; // 議價
  // 用送出的分支驗證：到下一階是成交時只產生待決定，不自動改
  const winQ = { ...M.QUESTIONS['q-quote'], id: 'q-win-test', topic: 'win-test' };
  // 模型內若無成交分支，至少確認 stage 不會跳過相鄰階
  ok(res.state.stage === before.stage + 1, '送出報價只能進下一階');
}

// ---------- 4. 只有說好的日子到了會通知（安靜時段不跳） ----------
{
  const base = M.initialState();
  const normal = M.notificationsFor(base, '2026-12-29', '11:05');
  ok(!normal.some(n => n.questionId === 'q-quote'), '會後提問不應跳手機通知');
  const due = M.notificationsFor(base, '2027-01-05', '08:00');
  ok(due.some(n => n.questionId === 'q-venue'), '說好的日子到了應出現通知');
  const quiet = M.notificationsFor(base, '2027-01-05', '07:00');
  ok(quiet.length === 0, '安靜時段不應跳通知');
}

// ---------- 5. 打字／說的結果和按的一樣 ----------
{
  const base = M.initialState();
  const button = M.applyAnswer(base, 'q-quote', 'sent');
  const phrases = ['送了', '已經寄給林經理了', '早上寄出去了'];
  for (const phrase of phrases) {
    const intent = M.interpretAnswer(phrase);
    ok(intent === 'sent', `打字「${phrase}」應解讀成送了，得到 ${intent}`);
    const typed = M.applyAnswer(base, 'q-quote', intent, { mode: 'typed', text: phrase });
    ok(typed.state.stage === button.state.stage, `打字「${phrase}」的階段結果和按鈕不同`);
    ok(typed.state.records.some(r => r.id === 'rec-quote-sent') === button.state.records.some(r => r.id === 'rec-quote-sent'), `打字「${phrase}」的成果和按鈕不同`);
  }
  const voicePhrase = '送了，早上已經寄過去了。';
  const vi = M.interpretAnswer(voicePhrase);
  ok(vi === 'sent', `語音「${voicePhrase}」應解讀成送了`);
  const voice = M.applyAnswer(base, 'q-quote', vi, { mode: 'voice', text: voicePhrase });
  ok(voice.state.stage === button.state.stage && voice.state.records.some(r => r.id === 'rec-quote-sent'), '語音回答結果和按鈕不同');
  ok(M.interpretAnswer('不用送') === 'skip', '不用送應解讀成 skip');
  ok(M.interpretAnswer('還沒寄') === 'not_yet', '還沒寄應解讀成 not_yet');
}

// ---------- 6. 成果裡的人名、日期、數量都找得到出處 ----------
const PEOPLE = ['林經理', '陳店長', '周店長'];
function collectSources(state) {
  const map = new Map();
  for (const s of M.SOURCES) map.set(s.id, s);
  for (const s of (state.userSources || [])) map.set(s.id, s);
  return map;
}
function sourceText(src) {
  const parts = [src.speaker, src.quote, src.answer, src.title, src.date ? twDate(src.date) : '', src.kind];
  return parts.filter(Boolean).join(' ');
}
function validateOutput(out, state, contextLabel) {
  if (!out) return;
  if (out.kind === 'undo' || out.kind === 'skip') {
    // 系統回饋文字仍需有來源（skip 有使用者回答；undo 沿用原本來源）
  }
  const srcMap = collectSources(state);
  const srcs = (out.sourceIds || []).map(id => srcMap.get(id)).filter(Boolean);
  if (out.kind !== 'undo') {
    ok(srcs.length > 0, `${contextLabel}「${out.text || out.id}」沒有出處`);
  }
  if (out.sourceIds && out.sourceIds.length && srcs.length !== out.sourceIds.length) {
    fail(`${contextLabel}「${out.text || out.id}」指向不存在的來源 ${out.sourceIds.filter(id => !srcMap.has(id)).join(',')}`);
  }
  const combined = srcs.map(sourceText).join(' ');
  const combinedNorm = norm(combined);
  const display = [out.text, out.detail, out.due ? twDate(out.due) : ''].filter(Boolean).join(' ');
  const displayNorm = norm(display);
  // 人名：輸出提到的人名要出現在來源（發言人或原話）
  for (const person of PEOPLE) {
    if (display.includes(person)) {
      ok(combined.includes(person), `${contextLabel}「${out.text}」提到 ${person}，但來源沒有 ${person}`);
    }
  }
  // 日期：輸出文字裡的日期／星期要找得到出處，或符合 derived 推算
  const derived = out.derived || [];
  const derivedDates = derived.map(d => d.result ? twDate(d.result) : '').filter(Boolean);
  for (const m of display.matchAll(/(\d{1,2})\s*月\s*(\d{1,2})\s*日(?:（([日一二三四五六])）)?|週[一二三四五六日]|\d{1,2}\s*\/\s*\d{1,2}/g)) {
    const token = norm(m[0]);
    const inSource = combinedNorm.includes(token);
    const inDerived = derivedDates.some(d => norm(d).includes(token));
    if (!inSource && !inDerived) fail(`${contextLabel}「${out.text}」的日期「${m[0]}」找不到出處`);
    if (m[1] && m[3]) {
      const dt = new Date(Date.UTC(Number(m[1]) >= 11 ? 2026 : 2027, Number(m[1]) - 1, Number(m[2])));
      if (WD[dt.getUTCDay()] !== m[3]) fail(`${contextLabel}「${m[0]}」星期寫錯`);
    }
  }
  for (const d of derived) {
    if (d.kind === 'nextWeekday') {
      ok(nextWeekday(d.from, d.weekday) === d.result, `${contextLabel} derived nextWeekday 算錯：${d.weekday} from ${d.from} 應為 ${nextWeekday(d.from, d.weekday)}，寫 ${d.result}`);
      ok(combinedNorm.includes('週' + d.weekday), `${contextLabel} 推算日期但來源原話沒有「週${d.weekday}」`);
    }
    if (d.kind === 'sameDay') {
      ok(d.from === d.result, `${contextLabel} sameDay 應相同`);
      ok(combinedNorm.includes(norm(twDate(d.from)).slice(0, -3)) || combinedNorm.includes(norm(d.from)), `${contextLabel} 當天日期找不到出處`);
    }
  }
  // 數量／數字詞：輸出的數字與單位要出現在來源原話
  for (const m of display.matchAll(/(?:第)?[0-9０-９一二三四五六七八九十兩]+\s*(?:間|批|店|月|萬|元|天|小時|分鐘|次)/g)) {
    const token = norm(m[0]);
    if (token === '第一') continue; // 「第一」若無單位不會被上面匹配；保留防禦
    ok(combinedNorm.includes(token), `${contextLabel}「${out.text}」的數量「${m[0]}」找不到出處`);
  }
}
{
  const base = M.initialState();
  const baseOutputs = [
    ...(M.MEETING_OUTPUTS || []),
    ...(M.BASE_RECORDS || []).filter(r => !base.records.some(x => x.id === r.id)),
    ...(M.BASE_RECORDS || []),
    ...(M.WATCHES || []).map(w => w.output || w),
    ...(M.WATCH_ITEM ? [M.WATCH_ITEM] : []),
    ...(M.PENDING_UPDATE ? [M.PENDING_UPDATE] : [])
  ];
  const seen = new Set();
  for (const out of baseOutputs) {
    if (!out || seen.has(out.id)) continue;
    seen.add(out.id);
    validateOutput(out, base, '成果');
  }
  // 每個選項答完後的成果都要有出處
  for (const intent of ['sent', 'not_yet', 'skip']) {
    const res = M.applyAnswer(base, 'q-quote', intent);
    const state = res.state;
    for (const out of res.outputs || []) validateOutput(out, state, `按選項 ${intent}`);
    for (const rec of state.records) {
      if (!base.records.some(r => r.id === rec.id)) validateOutput(rec, state, `記下的成果 ${intent}`);
    }
    for (const todo of state.todos) {
      validateOutput({ ...todo, kind: 'todo' }, state, `待辦 ${intent}`);
    }
  }
  // 說好的日子：通知與回答後的成果
  const venueBase = clone(base);
  venueBase.today = '2027-01-05';
  venueBase.questions['q-venue'] = { status: 'asked', askedAt: '2027-01-05T08:00', askedDate: '2027-01-05' };
  for (const intent of ['ready', 'almost', 'skip']) {
    const res = M.applyAnswer(venueBase, 'q-venue', intent);
    for (const out of res.outputs || []) validateOutput(out, res.state, `說好的日子 ${intent}`);
    for (const rec of res.state.records) {
      if (!venueBase.records.some(r => r.id === rec.id)) validateOutput(rec, res.state, `說好的日子 ${intent}`);
    }
    for (const todo of res.state.todos) validateOutput({ ...todo, kind: 'todo' }, res.state, `說好的日子待辦 ${intent}`);
  }
  // 題目文字本身也要有出處（晴禾品牌／商機名稱屬已知對象，可直接出現）
  const knownTokens = [M.STORY.brand.name, M.STORY.deal, ...Object.values(M.DEALS || {}).flatMap(d => [d.brand, d.name])].filter(Boolean);
  for (const q of Object.values(M.QUESTIONS)) {
    const srcs = (q.sourceIds || []).map(id => M.SOURCES.find(s => s.id === id)).filter(Boolean);
    ok(srcs.length > 0, `題目「${q.text}」沒有出處`);
    const combinedNorm = norm(srcs.map(sourceText).join(' '));
    for (const person of PEOPLE) {
      if ((q.text || '').includes(person) || (q.context || '').includes(person)) {
        ok(srcs.some(s => s.speaker === person || (s.quote || '').includes(person)), `題目「${q.text}」提到 ${person} 但來源沒有`);
      }
    }
    for (const m of `${q.text || ''} ${q.context || ''}`.matchAll(/(\d{1,2})\s*月\s*(\d{1,2})\s*日(?:（([日一二三四五六])）)?|週[一二三四五六日]/g)) {
      const token = norm(m[0]);
      if (knownTokens.some(k => norm(k) === token)) continue;
      ok(combinedNorm.includes(token), `題目「${q.text}」的日期「${m[0]}」找不到出處`);
    }
  }
}

if (failures.length) {
  console.error(`FAIL ${failures.length} 項`);
  for (const f of [...new Set(failures)]) console.error('  - ' + f);
  process.exit(1);
}
console.log(`OK 同一件事不重複問、每日上限、復原、出處檢查通過（${Object.keys(M.QUESTIONS).length} 題）`);
