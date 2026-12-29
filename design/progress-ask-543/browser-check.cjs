#!/usr/bin/env node
// 瀏覽器真的點：node design/progress-ask-543/browser-check.cjs（由 check.mjs 呼叫）
const fs = require('node:fs');
const path = require('node:path');
const { execFileSync } = require('node:child_process');

function loadPlaywright() {
  const candidates = [
    process.env.PLAYWRIGHT_MODULE,
    'playwright',
    '/data/home/.npm/_npx/e41f203b7505f1fb/node_modules/playwright'
  ].filter(Boolean);
  for (const c of candidates) {
    try { return require(c); } catch (e) {}
  }
  try {
    const base = '/data/home/.npm/_npx';
    for (const dir of fs.readdirSync(base)) {
      const p = path.join(base, dir, 'node_modules', 'playwright');
      if (fs.existsSync(p)) { try { return require(p); } catch (e) {} }
    }
  } catch (e) {}
  try {
    const root = execFileSync('npm', ['root', '-g'], { encoding: 'utf8' }).trim();
    const p = path.join(root, 'playwright');
    if (fs.existsSync(p)) return require(p);
  } catch (e) {}
  throw new Error('找不到 Playwright；可設定 PLAYWRIGHT_MODULE');
}

const HERE = __dirname;
const URL = 'file://' + path.join(HERE, 'index.html');
const failures = [];
const ok = (cond, msg) => { if (!cond) failures.push(msg); };

