#!/usr/bin/env node
// GitHub 交接完整性檢查：從追蹤票快照核對原需求、PR、版本、實跑結果、風險、回滾與未完項。
// 偵測：漏連結（missing-link）、狀態過期（stale-state）、把合併當手機已驗收（merged-as-phone-accepted）、機密外洩（secret-leak）。
// 只做唯讀檢查，不修改 GitHub；偵測到機密時只報欄位與規則，絕不回顯機密內容。
// 用法：node scripts/eval/check-handoff.mjs <snapshot.json | ->
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const VALID_PR_STATES = new Set(['OPEN', 'CLOSED', 'MERGED']);
const VALID_PHONE_STATUS = new Set(['未驗收', '模擬器已驗', '實機已驗']);
const EXPECTED_PHONE_METHOD = Object.freeze({
  模擬器已驗: 'emulator',
  實機已驗: 'device',
});
const CLAIMED_DONE_STATUS = new Set(['已完成', '已結案', '已驗收', 'done', 'closed']);
const VALID_ISSUE_URL = /^https:\/\/github\.com\/[^/\s]+\/[^/\s]+\/issues\/(\d+)$/;
const VALID_PR_URL = /^https:\/\/github\.com\/[^/\s]+\/[^/\s]+\/pull\/(\d+)$/;
const COMMIT_SHA = /^[0-9a-f]{7,40}$/i;

