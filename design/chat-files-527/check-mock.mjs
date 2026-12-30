#!/usr/bin/env node
// 檢查腳本：design/chat-files-527/index.html（票 #527）
// 1) STATES 完整度、禁用工程字詞、手機畫面禁用票號／示範用字、真實公司名禁用、每頁最多 1 顆實心主要按鈕
// 2) 412×915 與 360×740 × 100% 與 130% 字級：零橫向溢出、零文字裁切（含輸入框文字與提示）、零拆詞（含檔名）、標點不落行首、斷句不改動任何字
// 3) 同畫面不得重複相同句子或未送出檔案／重複提示
// 4) 兩條完整點擊路徑：直接問（含整理重點與看原頁）、記成公司資料（含修改與復原）
// 5) 產出截圖到 design/chat-files-527/screenshots/
import fs from 'node:fs';
import path from 'node:path';
import { createRequire } from 'node:module';
import { fileURLToPath, pathToFileURL } from 'node:url';

const require = createRequire(import.meta.url);
const { chromium } = require(process.env.PLAYWRIGHT || '/data/home/.npm/_npx/e41f203b7505f1fb/node_modules/playwright');

const here = path.dirname(fileURLToPath(import.meta.url));
const htmlPath = path.join(here, 'index.html');
const shotDir = path.join(here, 'screenshots');
const baseUrl = pathToFileURL(htmlPath).href;

const REQUIRED_STATES = [
  'Idle', 'Picker', 'Picker_files', 'Picker_photos', 'Attached', 'Recording',
  'Ask_intent', 'Reading', 'Ask_answer', 'Source_page',
  'Saved_card', 'Edit_item', 'Saved_undone',
  'Blurry', 'Blurry_edit', 'Card_376',
  'Partial', 'Queued', 'Offline', 'Send_failed',
  'Encrypted', 'Corrupted', 'Too_large'
];

const JARGON_DENY = ['模型', '頁轉圖片', '逐頁轉圖', 'PDF 轉圖', 'OCR', 'LLM', 'API', 'token', '供應商', '並行上限', 'WAITING_USER', 'TODO_STATE'];
const INTERNAL_UI_DENY = ['虛構範例', '走名片規則', '測只讀到一半', '看讀完結果', '示意稿', '測試用', '模擬讀完', '模擬恢復'];
const TICKET_RE = /#\d{2,}/;
const REAL_COMPANY_DENY = ['台積電', '鴻海', 'Google', 'Apple', 'Microsoft', '微軟', '王品', '鼎泰豐', '星巴克', '麥當勞', '大樹藥局', '全家'];

const TRACKED_TERMS = new RegExp(
  [
    '記成公司資料', '只看這次', '看不太清楚', '繼續讀剩下的', '先不讀了', '整理重點',
    '換一份檔案', '改用拍照', '移掉這份', '再送一次', '再試一次', '再存一次',
    '只留這支手機', '這支手機', '一天後', '不會留在', '確認無誤', '取消排隊',
    '晴禾餐飲', '晴和餐飲', '林志明', '禾日選物', '周明哲', '周店長', '森川照明',
    '型錄報價', '年度經銷', '合約草案', '保密報價單', '掃描附件', '大型產品畫冊', '翻拍報價單', '清晰價目表',
    'SL-240', 'SL-510', 'NT\\$ 128,000',
    '1,450 元', '2,800 元', '50 盞', '85 折', '82 折', '14 天', '3 年', '7 個工作天',
    '50 MB', '58 MB', '12 頁', '40 頁', '18 頁', '第 3 頁', '第 6 頁', '第 7 頁', '第 14 頁', '第 18 頁', '第 19 頁',
    '200 萬元', '30 日前', '待確認', '已確認', '已復原', '已修改', '排隊中', '沒網路', '沒送到', '有密碼', '公司名', '聯絡人',
    '\\d+(?:[.,]\\d+)?\\s*(?:MB|KB|GB|頁|天|日|年|元|盞|折|則|份|張|秒|%)'
  ].join('|'),
  'g'
);
const LINE_PUNCT = /^[，。、；：！？）」』】》〉%％,.;:!?]/;
const SEG_ZH = new Intl.Segmenter('zh-Hant', { granularity: 'word' });

const failures = [];
const fail = (cat, label, msg) => failures.push({ cat, label, msg });

