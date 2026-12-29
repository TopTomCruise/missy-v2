#!/usr/bin/env node
// 重跑檢查（票 #498 新流程＋範例公司品質）：
// 1) 示範資料每張卡都要標「示範」、不跳通知／寄信、不算數量、不用真實公司名
// 2) 按「結束示範」或說出第一個真客戶後，示範資料一筆不剩（首頁與品牌都沒有）
// 3) 真客戶不能寫使用者沒說過的人名、日期、時間、數量
// 4) 四組寫好的範例公司（軟體／GPU 租賃／保健食品賣藥局／餐飲設備）：每組內容完整、彼此不混字、錄音與真客戶例句都用自己那組
// 5) 自己填的內容不屬於四組時：只出現在首頁記住的那一行與欄位，不被拼進示範句子；示範用中性通順內容、加註「正式版會照你填的內容產生」、不出客戶類型選項
// 6) 真客戶例句與任意輸入：例句結果先寫好、標「實際由模型判斷」、不能出現叫「待補」的客戶、沒聽出客戶名另畫只問「是哪一家」
// 7) 商機頁沿用階段進度條、往來時間軸、可收合 MEDDIC 六格（指標／決策者／決策標準／決策流程／痛點／支持者），沒有競爭與英文欄位
// 8) 中文與英文、數字之間的空格一致
// 9) 第一頁：開頭句語意斷行、沒有範例公司（四組只在工具）、一次用說的講完是唯一實心紅重點鈕、只留先跳過且先跳過保留已填內容、同一頁沒有兩顆結果相同的按鈕、文案改為「哪種客戶最適合你們」
// 用法：node design/onboarding-498/check-mock.mjs
import fs from 'node:fs';
import vm from 'node:vm';
import path from 'node:path';
import os from 'node:os';
import { spawn } from 'node:child_process';
import { fileURLToPath, pathToFileURL } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const html = fs.readFileSync(path.join(here, 'index.html'), 'utf8');
const m = html.match(/<script>([\s\S]*?)<\/script>/);
if (!m) throw new Error('找不到 <script>');
const ctx = {
  URLSearchParams, URL, console,
  setTimeout, clearTimeout, setInterval, clearInterval
};
vm.createContext(ctx);
vm.runInContext(m[1], ctx);
const MOCK = ctx.__MOCK__;
if (!MOCK) throw new Error('index.html 沒有暴露 __MOCK__（檢查入口）');

const norm = s => String(s).replace(/[：]/g, ':').replace(/\s+/g, '').toLowerCase();
const decode = s => s
  .replace(/&amp;/g, '&').replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&#39;/g, "'");
const stripHtml = s => decode(String(s)
  .replace(/<svg[\s\S]*?<\/svg>/g, ' ')
  .replace(/<div class="sbar[^"]*">[\s\S]*?<\/div>/g, ' ')
  .replace(/<div class="ghost-word"[^>]*>[\s\S]*?<\/div>/g, ' ')
  .replace(/<[^>]+>/g, ' ')
  .replace(/\s+/g, ' ')
  .trim());
const stripSummary = s => String(s).replace(/<button class="summary-line"[\s\S]*?<\/button>/g, ' ');
const flat = s => norm(s);

const NAMES = [
  '青杉智能', '山嵐 AI', '大熊火鍋', '晴禾餐飲', '霽雲算力', '鼎廚餐飲設備',
  '吳總', '張經理', '陳店長', '林經理', '林協理', '王經理', '李店長', '晨光商行', '王老闆'
];
const REAL_COMPANY_DENY = ['台積電', '鴻海', 'Google', 'Apple', 'Microsoft', '微軟', '王品', '鼎泰豐', '星巴克', '麥當勞', '統一企業', '全家', '7-ELEVEN', '大樹藥局', '杏一', '寶雅'];
const FORBIDDEN_PHRASES = [
  '吳總會到場', '張經理在場', '月租與用量分開報', '前一天再確認水電', '人員訓練', '下週二上午'
];
const TIME_RE = /((?:今天|明天|明早|明晚|後天|下週[一二三四五六日天])?\s*(?:早上|上午|中午|下午|晚上)?\s*\d{1,2}[:：]\d{2})/g;
const DATE_RE = /(?:今天|明天|明早|明晚|後天|大後天|下下週[一二三四五六日天]|下週[一二三四五六日天]|這週[一二三四五六日天]|週[一二三四五六日天]|開幕前|開幕日|前一天|前兩天|前天|月底|月初|上週|\d{1,2}月\d{1,2}日)/g;
const DAYPART_RE = /(?:上午|下午|早上|晚上|中午|凌晨)/g;
const NUM_RE = /\d+(?:\.\d+)?\s*(?:張|天|小時|個|家|次|月|週|元|台|份|人|%|卡)?/g;

function tokensOf(text) {
  const out = [];
  const seen = new Set();
  const add = (type, raw) => {
    const n = norm(raw);
    if (!n) return;
    const key = type + '|' + n;
    if (seen.has(key)) return;
    seen.add(key);
    out.push({ type, raw: String(raw).trim(), norm: n });
  };
  for (const name of NAMES) if (text.includes(name)) add('人名', name);
  for (const m of text.matchAll(/[^\s的給問找打與和，。；：\-]{1,2}(?:總|經理|店長|協理|主任|老闆|先生|小姐|採購|負責人|窗口|專員|課長|處長|廠長|藥師|教授)/g)) add('人名', m[0]);
  let masked = text;
  for (const m of [...text.matchAll(TIME_RE)]) {
    add('時間', m[0]);
    masked = masked.replace(m[0], ' ');
  }
  for (const m of masked.matchAll(DATE_RE)) add('日期', m[0]);
  for (const m of masked.matchAll(DAYPART_RE)) add('時段', m[0]);
  for (const m of masked.matchAll(NUM_RE)) {
    const raw = m[0].trim();
    if (/\d/.test(raw)) add('數量', raw);
  }
  return out;
}

const failures = [];
function fail(scenario, label, msg) { failures.push({ scenario, label, msg }); }
function checkText(scenario, label, text, allowedText) {
  const outTokens = tokensOf(text);
  const allowedNorm = norm(allowedText);
  for (const t of outTokens) {
    if (allowedNorm.includes(t.norm)) continue;
    fail(scenario, label, `${t.type}「${t.raw}」不在使用者原句／先前說過的話裡`);
  }
  for (const phrase of FORBIDDEN_PHRASES) {
    if (text.includes(phrase)) fail(scenario, label, `出現編造說法「${phrase}」`);
  }
}
function spacingIssues(text) {
  const out = [];
  const re = /[\u4e00-\u9fff][A-Za-z0-9]|[A-Za-z0-9][\u4e00-\u9fff]|[A-Za-z0-9]  +[\u4e00-\u9fff]|[\u4e00-\u9fff]  +[A-Za-z0-9]/g;
  for (const m of String(text || '').matchAll(re)) out.push(m[0]);
  return [...new Set(out)];
}
function checkSpacing(scenario, label, text) {
  const issues = spacingIssues(text);
  if (issues.length) fail(scenario, label, `中英數字空格不一致：${issues.slice(0, 5).join('、')}`);
}
function demoCardsLabeled(scenario, label, htmlStr) {
  const chunks = String(htmlStr).split('data-demo="1"').slice(1);
  if (!chunks.length) fail(scenario, label, '示範頁沒有任何示範卡');
  chunks.forEach((chunk, i) => {
    if (!chunk.slice(0, 260).includes('示範')) fail(scenario, label, `第 ${i + 1} 張示範卡沒標示範`);
    const text = stripHtml(chunk);
    const count = (text.match(/示範/g) || []).length;
    if (count !== 1) fail(scenario, label, `第 ${i + 1} 張示範卡要只有 1 個「示範」標示（目前 ${count} 個）`);
    if (text.includes('假客戶') || text.includes('不算進數量')) fail(scenario, label, `第 ${i + 1} 張示範卡重複標示「假客戶／不算進數量」`);
  });
  const text = stripHtml(htmlStr);
  for (const bad of ['開啟通知', '寄出', '寄信', '通知權限']) {
    if (text.includes(bad)) fail(scenario, label, `示範畫面出現「${bad}」`);
  }
}
const hex = s => String(s).replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

