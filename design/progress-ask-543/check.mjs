#!/usr/bin/env node
// 重跑：node design/progress-ask-543/check.mjs
// 檢查票 #543 示意稿：時機自然、同一件事不重複問、每日上限、每種回答可復原、例句不假裝懂、成果出處；
// 最後會呼叫 browser-check.cjs 做瀏覽器實際點擊（2、3、4 與小地方）。
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const HTML_PATH = path.join(HERE, 'index.html');
const failures = [];
const fail = (msg) => failures.push(msg);
const ok = (cond, msg) => { if (!cond) fail(msg); };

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
const NAMES = ['STORY','SOURCES','QUESTIONS','WATCHES','DEALS','BASE_RECORDS','MEETING_OUTPUTS','WATCH_ITEM','PENDING_UPDATE','DIRECT_TODOS','EXAMPLE_ANSWERS','FREE_TEXT_NOTICE','initialState','canAsk','askQuestion','applyAnswer','applyExample','undoLast','morningBrief','notificationsFor','interpretAnswer','formatDateTW','formatISO'];
const exportCode = '\n;globalThis.__MODEL = {};\n' + NAMES.map(n => `try { globalThis.__MODEL.${n} = ${n}; } catch (e) {}`).join('\n');
const context = { console };
vm.createContext(context);
try {
  vm.runInContext(tagged[1] + exportCode, context);
} catch (e) {
  console.error('FAIL model-script 執行失敗：' + e.message);
  process.exit(1);
}
const M = context.__MODEL;
const clone = o => JSON.parse(JSON.stringify(o));
const WD = '日一二三四五六';
const norm = s => String(s || '').replace(/\s+/g, '');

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
  const target = WD.indexOf(twWeekday);
  if (target < 0) return null;
  for (let i = 1; i <= 7; i++) {
    const d = new Date(start.getTime() + i * 86400000);
    if (d.getUTCDay() === target) return `${d.getUTCFullYear()}-${String(d.getUTCMonth() + 1).padStart(2, '0')}-${String(d.getUTCDate()).padStart(2, '0')}`;
  }
  return null;
}
function sameState(a, b, keys) {
  return keys.every(k => JSON.stringify(a[k]) === JSON.stringify(b[k]));
}

if (!M.STORY || !M.QUESTIONS || !M.initialState) {
  fail('model-script 缺少必要資料或 initialState');
  console.error(`FAIL ${failures.length} 項\n  - ${failures.join('\n  - ')}`);
  process.exit(1);
}
const base = M.initialState();

// ---------- 0. 問的時機自然：會議聽不出來、又是進下一階關鍵；交代的事直接待辦 ----------
{
  ok(Array.isArray(M.DIRECT_TODOS) && M.DIRECT_TODOS.length > 0, '缺少會議交代直接變成的 DIRECT_TODOS');
  for (const q of Object.values(M.QUESTIONS)) {
    ok(typeof q.whyNow === 'string' && q.whyNow.length > 0, `題目「${q.text}」缺少 whyNow（為什麼現在問）`);
    if (q.trigger === 'after-meeting') {
      const srcs = (q.sourceIds || []).map(id => (M.SOURCES || []).find(s => s.id === id)).filter(Boolean);
      ok(srcs.length > 0, `題目「${q.text}」沒有會議來源`);
      for (const s of srcs) {
        ok(!/(寄給我|一起給我看|給我看|週三前給我|週四前給我)/.test(s.quote || ''), `題目「${q.text}」問的是會議裡客戶已交代的「${s.quote}」，應直接變待辦`);
      }
      ok(/(進不了|才能|卡在|進下一階|才能進)/.test(q.whyNow || ''), `題目「${q.text}」的 whyNow 沒說出為什麼是關鍵一件：${q.whyNow}`);
    }
  }
  if (M.DIRECT_TODOS) {
    for (const t of M.DIRECT_TODOS) {
      ok(t.kind === 'todo' && t.text && t.due && t.sourceIds?.length, `DIRECT_TODO「${t.text}」欄位不完整`);
      ok(!Object.values(M.QUESTIONS).some(q => q.topic === t.topic), `DIRECT_TODO「${t.text}」又被當成問題問一次`);
    }
    ok(M.DIRECT_TODOS.some(t => t.id === 'todo-shanwu-proposal'), '山霧會議交代的提案沒有直接變待辦');
    const stateTodos = base.todos || [];
    ok(stateTodos.some(t => t.id === 'todo-timeplan'), '會議交代「週三前把五店導入時程寄給我」沒有直接進初始待辦');
    const missing = M.DIRECT_TODOS.filter(t => t.dealId === 'deal-wudian').filter(t => !stateTodos.some(x => x.id === t.id));
    ok(missing.length === 0, `初始狀態少了直接待辦：${missing.map(t => t.text).join('、')}`);
  }
}

