#!/usr/bin/env node
// 重跑檢查（票 #498 新流程）：
// 1) 示範資料每張卡都要標「示範」、不跳通知／寄信、不算數量、不用真實公司名
// 2) 按「結束示範」或說出第一個真客戶後，示範資料一筆不剩（首頁與品牌都沒有）
// 3) 真客戶不能寫使用者沒說過的人名、日期、時間、數量
// 4) 示範要用問卷填的字組出來（三種沒準備過的行業＋只填一部分），不能漏出別行業的字
// 5) 真客戶例句與任意輸入：例句結果先寫好、標「實際由模型判斷」、不能出現叫「待補」的客戶、沒聽出客戶名另畫只問「是哪一家」
// 6) 商機頁沿用進度階段條、往來時間軸、可收合 MEDDIC 六格（指標／決策者／決策標準／決策流程／痛點／支持者），沒有競爭與英文欄位，空區塊收成一行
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
  for (const m of text.matchAll(/[^\s的給問找打與和，。；：\-]{1,2}(?:總|經理|店長|協理|主任|老闆|先生|小姐|採購|負責人|窗口|專員|課長|處長|廠長)/g)) add('人名', m[0]);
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
function demoCardsLabeled(scenario, label, htmlStr, singleLabel = true) {
  const chunks = String(htmlStr).split('data-demo="1"').slice(1);
  if (!chunks.length) fail(scenario, label, '示範頁沒有任何示範卡');
  chunks.forEach((chunk, i) => {
    if (!chunk.slice(0, 260).includes('示範')) fail(scenario, label, `第 ${i + 1} 張示範卡沒標示範`);
    if (singleLabel) {
      const text = stripHtml(chunk);
      const count = (text.match(/示範/g) || []).length;
      if (count !== 1) fail(scenario, label, `第 ${i + 1} 張示範卡要只有 1 個「示範」標示（目前 ${count} 個）`);
      if (text.includes('假客戶') || text.includes('不算進數量')) fail(scenario, label, `第 ${i + 1} 張示範卡重複標示「假客戶／不算進數量」`);
    }
  });
  const text = stripHtml(htmlStr);
  for (const bad of ['開啟通知', '寄出', '寄信', '通知權限']) {
    if (text.includes(bad)) fail(scenario, label, `示範畫面出現「${bad}」`);
  }
}

const simulate = MOCK.simulateNewFlow;
if (typeof simulate !== 'function') {
  console.log('✗ 檢查失敗：index.html 還沒有暴露 simulateNewFlow（新流程尚未實作）');
  process.exit(1);
}

const TYPED = {
  gpu: '我在追青杉智能，下週三前要給 2 張 H100 測試機報價，明早 9:00 提醒我打給林協理。',
  food: '我在追大熊火鍋，下週四要約試機，開幕前 2 天確認烤箱和排煙，明早 10:00 提醒我打給張經理。'
};
const REPRO = '昨天跟大樹藥局的陳採購談，他要先看樣品，下週二回覆';
const ARBITRARY = '今天跟朋友聊了毛衣編織的事，他說週末再看看';
const PHARMA = { company: '康禾生技', sells: '賣保健食品給藥局', target: '連鎖藥局' };