function attrsOf(tag) {
  const out = {};
  for (const m of String(tag).matchAll(/data-([a-z0-9-]+)="([^"]*)"/gi)) out['data-' + m[1].toLowerCase()] = m[2];
  for (const m of String(tag).matchAll(/class="([^"]*)"/gi)) out['class'] = m[1];
  return out;
}
function buttonResultKey(act, attrs, stateId) {
  const msg = attrs['data-msg'] || '';
  if (act === 'toast') return 'toast:' + msg;
  if (act === 'startUsing' || act === 'skipAll' || act === 'doneQ') return 'start-demo';
  if (act === 'navBrands' || act === 'backToBrands') {
    if (stateId === 'Deal_demo' || stateId === 'Deal_real') return 'brands-back';
    if (stateId === 'Brands' || stateId === 'Brands_demo') return 'brands-current';
    return 'brands-view';
  }
  if (act === 'navHome') {
    if (stateId === 'Demo_resume') return 'resume-demo';
    if (stateId === 'Demo_slow' || stateId === 'Demo_fail') return 'home-empty';
    if (stateId === 'Home_demo1' || stateId === 'Home_demo2' || stateId === 'Home_empty' || stateId === 'Home_real') return 'home-current';
    return 'home-view';
  }
  if (act === 'resumeDemo') return 'resume-demo';
  if (act === 'endDemo' && (stateId === 'Demo_slow' || stateId === 'Demo_fail')) return 'home-empty';
  if (act === 'navMissy') return 'capture';
  if (act === 'doFeature' && attrs['data-id'] === 'record') return 'capture';
  if (['useExample', 'pickFile', 'pickTarget', 'recordField', 'doFeature', 'meddicCell', 'pickPreset'].includes(act)) {
    return act + ':' + (attrs['data-id'] || attrs['data-file'] || attrs['data-val'] || attrs['data-field'] || attrs['data-key'] || '');
  }
  return act;
}
function auditDuplicateButtons(scenario, label, htmlStr, stateId) {
  const html = String(htmlStr || '');
  const navRanges = [...html.matchAll(/<nav\b[\s\S]*?<\/nav>/g)].map(n => [n.index, n.index + n[0].length]);
  const buttons = [...html.matchAll(/<button\b([^>]*)>([\s\S]*?)<\/button>/g)];
  const seen = new Map();
  for (const b of buttons) {
    const attrs = attrsOf(b[1]);
    const act = attrs['data-act'] || '';
    if (!act) continue;
    const key = buttonResultKey(act, attrs, stateId);
    const text = stripHtml(b[2]).slice(0, 28);
    const nav = navRanges.some(([s, e]) => b.index >= s && b.index < e);
    if (seen.has(key)) {
      const prev = seen.get(key);
      if (prev.nav || nav) continue;
      fail(scenario, label, `同一頁有兩顆按鈕結果相同（${key}）：「${prev.text}」與「${text}」（${act}）`);
    } else seen.set(key, { text, nav });
  }
}
function auditStatesAll(scenario) {
  if (typeof MOCK.auditStates !== 'function') { fail(scenario, '按鈕檢查', 'index.html 沒有暴露 auditStates'); return; }
  for (const pid of ['gpu', 'food']) {
    const states = MOCK.auditStates(pid) || [];
    if (!states.length) fail(scenario, '按鈕檢查', 'auditStates 沒有回傳狀態');
    for (const st of states) auditDuplicateButtons(scenario, `狀態 ${st.id}`, st.html, st.id);
  }
}

const simulate = MOCK.simulateNewFlow;
if (typeof simulate !== 'function') {
  console.log('✗ 檢查失敗：index.html 還沒有暴露 simulateNewFlow（新流程尚未實作）');
  process.exit(1);
}
const SCENARIOS = MOCK.SCENARIOS;
const PEOPLE = MOCK.PEOPLE;
const DEAL_ORDER = ['名稱', '階段與預期成交日', '待辦', '往來', 'MEDDIC', '客戶在意的事', '聯絡人'];
const MEDDIC_NAMES = ['指標', '決策者', '決策標準', '決策流程', '痛點', '支持者'];

const PRESET_MARKERS = {
  shop: ['網路商店', '會員 App', '試用後台', '禾漾服飾', '陳雅婷', '日光選物', '慢慢生活'],
  gpu: ['GPU', 'H100', 'A100', '測試機', '山嵐 AI', '林經理', '青杉智能', '光點遊戲'],
  supp: ['保健食品', '藥局', '試吃組', '晨禾連鎖藥局', '張藥師', '綠穗藥局', '好鄰藥局', '陳列'],
  food: ['烤箱', '排煙', '餐飲', '晴禾餐飲', '陳店長', '大熊火鍋', '米滿餐飲', '試用機', '開幕']
};
const CUSTOM_NEUTRAL_CASES = [
  { name: '重現-網路商店自填', profile: { company: '我自己開的公司', sells: '幫品牌開網路商店和會員 App', target: '服飾品牌' } },
  { name: '裝修', profile: { company: '阿明裝修', sells: '裝修', target: '老屋屋主' } },
  { name: '只填公司', profile: { company: '康禾生技', sells: '', target: '' } },
  { name: '只填賣什麼', profile: { company: '', sells: '賣保健食品給藥局', target: '' } }
];