// ---------- 1. 同一件事不重複問、每日上限 ----------
{
  const q = M.QUESTIONS['q-quote'];
  ok(q && q.options.length >= 3, 'q-quote 缺少可按選項');
  for (const intent of ['sent', 'not_yet', 'skip']) {
    const res = M.applyAnswer(base, 'q-quote', intent);
    ok(res && res.state, `q-quote ${intent} 沒有回傳 state`);
    const after = res.state;
    if (!after) continue;
    ok(after.answers && after.answers['q-quote'], `q-quote 回答 ${intent} 後沒有保留答案紀錄 answers`);
    ok(M.canAsk(after, 'q-quote', '2026-12-30').ok === false, `q-quote 回答 ${intent} 後還能再問`);
    const brief = M.morningBrief(after, '2026-12-30');
    ok(!brief.some(x => x.id === 'q-quote'), `q-quote 回答 ${intent} 後早報還出現`);
    const askedCount = after.askedLog.filter(x => x.questionId === 'q-quote').length;
    ok(askedCount <= 1, `q-quote 重複出現在 askedLog ${askedCount} 次`);
    if (intent === 'not_yet') {
      const todo = after.todos.find(t => t.topic === q.topic);
      ok(Boolean(todo), 'q-quote 按還沒沒有變成待辦');
      if (todo) {
        ok(isoDate(todo.due) === '2027-01-04', `q-quote 待辦日期應由「下週一送審」推得 2027-01-04，現在 ${todo.due}`);
        ok(M.canAsk(after, 'q-quote', '2026-12-30').ok === false, '已有待辦時又問同一件');
      }
    }
    if (intent === 'skip') {
      ok(M.canAsk(after, 'q-quote', '2026-12-30').ok === false, '按不用送後還能再問');
      ok(!M.askQuestion(after, 'q-quote', '2026-12-30').ok, '按不用送後 askQuestion 還成功');
    }
  }
  const briefNextDay = M.morningBrief(base, '2026-12-30');
  ok(briefNextDay.some(x => x.id === 'q-quote'), '未回答隔天早報應保留原本那題');
  const withTodo = clone(base);
  withTodo.todos.push({ id: 'constraint', topic: 'quote-sent', text: '既有待辦' });
  ok(M.canAsk(withTodo, 'q-quote', '2026-12-30').ok === false, '已有待辦仍在問同一件事');
  // 每日上限 2、同商機每日 1
  let s = base;
  const ask2 = M.askQuestion(s, 'q-website', '2026-12-29');
  ok(ask2.ok, '第 2 件（不同商機）應可問');
  s = ask2.state;
  const ask3 = M.askQuestion(s, 'q-shanwu', '2026-12-29');
  ok(!ask3.ok && ask3.reason === 'daily_limit', `當天已問 2 件，第 3 件應被每日上限擋下，得到 ${ask3.reason}`);
  const sameDeal = clone(base);
  sameDeal.askedLog = [{ date: '2027-01-05', questionId: 'q-quote', dealId: 'deal-wudian' }];
  sameDeal.questions['q-venue'] = { status: 'pending' };
  const sameRes = M.canAsk(sameDeal, 'q-venue', '2027-01-05');
  ok(!sameRes.ok && sameRes.reason === 'deal_daily_limit', `同商機同日應擋下，得到 ${sameRes.reason}`);
}

