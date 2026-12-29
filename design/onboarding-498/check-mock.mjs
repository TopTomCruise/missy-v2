#!/usr/bin/env node
// 重跑檢查：design/onboarding-498/index.html 的成果不能出現使用者沒說過的人名、日期、時間、數量。
// 用法：node design/onboarding-498/check-mock.mjs
// 先紅後綠：這個檔在修之前會列出違規而 exit 1；修完要 exit 0。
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
  .replace(/今天要做/g, ' ')
  .replace(/待辦 1/g, ' ')
  .replace(/逐項處理（1 項）/g, ' ')
  .trim());

const NAMES = [
  '青杉智能', '山嵐 AI', '大熊火鍋', '晴禾餐飲', '霽雲算力', '鼎廚餐飲設備',
  '吳總', '張經理', '陳店長', '林經理', '林協理', '王經理', '李店長'
];
const FORBIDDEN_PHRASES = [
  '吳總會到場', '張經理在場', '月租與用量分開報', '前一天再確認水電', '人員訓練', '下週二上午'
];
const TIME_RE = /((?:今天|明天|明早|明晚|後天|下週[一二三四五六日天])?\s*(?:早上|上午|中午|下午|晚上)?\s*\d{1,2}[:：]\d{2})/g;
const DATE_RE = /(?:今天|明天|明早|明晚|後天|大後天|下下週[一二三四五六日天]|下週[一二三四五六日天]|這週[一二三四五六日天]|週[一二三四五六日天]|開幕前|開幕日|前一天|前兩天|前天|月底|月初|\d{1,2}月\d{1,2}日)/g;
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
  // 其他「姓氏＋職稱」也當人名，避免只認固定清單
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
    // 只把真的含數字的當數量／數字
    if (/\d/.test(raw)) add('數量', raw);
  }
  return out;
}
function tokenInAllowed(t, allowedNorm) {
  if (allowedNorm.includes(t.norm)) return true;
  // 斷行空白差異：使用正規化字串比對；若是日期詞包含在較長詞裡已由 includes 處理
  return false;
}
function suggestedToken(t) {
  const s = norm(DEFAULT_TIME);
  if (s.includes(t.norm)) return true;
  return ['明早', '8:30'].includes(t.norm);
}

const failures = [];
function fail(scenario, label, msg) {
  failures.push({ scenario, label, msg });
}
function checkText(scenario, label, text, allowedText, allowSuggestion, suggestionLabelOk) {
  const outTokens = tokensOf(text);
  const allowedNorm = norm(allowedText);
  for (const t of outTokens) {
    if (tokenInAllowed(t, allowedNorm)) continue;
    if (allowSuggestion && suggestionLabelOk && suggestedToken(t)) continue;
    fail(scenario, label, `${t.type}「${t.raw}」不在使用者原句／先前說過的話裡`);
  }
  for (const phrase of FORBIDDEN_PHRASES) {
    if (text.includes(phrase)) fail(scenario, label, `出現編造說法「${phrase}」`);
  }
}