(async () => {
  const { chromium } = loadPlaywright();
  const executablePath = ['/usr/bin/chromium', '/usr/bin/chromium-browser', '/usr/bin/google-chrome'].find(p => fs.existsSync(p));
  const browser = await chromium.launch({ executablePath, headless: true, args: ['--no-sandbox'] });
  const page = await browser.newPage({ viewport: { width: 412, height: 915 }, deviceScaleFactor: 1 });
  const errors = [];
  page.on('pageerror', e => errors.push('PAGEERROR: ' + e.message));
  page.on('console', m => { if (m.type() === 'error') errors.push('CONSOLE: ' + m.text()); });
  await page.goto(URL);
  await page.waitForTimeout(180);

  async function go(scene) {
    if (await page.locator('#panel').isVisible()) {
      await page.locator('#panel [data-gact="closePanel"]').click();
      await page.waitForTimeout(30);
    }
    await page.click('#switchBtn');
    await page.waitForTimeout(40);
    await page.locator(`#panel [data-gact="scene"][data-scene="${scene}"]`).click();
    await page.waitForTimeout(120);
  }
  async function reset() {
    if (await page.locator('#panel').isVisible()) {
      await page.locator('#panel [data-gact="closePanel"]').click();
      await page.waitForTimeout(30);
    }
    await page.click('#switchBtn');
    await page.waitForTimeout(40);
    const resetBtn = page.locator('#panel [data-gact="reset"]');
    ok(await resetBtn.count() > 0, '示意切換裡沒有「重新開始」按鈕');
    if (await resetBtn.count() > 0) await resetBtn.click();
    await page.waitForTimeout(120);
  }
  const threadText = () => page.locator('#chatThread').innerText().catch(() => page.locator('.screen').innerText());
  const optionCount = async (qid = 'q-quote') => page.locator(`[data-question="${qid}"] [data-act="answer"]`).count();
  const resultCards = () => page.locator('[data-result-card]');

  // ---------- 2. 任何地方答過，其他地方顯示已回答結果；重新開始可用 ----------
  {
    await reset();
    await go('morning');
    ok(await page.locator('.screen').innerText().then(t => t.includes('晴禾的報價送出去了嗎？')), '早報應有原本那題');
    await page.locator('[data-act="answer"][data-intent="sent"]').click();
    await page.waitForTimeout(140);
    ok(await resultCards().count() >= 1, '早報按送了沒有結果卡');
    await go('nextday');
    let t = await threadText();
    ok(t.includes('晴禾的報價送出去了嗎？'), '隔天回來應保留原題');
    ok(t.includes('方案設計與報價送出'), '隔天回來應顯示已回答的結果（送了）');
    ok(await page.locator('[data-act="answer"][data-intent="sent"]').count() === 0, '早報答過送了，隔天回來還在問同一題');
    ok(await optionCount() === 0, '早報答過送了，隔天仍顯示答案選項');
    await go('morning');
    t = await page.locator('.screen').innerText();
    ok(t.includes('方案設計與報價送出'), '回到早報沒有顯示已回答的結果');
    ok(await optionCount() === 0, '回到早報仍在問同一題');
    await reset();
    ok(await page.locator('[data-question="q-quote"]').count() === 1 && await optionCount() === 3, '重新開始沒有回到可回答的那一題');
    await page.locator('[data-act="answer"][data-intent="not_yet"]').click();
    await page.waitForTimeout(140);
    ok(await resultCards().count() === 1, '會後按還沒沒有單一結果卡');
    await go('nextday');
    t = await threadText();
    ok(await optionCount() === 0 && (t.includes('待辦') || t.includes('12月30日') || t.includes('1月4日')), '會後答過還沒，隔天還在問同一題或沒顯示待辦結果');
    await go('morning');
    t = await page.locator('.screen').innerText();
    ok(await optionCount() === 0, '會後答過還沒，早報仍顯示答案選項');
    ok(t.includes('待辦') || t.includes('寄五店導入報價'), '會後答過還沒，早報沒有顯示待辦結果');
    await reset();
  }

  // ---------- 3. 回答後前面的對話不能消失 ----------
  {
    await reset();
    await go('ask');
    const before = await threadText();
    ok(before.includes('晴禾的報價送出去了嗎？'), '會後對話應有原題');
    ok(before.includes('五店要分兩批導入'), '會後對話應有剛記下的事');
    ok(before.includes('寄五店導入時程給林經理'), '會議裡交代的事應直接記成待辦，不用問');
    await page.locator('[data-act="answer"][data-intent="sent"]').click();
    await page.waitForTimeout(140);
    const after = await threadText();
    ok(after.includes('晴禾的報價送出去了嗎？'), '按了送了之後原題消失');
    ok(after.includes('五店要分兩批導入'), '按了送了之後剛記下的事消失');
    ok(after.includes('寄五店導入時程給林經理'), '按了送了之後直接待辦消失');
    ok(after.includes('方案設計與報價送出') && after.includes('提案／報價 → 議價'), '按了送了之後結果不見');
    ok(await page.locator('[data-question="q-quote"]').count() === 1, '按了送了之後原題卡不見');
    await reset();
  }

  // ---------- 4. 每種回答都能復原、一次回答合成一張卡、文案說人話 ----------
  {
    await reset();
    await go('ask');
    // 送了
    await page.locator('[data-act="answer"][data-intent="sent"]').click();
    await page.waitForTimeout(140);
    ok(await resultCards().count() === 1, `送了應合成 1 張結果卡，現在 ${await resultCards().count()} 張`);
    let cardText = await resultCards().first().innerText();
    ok(cardText.includes('方案設計與報價送出') && cardText.includes('提案／報價 → 議價'), '送了同一張卡沒有同時顯示記下與階段更新');
    ok(!(await page.locator('.screen').innerText()).includes('不會再做回去'), '仍出現看不懂的「不會再做回去」');
    let undo = page.locator('[data-act="undo"]');
    ok(await undo.count() === 1, '送了沒有復原按鈕');
    await undo.first().click();
    await page.waitForTimeout(120);
    ok(await optionCount() === 3, '送了復原後沒有回到可重新回答');
    ok(!(await threadText()).includes('方案設計與報價送出'), '送了復原後記下的成果沒有移除');
    // 還沒
    await page.locator('[data-act="answer"][data-intent="not_yet"]').click();
    await page.waitForTimeout(140);
    ok(await resultCards().count() === 1, `還沒應合成 1 張結果卡，現在 ${await resultCards().count()} 張`);
    cardText = await resultCards().first().innerText();
    ok(cardText.includes('1月4日（一）') || cardText.includes('待辦'), '還沒的結果卡沒有日期或待辦');
    ok(await page.locator('[data-act="undo"]').count() === 1, '還沒沒有復原按鈕');
    await page.locator('[data-act="undo"]').first().click();
    await page.waitForTimeout(120);
    ok(await optionCount() === 3, '還沒復原後沒有回到可重新回答');
    ok(!(await threadText()).includes('寄五店導入報價給林經理'), '還沒復原後待辦還在');
    // 不用送
    await page.locator('[data-act="answer"][data-intent="skip"]').click();
    await page.waitForTimeout(140);
    ok(await resultCards().count() === 1, `不用送應合成 1 張結果卡，現在 ${await resultCards().count()} 張`);
    ok(await page.locator('[data-act="undo"]').count() === 1, '不用送沒有復原按鈕');
    await page.locator('[data-act="undo"]').first().click();
    await page.waitForTimeout(120);
    ok(await optionCount() === 3, '不用送復原後沒有回到可重新回答');
    await reset();
  }

  // ---------- 5. 例句（實際由模型判斷）與其他輸入說明是示意 ----------
  {
    await reset();
    await go('type');
    const screenText = await page.locator('.screen').innerText();
    ok(screenText.includes('實際由模型判斷'), '例句區沒有標明「實際由模型判斷」');
    ok(await page.locator('.chat-input-bar .ib.mic').count() === 0, '對話輸入列仍有麥克風按鈕');
    ok(await page.locator('.voice-body').count() === 0, '仍有自製語音面板');
    ok(await page.locator('[data-act="example"]').count() >= 3, '缺少可點的例句');
    const noBtn = page.locator('[data-act="example"]', { hasText: '沒有寄出去' });
    ok(await noBtn.count() === 1, '缺少例句「沒有寄出去」');
    if (await noBtn.count() === 1) {
      await noBtn.first().click();
      await page.waitForTimeout(140);
      const t = await threadText();
      ok(!t.includes('提案／報價 → 議價'), '例句「沒有寄出去」被誤判成已送出並推進階段');
      ok(t.includes('1月4日（一）') || t.includes('待辦'), '例句「沒有寄出去」應對應還沒（待辦）');
      await page.locator('[data-act="undo"]').first().click();
      await page.waitForTimeout(120);
    }
    const yesBtn = page.locator('[data-act="example"]', { hasText: '有啊，昨天下午就給他了' });
    ok(await yesBtn.count() === 1, '缺少例句「有啊，昨天下午就給他了」');
    if (await yesBtn.count() === 1) {
      await yesBtn.first().click();
      await page.waitForTimeout(140);
      const t = await threadText();
      ok(t.includes('方案設計與報價送出') && t.includes('提案／報價 → 議價'), '例句「有啊，昨天下午就給他了」應對應送了');
      await reset();
    }
    await go('ask');
    const input = page.locator('[data-chat-input]');
    await input.fill('今天天氣很好');
    await page.locator('[data-act="sendChat"]').click();
    await page.waitForTimeout(120);
    const notice = await page.locator('.chat-notice').innerText().catch(() => '');
    ok(notice.includes('示意') && (notice.includes('模型') || notice.includes('例句')), '自己打其他內容沒有說明這是示意、沒接真模型');
    ok(await optionCount() === 3, '自己打其他內容被當成答案套用了');
    await reset();
  }

  // ---------- 7. 對話順序：先記下、再問題、回答與結果接在最下面；隔天同樣 ----------
  {
    const orderInfo = async () => page.evaluate(() => {
      const th = document.querySelector('#chatThread');
      if (!th) return null;
      const els = [...th.querySelectorAll('.msg-missy-bubble,.qcard,[data-result-card],.msg-tom,.meeting-card')];
      const idx = el => els.indexOf(el);
      const summary = els.find(el => el.classList.contains('msg-missy-bubble') && el.textContent.includes('剛整理完'));
      const q = th.querySelector('[data-question="q-quote"]');
      const res = th.querySelector('[data-result-card]');
      const toms = [...th.querySelectorAll('.msg-tom')];
      const scrollGap = th.scrollHeight - th.clientHeight - th.scrollTop;
      return {
        hasSummary: !!summary, hasQ: !!q,
        summaryBeforeQ: !!summary && !!q && idx(summary) < idx(q),
        qBeforeRes: !res || (!!q && idx(q) < idx(res)),
        resultAfterAll: !res || els.indexOf(res) > (summary ? idx(summary) : -1),
        qRect: q ? (() => { const r = q.getBoundingClientRect(); return { top: r.top, bottom: r.bottom }; })() : null,
        threadRect: (() => { const r = th.getBoundingClientRect(); return { top: r.top, bottom: r.bottom, scrollTop: th.scrollTop, scrollHeight: th.scrollHeight, clientHeight: th.clientHeight }; })(),
        optionRects: [...(q ? q.querySelectorAll('[data-act="answer"]') : [])].map(o => { const r = o.getBoundingClientRect(); return { top: r.top, bottom: r.bottom, left: r.left, right: r.right }; }),
        scrollGap
      };
    });
    await reset();
    await go('ask');
    let info = await orderInfo();
    ok(info && info.hasSummary && info.hasQ && info.summaryBeforeQ, '會後對話不是先「剛整理完」再問問題');
    ok(info && info.qBeforeRes, '會後對話問題與結果順序不對');
    const thInfo = await page.locator('#chatThread').evaluate(th => ({ gap: th.scrollHeight - th.clientHeight - th.scrollTop }));
    ok(thInfo.gap <= 4, `會後對話沒有自動捲到最下面（差 ${thInfo.gap}px）`);
    await page.locator('[data-act="answer"][data-intent="sent"]').click();
    await page.waitForTimeout(150);
    info = await orderInfo();
    ok(info && info.summaryBeforeQ && info.qBeforeRes && info.resultAfterAll, '按了送了之後結果沒有接在原題下面（或前面的對話順序跑掉）');
    const thInfo2 = await page.locator('#chatThread').evaluate(th => ({ gap: th.scrollHeight - th.clientHeight - th.scrollTop }));
    ok(thInfo2.gap <= 4, `按了送了之後沒有自動捲到最下面（差 ${thInfo2.gap}px）`);
    // 隔天回來同樣：先記下、再問題、結果接下面
    await reset();
    await go('nextday');
    info = await orderInfo();
    ok(info && info.hasSummary && info.hasQ && info.summaryBeforeQ, '隔天回來不是先「剛整理完」再問問題');
    await page.locator('[data-act="answer"][data-intent="sent"]').click();
    await page.waitForTimeout(150);
    info = await orderInfo();
    ok(info && info.summaryBeforeQ && info.qBeforeRes && info.resultAfterAll, '隔天回答後結果沒有接在原題下面');
    // 360x740 130% 一打開就看得到問題和選項（靠自動捲到底，不是把問題搬上面）
    const pSmall = await browser.newPage({ viewport: { width: 360, height: 740 }, deviceScaleFactor: 1 });
    await pSmall.goto(URL); await pSmall.waitForTimeout(150);
    await pSmall.click('#switchBtn'); await pSmall.locator('#panel [data-gact="font"][data-k="1.3"]').click(); await pSmall.waitForTimeout(150);
    const fitSmall = await pSmall.evaluate(() => {
      const th = document.querySelector('#chatThread');
      const card = th.querySelector('[data-question="q-quote"]');
      const title = card && card.querySelector('.qcard-title');
      const opts = [...(card ? card.querySelectorAll('[data-act="answer"]') : [])];
      const tr = th.getBoundingClientRect();
      const cr = card ? card.getBoundingClientRect() : null;
      const tit = title ? title.getBoundingClientRect() : null;
      const ob = opts.map(o => o.getBoundingClientRect());
      const bubbles = [...th.querySelectorAll('.msg-missy-bubble')];
      const summary = bubbles.find(b => b.textContent.includes('剛整理完'));
      const qIndex = card ? [...th.children].indexOf(card.closest('.msg-missy')) : -1;
      return {
        scrollGap: th.scrollHeight - th.clientHeight - th.scrollTop,
        cardTop: cr && cr.top, cardBottom: cr && cr.bottom,
        titleTop: tit && tit.top, titleBottom: tit && tit.bottom,
        opts: ob.map(r => ({ top: r.top, bottom: r.bottom, left: r.left, right: r.right })),
        threadTop: tr.top, threadBottom: tr.bottom, w: innerWidth, h: innerHeight,
        hasSummaryBeforeQ: !!summary && !!card && bubbles.indexOf(summary) >= 0 && !!(summary.compareDocumentPosition(card) & Node.DOCUMENT_POSITION_FOLLOWING),
        qAfterSummary: !!summary && !!card && summary.getBoundingClientRect().top < card.getBoundingClientRect().top
      };
    });
    ok(fitSmall.scrollGap <= 4, `360×740 130% 沒有自動捲到最下面（差 ${fitSmall.scrollGap}px）`);
    ok(fitSmall.qAfterSummary, '360×740 130% 問題不在「剛整理完」下面');
    ok(fitSmall.titleTop >= fitSmall.threadTop - 1 && fitSmall.cardBottom <= fitSmall.threadBottom + 1, `360×740 130% 問題卡沒有一打開完整在畫面內：${JSON.stringify(fitSmall)}`);
    ok(fitSmall.opts.length === 3 && fitSmall.opts.every(o => o.top >= fitSmall.threadTop - 1 && o.bottom <= fitSmall.threadBottom + 1 && o.left >= 0 && o.right <= fitSmall.w), `360×740 130% 選項沒有一打開完整看得到：${JSON.stringify(fitSmall)}`);
    await pSmall.click('#switchBtn'); await pSmall.locator('#panel [data-gact="scene"][data-scene="nextday"]').click(); await pSmall.waitForTimeout(150);
    const fitNext = await pSmall.evaluate(() => {
      const th = document.querySelector('#chatThread');
      const card = th.querySelector('[data-question="q-quote"]');
      const tr = th.getBoundingClientRect();
      const cr = card ? card.getBoundingClientRect() : null;
      return { gap: th.scrollHeight - th.clientHeight - th.scrollTop, top: cr && cr.top, bottom: cr && cr.bottom, tt: tr.top, tb: tr.bottom };
    });
    ok(fitNext.gap <= 4 && fitNext.top >= fitNext.tt - 1 && fitNext.bottom <= fitNext.tb + 1, `360×740 130% 隔天回來看不到問題：${JSON.stringify(fitNext)}`);
    await pSmall.close();
    await reset();
  }

  // ---------- 8. 商機頁：沒送報價停在 12/29；送了才有 1/8 與待你決定 ----------
  {
    await reset();
    await go('ask');
    await page.locator('[data-act="answer"][data-intent="not_yet"]').click();
    await page.waitForTimeout(140);
    await go('deal');
    let dealText = await page.locator('.pscr').innerText();
    ok(dealText.includes('寄五店導入報價給林經理') && dealText.includes('1月4日（一）'), '按還沒後商機頁待辦沒有報價那筆');
    let tlDates = await page.locator('.tl-row .tl-date').allInnerTexts();
    ok(tlDates.length === 1 && tlDates[0].trim() === '12/29', `按還沒後商機頁往來應停在 12/29，現在 ${tlDates.join(', ')}`);
    ok(!dealText.includes('合約簽回了') && !dealText.includes('標成成交'), '按還沒後商機頁仍有 1/8 合約簽回與標成交');
    ok(await page.locator('[data-pending-update]').count() === 0, '按還沒後仍有待你決定的標成交卡');
    await reset();
    await go('ask');
    await page.locator('[data-act="answer"][data-intent="sent"]').click();
    await page.waitForTimeout(140);
    await go('deal');
    dealText = await page.locator('.pscr').innerText();
    tlDates = await page.locator('.tl-row .tl-date').allInnerTexts();
    ok(tlDates.length >= 2 && tlDates[0].trim() === '1/8' && tlDates[1].trim() === '12/29', `送了才有 1/8 來電且新的在上，現在 ${tlDates.join(', ')}`);
    ok(dealText.includes('林經理來電：合約簽回了') && dealText.includes('要標成成交嗎？'), '送了之後商機頁沒有 1/8 合約簽回與標成交');
    ok(await page.locator('[data-pending-update]').count() === 1, '送了之後沒有待你決定的更新卡');
    await reset();
  }

  // ---------- 6. 小地方：360×740 130% 直接看得到問題、上限安靜、波浪時間軸排序、問題卡同底色 ----------
  {
    // 問題卡底色一致 + 時間軸
    await reset();
    await go('ask');
    const bgAsk = await page.locator('[data-question="q-quote"]').evaluate(el => getComputedStyle(el).backgroundColor);
    await go('morning');
    const bgMorning = await page.locator('[data-question="q-quote"]').evaluate(el => getComputedStyle(el).backgroundColor);
    await go('nextday');
    const bgNext = await page.locator('[data-question="q-quote"]').evaluate(el => getComputedStyle(el).backgroundColor);
    ok(bgAsk === bgMorning && bgAsk === bgNext, `問題卡底色不一致：會後 ${bgAsk}、早報 ${bgMorning}、隔天 ${bgNext}`);
    await go('cap');
    ok(!(await page.locator('.screen').innerText()).includes('今天已經問你 2 件'), '每日上限畫面仍出現「今天已經問你 2 件」');
    await reset();
    await page.locator('[data-act="answer"][data-intent="sent"]').click();
    await page.waitForTimeout(120);
    await go('deal');
    ok(await page.locator('.tl-wave').count() >= 2, '商機頁往來沒有沿用波浪時間軸');
    const dates = await page.locator('.tl-row .tl-date').allInnerTexts();
    ok(dates.length >= 2 && dates[0].trim() === '1/8' && dates[1].trim() === '12/29', `往來沒有照 App 新的在上排序：${dates.join(', ')}`);
    ok(!(await page.locator('.pscr').innerText()).includes('推進'), '商機頁仍有推進清單');
    // 360x740 130% 一打開要看到問題與選項
    const p2 = await browser.newPage({ viewport: { width: 360, height: 740 }, deviceScaleFactor: 1 });
    await p2.goto(URL);
    await p2.waitForTimeout(150);
    await p2.click('#switchBtn');
    await p2.locator('#panel [data-gact="font"][data-k="1.3"]').click();
    await p2.waitForTimeout(150);
    const fit = await p2.evaluate(() => {
      const card = document.querySelector('[data-question="q-quote"]');
      const title = card && card.querySelector('.qcard-title');
      const opts = [...(card ? card.querySelectorAll('[data-act="answer"]') : [])];
      const r = card ? card.getBoundingClientRect() : null;
      const tr = title ? title.getBoundingClientRect() : null;
      const ob = opts.map(o => { const b = o.getBoundingClientRect(); return { top: b.top, bottom: b.bottom, left: b.left, right: b.right }; });
      const input = document.querySelector('.chat-input-bar')?.getBoundingClientRect();
      return { r: r && { top: r.top, bottom: r.bottom }, tr: tr && { top: tr.top, bottom: tr.bottom }, opts: ob, inputTop: input?.top, h: innerHeight, w: innerWidth };
    });
    ok(fit.r && fit.r.top >= 60 && fit.r.bottom <= fit.h - 60, `360×740 130% 問題卡沒有一打開就在畫面內：${JSON.stringify(fit)}`);
    ok(fit.tr && fit.tr.top >= 60 && fit.tr.bottom <= fit.h - 60, `360×740 130% 問題標題不在畫面內：${JSON.stringify(fit)}`);
    ok(fit.opts.length === 3 && fit.opts.every(o => o.top >= 60 && o.bottom <= fit.h - 50 && o.left >= 0 && o.right <= fit.w), `360×740 130% 選項沒有一打開就完整看得到：${JSON.stringify(fit)}`);
    await p2.close();
  }

  ok(errors.length === 0, `瀏覽器錯誤：${errors.join(' | ')}`);
  await browser.close();
  if (failures.length) {
    console.error(`FAIL browser ${failures.length} 項`);
    for (const f of [...new Set(failures)]) console.error('  - ' + f);
    process.exit(1);
  }
  console.log('OK browser 實際點擊：保留答案、原題留著、每種回答可復原、例句、版面與時間軸通過');
})().catch(err => {
  console.error('FAIL browser 檢查異常：' + (err && err.stack ? err.stack : err));
  process.exit(1);
});