// ---------- 2. 復原回得去（每種回答都能復原、一次回答只有一張結果卡） ----------
{
  for (const intent of ['sent', 'not_yet', 'skip']) {
    const before = clone(base);
    const res = M.applyAnswer(before, 'q-quote', intent);
    const after = res.state;
    ok(after, `${intent} applyAnswer 沒有 state`);
    if (!after) continue;
    ok(Array.isArray(res.outputs) && res.outputs.length === 1, `${intent} 結果應合成一張卡，現在 ${res.outputs?.length} 張`);
    if (res.outputs && res.outputs[0]) {
      if (intent === 'sent') {
        ok(res.outputs[0].kind === 'answer' && (res.outputs[0].stageText || res.outputs[0].stage), '送了要同一張結果卡同時包含記下與階段更新');
        ok(after.stage === before.stage + 1, `按送了應推進一階，現在 ${after.stage}`);
        ok(after.records.some(r => r.id === 'rec-quote-sent'), '按送了沒有新增記下的成果');
      }
      if (intent === 'not_yet') {
        ok(res.outputs[0].kind === 'todo' && res.outputs[0].due === '2027-01-04', '還沒的結果卡應是待辦並顯示推得的日期');
      }
      if (intent === 'skip') {
        ok(res.outputs[0].kind === 'skip', '不用送結果卡應為不再問');
      }
    }
    const undone = M.undoLast(after);
    ok(undone && undone.undone === true, `${intent} 按錯後無法復原`);
    if (undone && undone.state) {
      ok(undone.state.stage === before.stage, `${intent} 復原後階段沒回去`);
      ok(undone.state.records.length === before.records.length, `${intent} 復原後成果沒移除`);
      ok(undone.state.todos.length === before.todos.length, `${intent} 復原後待辦沒移除`);
      ok(undone.state.suppressed.length === before.suppressed.length, `${intent} 復原後不再問的設定沒移除`);
      ok(undone.state.questions['q-quote'].status === 'asked', `${intent} 復原後原本那題沒有回到可回答`);
      ok(!undone.state.answers || !undone.state.answers['q-quote'], `${intent} 復原後還留著答案`);
      const undoText = (undone.outputs || []).map(o => `${o.text || ''}${o.detail || ''}`).join(' ');
      ok(!undoText.includes('不會再做回去'), `${intent} 復原文案還是「不會再做回去」`);
      ok(undoText.includes('已復原'), `${intent} 復原文案沒有說已復原`);
      const redo = M.applyAnswer(undone.state, 'q-quote', intent);
      ok(redo.state && redo.state.stage === after.stage, `${intent} 復原後重新選同一個答案應可再套用`);
      const twice = M.undoLast(undone.state);
      ok(twice.undone === false && twice.state.stage === before.stage, `${intent} 第二次復原不應再改狀態`);
    }
  }
}