let scenarioCount = 0;
for (const pid of ['gpu', 'food']) {
  const p = PEOPLE[pid];

  // ---- A. 人物主流程：正常填寫（對應範例組）與全部跳過 ----
  for (const skip of [false, true]) {
    scenarioCount++;
    const scenario = `${p.name}（${pid}）・${skip ? '全部跳過' : '人物示範'}`;
    let flow;
    try { flow = simulate(pid, { skip }); }
    catch (e) { fail(scenario, '模擬', `simulateNewFlow 失敗：${e.message}`); continue; }
    const demo = flow.demo || {};
    if (!demo.isDemo) fail(scenario, '示範資料', '假客戶沒有 isDemo 標記');
    if (demo.counted || demo.notify || demo.email) fail(scenario, '示範資料', '示範不能計數／跳通知／寄信');
    if (!demo.customer) fail(scenario, '示範資料', '假客戶沒有名稱');
    if (demo.customer === '待補') fail(scenario, '示範資料', '假客戶名稱不能是待補');
    for (const realName of REAL_COMPANY_DENY) {
      if (JSON.stringify(demo).includes(realName)) fail(scenario, '示範資料', `假客戶用了真實公司名「${realName}」`);
    }
    if (!skip && demo.customer === p.company) fail(scenario, '示範資料', '假客戶不能等於使用者的公司');
    demoCardsLabeled(scenario, '首頁示範 1/4', flow.demoHome1Html);
    demoCardsLabeled(scenario, '首頁示範 2/4', flow.demoHome2Html);
    demoCardsLabeled(scenario, '品牌示範 3/4', flow.demoBrandsHtml);
    demoCardsLabeled(scenario, '商機示範 4/4', flow.demoDealHtml);
    if (/[0-9]+\s*家/.test(stripHtml(flow.demoBrandsHtml))) fail(scenario, '品牌示範', '示範資料算進了家數');
    const afterEndHome = stripSummary(flow.afterEndHomeHtml);
    const afterEndText = stripHtml(afterEndHome) + ' ' + stripHtml(flow.afterEndBrandsHtml);
    if (/data-demo="1"/.test(String(flow.afterEndHomeHtml) + String(flow.afterEndBrandsHtml))) fail(scenario, '結束示範', '結束示範後還有示範卡');
    if (flow.afterEndDemoActive) fail(scenario, '結束示範', '結束示範後 demo.active 還是 true');
    if (afterEndText.includes(demo.customer)) fail(scenario, '結束示範', `首頁或品牌還留著假客戶「${demo.customer}」`);
    if (afterEndText.includes('示範')) fail(scenario, '結束示範', '結束示範後畫面還出現「示範」');
    if (demo.nextStep && afterEndText.includes(demo.nextStep)) fail(scenario, '結束示範', '結束示範後還留著示範待辦');
    if (flow.afterRealDemoActive) fail(scenario, '說出真客戶', '說出真客戶後 demo.active 還是 true');
    const demoDealText = stripHtml(flow.demoDealHtml || '');
    if (!/stage-ladder/.test(flow.demoDealHtml || '')) fail(scenario, '商機頁', '示範商機頁沒有階段進度條');
    if (!/timeline/.test(flow.demoDealHtml || '')) fail(scenario, '商機頁', '示範商機頁沒有往來時間軸');
    if (!/judge-head/.test(flow.demoDealHtml || '')) fail(scenario, '商機頁', '示範商機頁沒有可收合 MEDDIC');
    if (demoDealText.includes('競爭') || /Metrics|Economic buyer|Champion|Competition/.test(demoDealText)) fail(scenario, '商機頁', '示範商機頁出現競爭或英文 MEDDIC 欄位');
    const demoDealOpen = stripHtml(flow.demoDealOpenHtml || '');
    for (const n of MEDDIC_NAMES) if (!demoDealOpen.includes(n)) fail(scenario, '商機頁', `示範 MEDDIC 展開缺少「${n}」`);
  }

  // ---- A2. 四組寫好的範例公司：內容完整、彼此不混字、錄音與例句都用自己的 ----
  if (!Array.isArray(SCENARIOS) || SCENARIOS.length !== 4) {
    scenarioCount++;
    fail('範例公司', '四組', `MOCK.SCENARIOS 要有 4 組範例公司（目前 ${Array.isArray(SCENARIOS) ? SCENARIOS.length : typeof SCENARIOS}）`);
  } else {
    const ids = SCENARIOS.map(s => s.id);
    if (!['shop', 'gpu', 'supp', 'food'].every(id => ids.includes(id))) fail('範例公司', '四組', `範例組 id 應含 shop/gpu/supp/food，現在 ${ids.join(',')}`);
    for (const sc of SCENARIOS) {
      scenarioCount++;
      const scenario = `${p.name}（${pid}）・範例「${sc.label || sc.id}」`;
      if (!sc.label || !sc.profile || !sc.profile.company || !sc.profile.sells || !sc.profile.target) { fail(scenario, '範例資料', '範例公司缺少 label／profile 欄位'); continue; }
      if (!Array.isArray(sc.targetOptions) || sc.targetOptions.length < 2) fail(scenario, '範例資料', '客戶類型選項少於 2 個');
      if (!Array.isArray(sc.examples) || sc.examples.length < 2 || sc.examples.length > 3) fail(scenario, '範例資料', `例句要有 2～3 句（現在 ${sc.examples ? sc.examples.length : 0}）`);
      const own = PRESET_MARKERS[sc.id] || [];
      let flow;
      try { flow = simulate(pid, { profile: sc.profile }); }
      catch (e) { fail(scenario, '模擬', `simulateNewFlow 失敗：${e.message}`); continue; }
      if (flow.scenarioId !== sc.id) fail(scenario, '範例辨識', `填這組範例應對到 ${sc.id}，現在是 ${flow.scenarioId}`);
      const demo = flow.demo || {};
      if (!demo.isDemo || demo.counted || demo.notify || demo.email) fail(scenario, '示範資料', '示範旗標不對');
      if (demo.customer === sc.profile.company) fail(scenario, '示範資料', '假客戶不能等於使用者的公司');
      if (demo.customer === '待補') fail(scenario, '示範資料', '假客戶名稱不能是待補');
      for (const realName of REAL_COMPANY_DENY) {
        const allJson = JSON.stringify(demo) + JSON.stringify(flow.exampleCards || []) + JSON.stringify(flow.recordingCard || '');
        if (allJson.includes(realName)) fail(scenario, '範例資料', `出現真實公司名「${realName}」`);
      }
      if (stripHtml(flow.demoHome1Html).includes('正式版會照你填的內容產生') || stripHtml(flow.demoDealHtml).includes('正式版會照你填的內容產生')) {
        fail(scenario, '示範卡片', '四組範例不應出現中性示範的「正式版會照你填的內容產生」');
      }
      demoCardsLabeled(scenario, '首頁示範 1/4', flow.demoHome1Html);
      demoCardsLabeled(scenario, '首頁示範 2/4', flow.demoHome2Html);
      demoCardsLabeled(scenario, '品牌示範 3/4', flow.demoBrandsHtml);
      demoCardsLabeled(scenario, '商機示範 4/4', flow.demoDealHtml);
      // 問卷上的客戶類型選項只能是這一組的
      const qHtml = flow.questionnaireFilledHtml || '';
      const optMatch = qHtml.match(/<div class="q-options" id="qOptions">([\s\S]*?)<\/div>/);
      const optHtml = optMatch ? optMatch[1] : '';
      const optText = stripHtml(optHtml);
      for (const opt of (sc.targetOptions || [])) if (!flat(optText).includes(flat(opt))) fail(scenario, '客戶類型選項', `問卷缺少選項「${opt}」`);
      const optBtns = (optHtml.match(/data-act="pickTarget"/g) || []).length;
      if (optBtns !== (sc.targetOptions || []).length) fail(scenario, '客戶類型選項', `選項按鈕數應為 ${sc.targetOptions.length}，現在 ${optBtns}`);
      if (optBtns < 2) fail(scenario, '客戶類型選項', '沒有可按的客戶類型選項');
      for (const [otherId, markers] of Object.entries(PRESET_MARKERS)) {
        if (otherId === sc.id) continue;
        for (const marker of markers) {
          if (flat(optText).includes(flat(marker))) fail(scenario, '客戶類型選項', `問卷選項混到別組的字「${marker}」`);
        }
      }
      // 整組示範＋Capture＋例句內容不能混到別組
      const combined = [
        stripHtml(stripSummary(flow.demoHome1Html)), stripHtml(stripSummary(flow.demoHome2Html)),
        stripHtml(flow.demoBrandsHtml), stripHtml(flow.demoDealHtml), stripHtml(flow.demoDealOpenHtml),
        stripHtml(flow.captureHtml),
        ...(flow.exampleCards || []).map(ex => `${ex.text} ${ex.card && ex.card.customer || ''} ${ex.card && ex.card.contact || ''} ${ex.card && ex.card.nextFull || ''} ${ex.card && ex.card.todo || ''}`),
        `${flow.recordingFromText || ''} ${flow.recordingCard && flow.recordingCard.customer || ''} ${flow.recordingCard && flow.recordingCard.contact || ''} ${flow.recordingCard && flow.recordingCard.nextFull || ''} ${flow.recordingCard && flow.recordingCard.todo || ''}`
      ].join(' ');
      for (const marker of own) {
        if (!flat(combined).includes(flat(marker))) fail(scenario, '範例內容', `這一組缺少自己的字「${marker}」`);
      }
      for (const [otherId, markers] of Object.entries(PRESET_MARKERS)) {
        if (otherId === sc.id) continue;
        for (const marker of markers) {
          if (flat(combined).includes(flat(marker))) fail(scenario, '範例內容', `混到別組的字「${marker}」（${otherId}）`);
          if (flat(JSON.stringify(demo)).includes(flat(marker))) fail(scenario, '示範資料', `示範物件混到別組的字「${marker}」（${otherId}）`);
          if (flat(JSON.stringify(flow.exampleCards || [])).includes(flat(marker))) fail(scenario, '例句', `例句混到別組的字「${marker}」（${otherId}）`);
          if (flat(JSON.stringify(flow.recordingCard || '')).includes(flat(marker))) fail(scenario, '錄音示範', `錄音示範混到別組的字「${marker}」（${otherId}）`);
        }
      }
      // 例句與錄音示範
      const exCards = flow.exampleCards || [];
      if (exCards.length < 2 || exCards.length > 3) fail(scenario, '例句', `例句要有 2～3 句，現在 ${exCards.length} 句`);
      for (const ex of exCards) {
        if (!ex.text || !ex.card) { fail(scenario, '例句', '例句缺少文字或結果'); continue; }
        if (ex.card.customer === '待補' || !ex.card.customer) fail(scenario, '例句', `例句「${ex.text}」結果是待補客戶`);
        checkText(scenario, `例句結果「${ex.text.slice(0, 14)}…」`, `${ex.card.customer} ${ex.card.contact || ''} ${ex.card.nextFull || ''} ${ex.card.todo || ''} ${ex.card.when || ''}`, ex.text);
        checkSpacing(scenario, `例句「${ex.text.slice(0, 14)}…」`, `${ex.text} ${ex.card.customer} ${ex.card.contact || ''} ${ex.card.nextFull || ''} ${ex.card.todo || ''}`);
      }
      if (!flow.recordingCard || flow.recordingCard.customer === '待補' || !flow.recordingCard.customer) {
        fail(scenario, '錄音示範', '錄音示範沒有自己的真客戶結果');
      } else {
        checkText(scenario, '錄音示範', `${flow.recordingCard.customer} ${flow.recordingCard.contact || ''} ${flow.recordingCard.nextFull || ''} ${flow.recordingCard.todo || ''} ${flow.recordingCard.when || ''}`, flow.recordingFromText || '');
      }
      if (!stripHtml(flow.captureHtml || '').includes('實際由模型判斷')) fail(scenario, 'Capture', '例句沒有標「實際由模型判斷」');
      if (((flow.captureHtml || '').match(/data-act="useExample"/g) || []).length !== exCards.length) fail(scenario, 'Capture', 'Capture 顯示的例句數和資料不一致');
      // 這一組的例句跑真客戶流程
      const first = exCards[0];
      if (first) {
        let rf;
        try { rf = simulate(pid, { profile: sc.profile, realText: first.text, typed: true }); }
        catch (e) { fail(scenario, '真客戶例句', e.message); }
        if (rf) {
          const card = rf.realCard || {};
          if (card.customer !== first.card.customer) fail(scenario, '真客戶例句', `結果客戶應是「${first.card.customer}」，現在是「${card.customer}」`);
          if (card.contact !== (first.card.contact || '')) fail(scenario, '真客戶例句', `結果聯絡人不對：${card.contact}`);
          if (card.nextFull !== first.card.nextFull) fail(scenario, '真客戶例句', `結果下一步不對：${card.nextFull}`);
          const allowed = `${sc.profile.company} ${sc.profile.sells} ${sc.profile.target} ${first.text}`;
          for (const [lbl, htmlStr] of [['真客戶首頁', rf.realHomeHtml], ['真客戶品牌', rf.realBrandsHtml], ['真客戶商機頁', rf.realDealHtml]]) {
            const raw = stripHtml(htmlStr || '').replace(/MEDDIC\s*\d+／6\s*有依據/g, 'MEDDIC 有依據');
            checkText(scenario, lbl, raw, allowed);
            for (const [otherId, markers] of Object.entries(PRESET_MARKERS)) {
              if (otherId === sc.id) continue;
              for (const marker of markers) if (flat(raw).includes(flat(marker))) fail(scenario, lbl, `真客戶頁混到別組的字「${marker}」`);
            }
          }
        }
      }
      // 整組文字空格一致＋不出現舊文案
      const allText = stripHtml(flow.questionnaireFilledHtml) + ' ' + combined + ' ' + stripHtml(flow.recordingHtml);
      checkSpacing(scenario, '示範＋問卷＋例句', allText);
      if (allText.includes('最常追') || allText.includes('哪一類客戶')) fail(scenario, '文案一致', '還有「最常追／哪一類客戶」舊文案');
      // 結束示範要清空
      const afterEndText = stripHtml(stripSummary(flow.afterEndHomeHtml)) + ' ' + stripHtml(flow.afterEndBrandsHtml);
      if (/data-demo="1"/.test(String(flow.afterEndHomeHtml) + String(flow.afterEndBrandsHtml))) fail(scenario, '結束示範', '結束示範後還有示範卡');
      if (afterEndText.includes('示範')) fail(scenario, '結束示範', '結束示範後畫面還出現「示範」');
    }
  }

  // ---- A3. 自填內容不屬於四組：只出現在記住的那一行與欄位，示範中性通順、有註記、不出選項 ----
  for (const c of CUSTOM_NEUTRAL_CASES) {
    scenarioCount++;
    const scenario = `${p.name}（${pid}）・自填中性「${c.name}」`;
    let flow;
    try { flow = simulate(pid, { profile: c.profile }); }
    catch (e) { fail(scenario, '模擬', `simulateNewFlow 失敗：${e.message}`); continue; }
    if (flow.scenarioId) fail(scenario, '自填中性', `不屬於四組卻套了範例組 ${flow.scenarioId}`);
    const words = [c.profile.company, c.profile.sells, c.profile.target].filter(Boolean);
    const summaryMatch = String(flow.demoHome1Html || '').match(/<button class="summary-line"[\s\S]*?<\/button>/);
    const summaryText = stripHtml(summaryMatch ? summaryMatch[0] : '');
    for (const w of words) {
      if (!flat(summaryText).includes(flat(w))) fail(scenario, '摘要行', `首頁摘要沒有照原字記住「${w}」`);
    }
    const home1NoSummary = stripSummary(flow.demoHome1Html);
    const home2NoSummary = stripSummary(flow.demoHome2Html);
    const combined = [
      stripHtml(home1NoSummary), stripHtml(home2NoSummary), stripHtml(flow.demoBrandsHtml),
      stripHtml(flow.demoDealHtml), stripHtml(flow.demoDealOpenHtml), stripHtml(flow.captureHtml),
      ...(flow.exampleCards || []).map(ex => `${ex.text} ${ex.card && ex.card.customer || ''}`),
      `${flow.recordingFromText || ''} ${flow.recordingCard && flow.recordingCard.customer || ''}`
    ].join(' ');
    for (const w of words) {
      if (flat(combined).includes(flat(w))) fail(scenario, '自填內容外洩', `自填的「${w}」被拼進示範／例句／其他句子`);
      if (flat(JSON.stringify(flow.demo || {})).includes(flat(w))) fail(scenario, '示範物件', `示範資料含自填內容「${w}」`);
      if (flat(JSON.stringify(flow.exampleCards || [])).includes(flat(w))) fail(scenario, '例句', `例句含自填內容「${w}」`);
      if (flat(JSON.stringify(flow.recordingCard || '')).includes(flat(w))) fail(scenario, '錄音示範', `錄音示範含自填內容「${w}」`);
    }
    const demo = flow.demo || {};
    if (demo.isDemo !== true || demo.counted || demo.notify || demo.email) fail(scenario, '示範資料', '示範旗標不對');
    if (demo.nextStep !== '約時間介紹產品') fail(scenario, '中性示範', `下一步應是中性通順的「約時間介紹產品」，現在是「${demo.nextStep}」`);
    if (demo.customer === '待補' || !demo.customer) fail(scenario, '中性示範', '示範客戶名稱不對');
    const note = '正式版會照你填的內容產生';
    for (const [lbl, htmlStr] of [['首頁示範 1/4', flow.demoHome1Html], ['首頁示範 2/4', flow.demoHome2Html], ['商機示範 4/4', flow.demoDealHtml]]) {
      if (!stripHtml(htmlStr || '').includes(note)) fail(scenario, lbl, `沒有註明「${note}」`);
    }
    if (/data-act="pickTarget"/.test(flow.questionnaireFilledHtml || '')) fail(scenario, '客戶類型選項', '自填內容時不應出現客戶類型選項');
    if (!flow.questionnaireFilledHtml || !flow.questionnaireFilledHtml.includes('q-target-hint')) fail(scenario, '客戶類型選項', '缺少「誰最有機會買單，隨便打字或錄音」提示');
    checkSpacing(scenario, '自填中性畫面', stripHtml(flow.demoHome1Html) + ' ' + stripHtml(flow.demoDealHtml) + ' ' + stripHtml(flow.captureHtml));
    demoCardsLabeled(scenario, '首頁示範 1/4', flow.demoHome1Html);
    demoCardsLabeled(scenario, '商機示範 4/4', flow.demoDealHtml);
  }

  // ---- A4. 空問卷：不能先出人物行業選項 ----
  scenarioCount++;
  {
    const scenario = `${p.name}（${pid}）・空問卷`;
    let emptyFlow;
    try { emptyFlow = simulate(pid, {}); } catch (e) { fail(scenario, '模擬', e.message); }
    const qHtml = emptyFlow?.questionnaireHtml || '';
    const qText = stripHtml(qHtml);
    for (const need of ['公司', '賣什麼', '哪種客戶最適合你們', '公司資料', '好了，開始', '一次用說的講完']) {
      if (!qText.includes(need)) fail(scenario, '一頁填完', `缺少「${need}」`);
    }
    if (!flat(stripHtml(qHtml)).includes(flat('誰最有機會買單，隨便打字或錄音')) || !qHtml.includes('q-target-hint')) fail(scenario, '一頁填完', '客戶欄位提示不是完整可見的「誰最有機會買單，隨便打字或錄音」');
    if (qText.includes('最常追') || qText.includes('哪一類客戶') || qText.includes('開始使用') || qText.includes('先跳過')) fail(scenario, '一頁填完', '舊文案（最常追／哪一類客戶／開始使用／先跳過）還在');
    if ((qHtml.match(/<input/g) || []).length < 4) fail(scenario, '一頁填完', '欄位沒有並排在同一頁');
    if (/data-act="pickPreset"|preset-box|preset-btn/.test(qHtml) || qText.includes('範例公司') || qText.includes('示意用')) fail(scenario, '範例公司', '畫面上還出現範例公司區塊');
    if (/data-act="startUsing"|data-act="skipAll"/.test(qHtml) || qText.includes('開始使用') || qText.includes('先跳過')) fail(scenario, '離開按鈕', '畫面上還有「開始使用」或「先跳過」');
    const redBtns = (qHtml.match(/class="pill rec[^"]*"/g) || []).length;
    if (redBtns !== 1) fail(scenario, '紅主鈕', `問卷要有且只有 1 顆實心紅按鈕，現在 ${redBtns} 顆`);
    if (!/<button[^>]*class="pill rec[^"]*"[^>]*data-act="recordAll"|<button[^>]*data-act="recordAll"[^>]*class="pill rec/.test(qHtml)) fail(scenario, '紅主鈕', '「一次用說的講完」不是實心紅按鈕');
    if (!/<button[^>]*data-act="doneQ"[^>]*>好了，開始<\/button>/.test(qHtml)) fail(scenario, '離開按鈕', '底部沒有固定文字「好了，開始」');
    if (qHtml.indexOf('data-act="recordAll"') > qHtml.indexOf('class="q-card"')) fail(scenario, '紅主鈕', '「一次用說的講完」沒有排在表單前面');
    if (!/class="[^"]*\bq-intro\b/.test(qHtml) || (qHtml.match(/class="lb"/g) || []).length < 3) fail(scenario, '開頭斷句', '開頭句沒有用語意斷行樣式');
    if (!flat(qText).includes(flat('先填一下你的公司資料。每一題都能用說的或打字，沒填也能開始。'))) fail(scenario, '開頭斷句', '開頭句文字不完整');
    if (!/text-wrap:\s*pretty/.test(html)) fail(scenario, '中文斷句', '沒有 text-wrap: pretty 全域設定');
    if (!html.includes('Intl.Segmenter')) fail(scenario, '中文斷句', '沒有用 Segmenter 做中文詞界斷點');
    if ((html.match(/data-preset-tool=/g) || []).length < 4) fail(scenario, '工具範例', '四組範例公司沒有移到工具面板');
    if (/data-act="pickTarget"/.test(qHtml)) fail(scenario, '一頁填完', '還沒選範例或填賣什麼就出現客戶選項');
    for (const bad of ['AI 新創團隊', '大學實驗室', '遊戲公司', '連鎖餐飲', '中央廚房', '加盟主']) {
      if (qText.includes(bad)) fail(scenario, '一頁填完', `還沒填賣什麼就出現人物選項「${bad}」`);
    }
    if (!flat(qText).includes(flat('誰最有機會買單，隨便打字或錄音'))) fail(scenario, '一頁填完', '空問卷沒有完整提示「誰最有機會買單，隨便打字或錄音」');
    for (const bad of ['不擋其他題', '不擋開始使用', '不擋']) if (qText.includes(bad)) fail(scenario, '一頁填完', `工程師說法「${bad}」還在`);
    if (!stripHtml(emptyFlow?.partialHtml || '').includes('只聽懂一部分')) fail(scenario, '錄音只聽懂一部分', '沒有標示只聽懂一部分');
    if (!stripHtml(emptyFlow?.slowHtml || '').includes('示範')) fail(scenario, '產生示範很慢', '沒有畫慢的狀態');
    if (!(stripHtml(emptyFlow?.failHtml || '').includes('失敗') || stripHtml(emptyFlow?.failHtml || '').includes('沒生成'))) fail(scenario, '產生示範失敗', '沒有畫失敗的狀態');
    if (!stripHtml(emptyFlow?.resumeHtml || '').includes('繼續') && !stripHtml(emptyFlow?.resumeHtml || '').includes('回來')) fail(scenario, '示範中途離開', '沒有畫離開再回來');
    checkSpacing(scenario, '空問卷', qText);
  }

  // ---- B. 真客戶：錄音（人物原句）不能編造，示範清空 ----
  for (const skip of [false, true]) {
    scenarioCount++;
    const scenario = `${p.name}（${pid}）・真客戶錄音${skip ? '（跳過）' : ''}`;
    const text = p.self.sentence;
    let flow;
    try { flow = simulate(pid, { skip, realText: text, typed: false }); }
    catch (e) { fail(scenario, '模擬', `simulateNewFlow 失敗：${e.message}`); continue; }
    const allowed = (skip ? '' : `${p.company} ${p.sells} ${p.target}`) + ' ' + text;
    const card = flow.realCard || {};
    if (flow.demoActiveAfterReal) fail(scenario, '真客戶', '真客戶進來後示範還在');
    for (const [lbl, htmlStr] of [['真客戶首頁', flow.realHomeHtml], ['真客戶品牌', flow.realBrandsHtml], ['真客戶商機頁', flow.realDealHtml]]) {
      const rawText = stripHtml(htmlStr || '').replace(/MEDDIC\s*\d+／6\s*有依據/g, 'MEDDIC 有依據');
      checkText(scenario, lbl, rawText, allowed);
    }
    for (const bad of ['示範', '山嵐 AI', '晴禾餐飲', '晨光商行', '林經理', '陳店長']) {
      if (stripHtml(flow.realHomeHtml).includes(bad) || stripHtml(flow.realBrandsHtml).includes(bad)) fail(scenario, '真客戶', `真客戶首頁／品牌出現示範殘留「${bad}」`);
    }
    if (!flow.recordingHtml || stripHtml(flow.recordingHtml).includes('我在追')) fail(scenario, '錄音畫面', '錄音畫面出現逐字稿');
    if (card.customer === '待補') fail(scenario, '真客戶', '客戶名不能是待補');
    if (card.customer && card.customer !== '待補' && !text.includes(card.customer)) fail(scenario, '真客戶', `客戶名「${card.customer}」不在原句`);
    if (!stripHtml(flow.realHomeHtml).includes(card.customer)) fail(scenario, '真客戶', '首頁沒出現客戶名');
    if (flow.realHomeHtml.includes(`${p.company} · 剛剛記的`)) fail(scenario, '真客戶卡片', '真客戶卡片還寫使用者自己的公司');
    const dealText = stripHtml(flow.realDealHtml || '');
    let last = -1;
    for (const sec of DEAL_ORDER) {
      const idx = dealText.indexOf(sec);
      if (idx < 0) fail(scenario, '商機頁', `缺少段落「${sec}」`);
      else if (idx < last) fail(scenario, '商機頁', `段落順序錯誤：「${sec}」`);
      else last = idx;
    }
    if (dealText.includes('推進清單')) fail(scenario, '商機頁', '不應有推進清單');
    if (!/stage-ladder/.test(flow.realDealHtml || '')) fail(scenario, '商機頁', '真商機頁沒有階段進度條');
    if (!/timeline/.test(flow.realDealHtml || '')) fail(scenario, '商機頁', '真商機頁沒有往來時間軸');
    if (!/judge-head/.test(flow.realDealHtml || '')) fail(scenario, '商機頁', '真商機頁沒有可收合 MEDDIC');
    if (dealText.includes('競爭') || /Metrics|Economic buyer|Decision criteria|Champion|Competition/.test(dealText)) fail(scenario, '商機頁', '真商機頁出現競爭或英文 MEDDIC 欄位');
    const openText = stripHtml(flow.realDealOpenHtml || '');
    for (const n of MEDDIC_NAMES) if (!openText.includes(n)) fail(scenario, '商機頁', `真 MEDDIC 展開缺少「${n}」`);
    if (!flow.realHomeHtml.includes('剛剛記的')) fail(scenario, '真客戶卡片', '真客戶卡片缺少「剛剛記的」');
  }

  // ---- C. 任意打字保留原句與說明，不建卡；沒聽出客戶名只問一家 ----
  scenarioCount++;
  {
    const scenario = `${p.name}（${pid}）・任意輸入與問一家`;
    const arbitraryText = '今天跟朋友聊了毛衣編織的事，他說週末再看看';
    let flow;
    try { flow = simulate(pid, { profile: CUSTOM_NEUTRAL_CASES[1].profile, realText: arbitraryText, typed: true, arbitrary: true }); }
    catch (e) { fail(scenario, '模擬', e.message); }
    if (flow) {
      const arbText = stripHtml(flow.arbitraryHtml || '');
      if (!arbText.includes(arbitraryText)) fail(scenario, '任意打字', '原句沒有留著');
      if (!arbText.includes('不會真的讀懂')) fail(scenario, '任意打字', '沒有說明示意稿不會真的讀懂');
      if (arbText.includes('待補') || /給待補|寫給待補/.test(arbText)) fail(scenario, '任意打字', '出現待補客戶或待補字');
      if (flow.realCard) fail(scenario, '任意打字', '任意打字不應建立客戶卡');
      const askText = stripHtml(flow.askHtml || '');
      if (!askText.includes('是哪一家')) fail(scenario, '沒聽出客戶名', '沒有畫「是哪一家」');
      if (askText.includes('待補') || askText.includes('示範')) fail(scenario, '沒聽出客戶名', '問哪一家的畫面出現待補或示範');
    }
  }
}