const VIEWPORTS = [
  { w: 412, h: 915, k: 1, tag: '412-100' },
  { w: 412, h: 915, k: 1.3, tag: '412-130' },
  { w: 360, h: 740, k: 1, tag: '360-100' },
  { w: 360, h: 740, k: 1.3, tag: '360-130' }
];

const KEY_SHOTS = [
  'Idle', 'Picker', 'Picker_files', 'Picker_photos', 'Attached', 'Recording',
  'Ask_intent', 'Reading', 'Ask_answer', 'Source_page',
  'Saved_card', 'Edit_item', 'Blurry', 'Card_376',
  'Partial', 'Queued', 'Offline', 'Send_failed', 'Encrypted', 'Corrupted', 'Too_large'
];

function measureFn() {
  const screen = document.querySelector('#screen');
  const errors = [];
  if (document.documentElement.scrollWidth > innerWidth + 1) errors.push('頁面橫向溢出');
  if (screen.scrollWidth > screen.clientWidth + 4) errors.push(`畫面橫向溢出(${screen.scrollWidth}>${screen.clientWidth})`);

  // 只看目前最上層可見區
  const activeLayer = screen.querySelector('.rec-screen') || screen.querySelector('.sheet') || screen;
  const mainBtns = [...activeLayer.querySelectorAll('.pill.main')].filter(b => {
    const r = b.getBoundingClientRect();
    return r.width > 0 && r.height > 0;
  });
  if (mainBtns.length > 1) errors.push(`實心主要鈕超過 1 顆：${mainBtns.length}（${mainBtns.map(b => b.textContent.trim()).join('、')}）`);

  for (const el of screen.querySelectorAll('button, input, textarea')) {
    if (el.closest('[hidden]')) continue;
    const r = el.getBoundingClientRect();
    if (r.width > 0 && (r.right > innerWidth + 1.5 || r.left < -1.5)) {
      errors.push(`控制項超出畫面：${(el.textContent || el.getAttribute('aria-label') || el.tagName).trim().slice(0, 20)}`);
    }
  }

  // 輸入框值與 placeholder 裁切檢查
  for (const field of screen.querySelectorAll('textarea, input[type="text"]')) {
    if (field.closest('[hidden]')) continue;
    const r = field.getBoundingClientRect();
    if (r.width <= 0 || r.height <= 0) continue;
    const cs = getComputedStyle(field);
    if (field.value) {
      if (field.scrollWidth > field.clientWidth + 2) {
        errors.push(`輸入框文字橫向裁切：「${field.value.slice(0, 16)}」(${field.scrollWidth}>${field.clientWidth})`);
      }
      if (field.scrollHeight > field.clientHeight + 2) {
        errors.push(`輸入框文字直向裁切：「${field.value.slice(0, 16)}」(${field.scrollHeight}>${field.clientHeight})`);
      }
    } else if (field.getAttribute('placeholder')) {
      const ph = field.getAttribute('placeholder');
      // 用隱藏探針實際量測 placeholder 是否會被切掉
      const probe = document.createElement('span');
      probe.textContent = ph;
      probe.style.position = 'fixed';
      probe.style.visibility = 'hidden';
      probe.style.whiteSpace = 'nowrap';
      probe.style.font = cs.font;
      probe.style.letterSpacing = cs.letterSpacing;
      document.body.appendChild(probe);
      const phW = probe.getBoundingClientRect().width;
      probe.remove();
      const padH = (parseFloat(cs.paddingLeft) || 0) + (parseFloat(cs.paddingRight) || 0);
      const innerW = field.clientWidth - padH;
      if (phW > innerW + 2) {
        errors.push(`輸入框提示文字被截斷：「${ph}」(${Math.round(phW)}>${Math.round(innerW)})`);
      }
    }
  }

  // 文字量測（包含 .fname 檔名，排除 svg / sr-only / sbar / rec-timer）
  const ownerOf = el => {
    let cur = el;
    while (cur && cur.parentElement) {
      if (cur.matches && cur.matches('.w,.nw,.cl,.fname-seg')) { cur = cur.parentElement; continue; }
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
    if (parent.closest('svg, .sr-only, .sbar, .rec-timer')) continue;
    const cs = getComputedStyle(parent);
    if (cs.visibility === 'hidden' || cs.display === 'none') continue;
    const owner = ownerOf(parent);
    const range = document.createRange();
    for (let i = 0; i < val.length; i++) {
      const ch = val[i];
      if (/\s/.test(ch)) continue;
      range.setStart(node, i);
      range.setEnd(node, i + 1);
      const rects = range.getClientRects();
      if (!rects.length) continue;
      const r = rects[0];
      if (r.width === 0 && r.height === 0) continue;
      let data = ownerMap.get(owner);
      if (!data) { data = { chars: [], isFname: !!parent.closest('.fname') }; ownerMap.set(owner, data); }
      data.chars.push({ ch, top: r.top, bottom: r.bottom, left: r.left, right: r.right, h: r.height });
    }
  }

  const items = [];
  for (const [owner, data] of ownerMap) {
    const chars = data.chars;
    const or = owner.getBoundingClientRect();
    for (const c of chars) {
      if (c.right > innerWidth + 1.5 || c.left < -1.5) {
        errors.push(`文字超出畫面：「${c.ch}」`);
        break;
      }
      if ((or.width > 0 || or.height > 0) && (c.right > or.right + 3 || c.left < or.left - 3)) {
        errors.push(`文字被裁切：「${c.ch}」於 ${String(owner.className || owner.tagName).slice(0, 28)}`);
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
      items.push({ cls: String(owner.className || owner.tagName).slice(0, 32), lines, isFname: data.isFname });
    }
  }

  for (const el of screen.querySelectorAll('.w, .nw, .fname-seg')) {
    if (el.closest('[hidden]')) continue;
    const r = el.getBoundingClientRect();
    if (r.width === 0 && r.height === 0) continue;
    const range = document.createRange();
    range.selectNodeContents(el);
    const rects = [...range.getClientRects()].filter(x => x.width > 0 && x.height > 0);
    if (new Set(rects.map(x => Math.round(x.top))).size > 1) {
      errors.push(`受保護詞被拆行：「${el.textContent}」`);
    }
  }

  // 同畫面重複句子／重複檔名／重複提示檢查
  const duplicates = [];
  const normLine = s => String(s || '').replace(/\s+/g, '').replace(/[，。；：、,.!！?？「」]/g, '');
  // 1) 重複 .rh 提示（排除已修改標籤本身）
  const rhList = [...screen.querySelectorAll('.item-row .rh')].map(el => el.textContent.trim()).filter(t => t && t.includes('點這列可以改'));
  if (rhList.length > 1) duplicates.push(`重複列提示：「${rhList[0]}」出現 ${rhList.length} 次`);

  // 2) 重複可見檔名（對話泡泡 vs 輸入列）
  const bubbleFnames = [...screen.querySelectorAll('.msg-me .fname')].map(el => el.textContent.trim());
  const trayFnames = [...screen.querySelectorAll('.attach-tray .fname')].map(el => el.textContent.trim());
  for (const fn of trayFnames) {
    if (bubbleFnames.includes(fn)) duplicates.push(`同一檔名重複出現在對話與輸入列：「${fn}」`);
  }

  // 3) 重複訊息文字（對話泡泡 vs 輸入框已打字）
  const bubbleMsgs = [...screen.querySelectorAll('.msg-me')].map(el => {
    const c = el.cloneNode(true);
    c.querySelectorAll('.bubble-file').forEach(x => x.remove());
    return normLine(c.textContent);
  }).filter(t => t.length >= 4);
  for (const field of screen.querySelectorAll('#chatInput')) {
    const v = normLine(field.value);
    if (v.length >= 4 && bubbleMsgs.includes(v)) {
      duplicates.push(`同一句話重複出現在對話與輸入框：「${field.value}」`);
    }
  }

  // 4) 重複「沒有網路」提示
  const offlineNotes = [...screen.querySelectorAll('.msg-me-status, .ai-text, .composer-note')].filter(el => el.textContent.includes('沒網路') || el.textContent.includes('沒有網路'));
  if (offlineNotes.length > 1) {
    duplicates.push(`離線提示重複出現 ${offlineNotes.length} 次`);
  }

  return { errors, items, duplicates };
}

function lineIssues(item) {
  const issues = [];
  for (const line of item.lines) {
    if (LINE_PUNCT.test(line)) issues.push(`標點落行首「${line.slice(0, 8)}」`);
  }
  const full = item.lines.join('');
  const bounds = [];
  let acc = 0;
  for (let i = 0; i < item.lines.length - 1; i++) {
    acc += item.lines[i].length;
    bounds.push(acc);
  }
  for (const m of full.matchAll(TRACKED_TERMS)) {
    const s = m.index, e = s + m[0].length;
    if (bounds.some(b => s < b && b < e)) {
      issues.push(`拆到詞／名稱／數字「${m[0]}」`);
    }
  }
  for (const seg of SEG_ZH.segment(full)) {
    const tok = seg.segment;
    if (tok.length < 2 || /^\s+$/.test(tok) || !/[\u4e00-\u9fffA-Za-z0-9]/.test(tok)) continue;
    const s = seg.index, e = s + tok.length;
    if (bounds.some(b => s < b && b < e)) {
      issues.push(`拆到詞「${tok}」`);
    }
  }
  return [...new Set(issues)];
}

(async () => {
  fs.mkdirSync(shotDir, { recursive: true });
  const browser = await chromium.launch({ executablePath: '/usr/bin/chromium', headless: true, args: ['--no-sandbox'] });

  const page = await browser.newPage({ viewport: { width: 412, height: 915 } });
  await page.goto(`${baseUrl}?shot=1&rm=1&s=Idle`, { waitUntil: 'domcontentloaded' });

  // 1) STATES 完整度
  const stateIds = await page.evaluate(() => window.__MOCK__.STATES.map(s => s.id));
  for (const req of REQUIRED_STATES) {
    if (!stateIds.includes(req)) fail('狀態清單', req, 'STATES 缺少必要狀態');
  }

  // 2) 全視口 × 字級 × 全狀態檢查 + 截圖
  let checked = 0;
  for (const vp of VIEWPORTS) {
    await page.setViewportSize({ width: vp.w, height: vp.h });
    for (const sid of stateIds) {
      await page.evaluate(({ id, k }) => window.__MOCK__.setView(id, k), { id: sid, k: vp.k });
      await page.waitForTimeout(30);

      if (vp.tag === '412-100') {
        const textCheck = await page.evaluate(({ id, k }) => {
          const live = document.querySelector('#screen').textContent;
          const raw = window.__MOCK__.rawState(id, k);
          return { live, raw, same: live === raw };
        }, { id: sid, k: vp.k });
        if (!textCheck.same) {
          let i = 0;
          while (i < textCheck.live.length && i < textCheck.raw.length && textCheck.live[i] === textCheck.raw[i]) i++;
          fail('斷句不改字', sid, `原文「${textCheck.raw.slice(Math.max(0, i - 8), i + 12)}」→「${textCheck.live.slice(Math.max(0, i - 8), i + 12)}」`);
        }
        for (const bad of JARGON_DENY) {
          if (textCheck.live.includes(bad)) fail('技術字禁令', sid, `出現「${bad}」`);
        }
        for (const bad of INTERNAL_UI_DENY) {
          if (textCheck.live.includes(bad)) fail('內部示範字禁令', sid, `出現「${bad}」`);
        }
        const ticketMatch = textCheck.live.match(TICKET_RE);
        if (ticketMatch) fail('票號禁令', sid, `手機畫面出現票號「${ticketMatch[0]}」`);
        for (const co of REAL_COMPANY_DENY) {
          if (textCheck.live.includes(co)) fail('虛構資料禁令', sid, `出現真實公司「${co}」`);
        }
      }

      const res = await page.evaluate(measureFn);
      checked++;
      for (const err of res.errors) fail('版面與裁切', `${vp.tag} ${sid}`, err);
      for (const dup of res.duplicates) fail('重複文字', `${vp.tag} ${sid}`, dup);
      for (const item of res.items) {
        const iss = lineIssues(item);
        if (iss.length) fail(item.isFname ? '檔名拆詞' : '斷句', `${vp.tag} ${sid}`, `${item.cls}：${iss.slice(0, 3).join('；')}（${item.lines.join('｜')}）`);
      }

      if (vp.tag === '412-100' && KEY_SHOTS.includes(sid)) {
        await page.screenshot({ path: path.join(shotDir, `412-100-${sid}.png`) });
      }
      if (vp.tag === '360-130' && ['Attached', 'Offline', 'Ask_intent', 'Reading', 'Ask_answer', 'Saved_card', 'Blurry', 'Partial', 'Encrypted'].includes(sid)) {
        await page.screenshot({ path: path.join(shotDir, `360-130-${sid}.png`) });
      }
    }
  }

  // 3) 桌機殼與手機工具鈕截圖
  await page.setViewportSize({ width: 1200, height: 920 });
  await page.goto(`${baseUrl}?s=Ask_answer`, { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(100);
  await page.screenshot({ path: path.join(shotDir, 'desktop-shell.png') });

  await page.setViewportSize({ width: 360, height: 740 });
  await page.goto(`${baseUrl}?s=Saved_card`, { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(100);
  await page.click('#mobileToolsBtn');
  await page.waitForTimeout(100);
  await page.screenshot({ path: path.join(shotDir, 'mobile-360-tools.png') });

  // 4) 端對端點擊旅程：整理重點（自動讀完）& 記成公司資料
  await page.setViewportSize({ width: 412, height: 915 });
  await page.goto(`${baseUrl}?shot=1&rm=1&s=Idle`, { waitUntil: 'domcontentloaded' });
  await page.click('[data-act="openPicker"]');
  await page.click('[data-act="openFiles"]');
  await page.click('[data-act="pickFile"][data-id="catalog"]');
  await page.click('[data-act="quickAsk"]');
  let txt = await page.textContent('#screen');
  if (!txt.includes('正在讀檔案') || !txt.includes('下午有 2 場')) fail('旅程一：整理重點', 'Reading', '沒有看到讀檔中不擋對話');
  // 透過工具跳到讀完結果（App 內不放「看讀完結果」按鈕）
  await page.evaluate(() => window.__MOCK__.setView('Ask_answer', 1));
  txt = await page.textContent('#screen');
  if (!txt.includes('第 3 頁') || !txt.includes('一天後會清掉')) fail('旅程一：整理重點', 'Ask_answer', '缺少頁碼或一天後清除提醒');
  await page.click('[data-act="openSource"][data-id="p3"]');
  txt = await page.textContent('#screen');
  if (!txt.includes('來源：第 3 頁')) fail('旅程一：整理重點', 'Source_page', '點頁碼沒有打開原頁預覽');

  await page.goto(`${baseUrl}?shot=1&rm=1&s=Idle`, { waitUntil: 'domcontentloaded' });
  await page.click('[data-act="openPicker"]');
  await page.click('[data-act="openFiles"]');
  await page.click('[data-act="pickFile"][data-id="catalog"]');
  await page.click('[data-act="send"]'); // 不打字直接送
  txt = await page.textContent('#screen');
  if (!txt.includes('記成公司資料') || !txt.includes('只看這次')) fail('旅程二：記成公司資料', 'Ask_intent', '不打字送出後沒給兩顆選項');
  await page.click('[data-act="chooseSave"]');
  txt = await page.textContent('#screen');
  if (!txt.includes('已記成公司資料') || !txt.includes('原始檔一天後會清掉')) fail('旅程二：記成公司資料', 'Saved_card', '沒有直接存好或缺少原始檔清除提醒');
  await page.click('[data-act="openEditItem"][data-id="k2"]');
  await page.fill('#editItemInput', '年約滿 30 盞享 88 折');
  await page.click('[data-act="saveEditItem"]');
  txt = await page.textContent('#screen');
  if (!txt.includes('年約滿 30 盞享 88 折')) fail('旅程二：記成公司資料', 'Edit_item', '修改內容沒有反映回卡片');
  await page.click('[data-act="undoSave"]');
  txt = await page.textContent('#screen');
  if (!txt.includes('已復原')) fail('旅程二：記成公司資料', 'Saved_undone', '復原沒有生效');
  await page.click('[data-act="redoSave"]');
  txt = await page.textContent('#screen');
  if (!txt.includes('已記成公司資料')) fail('旅程二：記成公司資料', 'redoSave', '再存一次沒有恢復');

  // 5) 模糊翻拍不可前後矛盾（不能說「幫我記下」又說「不會留」）
  await page.evaluate(() => window.__MOCK__.setView('Blurry', 1));
  txt = await page.textContent('#screen');
  if (txt.includes('幫我記下') && txt.includes('不會留在公司資料裡')) {
    fail('文案矛盾', 'Blurry', '使用者說「幫我記下」但底下卻寫「不會留在公司資料裡」');
  }

  // 6) 選檔面板不可出現提示字或預告讀不讀得到
  for (const [sid, forbidden] of [
    ['Picker', ['跟拍名片共用同一個入口']],
    ['Picker_files', ['有密碼', '壞掉的檔案', '超過 50 MB']],
    ['Picker_photos', ['清楚的圖片', '有點糊']]
  ]) {
    await page.evaluate(id => window.__MOCK__.setView(id, 1), sid);
    const t = await page.textContent('#screen');
    for (const w of forbidden) {
      if (t.includes(w)) fail('選檔面板字樣', sid, `不該出現「${w}」`);
    }
    if (sid === 'Picker_files' || sid === 'Picker_photos') {
      const warnCount = await page.locator('#screen .a-ico.warn').count();
      if (warnCount > 0) fail('選檔面板圖示', sid, `不該先顯示黃色警告圖示（${warnCount} 個）`);
    }
  }

  // 7) 讀檔時不可重複說「可以先聊／繼續問別的事」
  await page.evaluate(() => window.__MOCK__.setView('Reading', 1));
  txt = await page.textContent('#screen');
  const chatHints = (txt.match(/先聊別的事|繼續問別的事/g) || []).length;
  if (chatHints > 1) fail('重複文字', 'Reading', `「可以先聊／繼續問別的事」出現 ${chatHints} 次`);

  // 8) 自己打一句沒準備過的話送出，對話裡必須一字不差出現；打折扣問題要對到折扣回答
  const customMsg = '客戶地址在高雄嗎？';
  await page.setViewportSize({ width: 412, height: 915 });
  await page.goto(`${baseUrl}?shot=1&rm=1&s=Idle`, { waitUntil: 'domcontentloaded' });
  await page.click('[data-act="openPicker"]');
  await page.click('[data-act="openFiles"]');
  await page.click('[data-act="pickFile"][data-id="catalog"]');
  await page.fill('#chatInput', customMsg);
  await page.click('[data-act="send"]');
  txt = await page.textContent('#screen');
  if (!txt.includes(customMsg)) fail('自訂提問保留', 'send', `送出後對話裡找不到原話「${customMsg}」`);
  if (!txt.includes('沒看到直接寫到')) fail('自訂提問回答', 'unknown', '沒準備過的問題應老實說沒看到直接寫到');

  await page.goto(`${baseUrl}?shot=1&rm=1&s=Idle`, { waitUntil: 'domcontentloaded' });
  await page.click('[data-act="openPicker"]');
  await page.click('[data-act="openFiles"]');
  await page.click('[data-act="pickFile"][data-id="catalog"]');
  await page.fill('#chatInput', '這份年約最低幾折？');
  await page.click('[data-act="send"]');
  txt = await page.textContent('#screen');
  if (!txt.includes('這份年約最低幾折？') || !txt.includes('85 折')) fail('折扣提問對應', 'discount', '沒有保留「這份年約最低幾折？」或沒對到折扣回答');

  // 9) 360×740 × 130%：按「復原」不應出黑色提示條，且「再存一次」要能馬上按到並生效
  await page.setViewportSize({ width: 360, height: 740 });
  await page.goto(`${baseUrl}?shot=1&rm=1&s=Saved_card&k=1.3`, { waitUntil: 'domcontentloaded' });
  await page.click('[data-act="undoSave"]');
  const snackCount = await page.locator('#screen .snack-inline').count();
  if (snackCount > 0) fail('復原重複提示', '360-130 Saved_undone', '按復原後不該再出現底部黑色提示條');
  try {
    await page.click('[data-act="redoSave"]', { timeout: 1000 });
    txt = await page.textContent('#screen');
    if (!txt.includes('已記成公司資料')) fail('復原後再存一次', '360-130 Saved_undone', '按下再存一次後沒有回到已記成公司資料');
  } catch (e) {
    fail('復原後再存一次', '360-130 Saved_undone', `按復原後無法立即按「再存一次」：${e.message.split('\n')[0]}`);
  }

  await browser.close();

  if (failures.length) {
    console.log(`✗ 檢查失敗：${failures.length} 項（量測 ${checked} 個畫面）`);
    for (const f of failures.slice(0, 60)) {
      console.log(`  - [${f.cat}] ${f.label}：${f.msg}`);
    }
    if (failures.length > 60) console.log(`  ...另有 ${failures.length - 60} 項`);
    process.exit(1);
  }
  console.log(`✓ 檢查通過：${stateIds.length} 個狀態 × 4 組視口／字級（共 ${checked} 畫面）、兩條端對端旅程、零票號／示範字、零裁切（含輸入框與提示）、零拆詞（含檔名）、零重複文字、斷句零改字。`);
})();