// 三種示意稿沒準備過的行業＋三種只填一部分
const CUSTOM_CASES = [
  { name: '生技保健', profile: PHARMA, must: ['連鎖藥局', '保健食品'], deny: ['山嵐', 'H100', '測試機', '伺服器', 'GPU', '算力', '青杉', '烤箱', '晴禾', '餐飲', '火鍋', '鼎廚', '試用機', '排煙', '晨光'] },
  { name: '物流倉儲', profile: { company: '海川物流', sells: '提供倉儲代管給電商業者', target: '電商業者' }, must: ['電商業者', '倉儲代管'], deny: ['山嵐', 'H100', '測試機', '伺服器', 'GPU', '算力', '青杉', '烤箱', '晴禾', '餐飲', '火鍋', '鼎廚', '試用機', '排煙', '晨光', '保健食品', '藥局', '康禾'] },
  { name: '室內設計', profile: { company: '青禾設計', sells: '提供室內設計給新建案', target: '建商' }, must: ['建商', '室內設計'], deny: ['山嵐', 'H100', '測試機', '伺服器', 'GPU', '算力', '青杉', '烤箱', '晴禾', '餐飲', '火鍋', '鼎廚', '試用機', '排煙', '晨光', '保健食品', '藥局', '康禾', '倉儲', '電商'] },
  { name: '只填公司', profile: { company: '康禾生技', sells: '', target: '' }, must: ['康禾生技'], deny: ['山嵐', 'H100', '測試機', '伺服器', 'GPU', '算力', '青杉', '烤箱', '晴禾', '餐飲', '火鍋', '鼎廚', '試用機', '排煙', '晨光'] },
  { name: '只填賣什麼', profile: { company: '', sells: '賣保健食品給藥局', target: '' }, must: ['保健食品', '藥局'], deny: ['山嵐', 'H100', '測試機', '伺服器', 'GPU', '算力', '青杉', '烤箱', '晴禾', '餐飲', '火鍋', '鼎廚', '試用機', '排煙', '晨光'] },
  { name: '只填客戶', profile: { company: '', sells: '', target: '連鎖藥局' }, must: ['連鎖藥局'], deny: ['山嵐', 'H100', '測試機', '伺服器', 'GPU', '算力', '青杉', '烤箱', '晴禾', '餐飲', '火鍋', '鼎廚', '試用機', '排煙', '晨光'] }
];
const DEAL_ORDER = ['名稱', '階段與預期成交日', '待辦', '往來', 'MEDDIC', '客戶在意的事', '聯絡人'];
const MEDDIC_NAMES = ['指標', '決策者', '決策標準', '決策流程', '痛點', '支持者'];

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
    const afterEndHome = String(flow.afterEndHomeHtml).replace(/<button class="summary-line"[\s\S]*?<\/button>/, ' ');
    const afterEndText = stripHtml(afterEndHome) + ' ' + stripHtml(flow.afterEndBrandsHtml);
    if (/data-demo="1"/.test(String(flow.afterEndHomeHtml) + String(flow.afterEndBrandsHtml))) fail(scenario, '結束示範', '結束示範後還有示範卡');
    if (flow.afterEndDemoActive) fail(scenario, '結束示範', '結束示範後 demo.active 還是 true');
    if (afterEndText.includes(demo.customer)) fail(scenario, '結束示範', `首頁或品牌還留著假客戶「${demo.customer}」`);
    if (afterEndText.includes('示範')) fail(scenario, '結束示範', '結束示範後畫面還出現「示範」');
    if (demo.nextStep && afterEndText.includes(demo.nextStep)) fail(scenario, '結束示範', '結束示範後還留著示範待辦');
    if (flow.afterRealDemoActive) fail(scenario, '說出真客戶', '說出真客戶後 demo.active 還是 true');
    // 商機頁沿用 component
    const demoDealText = stripHtml(flow.demoDealHtml || '');
    if (!/stage-ladder/.test(flow.demoDealHtml || '')) fail(scenario, '商機頁', '示範商機頁沒有階段進度條');
    if (!/timeline/.test(flow.demoDealHtml || '')) fail(scenario, '商機頁', '示範商機頁沒有往來時間軸');
    if (!/judge-head/.test(flow.demoDealHtml || '')) fail(scenario, '商機頁', '示範商機頁沒有可收合 MEDDIC');
    if (demoDealText.includes('競爭') || /Metrics|Economic buyer|Champion|Competition/.test(demoDealText)) fail(scenario, '商機頁', '示範商機頁出現競爭或英文 MEDDIC 欄位');
    const demoDealOpen = stripHtml(flow.demoDealOpenHtml || '');
    for (const n of MEDDIC_NAMES) if (!demoDealOpen.includes(n)) fail(scenario, '商機頁', `示範 MEDDIC 展開缺少「${n}」`);
  }

  // ---- A2. 示範要用填寫內容：三種沒準備過的行業＋三種部分填寫 ----
  for (const c of CUSTOM_CASES) {
    scenarioCount++;
    const scenario = `${p.name}（${pid}）・自填「${c.name}」`;
    let flow;
    try { flow = simulate(pid, { profile: c.profile }); }
    catch (e) { fail(scenario, '模擬', `simulateNewFlow 失敗：${e.message}`); continue; }
    const demo = flow.demo || {};
    const allDemoHtml = [flow.demoHome1Html, flow.demoHome2Html, flow.demoBrandsHtml, flow.demoDealHtml].join(' ');
    const allDemoText = stripHtml(allDemoHtml);
    const demoJson = JSON.stringify(demo);
    if (!demo.isDemo || demo.counted || demo.notify || demo.email) fail(scenario, '示範資料', '示範旗標不對');
    if (demo.customer === c.profile.company && c.profile.company) fail(scenario, '示範資料', '假客戶不能等於使用者的公司');
    if (demo.customer === '待補') fail(scenario, '示範資料', '假客戶名稱不能是待補');
    for (const need of c.must) {
      if (!allDemoText.includes(need)) fail(scenario, '示範內容', `示範畫面沒有用到填寫的字「${need}」`);
      if (!stripHtml(flow.demoDealHtml || '').includes(need)) fail(scenario, '示範商機頁', `示範商機頁沒有用到填寫的字「${need}」`);
    }
    for (const bad of c.deny) {
      if (allDemoText.includes(bad) || demoJson.includes(bad)) fail(scenario, '示範內容', `出現別行業／別的詞「${bad}」`);
    }
    for (const realName of REAL_COMPANY_DENY) {
      if (demoJson.includes(realName)) fail(scenario, '示範資料', `假客戶用了真實公司名「${realName}」`);
    }
    demoCardsLabeled(scenario, '首頁示範 1/4', flow.demoHome1Html);
    demoCardsLabeled(scenario, '品牌示範 3/4', flow.demoBrandsHtml);
    demoCardsLabeled(scenario, '商機示範 4/4', flow.demoDealHtml);
    const afterEndHome = String(flow.afterEndHomeHtml).replace(/<button class="summary-line"[\s\S]*?<\/button>/, ' ');
    const afterEndText = stripHtml(afterEndHome) + ' ' + stripHtml(flow.afterEndBrandsHtml);
    if (/data-demo="1"/.test(String(flow.afterEndHomeHtml) + String(flow.afterEndBrandsHtml))) fail(scenario, '結束示範', '結束示範後還有示範卡');
    if (afterEndText.includes(demo.customer) || afterEndText.includes('示範')) fail(scenario, '結束示範', '結束示範後還有假資料');
  }

  // ---- A3. 問卷選項要用填的賣什麼來組，還沒填賣什麼不能先出人物行業選項 ----
  scenarioCount++;
  {
    const scenario = `${p.name}（${pid}）・問卷選項`;
    let emptyFlow, filledFlow;
    try { emptyFlow = simulate(pid, {}); } catch (e) { fail(scenario, '模擬', e.message); }
    try { filledFlow = simulate(pid, { profile: { company: '康禾生技', sells: '賣保健食品給藥局', target: '' } }); } catch (e) { fail(scenario, '模擬', e.message); }
    const qText = stripHtml(emptyFlow?.questionnaireHtml || '');
    for (const need of ['公司', '賣什麼', '最常追哪類客戶', '公司資料', '開始使用', '先跳過', '一次用說的講完']) {
      if (!qText.includes(need)) fail(scenario, '一頁填完', `缺少「${need}」`);
    }
    if ((emptyFlow?.questionnaireHtml || '').match(/<input/g)?.length < 4) fail(scenario, '一頁填完', '欄位沒有並排在同一頁');
    for (const bad of ['AI 新創團隊', '大學實驗室', '遊戲公司', '連鎖餐飲', '中央廚房', '加盟主']) {
      if (qText.includes(bad)) fail(scenario, '一頁填完', `還沒填賣什麼就出現人物選項「${bad}」`);
    }
    for (const bad of ['不擋其他題', '不擋開始使用', '不擋']) {
      if (qText.includes(bad)) fail(scenario, '一頁填完', `工程師說法「${bad}」還在`);
    }
    if (!stripHtml(emptyFlow?.partialHtml || '').includes('只聽懂一部分')) fail(scenario, '錄音只聽懂一部分', '沒有標示只聽懂一部分');
    if (!stripHtml(emptyFlow?.slowHtml || '').includes('示範')) fail(scenario, '產生示範很慢', '沒有畫慢的狀態');
    if (!(stripHtml(emptyFlow?.failHtml || '').includes('失敗') || stripHtml(emptyFlow?.failHtml || '').includes('沒生成'))) fail(scenario, '產生示範失敗', '沒有畫失敗的狀態');
    if (!stripHtml(emptyFlow?.resumeHtml || '').includes('繼續') && !stripHtml(emptyFlow?.resumeHtml || '').includes('回來')) fail(scenario, '示範中途離開', '沒有畫離開再回來');
    const filledQ = stripHtml(filledFlow?.questionnaireFilledHtml || '');
    if (!filledQ.includes('藥局')) fail(scenario, '問卷選項', '填了賣保健食品給藥局後，客戶選項沒用到「藥局」');
    for (const bad of ['AI 新創團隊', '大學實驗室', '遊戲公司', '連鎖餐飲', '中央廚房', '加盟主']) {
      if (filledQ.includes(bad)) fail(scenario, '問卷選項', `填了別的內容還出現人物選項「${bad}」`);
    }
    if (!(filledFlow?.questionnaireFilledHtml || '').includes('pickTarget')) fail(scenario, '問卷選項', '填了賣什麼後沒有可按的客戶選項');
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
    for (const [lbl, htmlStr] of [
      ['真客戶首頁', flow.realHomeHtml],
      ['真客戶品牌', flow.realBrandsHtml],
      ['真客戶商機頁', flow.realDealHtml]
    ]) {
      const rawText = stripHtml(htmlStr || '').replace(/MEDDIC\s*\d+／6\s*有依據/g, 'MEDDIC 有依據');
      checkText(scenario, lbl, rawText, allowed);
    }
    for (const bad of ['示範', '山嵐 AI', '晴禾餐飲', '晨光商行', '林經理', '陳店長']) {
      if (stripHtml(flow.realHomeHtml).includes(bad) || stripHtml(flow.realBrandsHtml).includes(bad)) {
        fail(scenario, '真客戶', `真客戶首頁／品牌出現示範殘留「${bad}」`);
      }
    }
    if (!flow.recordingHtml || stripHtml(flow.recordingHtml).includes('我在追')) fail(scenario, '錄音畫面', '錄音畫面出現逐字稿');
    if (card.customer === '待補') fail(scenario, '真客戶', '客戶名不能是待補');
    if (card.customer && card.customer !== '待補' && !text.includes(card.customer)) fail(scenario, '真客戶', `客戶名「${card.customer}」不在原句`);
    if (!stripHtml(flow.realHomeHtml).includes(card.customer)) fail(scenario, '真客戶', '首頁沒出現客戶名');
    if (flow.realHomeHtml.includes(`${skip ? p.company : p.company} · 剛剛記的`)) fail(scenario, '真客戶卡片', '真客戶卡片還寫使用者自己的公司');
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
    const dupName = (dealText.match(new RegExp(escapeRe(card.customer), 'g')) || []).length;
    if (dupName > 2) fail(scenario, '商機頁', `名稱重複太多次（${dupName} 次）`);
    if (!flow.realHomeHtml.includes('剛剛記的')) fail(scenario, '真客戶卡片', '真客戶卡片缺少「剛剛記的」');
  }

  // ---- C. 真客戶例句、任意打字、與沒聽出客戶名 ----
  scenarioCount++;
  {
    const scenario = `${p.name}（${pid}）・真客戶例句與任意輸入`;
    let flow;
    try { flow = simulate(pid, { profile: PHARMA, realText: REPRO, typed: true }); }
    catch (e) { fail(scenario, '模擬', `simulateNewFlow 失敗：${e.message}`); }
    if (flow) {
      // 重現句：大樹藥局不能被叫待補
      const card = flow.realCard || {};
      if (card.customer !== '大樹藥局') fail(scenario, '重現句', `客戶名應是「大樹藥局」，現在是「${card.customer}」`);
      if (card.contact !== '陳採購') fail(scenario, '重現句', `聯絡人應是「陳採購」，現在是「${card.contact}」`);
      if (!String(card.nextFull || '').includes('樣品') || !String(card.nextFull || '').includes('下週二')) fail(scenario, '重現句', `下一步沒抓對：「${card.nextFull}」`);
      if (!String(card.todo || '').includes('陳採購')) fail(scenario, '重現句', `待辦沒抓到聯絡人：「${card.todo}」`);
      const allowed = `${PHARMA.company} ${PHARMA.sells} ${PHARMA.target} ${REPRO}`;
      for (const [lbl, htmlStr] of [['首頁', flow.realHomeHtml], ['品牌', flow.realBrandsHtml], ['商機頁', flow.realDealHtml]]) {
        const text = stripHtml(htmlStr || '').replace(/MEDDIC\s*\d+／6\s*有依據/g, 'MEDDIC 有依據');
        checkText(scenario, lbl, text, allowed);
        if (/給待補|寫給待補|待補的信稿/.test(text)) fail(scenario, lbl, '出現叫「待補」的客戶或信稿');
      }
      const dealText = stripHtml(flow.realDealHtml || '');
      const pendingCount = (dealText.match(/待補/g) || []).length;
      if (pendingCount > 3) fail(scenario, '商機頁', `新真客戶還有一整排待補（${pendingCount} 次）`);
      if ((flow.realDealHtml || '').includes('jcell gap')) fail(scenario, '商機頁', '新真客戶 MEDDIC 不應直接攤開一排缺口');
      // Capture 例句
      if (!stripHtml(flow.captureHtml || '').includes('實際由模型判斷')) fail(scenario, 'Capture', '例句沒有標「實際由模型判斷」');
      if (((flow.captureHtml || '').match(/data-act="useExample"/g) || []).length < 2) fail(scenario, 'Capture', '沒有 2～3 句可點的例句');
      const cards = flow.exampleCards || [];
      if (cards.length < 2 || cards.length > 3) fail(scenario, '例句', `例句要有 2～3 句，現在 ${cards.length} 句`);
      for (const ex of cards) {
        if (!ex.text || !ex.card) { fail(scenario, '例句', '例句缺少文字或結果'); continue; }
        if (ex.card.customer === '待補' || !ex.card.customer) fail(scenario, '例句', `例句「${ex.text}」結果是待補客戶`);
        checkText(scenario, `例句結果「${ex.text.slice(0, 14)}…」`, `${ex.card.customer} ${ex.card.contact} ${ex.card.nextFull} ${ex.card.todo}`, ex.text);
      }
      // 任意打字保留原句＋說明，不產生待補客戶
      let arbFlow;
      try { arbFlow = simulate(pid, { profile: PHARMA, realText: ARBITRARY, typed: true, arbitrary: true }); }
      catch (e) { fail(scenario, '任意打字', e.message); }
      if (arbFlow) {
        const arbText = stripHtml(arbFlow.arbitraryHtml || '');
        if (!arbText.includes(ARBITRARY)) fail(scenario, '任意打字', '原句沒有留著');
        if (!arbText.includes('不會真的讀懂') && !arbText.includes('示意稿')) fail(scenario, '任意打字', '沒有說明示意稿不會真的讀懂');
        if (arbText.includes('待補') || /給待補|寫給待補/.test(arbText)) fail(scenario, '任意打字', '出現待補客戶或待補字');
      }
      // 沒聽出客戶名：只問一句是哪一家
      const askText = stripHtml(flow.askHtml || '');
      if (!askText.includes('是哪一家')) fail(scenario, '沒聽出客戶名', '沒有畫「是哪一家」');
      if (askText.includes('待補') || askText.includes('示範')) fail(scenario, '沒聽出客戶名', '問哪一家的畫面出現待補或示範');
    }
  }

  // ---- D. 插圖／舊流程資料防線 ----
  scenarioCount++;
  {
    const scenario = `${p.name}（${pid}）・舊打字句也不能編造`;
    const text = TYPED[pid];
    let flow;
    try { flow = simulate(pid, { profile: profileOf(p), realText: text, typed: true }); }
    catch (e) { fail(scenario, '模擬', e.message); continue; }
    const allowed = `${p.company} ${p.sells} ${p.target} ${text}`;
    const card = flow.realCard || {};
    if (card.customer === '待補') fail(scenario, '真客戶', '客戶名不能是待補');
    for (const [lbl, htmlStr] of [['首頁', flow.realHomeHtml], ['品牌', flow.realBrandsHtml], ['商機頁', flow.realDealHtml]]) {
      checkText(scenario, lbl, stripHtml(htmlStr || '').replace(/MEDDIC\s*\d+／6\s*有依據/g, 'MEDDIC 有依據'), allowed);
    }
  }
}

// ---- E. 樣式與重複標示規則 ----
scenarioCount++;
{
  const scenario = '樣式與標示';
  if (!/\.bnav\s*\{[^}]*background:\s*var\(--raised\)/.test(html)) fail(scenario, '底部導覽', '底部導覽列不是實色背景，捲動內容會透出來');
}

function profileOf(p) { return { company: p.company, sells: p.sells, target: p.target }; }
function escapeRe(v) { return String(v).replace(/[.*+?^${}()|[\]\\]/g, '\\$&'); }
void TIME_RE;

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
  console.log(`✓ 檢查通過：${scenarioCount} 個情境（示範用自填內容 3 行業＋3 部分、例句與任意輸入、商機頁元件、2 人物 × 正常／跳過）；示範都有標、結束後一筆不剩、真客戶不編造、沒有待補客戶。`);
  process.exit(0);
}