// ---- D2. 先跳過要保留已填內容、首頁照樣記得；四組在工具、不在畫面；全狀態文案與按鈕去重 ----
scenarioCount++;
{
  const scenario = '好了，開始與範例位置';
  if (typeof MOCK.simulateSkip !== 'function') {
    fail(scenario, '好了，開始', 'index.html 沒有暴露 simulateSkip（無法驗證按好了，開始保留內容）');
  } else {
    const custom = { company: '阿明裝修', sells: '裝修', target: '老屋屋主' };
    for (const pid of ['gpu', 'food']) {
      const out = MOCK.simulateSkip(pid, custom);
      const summary = stripHtml(out.summary || '');
      for (const w of Object.values(custom)) {
        if (!flat(summary).includes(flat(w))) fail(scenario, '好了，開始', `按好了，開始後首頁沒有記住「${w}」`);
      }
      if (!stripHtml(out.html || '').includes('正式版會照你填的內容產生')) fail(scenario, '好了，開始', '自填內容按好了，開始後沒有中性示範註記');
      if ((out.demo && out.demo.nextStep) !== '約時間介紹產品') fail(scenario, '好了，開始', '自填內容按好了，開始後示範被拼字');
    }
    const sc0 = Array.isArray(SCENARIOS) && SCENARIOS[0];
    if (sc0) {
      const out = MOCK.simulateSkip('gpu', sc0.profile);
      if (!stripHtml(out.html || '').includes(sc0.demo.customer)) fail(scenario, '好了，開始', '選了範例後按好了，開始，示範沒有用那一組');
      if (stripHtml(out.summary || '').includes(sc0.profile.company) === false) fail(scenario, '好了，開始', '選了範例後按好了，開始，摘要沒有記住公司');
    }
  }
  if (typeof MOCK.auditStates === 'function') {
    for (const pid of ['gpu', 'food']) {
      for (const st of (MOCK.auditStates(pid) || [])) {
        const t = stripHtml(st.html || '');
        if (t.includes('最常追') || t.includes('哪一類客戶')) fail(scenario, `狀態 ${st.id}`, '畫面還有「最常追／哪一類客戶」舊文案');
        if (t.includes('範例公司') || t.includes('示意用') || /data-act="pickPreset"|preset-btn|preset-box/.test(st.html || '')) fail(scenario, `狀態 ${st.id}`, '畫面上還出現範例公司');
        if (t.includes('先跳過') || t.includes('開始使用')) fail(scenario, `狀態 ${st.id}`, '畫面還有「先跳過／開始使用」');
        if (st.id === 'Notif_perm' && pid === 'food') {
          if (!t.includes('到時候才叫得到你')) fail(scenario, '通知面板', '沒有提醒時間時通知面板只剩半句「才叫得到你。」');
        }
      }
    }
  }
  // 首頁摘要、修改面板、錄音提示都要用新說法
  let qflow;
  try { qflow = simulate('gpu', { profile: { company: '康禾生技', sells: '賣保健食品給藥局', target: '連鎖藥局' } }); } catch (e) { fail(scenario, '模擬', e.message); }
  if (qflow) {
    if (!flat(qflow.demoHome1Html).includes(flat('最適合你們的客戶是'))) fail(scenario, '首頁摘要', '摘要沒有改成「最適合你們的客戶是…」的意思');
    if (stripHtml(qflow.demoHome1Html).includes('最常追')) fail(scenario, '首頁摘要', '摘要還有「最常追」');
  }
  if (typeof MOCK.auditStates === 'function') {
    const states = MOCK.auditStates('gpu');
    const edit = states.find(x => x.id === 'Home_edit');
    if (edit && !flat(stripHtml(edit.html)).includes(flat('哪種客戶最適合你們'))) fail(scenario, '修改面板', '修改面板欄位名沒有改');
    const rec = states.find(x => x.id === 'Q_recording');
    if (rec && !flat(stripHtml(rec.html)).includes(flat('哪種客戶最適合你們'))) fail(scenario, '錄音提示', '錄音提示沒有改成「哪種客戶最適合你們」');
  }
  auditStatesAll(scenario);
  // 結束示範後空的品牌頁也檢查按鈕重複
  try {
    const emptyFlow = simulate('gpu', { skip: true });
    auditDuplicateButtons(scenario, '空品牌頁', emptyFlow.afterEndBrandsHtml, 'Brands');
    auditDuplicateButtons(scenario, '自填首頁', simulate('gpu', { profile: { company: '阿明裝修', sells: '裝修', target: '老屋屋主' } }).demoHome1Html, 'Home_demo1');
  } catch (e) { fail(scenario, '模擬', e.message); }
}

