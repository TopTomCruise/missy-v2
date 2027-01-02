import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { checkHandoff } from './check-handoff.mjs';

function validSnapshot() {
  return {
    issue: {
      number: 599,
      title: '開發流程｜用實測決定成本與品質，交接從 GitHub 接得回來',
      state: 'OPEN',
      url: 'https://github.com/TopTomCruise/missy-v2/issues/599',
      requirements: ['版本比較器', '流程檢查效益量測', 'GitHub 交接完整性檢查'],
    },
    prs: [
      {
        number: 650,
        state: 'MERGED',
        merged: true,
        url: 'https://github.com/TopTomCruise/missy-v2/pull/650',
        headCommit: '7cca7fdd357f527f427f38f09e8f12d89ed9c7f3',
        issueRefs: [599],
      },
    ],
    version: {
      branch: 'TopTomCruise/eval-handoff-599',
      commit: '7cca7fdd357f527f427f38f09e8f12d89ed9c7f3',
    },
    verification: {
      commit: '7cca7fdd357f527f427f38f09e8f12d89ed9c7f3',
      status: 'pass',
      commands: ['node --test scripts/eval/*.test.mjs'],
      results: ['11 pass, 0 fail'],
    },
    risks: ['僅使用虛構樣本，尚未接入真實模型 API 帳單'],
    rollback: 'revert PR #650 並移除 check-docs.yml 對應測試步驟',
    remaining: ['待實機驗收後續整合流程'],
    phoneAcceptance: {
      status: '未驗收',
      notes: '本次僅改開發流程腳本，尚未手機驗收',
    },
    handoffStatus: '待核對',
    handoffUpdatedAt: '2027-01-02T09:00:00Z',
    issueUpdatedAt: '2027-01-02T08:30:00Z',
    latestPrHeadCommit: '7cca7fdd357f527f427f38f09e8f12d89ed9c7f3',
    summary: '工具與測試已合併，手機端維持未驗收。',
  };
}

test('完整交接樣本通過', () => {
  const result = checkHandoff(validSnapshot());
  assert.equal(result.ok, true, JSON.stringify(result.issues));
  assert.deepEqual(result.issues, []);
});

test('漏連結反例：缺原需求、缺 PR 連結、PR 未回指票號、缺風險或回滾或未完項皆拒收', () => {
  const snap = validSnapshot();
  snap.issue.url = '';
  snap.issue.requirements = [];
  snap.prs[0].url = '';
  snap.prs[0].issueRefs = [];
  snap.verification.commands = [];
  snap.risks = [];
  snap.rollback = '';
  delete snap.remaining;

  const result = checkHandoff(snap);
  assert.equal(result.ok, false);
  const missing = result.issues.filter((i) => i.code === 'missing-link');
  assert.ok(missing.length >= 6, JSON.stringify(result.issues));
  assert.ok(missing.some((i) => i.field === 'issue.url'));
  assert.ok(missing.some((i) => i.field === 'issue.requirements'));
  assert.ok(missing.some((i) => i.field === 'prs[0].url'));
  assert.ok(missing.some((i) => i.field === 'prs[0].issueRefs'));
  assert.ok(missing.some((i) => i.field === 'verification.commands'));
  assert.ok(missing.some((i) => i.field === 'risks'));
  assert.ok(missing.some((i) => i.field === 'rollback'));
  assert.ok(missing.some((i) => i.field === 'remaining'));
});

test('漏連結反例：沒有任何 PR 時拒收', () => {
  const snap = validSnapshot();
  snap.prs = [];
  const result = checkHandoff(snap);
  assert.equal(result.ok, false);
  assert.ok(result.issues.some((i) => i.code === 'missing-link' && i.field === 'prs'));
});

test('狀態過期反例：版本落後、實跑結果非同一 commit、票未關卻寫已完成、時間戳過期、PR 狀態矛盾', () => {
  const snap = validSnapshot();
  snap.latestPrHeadCommit = '000000000000000000000000000000000000dead';
  snap.verification.commit = '111111111111111111111111111111111111beef';
  snap.handoffStatus = '已完成';
  snap.handoffUpdatedAt = '2027-01-02T07:00:00Z';
  snap.issueUpdatedAt = '2027-01-02T08:30:00Z';
  snap.prs[0].state = 'OPEN';
  snap.prs[0].merged = true;

  const result = checkHandoff(snap);
  assert.equal(result.ok, false);
  const stale = result.issues.filter((i) => i.code === 'stale-state');
  assert.ok(stale.some((i) => i.field === 'latestPrHeadCommit'), JSON.stringify(stale));
  assert.ok(stale.some((i) => i.field === 'verification.commit'), JSON.stringify(stale));
  assert.ok(stale.some((i) => i.field === 'handoffStatus'), JSON.stringify(stale));
  assert.ok(stale.some((i) => i.field === 'handoffUpdatedAt'), JSON.stringify(stale));
  assert.ok(stale.some((i) => i.field === 'prs[0].state'), JSON.stringify(stale));
});

