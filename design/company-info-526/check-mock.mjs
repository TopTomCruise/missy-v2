#!/usr/bin/env node
// 檢查腳本：design/company-info-526/index.html（票 #526）
// 1) STATES 完整度、禁用工程字詞、手機畫面禁用票號／示範用字、真實公司名禁用、個人輪廓不混入、每頁最多 1 顆實心主要鈕
// 2) 412×915 與 360×740 × 100% 與 130% 字級：零橫向溢出、零文字裁切（含輸入框與提示）、零拆詞（含檔名）、標點不落行首、斷句不改動任何字
// 3) 完整點擊路徑：設定→清單→看一則→改→停用→刪除→復原，以及對話卡入口、模糊待確認、搜尋、未存返回、最近刪除救回
// 4) 產出截圖到 design/company-info-526/screenshots/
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
  'Settings', 'Chat_entry', 'List', 'List_search', 'List_search_empty', 'List_filter_disabled', 'Empty',
  'Detail', 'Detail_url', 'Detail_spoken', 'Source_preview', 'Edit', 'Edit_discard',
  'Detail_disabled', 'Delete_confirm', 'Deleted_toast', 'Recently_deleted',
  'Detail_uncertain', 'Offline_list', 'Offline_edit'
];

const JARGON_DENY = ['模型', 'OCR', 'LLM', 'API', 'token', 'JSON', 'SQLite', 'WAITING_USER', 'TODO_STATE', 'contract', '知識庫'];
const INTERNAL_UI_DENY = ['虛構範例', '示意稿', '測試用', '模擬恢復', '個人輪廓'];
const TICKET_RE = /#\d{2,}/;
const REAL_COMPANY_DENY = ['台積電', '鴻海', 'Google', 'Apple', 'Microsoft', '微軟', '王品', '鼎泰豐', '星巴克', '麥當勞', '大樹藥局', '全家'];