// 兩個人物、三種輸入方式（錄音／按建議句／自己打字）
const TYPED = {
  gpu: '我在追青杉智能，下週三前要給 2 張 H100 測試機報價，明早 9:00 提醒我打給林協理。',
  food: '我在追大熊火鍋，下週四要約試機，開幕前 2 天確認烤箱和排煙，明早 10:00 提醒我打給張經理。'
};
let scenarioCount = 0;
for (const pid of ['gpu', 'food']) {
  const p = PEOPLE[pid];
  const inputs = [
    ['錄音', p.self.sentence, false],
    ['建議句', p.self.chip, true],
    ['打字', TYPED[pid], true]
  ];
  for (const [method, text, typed] of inputs) {
    scenarioCount++;
    const scenario = `${p.name}（${pid}）・${method}`;
    const out = MOCK.renderScenario(pid, text, typed);
    const allowed = p.q1Full + ' ' + text;
    const suggestionLabelOk = out.acceptedSuggestion
      ? (stripHtml(out.o5SuggestionHtml).includes('Missy 建議') &&
         (stripHtml(out.o5SuggestionHtml).includes('先幫你放') || stripHtml(out.o5SuggestionHtml).includes('建議')))
      : false;
    if (out.acceptedSuggestion && !suggestionLabelOk) {
      fail(scenario, 'O5 建議', 'Missy 自己建議的提醒時間沒有標明是建議');
    }
    if (out.acceptedSuggestion) {
      const st = stripHtml(out.o5SuggestionHtml);
      if (!st.includes(DEFAULT_TIME)) fail(scenario, 'O5 建議', `建議提醒沒有顯示建議時間 ${DEFAULT_TIME}`);
    }
    const allowSuggestion = out.acceptedSuggestion && suggestionLabelOk;
    checkText(scenario, 'O5 成果頁', stripHtml(out.o5Html), allowed, allowSuggestion, suggestionLabelOk);
    if (out.o5SuggestionHtml) {
      checkText(scenario, 'O5 建議狀態', stripHtml(out.o5SuggestionHtml), allowed, true, suggestionLabelOk);
    }
    checkText(scenario, '首頁', stripHtml(out.homeHtml), allowed, allowSuggestion, suggestionLabelOk);
    checkText(scenario, '卡片全文', stripHtml(out.detailHtml), allowed, allowSuggestion, suggestionLabelOk);
    checkText(scenario, '隔天通知', stripHtml(out.nextMorningHtml), allowed, allowSuggestion, suggestionLabelOk);
    checkText(scenario, '首頁三句成果（全部）', stripHtml(out.homeAllFeaturesHtml), allowed, allowSuggestion, suggestionLabelOk);
    for (const f of out.features) {
      checkText(scenario, `首頁可按句 ${f.id}`, `${f.phrase} ${f.badge} ${f.title} ${f.body}`, allowed, allowSuggestion, suggestionLabelOk);
    }
    // 不能推薦已經做好的事，而且要接到使用者剛說的客戶、涵蓋三種新動作
    const card = out.card || {};
    const doneBits = [card.todo, card.reminder ? card.when : null].filter(v => v && v !== '待補');
    const feats = out.features || [];
    if (feats.length !== 3) fail(scenario, '首頁三句', `要剛好 3 句，現在 ${feats.length} 句`);
    if (new Set(feats.map(f => f.id)).size !== feats.length) fail(scenario, '首頁三句', '有重複的建議 id');
    const kinds = { letter: 0, meet: 0, record: 0 };
    for (const f of feats) {
      const label = `首頁三句 ${f.id || '(無 id)'}`;
      const actionText = `${f.phrase || ''} ${f.badge || ''} ${f.title || ''}`;
      if (/待辦|提醒|打給/.test(actionText)) fail(scenario, label, `推荐了已經做好的事（${actionText.trim()}）`);
      if (doneBits.some(bit => `${f.phrase || ''} ${f.title || ''} ${f.body || ''}`.includes(bit))) {
        fail(scenario, label, `重复已做好的待辦或提醒（${doneBits.find(bit => `${f.phrase || ''} ${f.title || ''} ${f.body || ''}`.includes(bit))}）`);
      }
      if (card.customer && card.customer !== '待補' && !(f.phrase || '').includes(card.customer)) {
        fail(scenario, label, `沒有接著剛說的客戶「${card.customer}」`);
      }
      if (/信稿|寫信/.test(f.phrase || '')) kinds.letter++;
      if (/見面/.test(f.phrase || '')) kinds.meet++;
      if (/錄音/.test(f.phrase || '')) kinds.record++;
      if (!['artifact', 'record'].includes(f.action || '')) fail(scenario, label, '沒有指定按了要看成果還是進錄音畫面');
      if (/錄音/.test(f.phrase || '') && f.action !== 'record') fail(scenario, label, '錄音這句要進錄音畫面');
    }
    if (kinds.letter !== 1 || kinds.meet !== 1 || kinds.record !== 1) {
      fail(scenario, '首頁三句', `要各有一句寫信稿／見面要問什麼／記下錄音，現在是 寫信稿${kinds.letter} 見面${kinds.meet} 錄音${kinds.record}`);
    }
    for (const a of out.artifacts) {
      checkText(scenario, `幫你做的 ${a.id}`, `${a.badge} ${a.title} ${a.body}`, allowed, allowSuggestion, suggestionLabelOk);
    }
  }
  // 例子卡也要跟例子句一致（只示範，不存檔）
  scenarioCount++;
  const ex = p.example;
  const exOutput = `${ex.customer} ${ex.nextFull} ${DEFAULT_TIME} 提醒你${ex.reminderText}`;
  checkText(`${p.name}（${pid}）・例子卡`, 'O1_ok 例子卡', exOutput, ex.sentence, false, false);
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
    for (const f of list) console.log(`  - ${f.label}：${f.msg}`);
  }
  process.exit(1);
} else {
  console.log(`✓ 檢查通過：${scenarioCount} 個情境（2 人物 × 錄音／建議句／打字＋例子卡），人名、日期、時間、數量都在使用者原句或標明為建議的提醒裡。`);
  process.exit(0);
}