// ---------- 3. 意思不能判反：不能用字句比對；例句先寫好結果 ----------
{
  ok(typeof M.interpretAnswer === 'undefined', '仍在用 interpretAnswer 字句比對假裝聽得懂');
  ok(Array.isArray(M.EXAMPLE_ANSWERS) && M.EXAMPLE_ANSWERS.length >= 3, '缺少可點的 EXAMPLE_ANSWERS 例句');
  if (M.EXAMPLE_ANSWERS) {
    const byText = Object.fromEntries(M.EXAMPLE_ANSWERS.map(x => [x.text, x]));
    ok(byText['沒有寄出去'] && byText['沒有寄出去'].intent === 'not_yet', '例句「沒有寄出去」應先寫好對應還沒，不能判成已送出');
    ok(byText['有啊，昨天下午就給他了'] && byText['有啊，昨天下午就給他了'].intent === 'sent', '例句「有啊，昨天下午就給他了」應先寫好對應送了');
    ok(M.EXAMPLE_ANSWERS.some(x => x.intent === 'skip'), '例句缺少不用送');
    for (const ex of M.EXAMPLE_ANSWERS) {
      ok(typeof ex.note === 'string' && ex.note.length > 0, `例句「${ex.text}」缺少對應結果說明`);
      if (typeof M.applyExample === 'function') {
        const byEx = M.applyExample(clone(base), 'q-quote', ex.id);
        const byIntent = M.applyAnswer(clone(base), 'q-quote', ex.intent);
        ok(byEx.state && byIntent.state, `例句「${ex.text}」沒有回傳狀態`);
        if (byEx.state && byIntent.state) {
          ok(byEx.state.questions['q-quote'].status === byIntent.state.questions['q-quote'].status, `例句「${ex.text}」的結果和按選項不同`);
          ok(byEx.state.stage === byIntent.state.stage, `例句「${ex.text}」的階段和按選項不同`);
        }
      }
    }
  }
  ok(typeof M.FREE_TEXT_NOTICE === 'string' && /示意/.test(M.FREE_TEXT_NOTICE) && /(模型|例句|選項)/.test(M.FREE_TEXT_NOTICE), '自己打其他內容缺少「這是示意、沒有接真模型」的說明');
  ok(html.includes('實際由模型判斷'), '畫面沒有標明「實際由模型判斷」');
  ok(!html.includes('data-act="openVoice"'), '仍有自製語音面板／麥克風按鈕');
  ok(!html.includes('voice-body'), '仍保留自製語音面板');
  ok(!html.includes('今天已經問你 2 件'), '到每日上限仍出現「今天已經問你 2 件」');
  ok(html.includes('tl-wave'), '商機頁往來沒有沿用波浪時間軸');
}

// ---------- 4. 只有說好的日子會通知（安靜時段不跳） ----------
{
  const normal = M.notificationsFor(base, '2026-12-29', '11:05');
  ok(!normal.some(n => n.questionId === 'q-quote'), '會後提問不應跳手機通知');
  const due = M.notificationsFor(base, '2027-01-05', '08:00');
  ok(due.some(n => n.questionId === 'q-venue'), '說好的日子到了應出現通知');
  const quiet = M.notificationsFor(base, '2027-01-05', '07:00');
  ok(quiet.length === 0, '安靜時段不應跳通知');
}