// ---- D3. 斷句檢查：用無頭 Chromium 在四種設定實際量每一行（四組範例＋一組自填、全部 30 狀態＋MEDDIC 展開） ----
const LINE_STATES = [
  'Q','Q_partial','Q_url_reading','Q_url_slow','Q_url_fail','Q_file','Q_file_reading','Q_file_fail','Q_recording','Mic_perm','Mic_denied',
  'Home_demo1','Home_demo2','Brands_demo','Deal_demo','Demo_slow','Demo_fail','Demo_resume','Home_empty','Home_edit','Home_real','Brands','Deal_real',
  'Capture','Capture_ask','Capture_recording','Notif_perm','Settings','Startup','Startup_failed'
];
const LINE_SETTINGS = [
  { w: 412, h: 915, k: 1 }, { w: 360, h: 740, k: 1 },
  { w: 412, h: 915, k: 1.3 }, { w: 360, h: 740, k: 1.3 }
];
const LINE_PROFILES = ['shop', 'gpu', 'supp', 'food', 'custom'];
const TRACKED_TERMS = (() => {
  const dyn = [];
  for (const p of Object.values(PEOPLE)) {
    dyn.push(p.company, p.name, p.fullName, p.self && p.self.customer, p.example && p.example.customer, ...(p.q2Options || []));
  }
  for (const sc of (Array.isArray(SCENARIOS) ? SCENARIOS : [])) {
    dyn.push(sc.profile.company, sc.profile.target, sc.demo.customer, sc.demo.contact, ...sc.targetOptions);
    for (const ex of sc.examples) dyn.push(ex.card.customer, ex.card.contact);
  }
  const manual = [
    '指標','決策者','決策標準','決策流程','痛點','支持者','客戶在意的事','階段與預期成交日',
    '網路商店','會員 App','試用後台','試用成果','保健食品','試吃組','連鎖藥局','社區藥局','連鎖餐飲','中央廚房','商用廚房',
    '測試機','測試方案','GPU 伺服器','GPU 測試機','H100','A100','試用機','烤箱','排煙','開幕日','開幕前','陳列位置','進貨價',
    '一次用說的講完','好了，開始','哪種客戶最適合你們','誰最有機會買單','隨便打字或錄音','先填一下','每一題','沒填也能開始','打給','寄給','傳給','交給','送給','寫給','先給','提供給','發給','賣給','留給','帶給',
    '禾日商行','青禾工作室','周經理','李小姐','晨光商行','王老闆','阿明裝修','老屋屋主'
  ];
  const terms = [...new Set([...manual, ...dyn].map(x => String(x || '').trim()).filter(Boolean))]
    .filter(t => t.length <= 10 && !/[。！？]/.test(t))
    .sort((a, b) => b.length - a.length)
    .map(t => t.split(/\s+/).map(part => part.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')).join('\\s*'));
  const patterns = [
    '\\d+(?:\\.\\d+)?\\s*(?:張|天|小時|個|家|次|月|週|元|台|份|人|%|％|卡|MB|KB|GB|日|年|分鐘|秒)',
    '(?:今天|明天|明早|明晚|後天|下週[一二三四五六日天]|這週[一二三四五六日天]|週[一二三四五六日天]|下下週[一二三四五六日天]|(?:這個|下個)?月底(?:前)?|開幕前|開幕日|\\d{1,2}月\\d{1,2}日)',
    '(?:今天|明天|明早|明晚|後天)?\\s*\\d{1,2}[:：]\\d{2}'
  ];
  return new RegExp([...terms, ...patterns].join('|'), 'g');
})();
const LINE_PUNCT = /^[，。、；：！？）」』】》〉%％,.;:!?]/;
const SEG_ZH = new Intl.Segmenter('zh-Hant', { granularity: 'word' });

function pageMeasureFn() {
  const screen = document.querySelector('#screen');
  const errors = [];
  if (document.documentElement.scrollWidth > innerWidth + 1) errors.push('頁面橫向溢出');
  if (screen.scrollWidth > screen.clientWidth + 5) errors.push('App 畫面橫向溢出');
  for (const el of screen.querySelectorAll('input, textarea, select, button')) {
    const r = el.getBoundingClientRect();
    if (r.width > 0 && (r.right > innerWidth + 1.5 || r.left < -1.5)) {
      errors.push('控制項超出畫面：' + (el.id || el.className || el.tagName));
    }
  }
  const ownerOf = el => {
    let cur = el;
    while (cur && cur.parentElement) {
      if (cur.matches && cur.matches('.w,.nw,.cl,.hint-clause,.file-part')) { cur = cur.parentElement; continue; }
      const cs = getComputedStyle(cur);
      if (!['inline', 'contents'].includes(cs.display)) return cur;
      cur = cur.parentElement;
    }
    return el;
  };
  const ownerMap = new Map();
  const walker = document.createTreeWalker(screen, NodeFilter.SHOW_TEXT);
  while (walker.nextNode()) {
    const node = walker.currentNode;
    const val = node.nodeValue;
    if (!val || !val.trim()) continue;
    const parent = node.parentElement;
    if (!parent) continue;
    if (parent.closest('svg, .sr-only, .ghost-word, .sbar, .rec-timer')) continue;
    const cs = getComputedStyle(parent);
    if (cs.visibility === 'hidden' || cs.display === 'none') continue;
    const owner = ownerOf(parent);
    if (!owner) continue;
    const range = document.createRange();
    for (let i = 0; i < val.length; i++) {
      const ch = val[i];
      if (/\s/.test(ch)) continue;
      range.setStart(node, i); range.setEnd(node, i + 1);
      const rects = range.getClientRects();
      if (!rects.length) continue;
      const r = rects[0];
      if (r.width === 0 && r.height === 0) continue;
      let data = ownerMap.get(owner);
      if (!data) { data = { chars: [] }; ownerMap.set(owner, data); }
      data.chars.push({ ch, top: r.top, bottom: r.bottom, left: r.left, right: r.right, h: r.height });
    }
  }
  const items = [];
  for (const [owner, data] of ownerMap) {
    const chars = data.chars;
    if (!chars.length) continue;
    const or = owner.getBoundingClientRect();
    for (const c of chars) {
      if (c.right > innerWidth + 1.5 || c.left < -1.5) {
        errors.push(`文字超出畫面：「${c.ch}」`);
        break;
      }
      if ((or.width > 0 || or.height > 0) && (c.right > or.right + 2.5 || c.left < or.left - 2.5)) {
        errors.push(`文字被容器裁切：「${c.ch}」於 ${String(owner.className || owner.tagName).slice(0, 28)}`);
        break;
      }
    }
    chars.sort((a, b) => (a.top - b.top) || (a.left - b.left));
    const rows = [];
    for (const c of chars) {
      const cy = (c.top + c.bottom) / 2;
      let row = rows.find(r => Math.abs(r.cy - cy) < Math.max(4, c.h * 0.42));
      if (!row) { row = { cy, chars: [], n: 0 }; rows.push(row); }
      row.chars.push(c);
      row.n += 1;
      row.cy = (row.cy * (row.n - 1) + cy) / row.n;
    }
    rows.sort((a, b) => a.cy - b.cy);
    const lines = rows.map(r => {
      r.chars.sort((a, b) => a.left - b.left);
      return r.chars.map(c => c.ch).join('');
    }).filter(Boolean);
    if (lines.length > 1) {
      const cls = (owner.className && String(owner.className).slice(0, 36)) || owner.tagName;
      items.push({ cls, lines });
    }
  }
  for (const el of screen.querySelectorAll('.w, .nw, .lb')) {
    const cs = getComputedStyle(el);
    if (cs.display === 'none' || el.closest('[hidden]')) continue;
    const r = el.getBoundingClientRect();
    if (r.width === 0 && r.height === 0) continue;
    const range = document.createRange();
    range.selectNodeContents(el);
    const rects = [...range.getClientRects()].filter(x => x.width > 0 && x.height > 0);
    if (new Set(rects.map(x => Math.round(x.top))).size > 1) {
      errors.push(`詞被拆到兩行：「${el.textContent}」`);
    }
  }
  return { errors, items };
}

function lineItemIssues(item) {
  const issues = [];
  for (const line of item.lines) {
    if (LINE_PUNCT.test(line)) issues.push(`標點落在行首「${line.slice(0, 8)}」`);
  }
  const full = item.lines.join('');
  const bounds = [];
  let acc = 0;
  for (let i = 0; i < item.lines.length - 1; i++) { acc += item.lines[i].length; bounds.push(acc); }
  for (const m of full.matchAll(TRACKED_TERMS)) {
    const start = m.index, end = start + m[0].length;
    if (bounds.some(b => start < b && b < end)) {
      issues.push(`拆到詞／數量／名稱「${m[0]}」`);
      if (issues.length >= 3) break;
    }
  }
  if (issues.length < 3) {
    for (const seg of SEG_ZH.segment(full)) {
      const tok = seg.segment;
      if (tok.length < 2 || /^\s+$/.test(tok) || !/[\u4e00-\u9fffA-Za-z0-9]/.test(tok)) continue;
      const start = seg.index, end = start + tok.length;
      if (bounds.some(b => start < b && b < end)) {
        issues.push(`拆到詞「${tok}」`);
        if (issues.length >= 3) break;
      }
    }
  }
  if (item.lines.length > 1) {
    const last = item.lines[item.lines.length - 1].replace(/[，。、；：！？）」』】》〉]/g, '');
    if (last.length <= 2 && /[\u4e00-\u9fff]/.test(last)) issues.push(`行尾剩一兩個字「${last}」`);
  }
  return [...new Set(issues)];
}

function findChrome() {
  for (const p of [process.env.CHROME_PATH, '/usr/bin/chromium', '/usr/bin/chromium-browser', '/usr/bin/google-chrome', '/usr/bin/google-chrome-stable']) {
    if (p && fs.existsSync(p)) return p;
  }
  return null;
}
async function runLineBreakCheck() {
  const scenario = '斷句檢查（412×915／360×740 × 100%／130%）';
  scenarioCount++;
  const chrome = findChrome();
  if (!chrome) { fail(scenario, '瀏覽器', '找不到 Chromium，無法實際量斷行'); return; }
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'onb498-'));
  const proc = spawn(chrome, ['--headless=new', '--no-sandbox', '--disable-gpu', '--hide-scrollbars', '--remote-debugging-port=0', `--user-data-dir=${dir}`], { stdio: ['ignore', 'ignore', 'pipe'] });
  let stderr = '';
  let wsUrl = null;
  proc.stderr.on('data', d => {
    stderr += d.toString();
    const m = stderr.match(/DevTools listening on (ws:\/\/\S+)/);
    if (m && !wsUrl) wsUrl = m[1];
  });
  const cleanup = () => { try { proc.kill(); } catch {} try { fs.rmSync(dir, { recursive: true, force: true }); } catch {} };
  try {
    await new Promise((resolve, reject) => {
      const t = setInterval(() => { if (wsUrl) { clearInterval(t); resolve(); } }, 20);
      setTimeout(() => { clearInterval(t); reject(new Error('Chromium 啟動逾時：' + stderr.slice(0, 200))); }, 15000);
    });
    const ws = new WebSocket(wsUrl);
    await new Promise((resolve, reject) => { ws.addEventListener('open', resolve); ws.addEventListener('error', reject); });
    let msgId = 0;
    const pending = new Map();
    const waiters = new Map();
    ws.addEventListener('message', ev => {
      const msg = JSON.parse(ev.data);
      if (msg.id && pending.has(msg.id)) {
        const { resolve, reject } = pending.get(msg.id);
        pending.delete(msg.id);
        if (msg.error) reject(new Error(JSON.stringify(msg.error)));
        else resolve(msg.result);
        return;
      }
      if (msg.method && waiters.has(msg.method)) {
        for (const fn of waiters.get(msg.method)) fn(msg.params);
        waiters.delete(msg.method);
      }
    });
    const send = (method, params = {}, sessionId) => {
      const id = ++msgId;
      return new Promise((resolve, reject) => {
        pending.set(id, { resolve, reject });
        ws.send(JSON.stringify({ id, method, params, ...(sessionId ? { sessionId } : {}) }));
      });
    };
    const { targetId } = await send('Target.createTarget', { url: 'about:blank' });
    const { sessionId } = await send('Target.attachToTarget', { targetId, flatten: true });
    await send('Page.enable', {}, sessionId);
    await send('Runtime.enable', {}, sessionId);
    await send('Emulation.setDeviceMetricsOverride', { width: 412, height: 915, deviceScaleFactor: 1, mobile: true }, sessionId);
    const url = pathToFileURL(path.join(here, 'index.html')).href + '?shot=1&rm=1&s=Q&persona=gpu&k=1';
    const load = () => new Promise((resolve, reject) => {
      const list = waiters.get('Page.loadEventFired') || new Set();
      const done = () => { clearTimeout(t); resolve(); };
      list.add(done);
      waiters.set('Page.loadEventFired', list);
      const t = setTimeout(() => reject(new Error('頁面載入逾時')), 15000);
    });
    const loaded = load();
    await send('Page.navigate', { url }, sessionId);
    await loaded;
    const evalExpr = async expr => {
      const r = await send('Runtime.evaluate', { expression: expr, returnByValue: true }, sessionId);
      if (r.exceptionDetails) throw new Error(r.exceptionDetails.text || 'Runtime evaluate 失敗');
      return r.result && r.result.value;
    };
    const hasSetView = await evalExpr('typeof window.__MOCK__ === "object" && typeof window.__MOCK__.setView === "function"');
    const measureStr = `(${pageMeasureFn.toString()})()`;
    let pagesChecked = 0;
    if (hasSetView) {
      for (const preset of LINE_PROFILES) {
        for (const st of LINE_SETTINGS) {
          await send('Emulation.setDeviceMetricsOverride', { width: st.w, height: st.h, deviceScaleFactor: 1, mobile: true }, sessionId);
          for (const sid of LINE_STATES) {
            await evalExpr(`window.__MOCK__.setView('gpu', ${JSON.stringify(sid)}, ${JSON.stringify(preset)}, ${st.k}); true`);
            let res = await evalExpr(measureStr);
            pagesChecked++;
            let problems = [...res.errors];
            // 1) 處理後文字必須和原文一字不差
            const textEq = await evalExpr(`(() => {
              const raw = window.__MOCK__.rawState('gpu', ${JSON.stringify(sid)}, ${JSON.stringify(preset)}, ${st.k}, false);
              const d = document.createElement('div'); d.innerHTML = raw;
              const live = document.querySelector('#screen').textContent.replace(/00:\\d{2}/g, '00:XX');
              const orig = d.textContent.replace(/00:\\d{2}/g, '00:XX');
              if (live === orig) return null;
              let i = 0; while (i < live.length && i < orig.length && live[i] === orig[i]) i++;
              return '原文「' + orig.slice(Math.max(0, i - 12), i + 18) + '」→ 變成「' + live.slice(Math.max(0, i - 12), i + 18) + '」';
            })()`);
            if (textEq) problems.push('文字被改動／搬動：' + textEq);
            // 2) 問卷提示必須在輸入框內
            if (sid === 'Q' && !preset.startsWith('custom')) {
              const hintState = await evalExpr(`(() => {
                const hint = document.querySelector('#qTargetHint');
                const input = document.querySelector('#qTarget');
                if (!hint || !input) return '沒有提示或輸入框';
                if (hint.hidden) return null;
                const hb = hint.getBoundingClientRect(), ib = input.getBoundingClientRect();
                const box = input.closest('.q-target-box') || input.parentElement;
                const bb = box.getBoundingClientRect();
                if (hint.closest('.q-target-box')) return null;
                return '提示不在輸入框內（提示 ' + Math.round(hb.top) + '／框 ' + Math.round(bb.top) + '-' + Math.round(bb.bottom) + '）';
              })()`);
              if (hintState) problems.push(hintState);
            }
            for (const item of res.items) {
              const issues = lineItemIssues(item);
              if (issues.length) problems.push(`${item.cls}：${issues.join('; ')}（${item.lines.map(l => l.slice(0, 18)).join('｜')}）`);
            }
            if (problems.length) fail(scenario, `${preset} ${st.w}×${st.h} ${Math.round(st.k * 100)}% ${sid}`, problems.slice(0, 3).join(' / '));
            if (sid === 'Deal_demo' || sid === 'Deal_real') {
              await evalExpr(`(() => { const b = document.querySelector('#screen [data-act="toggleMeddic"]'); if (b) b.click(); return true; })()`);
              res = await evalExpr(measureStr);
              pagesChecked++;
              problems = [...res.errors];
              const textEqOpen = await evalExpr(`(() => {
                const raw = window.__MOCK__.rawState('gpu', ${JSON.stringify(sid)}, ${JSON.stringify(preset)}, ${st.k}, true);
                const d = document.createElement('div'); d.innerHTML = raw;
                const live = document.querySelector('#screen').textContent.replace(/00:\\d{2}/g, '00:XX');
                const orig = d.textContent.replace(/00:\\d{2}/g, '00:XX');
                if (live === orig) return null;
                let i = 0; while (i < live.length && i < orig.length && live[i] === orig[i]) i++;
                return '原文「' + orig.slice(Math.max(0, i - 12), i + 18) + '」→ 變成「' + live.slice(Math.max(0, i - 12), i + 18) + '」';
              })()`);
              if (textEqOpen) problems.push('文字被改動／搬動：' + textEqOpen);
              for (const item of res.items) {
                const issues = lineItemIssues(item);
                if (issues.length) problems.push(`${item.cls}：${issues.join('; ')}`);
              }
              if (problems.length) fail(scenario, `${preset} ${st.w}×${st.h} ${Math.round(st.k * 100)}% ${sid} MEDDIC 展開`, problems.slice(0, 3).join(' / '));
            }
          }
        }
      }
    } else {
      // 舊版沒有 setView：用網址實際載入關鍵狀態，至少量到四種設定的真實斷行
      const keyStates = ['Q','Q_url_reading','Home_demo1','Home_demo2','Brands_demo','Deal_demo','Home_real','Deal_real','Capture','Q_file'];
      for (const st of LINE_SETTINGS) {
        await send('Emulation.setDeviceMetricsOverride', { width: st.w, height: st.h, deviceScaleFactor: 1, mobile: true }, sessionId);
        for (const sid of keyStates) {
          const navUrl = pathToFileURL(path.join(here, 'index.html')).href + `?shot=1&rm=1&s=${sid}&persona=gpu&k=${st.k}`;
          const loaded2 = new Promise((resolve, reject) => {
            const list = waiters.get('Page.loadEventFired') || new Set();
            const done = () => { clearTimeout(t2); resolve(); };
            list.add(done);
            waiters.set('Page.loadEventFired', list);
            const t2 = setTimeout(() => reject(new Error('頁面載入逾時')), 15000);
          });
          await send('Page.navigate', { url: navUrl }, sessionId);
          await loaded2;
          const res = await evalExpr(measureStr);
          pagesChecked++;
          const problems = [...res.errors];
          for (const item of res.items) {
            const issues = lineItemIssues(item);
            if (issues.length) problems.push(`${item.cls}：${issues.join('; ')}`);
          }
          if (problems.length) fail(scenario, `舊版 ${st.w}×${st.h} ${Math.round(st.k * 100)}% ${sid}`, problems.slice(0, 2).join(' / '));
        }
      }
    }
    ws.close();
    if (process.env.CHECK_MOCK_VERBOSE) console.log(`斷句量測頁面數：${pagesChecked}`);
    if (!pagesChecked) fail(scenario, '量測', '沒有量到任何頁面');
  } catch (e) {
    fail(scenario, '瀏覽器量測', e.message);
  } finally {
    cleanup();
  }
}
await runLineBreakCheck();

// ---- E. 樣式與重複標示規則 ----
scenarioCount++;
{
  const scenario = '樣式與標示';
  if (!/\.bnav\s*\{[^}]*background:\s*var\(--raised\)/.test(html)) fail(scenario, '底部導覽', '底部導覽列不是實色背景，捲動內容會透出來');
}

if (failures.length) {
  console.log(`✗ 檢查失敗：${failures.length} 項違規（${scenarioCount} 個情境）`);
  const byScenario = new Map();
  for (const f of failures) {
    if (!byScenario.has(f.scenario)) byScenario.set(f.scenario, []);
    byScenario.get(f.scenario).push(f);
  }
  for (const [scenario, list] of byScenario) {
    console.log(`\n[${scenario}]`);
    for (const f of list.slice(0, 14)) console.log(`  - ${f.label}：${f.msg}`);
  }
  process.exit(1);
} else {
  console.log(`✓ 檢查通過：${scenarioCount} 個情境（四組範例公司彼此不混字、自填內容只留在摘要與欄位、例句與任意輸入、商機頁元件、2 人物 × 正常／跳過）；示範都有標、結束後一筆不剩、真客戶不編造、中英數字空格一致。`);
  process.exit(0);
}