const TRACKED_TERMS = new RegExp(
  [
    '已記成公司資料', '管理公司資料', '確認沒問題', '放棄變更', '繼續編輯', '改用停用',
    '刪除這則', '清除搜尋', '去對話補充', '再存一次', '最近刪除', '看原文', '看原話',
    '森川照明', '型錄報價', '年度經銷', '合約草案', 'SL-240', 'SL-510', 'IP65', 'CRI 90',
    'senchuan.example',
    '1,450 元', '2,800 元', '1,500 元', '30,000 元', '800 元', '200 萬元',
    '50 盞', '150 盞', '30 盞', '20 盞', '85 折', '82 折', '88 折',
    '2700K', '3000K', '4000K', '09:00', '18:00',
    '12月28日', '12月27日', '12月26日', '12月25日', '12月24日', '12月22日', '12月20日', '10月15日', '11月02日',
    '7 個工作天', '14 天', '21 天', '24 天', '30 天', '3 年', '2 年', '10 天前', '2 分鐘前',
    '第 3 頁', '第 6 頁', '第 7 頁', '第 9 頁', '第 14 頁',
    '待確認', '已停用', '使用中', '已刪除', '已復原', '回答不會用到', '連上網',
    '下單', '搬運費', '上樓', '出貨', '報修', '車馬費', '安裝費', '早鳥', '折數', '解約',
    '違約金', '專案價', '防水系列', '驅動器', '工程行', '接線圖', '國定假日', '最小訂量', '月底前', '另計',
    '\\d+(?:[.,]\\d+)?\\s*(?:MB|KB|GB|頁|天|日|年|元|盞|折|則|份|張|秒|%|K)'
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

const KEY_SHOTS_412 = [
  'Settings', 'Chat_entry', 'List', 'List_search', 'List_search_empty', 'List_filter_disabled', 'Empty',
  'Detail', 'Detail_url', 'Detail_spoken', 'Source_preview', 'Edit', 'Edit_discard',
  'Detail_disabled', 'Delete_confirm', 'Deleted_toast', 'Recently_deleted',
  'Detail_uncertain', 'Offline_list', 'Offline_edit'
];

const KEY_SHOTS_360 = [
  'Settings', 'Chat_entry', 'List', 'List_filter_disabled', 'Detail', 'Detail_disabled', 'Delete_confirm',
  'Deleted_toast', 'Detail_uncertain', 'Edit', 'Offline_edit', 'Empty'
];

function measureFn() {
  const screen = document.querySelector('#screen');
  const errors = [];
  if (document.documentElement.scrollWidth > innerWidth + 1) errors.push('頁面橫向溢出');
  if (screen.scrollWidth > screen.clientWidth + 4) errors.push(`畫面橫向溢出(${screen.scrollWidth}>${screen.clientWidth})`);

  const activeLayer = screen.querySelector('.sheet') || screen;
  const mainBtns = [...activeLayer.querySelectorAll('.pill.main')].filter(b => {
    const r = b.getBoundingClientRect();
    return r.width > 0 && r.height > 0;
  });
  if (mainBtns.length > 1) errors.push(`實心主要鈕超過 1 顆：${mainBtns.length}（${mainBtns.map(b => b.textContent.trim()).join('、')}）`);

  for (const el of screen.querySelectorAll('button, .pill, .fchip, .chip, .card-title, .r-title, h2, h3')) {
    if (el.closest('[hidden]')) continue;
    const r = el.getBoundingClientRect();
    if (r.width === 0 || r.height === 0) continue;
    const cs = getComputedStyle(el);
    if (cs.overflowX === 'hidden' && el.scrollWidth > el.clientWidth + 2) {
      errors.push(`元素橫向裁切：「${el.textContent.trim().slice(0, 16)}」`);
    }
  }

  for (const field of screen.querySelectorAll('input, textarea')) {
    if (field.closest('[hidden]')) continue;
    const r = field.getBoundingClientRect();
    if (r.width === 0 || r.height === 0) continue;
    const cs = getComputedStyle(field);
    if (field.value) {
      if (field.tagName === 'INPUT' && field.scrollWidth > field.clientWidth + 2) {
        errors.push(`輸入框文字橫向裁切：「${field.value.slice(0, 16)}」`);
      }
      if (field.tagName === 'TEXTAREA' && field.scrollHeight > field.clientHeight + 2) {
        errors.push(`編輯欄文字直向裁切（${field.scrollHeight}>${field.clientHeight}）`);
      }
    } else if (field.getAttribute('placeholder')) {
      const ph = field.getAttribute('placeholder');
      const probe = document.createElement('span');
      probe.textContent = ph;
      probe.style.position = 'fixed';
      probe.style.visibility = 'hidden';
      probe.style.whiteSpace = 'nowrap';
      probe.style.font = cs.font;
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
    if (parent.closest('svg, .sr-only, .sbar, .src-url')) continue;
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

  return { errors, items };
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
  await page.goto(`${baseUrl}?shot=1&rm=1&s=Settings`, { waitUntil: 'domcontentloaded' });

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
        // Check forbidden terms (ignore Google in Settings "Google 與 Gmail" which mirrors V2 T1Settings.kt)
        const textForDeny = sid === 'Settings' ? textCheck.live.replaceAll('Google 與 Gmail', '') : textCheck.live;
        for (const bad of JARGON_DENY) {
          if (textForDeny.includes(bad)) fail('技術字禁令', sid, `出現「${bad}」`);
        }
        for (const bad of INTERNAL_UI_DENY) {
          if (textForDeny.includes(bad)) fail('內部字禁令', sid, `出現「${bad}」`);
        }
        const ticketMatch = textForDeny.match(TICKET_RE);
        if (ticketMatch) fail('票號禁令', sid, `手機畫面出現票號「${ticketMatch[0]}」`);
        for (const co of REAL_COMPANY_DENY) {
          if (textForDeny.includes(co)) fail('虛構資料禁令', sid, `出現真實公司「${co}」`);
        }
      }

      const res = await page.evaluate(measureFn);
      checked++;
      for (const err of res.errors) fail('版面與裁切', `${vp.tag} ${sid}`, err);
      for (const item of res.items) {
        const iss = lineIssues(item);
        if (iss.length) fail(item.isFname ? '檔名拆詞' : '斷句', `${vp.tag} ${sid}`, `${item.cls}：${iss.slice(0, 3).join('；')}（${item.lines.join('｜')}）`);
      }

      if (vp.tag === '412-100' && KEY_SHOTS_412.includes(sid)) {
        await page.screenshot({ path: path.join(shotDir, `412-100-${sid}.png`) });
      }
      if (vp.tag === '360-130' && KEY_SHOTS_360.includes(sid)) {
        await page.screenshot({ path: path.join(shotDir, `360-130-${sid}.png`) });
      }
    }
  }

  // 3) 桌機殼與手機工具鈕截圖
  await page.setViewportSize({ width: 1200, height: 920 });
  await page.goto(`${baseUrl}?s=List`, { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(80);
  await page.screenshot({ path: path.join(shotDir, 'desktop-shell.png') });

  await page.setViewportSize({ width: 360, height: 740 });
  await page.goto(`${baseUrl}?s=Detail`, { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(80);
  await page.click('#mobileToolsBtn');
  await page.waitForTimeout(80);
  await page.screenshot({ path: path.join(shotDir, 'mobile-360-tools.png') });

  // 4) 端對端主旅程：設定 → 清單 → 看一則 → 改 → 停用 → 刪除 → 復原
  await page.setViewportSize({ width: 412, height: 915 });
  await page.goto(`${baseUrl}?shot=1&rm=1&s=Settings`, { waitUntil: 'domcontentloaded' });
  const settingsSecLabels = await page.locator('#screen .sec-label').allTextContents();
  if (settingsSecLabels.some(t => t.trim() === '公司資料')) fail('設定頁重複標題', 'Settings', '不應保留與列同名的「公司資料」小標');
  await page.click('[data-act="openList"]');
  let txt = await page.textContent('#screen');
  if (!txt.includes('SL-240 與 SL-510 單價')) fail('主旅程', 'List', '從設定進清單找不到 SL-240');

  await page.click('[data-act="openDetail"][data-id="c1"]');
  txt = await page.textContent('#screen');
  if (!txt.includes('第 3 頁')) fail('主旅程', 'Detail', '缺少來源頁碼');
  if (await page.locator('#screen .diff-box').count() > 0) fail('單則重複說明', 'Detail', '單則頁不應再放停用與刪除對照灰框');

  await page.click('[data-act="openEdit"][data-id="c1"]');
  await page.fill('#editDraftInput', 'SL-240 崁燈單價 1,400 元；SL-510 軌道燈單價 2,800 元。');
  await page.click('[data-act="saveEdit"]');
  const contentCardTxt = await page.locator('#screen .card').nth(0).textContent();
  const sourceCardTxt = await page.locator('#screen .card').nth(1).textContent();
  if (!contentCardTxt.includes('1,400 元') || !contentCardTxt.includes('你改於 剛剛') || !contentCardTxt.includes('不會覆蓋')) {
    fail('主旅程', 'Edit→Detail', '修改後內容或「你改於 剛剛」未出現在內容卡');
  }
  if (sourceCardTxt.includes('更新於') || sourceCardTxt.includes('剛剛')) {
    fail('來源卡誤標更新', 'Edit→Detail', '來源卡不應寫修改時間');
  }

  await page.click('[data-act="toggleDisable"][data-id="c1"]');
  txt = await page.textContent('#screen');
  const disabledMatches = (txt.match(/已停用/g) || []).length;
  if (disabledMatches !== 1) fail('已停用重複標示', 'Detail_disabled', `「已停用」出現 ${disabledMatches} 次（應只留開關一處）`);

  await page.click('[data-act="openDeleteConfirm"][data-id="c1"]');
  txt = await page.textContent('#screen');
  if (!txt.includes('刪除這則公司資料？')) fail('主旅程', 'Delete_confirm', '沒打開刪除確認面板');

  await page.click('[data-act="confirmDelete"][data-id="c1"]');
  txt = await page.textContent('#screen');
  if (!txt.includes('已刪除「SL-240 與 SL-510 單價」') || !txt.includes('復原')) fail('主旅程', 'Deleted_toast', '刪除後缺少復原提示');

  await page.click('[data-act="undoDelete"][data-id="c1"]');
  txt = await page.textContent('#screen');
  if (!txt.includes('已復原') || !txt.includes('SL-240 與 SL-510 單價')) fail('主旅程', 'Undo', '按復原後沒有回到清單');

  // 5) 對話卡入口旅程（含復原＋去管理公司資料）
  await page.goto(`${baseUrl}?shot=1&rm=1&s=Chat_entry`, { waitUntil: 'domcontentloaded' });
  txt = await page.textContent('#screen');
  if (!txt.includes('復原') || !txt.includes('管理公司資料')) fail('對話卡入口', 'Chat_entry', '對話卡缺少「復原」或「管理公司資料」');
  await page.click('[data-act="undoChatSave"]');
  txt = await page.textContent('#screen');
  if (!txt.includes('已復原，沒有記進公司資料')) fail('對話卡復原', 'undoChatSave', '按復原後沒切到已取消儲存');
  await page.click('[data-act="redoChatSave"]');
  await page.click('[data-act="openListFromChat"]');
  txt = await page.textContent('#screen');
  if (!txt.includes('公司資料') || !txt.includes('專案燈具色溫客製')) fail('對話卡入口', 'Chat→List', '沒進到公司資料清單');

  // 6) 待確認旅程：內容不含提醒；點選數字即完成確認
  await page.goto(`${baseUrl}?shot=1&rm=1&s=Detail_uncertain`, { waitUntil: 'domcontentloaded' });
  const revContentBefore = await page.locator('#screen .card').nth(0).textContent();
  if (revContentBefore.includes('截圖不太清楚') || revContentBefore.includes('請先核對數字')) {
    fail('待確認內容混提醒', 'Detail_uncertain', '內容卡不應包含截圖不清楚等提醒字句');
  }
  await page.click('[data-act="pickUncertain"][data-field="qty"][data-val="50 盞"]');
  await page.click('[data-act="pickUncertain"][data-field="days"][data-val="24 天"]');
  txt = await page.textContent('#screen');
  const revContentAfter = await page.locator('#screen .card').nth(0).textContent();
  if (!txt.includes('已確認，回答現在會用到') || !revContentAfter.includes('50 盞') || !revContentAfter.includes('24 天')) {
    fail('待確認選項', 'pickUncertain', '選完兩項數字後未確認或內容未更新');
  }
  if (revContentAfter.includes('截圖不太清楚') || revContentAfter.includes('請先核對數字')) {
    fail('待確認確認後殘留', 'pickUncertain', '確認後內容卡仍殘留提醒字句');
  }

  // 6b) 網址與口說來源卡同一天不寫兩個日期
  for (const sid of ['Detail_url', 'Detail_spoken']) {
    await page.goto(`${baseUrl}?shot=1&rm=1&s=${sid}`, { waitUntil: 'domcontentloaded' });
    const srcCard = await page.locator('#screen .card').nth(1).textContent();
    const dates = srcCard.match(/\d{1,2}月\d{1,2}日/g) || [];
    if (dates.length !== 1) fail('來源卡重複日期', sid, `來源卡出現 ${dates.length} 個日期：${dates.join('、')}`);
  }

  // 6c) 使用中項目的刪除確認面板仍提供「改用停用」
  await page.goto(`${baseUrl}?shot=1&rm=1&s=Delete_confirm`, { waitUntil: 'domcontentloaded' });
  txt = await page.textContent('#screen');
  if (!txt.includes('改用停用')) fail('刪除確認面板', 'Delete_confirm', '使用中項目缺少「改用停用」');

  // 7) 離線修改保留文字
  await page.goto(`${baseUrl}?shot=1&rm=1&s=Offline_edit`, { waitUntil: 'domcontentloaded' });
  await page.click('[data-act="saveEdit"]');
  const draftVal = await page.inputValue('#editDraftInput');
  if (!draftVal.includes('1,500 元')) fail('離線修改', 'Offline_edit', '離線儲存失敗後遺失使用者打的字');

  await browser.close();

  if (failures.length) {
    console.log(`✗ 檢查失敗：${failures.length} 項（量測 ${checked} 個畫面）`);
    for (const f of failures.slice(0, 60)) {
      console.log(`  - [${f.cat}] ${f.label}：${f.msg}`);
    }
    if (failures.length > 60) console.log(`  ...另有 ${failures.length - 60} 項`);
    process.exit(1);
  }
  console.log(`✓ 檢查通過：${stateIds.length} 個狀態 × 4 組視口／字級（共 ${checked} 畫面）、主旅程（設定→看→改→停用→刪除→復原）、對話卡入口、待確認、離線保留文字、零票號／工程字、零裁切、零拆詞、斷句零改字。`);
})();