// ---------- 5. 成果裡的人名、日期、數量都找得到出處 ----------
const PEOPLE = ['林經理', '陳店長', '周店長'];
function collectSources(state) {
  const map = new Map();
  for (const s of M.SOURCES || []) map.set(s.id, s);
  for (const s of (state.userSources || [])) map.set(s.id, s);
  return map;
}
function sourceText(src) {
  return [src.speaker, src.quote, src.answer, src.title, src.date ? twDate(src.date) : '', src.kind].filter(Boolean).join(' ');
}
function validateOutput(out, state, contextLabel) {
  if (!out) return;
  const srcMap = collectSources(state);
  const srcs = (out.sourceIds || []).map(id => srcMap.get(id)).filter(Boolean);
  if (out.kind !== 'undo') ok(srcs.length > 0, `${contextLabel}「${out.text || out.id}」沒有出處`);
  if (out.sourceIds && out.sourceIds.length && srcs.length !== out.sourceIds.length) {
    fail(`${contextLabel}「${out.text || out.id}」指向不存在的來源 ${out.sourceIds.filter(id => !srcMap.has(id)).join(',')}`);
  }
  const combined = srcs.map(sourceText).join(' ');
  const combinedNorm = norm(combined);
  const display = [out.text, out.detail, out.stageText, out.due ? twDate(out.due) : ''].filter(Boolean).join(' ');
  for (const person of PEOPLE) {
    if (display.includes(person)) ok(combined.includes(person), `${contextLabel}「${out.text}」提到 ${person}，但來源沒有 ${person}`);
  }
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
    }
  }
  for (const m of display.matchAll(/(?:第)?[0-9０-９一二三四五六七八九十兩]+\s*(?:間|批|店|月|萬|元|天|小時|分鐘|次)/g)) {
    const token = norm(m[0]);
    if (token === '第一') continue;
    const inSource = combinedNorm.includes(token);
    const inDerived = derivedDates.some(d => norm(d).includes(token));
    ok(inSource || inDerived, `${contextLabel}「${out.text}」的數量「${m[0]}」找不到出處`);
  }
}
{
  const baseOutputs = [
    ...(M.MEETING_OUTPUTS || []),
    ...(M.BASE_RECORDS || []),
    ...(M.DIRECT_TODOS || []),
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
  for (const intent of ['sent', 'not_yet', 'skip']) {
    const res = M.applyAnswer(base, 'q-quote', intent);
    for (const out of res.outputs || []) validateOutput(out, res.state, `按選項 ${intent}`);
    for (const rec of res.state.records) if (!base.records.some(r => r.id === rec.id)) validateOutput(rec, res.state, `記下的成果 ${intent}`);
    for (const todo of res.state.todos) if (!base.todos.some(t => t.id === todo.id)) validateOutput({ ...todo, kind: 'todo' }, res.state, `待辦 ${intent}`);
  }
  if (M.EXAMPLE_ANSWERS && typeof M.applyExample === 'function') {
    for (const ex of M.EXAMPLE_ANSWERS) {
      const res = M.applyExample(clone(base), 'q-quote', ex.id);
      for (const out of res.outputs || []) validateOutput(out, res.state, `例句「${ex.text}」`);
    }
  }
  const venueBase = clone(base);
  venueBase.today = '2027-01-05';
  venueBase.questions['q-venue'] = { status: 'asked', askedAt: '2027-01-05T08:00', askedDate: '2027-01-05' };
  for (const intent of ['ready', 'almost', 'skip']) {
    const res = M.applyAnswer(venueBase, 'q-venue', intent, { date: '2027-01-05' });
    for (const out of res.outputs || []) validateOutput(out, res.state, `說好的日子 ${intent}`);
    for (const todo of res.state.todos) if (!venueBase.todos.some(t => t.id === todo.id)) validateOutput({ ...todo, kind: 'todo' }, res.state, `說好的日子待辦 ${intent}`);
  }
  for (const q of Object.values(M.QUESTIONS)) {
    const srcs = (q.sourceIds || []).map(id => (M.SOURCES || []).find(s => s.id === id)).filter(Boolean);
    ok(srcs.length > 0, `題目「${q.text}」沒有出處`);
    const combinedNorm = norm(srcs.map(sourceText).join(' '));
    for (const person of PEOPLE) {
      if ((q.text || '').includes(person) || (q.whyNow || '').includes(person)) {
        ok(srcs.some(s => s.speaker === person || (s.quote || '').includes(person)), `題目「${q.text}」提到 ${person} 但來源沒有`);
      }
    }
    for (const m of `${q.text || ''} ${q.whyNow || ''}`.matchAll(/(\d{1,2})\s*月\s*(\d{1,2})\s*日(?:（([日一二三四五六])）)?|週[一二三四五六日]/g)) {
      ok(combinedNorm.includes(norm(m[0])), `題目「${q.text}」的日期「${m[0]}」找不到出處`);
    }
  }
}

if (failures.length) {
  console.error(`FAIL ${failures.length} 項`);
  for (const f of [...new Set(failures)]) console.error('  - ' + f);
  process.exit(1);
}
// 瀏覽器實際點擊（2、3、4 與小地方）
const browser = spawnSync(process.execPath, [path.join(HERE, 'browser-check.cjs')], { stdio: 'inherit' });
if (browser.status !== 0) process.exit(browser.status || 1);
console.log(`OK 時機、不重複問、每日上限、每種回答可復原、例句與出處檢查通過（${Object.keys(M.QUESTIONS).length} 題）`);