test('結構化手機驗收：未驗收、舊狀態與缺失皆照契約判斷', () => {
  const unverified = validSnapshot();
  unverified.phoneAcceptance = { status: '未驗收' };
  assert.equal(checkHandoff(unverified).ok, true);

  for (const badStatus of ['待實機', '未驗', '已合併', '']) {
    const snap = validSnapshot();
    snap.phoneAcceptance = { status: badStatus };
    const r = checkHandoff(snap);
    assert.equal(r.ok, false, `status=${badStatus} 應拒收`);
    assert.ok(r.issues.some((i) => i.code === 'merged-as-phone-accepted' && i.field === 'phoneAcceptance'), JSON.stringify(r.issues));
  }

  const missing = validSnapshot();
  delete missing.phoneAcceptance;
  const rMissing = checkHandoff(missing);
  assert.equal(rMissing.ok, false);
  assert.ok(rMissing.issues.some((i) => i.code === 'merged-as-phone-accepted' && i.field === 'phoneAcceptance'));
});

test('結構化手機驗收：模擬器已驗與實機已驗的正反例（不以正則解析 notes 判過或擋）', () => {
  const commit = '7cca7fdd357f527f427f38f09e8f12d89ed9c7f3';

  const emulatorOk = validSnapshot();
  emulatorOk.phoneAcceptance = {
    status: '模擬器已驗',
    method: 'emulator',
    verifiedCommit: commit,
    runRef: 'gha-run-123456',
    notes: '尚未實機測試',
  };
  assert.equal(checkHandoff(emulatorOk).ok, true, JSON.stringify(checkHandoff(emulatorOk).issues));

  const deviceOk = validSnapshot();
  deviceOk.phoneAcceptance = {
    status: '實機已驗',
    method: 'device',
    verifiedCommit: commit,
    runRef: 'pixel9-run-20270102-01',
    notes: 'PR 已合併，實機錄影確認通過',
  };
  assert.equal(checkHandoff(deviceOk).ok, true, JSON.stringify(checkHandoff(deviceOk).issues));

  for (const [status, badMethod] of [
    ['實機已驗', 'pr_merge'],
    ['實機已驗', 'ci'],
    ['實機已驗', 'emulator'],
    ['實機已驗', undefined],
    ['模擬器已驗', 'device'],
    ['模擬器已驗', 'pr_merge'],
    ['模擬器已驗', 'ci'],
  ]) {
    const snap = validSnapshot();
    snap.phoneAcceptance = {
      status,
      method: badMethod,
      verifiedCommit: commit,
      runRef: 'run-ref-001',
    };
    const r = checkHandoff(snap);
    assert.equal(r.ok, false, `${status} + method=${String(badMethod)} 應拒收`);
    assert.ok(r.issues.some((i) => i.code === 'merged-as-phone-accepted' && i.field === 'phoneAcceptance.method'), JSON.stringify(r.issues));
  }

  for (const badRunRef of ['', '   ', undefined, 'https://github.com/TopTomCruise/missy-v2/pull/650', 'https://github.com/TopTomCruise/missy-v2/issues/599']) {
    const snap = validSnapshot();
    snap.phoneAcceptance = {
      status: '實機已驗',
      method: 'device',
      verifiedCommit: commit,
      runRef: badRunRef,
    };
    const r = checkHandoff(snap);
    assert.equal(r.ok, false, `runRef=${String(badRunRef)} 應拒收`);
    assert.ok(r.issues.some((i) => i.code === 'merged-as-phone-accepted' && i.field === 'phoneAcceptance.runRef'), JSON.stringify(r.issues));
  }

  const missingCommit = validSnapshot();
  missingCommit.phoneAcceptance = { status: '實機已驗', method: 'device', runRef: 'run-ref-001' };
  const rMissingCommit = checkHandoff(missingCommit);
  assert.equal(rMissingCommit.ok, false);
  assert.ok(rMissingCommit.issues.some((i) => i.field === 'phoneAcceptance.verifiedCommit'), JSON.stringify(rMissingCommit.issues));

  const staleCommit = validSnapshot();
  staleCommit.phoneAcceptance = {
    status: '實機已驗',
    method: 'device',
    verifiedCommit: '000000000000000000000000000000000000dead',
    runRef: 'run-ref-001',
  };
  const rStaleCommit = checkHandoff(staleCommit);
  assert.equal(rStaleCommit.ok, false);
  assert.ok(rStaleCommit.issues.some((i) => i.field === 'phoneAcceptance.verifiedCommit'), JSON.stringify(rStaleCommit.issues));
});

