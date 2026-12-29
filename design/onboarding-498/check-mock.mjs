#!/usr/bin/env node
// 重跑檢查（票 #498 新流程）：
// 1) 示範資料每張卡都要標「示範」、不跳通知／寄信、不算數量、不用真實公司名
// 2) 按「結束示範」或說出第一個真客戶後，示範資料一筆不剩（首頁與品牌都沒有）
// 3) 真客戶不能寫使用者沒說過的人名、日期、時間、數量
// 4) 新流程三段的頁面與邊界：一頁填完、直接首頁、首頁示範 4 步、慢／失敗／只聽懂一部分／中途離開再回來
// 用法：node design/onboarding-498/check-mock.mjs
import fs from 'node:fs';
import vm from 'node:vm';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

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

const DEFAULT_TIME = MOCK.DEFAULT_TIME;
const PEOPLE = MOCK.PEOPLE;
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

const NAMES = [
  '青杉智能', '山嵐 AI', '大熊火鍋', '晴禾餐飲', '霽雲算力', '鼎廚餐飲設備',
  '吳總', '張經理', '陳店長', '林經理', '林協理', '王經理', '李店長', '晨光商行', '王老闆'
];
const REAL_COMPANY_DENY = ['台積電', '鴻海', 'Google', 'Apple', 'Microsoft', '微軟', '王品', '鼎泰豐', '星巴克', '麥當勞', '統一企業', '全家', '7-ELEVEN'];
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
  for (const name of NAMES) {
    if (text.includes(name)) add('人名', name);
  }
  for (const m of text.matchAll(/[^\s的給問找打與和，。；：\-]{1,2}(?:總|經理|店長|協理|主任|老闆|先生|小姐)/g)) add('人名', m[0]);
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
function fail(scenario, label, msg) {
  failures.push({ scenario, label, msg });
}
function checkText(scenario, label, text, allowedText, allowSuggestion = false, suggestionLabelOk = false) {
  const outTokens = tokensOf(text);
  const allowedNorm = norm(allowedText);
  for (const t of outTokens) {
    if (allowedNorm.includes(t.norm)) continue;
    if (allowSuggestion && suggestionLabelOk && (norm(DEFAULT_TIME).includes(t.norm) || ['明早', '8:30'].includes(t.norm))) continue;
    fail(scenario, label, `${t.type}「${t.raw}」不在使用者原句／先前說過的話裡`);
  }
  for (const phrase of FORBIDDEN_PHRASES) {
    if (text.includes(phrase)) fail(scenario, label, `出現編造說法「${phrase}」`);
  }
}
function demoCardsLabeled(scenario, label, html) {
  const chunks = String(html).split('data-demo="1"').slice(1);
  if (!chunks.length) fail(scenario, label, '示範頁沒有任何示範卡');
  chunks.forEach((chunk, i) => {
    if (!chunk.slice(0, 260).includes('示範')) fail(scenario, label, `第 ${i + 1} 張示範卡沒標示範`);
  });
  const text = stripHtml(html);
  for (const bad of ['開啟通知', '寄出', '寄信', '通知權限']) {
    if (text.includes(bad)) fail(scenario, label, `示範畫面出現「${bad}」`);
  }
}

const simulate = MOCK.simulateNewFlow;
if (typeof simulate !== 'function') {
  console.log('✗ 檢查失敗：index.html 還沒有暴露 simulateNewFlow（新流程尚未實作）');
  console.log('  - 需要的檢查：一頁填完、首頁示範 4 步、示範標記、結束示範清空、真客戶不編造、慢／失敗／只聽懂一部分／中途離開再回來');
  process.exit(1);
}

// 真客戶的三種輸入（錄音／自己打字／只填一部分後自己打字）
const TYPED = {
  gpu: '我在追青杉智能，下週三前要給 2 張 H100 測試機報價，明早 9:00 提醒我打給林協理。',
  food: '我在追大熊火鍋，下週四要約試機，開幕前 2 天確認烤箱和排煙，明早 10:00 提醒我打給張經理。'
};
let scenarioCount = 0;