const SECRET_RULES = [
  { name: 'GitHub Token', pattern: /\b(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{20,}\b/ },
  { name: 'GitHub Fine-Grained Token', pattern: /\bgithub_pat_[A-Za-z0-9_]{20,}\b/ },
  { name: 'API Key (sk-)', pattern: /\bsk-[A-Za-z0-9_-]{20,}\b/ },
  { name: 'AWS Access Key', pattern: /\bAKIA[0-9A-Z]{16}\b/ },
  { name: 'Bearer Token', pattern: /\bBearer\s+[A-Za-z0-9._~+/=-]{16,}/i },
  { name: 'Private Key', pattern: /-----BEGIN (?:[A-Z ]+ )?PRIVATE KEY-----/ },
  { name: '敏感賦值', pattern: /\b(?:api[_-]?key|password|secret|access[_-]?token|COMMANDCODE_API_KEY|OPENKODO_API_KEY)\s*[:=]\s*['"]?[^\s'"]{8,}/i },
];

function hasSecret(text) {
  return SECRET_RULES.some((rule) => rule.pattern.test(text));
}

function isPlainIssueOrPrUrl(value) {
  try {
    const parsed = new URL(value);
    const host = parsed.hostname.toLowerCase();
    if (host !== 'github.com' && host !== 'www.github.com') return false;
    const pathname = parsed.pathname.replace(/\/+$/, '');
    return /^\/[^/]+\/[^/]+\/(?:issues|pull)\/\d+$/i.test(pathname);
  } catch {
    return false;
  }
}

function isNonBlankString(value) {
  return typeof value === 'string' && value.trim().length > 0;
}

function isStringArray(value, { allowEmpty = false } = {}) {
  if (!Array.isArray(value)) return false;
  if (!allowEmpty && value.length === 0) return false;
  return value.every(isNonBlankString);
}

function sameCommit(a, b) {
  if (!isNonBlankString(a) || !isNonBlankString(b)) return false;
  const left = a.trim().toLowerCase();
  const right = b.trim().toLowerCase();
  return left === right || left.startsWith(right) || right.startsWith(left);
}

function scanSecrets(value, path, issues, seen = new WeakSet()) {
  if (typeof value === 'string') {
    for (const rule of SECRET_RULES) {
      if (rule.pattern.test(value)) {
        issues.push({
          code: 'secret-leak',
          field: path,
          message: `偵測到疑似機密格式（${rule.name}），已拒收且不回顯內容`,
        });
      }
    }
    return;
  }
  if (!value || typeof value !== 'object') return;
  if (seen.has(value)) return;
  seen.add(value);
  if (Array.isArray(value)) {
    value.forEach((item, index) => scanSecrets(item, `${path}[${index}]`, issues, seen));
    return;
  }
  for (const [key, entry] of Object.entries(value)) {
    const safeKey = hasSecret(key) ? '<redacted-key>' : key;
    const nextPath = path ? `${path}.${safeKey}` : safeKey;
    if (safeKey === '<redacted-key>') {
      issues.push({
        code: 'secret-leak',
        field: nextPath,
        message: '欄位名稱偵測到疑似機密格式，已拒收且不回顯內容',
      });
    }
    scanSecrets(entry, nextPath, issues, seen);
  }
}

export function checkHandoff(snapshot) {
  const issues = [];
  const add = (code, field, message) => issues.push({ code, field, message });

  if (!snapshot || typeof snapshot !== 'object' || Array.isArray(snapshot)) {
    return {
      ok: false,
      issues: [{ code: 'missing-link', field: 'snapshot', message: '交接快照必須是物件' }],
    };
  }

  // 1. 機密外洩掃描（全欄位，絕不回顯原值）
  scanSecrets(snapshot, '', issues);

  // 2. 追蹤票與原需求
  const issue = snapshot.issue;
  const issueNumber = Number.isInteger(issue?.number) && issue.number > 0 ? issue.number : null;
  if (!issue || typeof issue !== 'object') {
    add('missing-link', 'issue', '缺少追蹤票資訊');
  } else {
    if (issueNumber === null) {
      add('missing-link', 'issue.number', '缺少有效追蹤票號');
    }
    const issueUrlMatch = isNonBlankString(issue.url) ? VALID_ISSUE_URL.exec(issue.url.trim()) : null;
    if (!issueUrlMatch) {
      add('missing-link', 'issue.url', '缺少有效 GitHub 追蹤票連結（須為 /issues/<編號>）');
    } else if (issueNumber !== null && Number(issueUrlMatch[1]) !== issueNumber) {
      add('missing-link', 'issue.url', '追蹤票連結編號與 issue.number 不一致');
    }
    if (!isStringArray(issue.requirements)) {
      add('missing-link', 'issue.requirements', '缺少原需求清單');
    }
  }

  // 3. 版本
  const version = snapshot.version;
  const versionCommit = version?.commit;
  if (!version || typeof version !== 'object') {
    add('missing-link', 'version', '缺少版本資訊');
  } else {
    if (!isNonBlankString(version.branch)) {
      add('missing-link', 'version.branch', '缺少版本分支');
    }
    if (!isNonBlankString(versionCommit) || !COMMIT_SHA.test(versionCommit.trim())) {
      add('missing-link', 'version.commit', '缺少有效版本 commit SHA');
    }
  }

  // 4. PR 連結與狀態
  const prs = snapshot.prs;
  const prHeadCommits = [];
  if (!Array.isArray(prs) || prs.length === 0) {
    add('missing-link', 'prs', '缺少關聯 PR');
  } else {
    prs.forEach((pr, idx) => {
      const prefix = `prs[${idx}]`;
      if (!pr || typeof pr !== 'object') {
        add('missing-link', prefix, 'PR 項目格式無效');
        return;
      }
      const prNumber = Number.isInteger(pr.number) && pr.number > 0 ? pr.number : null;
      if (prNumber === null) {
        add('missing-link', `${prefix}.number`, '缺少有效 PR 編號');
      }
      const prUrlMatch = isNonBlankString(pr.url) ? VALID_PR_URL.exec(pr.url.trim()) : null;
      if (!prUrlMatch) {
        add('missing-link', `${prefix}.url`, '缺少有效 PR 連結（須為 /pull/<編號>）');
      } else if (prNumber !== null && Number(prUrlMatch[1]) !== prNumber) {
        add('missing-link', `${prefix}.url`, 'PR 連結編號與 pr.number 不一致');
      }
      if (issueNumber !== null && (!Array.isArray(pr.issueRefs) || !pr.issueRefs.includes(issueNumber))) {
        add('missing-link', `${prefix}.issueRefs`, `PR 未回指追蹤票 #${issueNumber}`);
      }
      if (!VALID_PR_STATES.has(pr.state)) {
        add('missing-link', `${prefix}.state`, 'PR 狀態無效或缺失');
      }
      if (pr.merged === true && pr.state !== 'MERGED') {
        add('stale-state', `${prefix}.state`, 'PR 標示已合併，但 state 不是 MERGED');
      }
      if (pr.merged === false && pr.state === 'MERGED') {
        add('stale-state', `${prefix}.state`, 'PR state 為 MERGED，但 merged 為 false');
      }
      if (isNonBlankString(pr.headCommit)) prHeadCommits.push(pr.headCommit);
    });
    if (isNonBlankString(snapshot.latestPrHeadCommit) && prHeadCommits.length > 0) {
      if (!prHeadCommits.some((sha) => sameCommit(sha, snapshot.latestPrHeadCommit))) {
        add('stale-state', 'latestPrHeadCommit', '交接紀錄的 PR headCommit 已落後於最新 commit');
      }
    }
    const targetPrCommit = isNonBlankString(snapshot.latestPrHeadCommit)
      ? snapshot.latestPrHeadCommit
      : prs.length === 1 && prHeadCommits.length === 1
        ? prHeadCommits[0]
        : null;
    if (targetPrCommit !== null) {
      if (isNonBlankString(versionCommit) && !sameCommit(versionCommit, targetPrCommit)) {
        add(
          'stale-state',
          isNonBlankString(snapshot.latestPrHeadCommit) ? 'latestPrHeadCommit' : 'version.commit',
          '版本 commit 與最新 PR head commit 不一致',
        );
      }
      if (
        isNonBlankString(snapshot.verification?.commit) &&
        COMMIT_SHA.test(snapshot.verification.commit.trim()) &&
        !sameCommit(snapshot.verification.commit, targetPrCommit)
      ) {
        add('stale-state', 'verification.commit', '實跑結果未對到最新 PR head commit，狀態已過期');
      }
    }
  }

  // 5. 實跑結果
  const verification = snapshot.verification;
  if (!verification || typeof verification !== 'object') {
    add('missing-link', 'verification', '缺少實跑結果');
  } else {
    if (!isStringArray(verification.commands)) {
      add('missing-link', 'verification.commands', '缺少實跑指令');
    }
    if (!isStringArray(verification.results)) {
      add('missing-link', 'verification.results', '缺少實跑輸出摘要');
    }
    if (!isNonBlankString(verification.commit) || !COMMIT_SHA.test(verification.commit.trim())) {
      add('missing-link', 'verification.commit', '缺少實跑對應的 commit SHA');
    } else if (isNonBlankString(versionCommit) && !sameCommit(verification.commit, versionCommit)) {
      add('stale-state', 'verification.commit', '實跑結果來自不同 commit，狀態已過期');
    }
  }

  // 6. 風險、回滾與未完項
  if (!isStringArray(snapshot.risks)) {
    add('missing-link', 'risks', '缺少風險說明');
  }
  if (!isNonBlankString(snapshot.rollback)) {
    add('missing-link', 'rollback', '缺少回滾方式');
  }
  if (!isStringArray(snapshot.remaining, { allowEmpty: true })) {
    add('missing-link', 'remaining', '缺少未完項清單（無未完項須明寫 []）');
  }

  // 7. 狀態過期（票狀態、更新時間、PR 最新 commit）
  if (isNonBlankString(snapshot.handoffStatus) && CLAIMED_DONE_STATUS.has(snapshot.handoffStatus.trim())) {
    if (issue?.state === 'OPEN') {
      add('stale-state', 'handoffStatus', '交接標示已完成，但追蹤票仍為 OPEN');
    }
  }
  if (isNonBlankString(snapshot.issueUpdatedAt) && isNonBlankString(snapshot.handoffUpdatedAt)) {
    const issueTime = Date.parse(snapshot.issueUpdatedAt);
    const handoffTime = Date.parse(snapshot.handoffUpdatedAt);
    if (Number.isFinite(issueTime) && Number.isFinite(handoffTime) && issueTime > handoffTime) {
      add('stale-state', 'handoffUpdatedAt', '追蹤票有比交接更新的異動，交接狀態可能過期');
    }
  }
  if (isNonBlankString(snapshot.latestPrHeadCommit) && isNonBlankString(versionCommit)) {
    if (!sameCommit(versionCommit, snapshot.latestPrHeadCommit)) {
      const alreadyReported = issues.some((i) => i.code === 'stale-state' && i.field === 'latestPrHeadCommit');
      if (!alreadyReported) {
        add('stale-state', 'latestPrHeadCommit', '版本 commit 與最新 PR head commit 不一致');
      }
    }
  }

  // 8. 手機驗收（純結構化欄位驗證，不以正則解析自由文字 notes 或 summary）
  const phone = snapshot.phoneAcceptance;
  if (!phone || typeof phone !== 'object' || Array.isArray(phone) || !VALID_PHONE_STATUS.has(phone.status)) {
    add('merged-as-phone-accepted', 'phoneAcceptance', 'phoneAcceptance.status 僅允許「未驗收」「模擬器已驗」「實機已驗」');
  } else if (Object.hasOwn(EXPECTED_PHONE_METHOD, phone.status)) {
    const expectedMethod = EXPECTED_PHONE_METHOD[phone.status];
    if (phone.method !== expectedMethod) {
      add(
        'merged-as-phone-accepted',
        'phoneAcceptance.method',
        `status 為「${phone.status}」時 method 必須為 ${expectedMethod}，拒收 pr_merge、ci 或不一致值`,
      );
    }
    const verifiedCommit = isNonBlankString(phone.verifiedCommit) ? phone.verifiedCommit.trim() : '';
    if (!COMMIT_SHA.test(verifiedCommit)) {
      add('merged-as-phone-accepted', 'phoneAcceptance.verifiedCommit', '缺少有效的 verifiedCommit SHA');
    } else if (isNonBlankString(versionCommit) && !sameCommit(verifiedCommit, versionCommit)) {
      add('stale-state', 'phoneAcceptance.verifiedCommit', 'phoneAcceptance.verifiedCommit 與版本 commit 不一致');
    }
    const runRef = isNonBlankString(phone.runRef) ? phone.runRef.trim() : '';
    if (!runRef || isPlainIssueOrPrUrl(runRef)) {
      add('merged-as-phone-accepted', 'phoneAcceptance.runRef', '缺少有效的實跑紀錄識別（runRef 不得為空或單以 PR／追蹤票連結充數）');
    }
  }

  return { ok: issues.length === 0, issues };
}

const isMain = process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isMain) {
  try {
    const target = process.argv[2];
    if (!target) throw new RangeError('請指定快照 JSON 檔路徑或 -（從 stdin 讀取）');
    const raw = target === '-' ? readFileSync(0, 'utf8') : readFileSync(target, 'utf8');
    const snapshot = JSON.parse(raw);
    const result = checkHandoff(snapshot);
    console.log(JSON.stringify(result, null, 2));
    if (!result.ok) process.exitCode = 1;
  } catch (error) {
    const detail = error instanceof SyntaxError ? 'JSON 格式無效' : error.message;
    console.error(`用法：node scripts/eval/check-handoff.mjs <snapshot.json | ->（${detail}）`);
    process.exitCode = 1;
  }
}