test('notes 與 summary 的自由文字不以正則判過或擋手機驗收，但仍掃描機密', () => {
  const s1 = validSnapshot();
  s1.phoneAcceptance = {
    status: '模擬器已驗',
    method: 'emulator',
    verifiedCommit: '7cca7fdd357f527f427f38f09e8f12d89ed9c7f3',
    runRef: 'emu-run-99',
    notes: 'PR 已合併，實機尚未測試',
  };
  s1.summary = 'PR 已合併，本欄僅供人閱讀不靠正則猜語意';
  assert.equal(checkHandoff(s1).ok, true, JSON.stringify(checkHandoff(s1).issues));

  const s2 = validSnapshot();
  const fakeSecret = 'ghp_' + 'Q'.repeat(36);
  s2.phoneAcceptance = { status: '未驗收', notes: `token=${fakeSecret}` };
  const r2 = checkHandoff(s2);
  assert.equal(r2.ok, false);
  assert.ok(r2.issues.some((i) => i.code === 'secret-leak'));
  assert.equal(JSON.stringify(r2).includes(fakeSecret), false);
});

test('機密外洩反例：偵測常見憑據與金鑰，拒收且輸出不回顯機密值', () => {
  const fakeGhToken = 'ghp_1234567890abcdefghijklmnopqrstuvwx';
  const fakeOpenAiKey = 'sk-abcdefghijklmnopqrstuvwxyz123456';
  const fakeBearer = 'Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.fake.sig';

  const snap = validSnapshot();
  snap.verification.results = [`跑完 ok token=${fakeGhToken}`];
  snap.risks = [`注意 key ${fakeOpenAiKey}`];
  snap.summary = `header ${fakeBearer}`;

  const result = checkHandoff(snap);
  assert.equal(result.ok, false);
  const leaks = result.issues.filter((i) => i.code === 'secret-leak');
  assert.ok(leaks.length >= 3, JSON.stringify(result.issues));

  const serialized = JSON.stringify(result);
  assert.ok(!serialized.includes(fakeGhToken));
  assert.ok(!serialized.includes(fakeOpenAiKey));
  assert.ok(!serialized.includes('eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9'));
});

test('CLI 從 stdin 讀取 JSON：完整樣本回 0，有落差回 1 且不洩漏機密', () => {
  const script = fileURLToPath(new URL('./check-handoff.mjs', import.meta.url));
  const okRun = spawnSync(process.execPath, [script, '-'], {
    input: JSON.stringify(validSnapshot()),
    encoding: 'utf8',
  });
  assert.equal(okRun.status, 0, okRun.stderr);
  assert.equal(JSON.parse(okRun.stdout).ok, true);

  const bad = validSnapshot();
  const fakeSecret = 'ghp_ZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZ';
  bad.rollback = `export TOKEN=${fakeSecret}`;
  const badRun = spawnSync(process.execPath, [script, '-'], {
    input: JSON.stringify(bad),
    encoding: 'utf8',
  });
  assert.equal(badRun.status, 1);
  assert.equal(JSON.parse(badRun.stdout).ok, false);
  assert.ok(!badRun.stdout.includes(fakeSecret));
  assert.ok(!badRun.stderr.includes(fakeSecret));
});

test('多 PR 追蹤票只要有最新 PR 對到 latestPrHeadCommit 即通過，不誤報舊 PR 過期', () => {
  const snap = validSnapshot();
  snap.prs.unshift({
    number: 649,
    state: 'MERGED',
    merged: true,
    url: 'https://github.com/TopTomCruise/missy-v2/pull/649',
    headCommit: 'aaaaaaaa11111111222222223333333344444444',
    issueRefs: [599],
  });
  const result = checkHandoff(snap);
  assert.equal(result.ok, true, JSON.stringify(result.issues));
});

test('錯貼追蹤票網址不能當 PR 連結', () => {
  const s = validSnapshot();
  s.prs[0].url = s.issue.url;
  assert.equal(checkHandoff(s).ok, false);
});

test('PR 已更新但版本和實跑仍停在舊版', () => {
  const s = validSnapshot();
  delete s.latestPrHeadCommit;
  s.prs[0].headCommit = 'a'.repeat(40);
  assert.equal(checkHandoff(s).ok, false);
});

test('未填結構化欄位的「實機已驗」不能只靠合併備註通過', () => {
  const s = validSnapshot();
  s.phoneAcceptance = { status: '實機已驗', notes: 'PR 已合併，實機尚未測試' };
  assert.equal(checkHandoff(s).ok, false);
});

test('錯欄憑據不得出現在診斷', () => {
  const token = 'ghp_' + 'Z'.repeat(36);
  const s = validSnapshot();
  s.prs[0].state = token;
  const r = checkHandoff(s);
  assert.ok(r.issues.some((i) => i.code === 'secret-leak'));
  assert.equal(JSON.stringify(r).includes(token), false);
});

test('明示合併不等於驗收應通過', () => {
  const s = validSnapshot();
  s.summary = 'PR 已合併不代表手機已驗收';
  assert.equal(checkHandoff(s).ok, true);
});

for (const ref of ['prs', 'issue']) {
  test('runRef 仍是單純 GitHub 連結 ' + ref, () => {
    const s = validSnapshot();
    const runRef = ref === 'prs' ? s.prs[0].url + '/' : s.issue.url + '?notification_referrer_id=123';
    s.phoneAcceptance = { status: '實機已驗', method: 'device', verifiedCommit: s.version.commit, runRef };
    assert.equal(checkHandoff(s).ok, false);
  });
}