for (const pid of ['gpu', 'food']) {
  const p = PEOPLE[pid];
  // ---- A. 示範流程（正常填寫與全部跳過通用假客戶） ----
  for (const skip of [false, true]) {
    scenarioCount++;
    const scenario = `${p.name}（${pid}）・${skip ? '全部跳過' : '示範'}`;
    let flow;
    try { flow = simulate(pid, { skip }); }
    catch (e) { fail(scenario, '模擬', `simulateNewFlow 失敗：${e.message}`); continue; }
    const demo = flow.demo || {};
    if (!demo.isDemo) fail(scenario, '示範資料', '假客戶沒有 isDemo 標記');
    if (demo.counted || demo.notify || demo.email) fail(scenario, '示範資料', '示範不能計數／跳通知／寄信');
    if (!demo.customer) fail(scenario, '示範資料', '假客戶沒有名稱');
    for (const realName of REAL_COMPANY_DENY) {
      if (JSON.stringify(demo).includes(realName)) fail(scenario, '示範資料', `假客戶用了真實公司名「${realName}」`);
    }
    if (!skip) {
      if (demo.customer === p.company) fail(scenario, '示範資料', '假客戶不能等於使用者的公司');
    }
    demoCardsLabeled(scenario, '首頁示範 1/4', flow.demoHome1Html);
    demoCardsLabeled(scenario, '首頁示範 2/4', flow.demoHome2Html);
    demoCardsLabeled(scenario, '品牌示範 3/4', flow.demoBrandsHtml);
    demoCardsLabeled(scenario, '商機示範 4/4', flow.demoDealHtml);
    if (/[0-9]+\s*家/.test(stripHtml(flow.demoBrandsHtml))) fail(scenario, '品牌示範', '示範資料算進了家數');
    // 示範資料內容不能在真實首頁/品牌留下
    const afterEndText = stripHtml(flow.afterEndHomeHtml) + ' ' + stripHtml(flow.afterEndBrandsHtml);
    if (flow.afterEndDemoActive) fail(scenario, '結束示範', '結束示範後 demo.active 還是 true');
    if (afterEndText.includes(demo.customer)) fail(scenario, '結束示範', `首頁或品牌還留著假客戶「${demo.customer}」`);
    if (afterEndText.includes('示範')) fail(scenario, '結束示範', '結束示範後畫面還出現「示範」');
    if (demo.nextStep && afterEndText.includes(demo.nextStep)) fail(scenario, '結束示範', '結束示範後還留著示範待辦');
    if (flow.afterRealDemoActive) fail(scenario, '說出真客戶', '說出真客戶後 demo.active 還是 true');
  }
  // ---- B. 真客戶：錄音、打字、跳過後打字，各自不能編造 ----
  const realCases = [
    ['錄音', p.self.sentence, false, false],
    ['打字', TYPED[pid], true, false],
    ['跳過後打字', TYPED[pid], true, true]
  ];
  for (const [method, text, typed, skip] of realCases) {
    scenarioCount++;
    const scenario = `${p.name}（${pid}）・真客戶${method}`;
    let flow;
    try { flow = simulate(pid, { skip, realText: text, typed }); }
    catch (e) { fail(scenario, '模擬', `simulateNewFlow 失敗：${e.message}`); continue; }
    const allowed = (skip ? '' : `${p.company} ${p.sells} ${p.target}`) + ' ' + text;
    const card = flow.realCard || {};
    if (flow.demoActiveAfterReal) fail(scenario, '真客戶', '真客戶進來後示範還在');
    for (const label of ['api']) void label;
    for (const [lbl, htmlStr] of [
      ['真客戶首頁', flow.realHomeHtml],
      ['真客戶品牌', flow.realBrandsHtml],
      ['真客戶商機頁', flow.realDealHtml],
      ['真客戶錄音/輸入畫面', flow.captureHtml]
    ]) {
      checkText(scenario, lbl, stripHtml(htmlStr || ''), allowed);
    }
    for (const bad of ['示範', '山嵐 AI', '晴禾餐飲', '晨光商行', '林經理', '陳店長']) {
      if (stripHtml(flow.realHomeHtml).includes(bad) || stripHtml(flow.realBrandsHtml).includes(bad)) {
        fail(scenario, '真客戶', `真客戶首頁／品牌出現示範殘留「${bad}」`);
      }
    }
    if (!typed) {
      if (stripHtml(flow.recordingHtml || '').includes('我在追')) fail(scenario, '錄音畫面', '錄音畫面出現逐字稿');
    }
    // 真客戶商機頁七段順序與沒有推進清單
    const dealText = stripHtml(flow.realDealHtml || '');
    const order = ['名稱', '階段與預期成交日', '待辦', '往來', 'MEDDIC', '客戶在意的事', '聯絡人'];
    let last = -1;
    for (const sec of order) {
      const idx = dealText.indexOf(sec);
      if (idx < 0) fail(scenario, '商機頁', `缺少段落「${sec}」`);
      else if (idx < last) fail(scenario, '商機頁', `段落順序錯誤：「${sec}」`);
      else last = idx;
    }
    if (dealText.includes('推進清單')) fail(scenario, '商機頁', '不應有推進清單');
    if (!dealText.includes('待補')) fail(scenario, '商機頁', '缺的欄位要寫待補');
    if (card.customer && card.customer !== '待補' && !text.includes(card.customer)) {
      fail(scenario, '真客戶', `客戶名「${card.customer}」不在原句`);
    }
  }
  // ---- C. 一次填寫與問卷頁面內容 / 邊界狀態 ----
  scenarioCount++;
  const scenarioQ = `${p.name}（${pid}）・問卷與邊界`;
  let qflow;
  try { qflow = simulate(pid, {}); }
  catch (e) { fail(scenarioQ, '模擬', `simulateNewFlow 失敗：${e.message}`); continue; }
  const qText = stripHtml(qflow.questionnaireHtml || '');
  for (const need of ['公司', '賣什麼', '最常追哪類客戶', '公司資料', '開始使用', '先跳過', '一次用說的講完']) {
    if (!qText.includes(need)) fail(scenarioQ, '一頁填完', `缺少「${need}」`);
  }
  if (qflow.questionnaireHtml && (qflow.questionnaireHtml.match(/<input/g) || []).length < 4) fail(scenarioQ, '一頁填完', '欄位沒有並排在同一頁');
  if (!stripHtml(qflow.partialHtml || '').includes('只聽懂一部分')) fail(scenarioQ, '錄音只聽懂一部分', '沒有標示只聽懂一部分');
  if (!stripHtml(qflow.slowHtml || '').includes('示範')) fail(scenarioQ, '產生示範很慢', '沒有畫慢的狀態');
  if (!(stripHtml(qflow.failHtml || '').includes('失敗') || stripHtml(qflow.failHtml || '').includes('沒生成'))) fail(scenarioQ, '產生示範失敗', '沒有畫失敗的狀態');
  if (!stripHtml(qflow.resumeHtml || '').includes('繼續') && !stripHtml(qflow.resumeHtml || '').includes('回來')) fail(scenarioQ, '示範中途離開', '沒有畫離開再回來');
}

void DEFAULT_TIME;

if (failures.length) {
  console.log(`✗ 檢查失敗：${failures.length} 項違規（${scenarioCount} 個情境）`);
  const byScenario = new Map();
  for (const f of failures) {
    if (!byScenario.has(f.scenario)) byScenario.set(f.scenario, []);
    byScenario.get(f.scenario).push(f);
  }
  for (const [scenario, list] of byScenario) {
    console.log(`\n[${scenario}]`);
    for (const f of list.slice(0, 12)) console.log(`  - ${f.label}：${f.msg}`);
  }
  process.exit(1);
} else {
  console.log(`✓ 檢查通過：${scenarioCount} 個情境（2 人物 × 正常／全部跳過示範、真客戶錄音／打字、問卷與 4 個邊界）；示範都有標、結束後一筆不剩、真客戶不編造。`);
  process.exit(0);
}
