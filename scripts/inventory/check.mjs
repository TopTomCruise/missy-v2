#!/usr/bin/env node
// #640 重構前只讀資產盤點檢核器：驗證結構、證據存在性、#282/#283/#598/#620 關聯、無私密資料與零業務改動。
// 用法：node scripts/inventory/check.mjs [--summary | --preflight-state | --json | --check-diff <gitRange>]
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  ANTI_EXAMPLES,
  BASELINE,
  CAPABILITY_PREFIX_COVERAGE,
  DOMAIN_PATHS,
  JOURNEY_PLANS,
  PORTABLE_CANDIDATES,
  SOURCES,
  buildPreflightState,
} from './assets.mjs';
import { REUSE_LADDER } from '../preflight/check.mjs';
import { STAGE_ORDER } from '../selector/stages.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');

export const REQUIRED_DOMAINS = Object.freeze([
  'todo',
  'brand',
  'deal',
  'contact',
  'meeting',
  'draft',
  'knowledge',
  'automation',
]);

export const REQUIRED_JOURNEYS = Object.freeze([625, 588, 521]);

const VALID_STATUSES = new Set(['shared', 'duplicated', 'gap', 'unverified', 'overlapping_ticket']);
const VALID_DISPOSITIONS = new Set(['retain', 'merge', 'retire']);
const CODE_ADOPTION_ACTIONS = new Set(['direct_reuse', 'port_with_tests', 'local_modify']);
const LADDER_WITHOUT_V2 = REUSE_LADDER.filter((r) => r !== 'use_v2');
const BUSINESS_PREFIXES = ['cloud/src/', 'android/app/src/main/', 'contract/'];

const SENSITIVE_PATTERNS = Object.freeze([
  { name: 'api_key', regex: /\b(?:sk-[A-Za-z0-9_-]{16,}|pk[-_][A-Za-z0-9_-]{16,}|AIza[A-Za-z0-9_-]{16,}|gh[pousr]_[A-Za-z0-9_]{16,}|xox[bp]-[A-Za-z0-9_-]{16,})\b/g },
  { name: 'private_key', regex: /-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----/g },
  { name: 'email', regex: /\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b/g },
  { name: 'tw_mobile', regex: /\b09\d{2}[-\s]?\d{3}[-\s]?\d{3}\b/g },
]);

const nonEmpty = (v) => typeof v === 'string' && v.trim().length > 0;

function countFileLines(filePath) {
  const raw = readFileSync(filePath, 'utf8').replace(/\r\n?/g, '\n');
  if (raw === '') return 0;
  const parts = raw.split('\n');
  return raw.endsWith('\n') ? parts.length - 1 : parts.length;
}

function validateEvidenceList(ownerLabel, list, root, push) {
  if (!Array.isArray(list) || list.length === 0) {
    push(`${ownerLabel} 缺少 evidence`);
    return;
  }
  for (const ev of list) {
    if (!nonEmpty(ev?.file) || !Number.isInteger(ev?.line) || ev.line < 1) {
      push(`${ownerLabel} evidence 格式錯誤`);
      continue;
    }
    const full = join(root, ev.file);
    if (!existsSync(full)) {
      push(`${ownerLabel} evidence 檔案不存在：${ev.file}`);
      continue;
    }
    const maxLine = countFileLines(full);
    if (ev.line > maxLine) {
      push(`${ownerLabel} evidence 行號超出檔尾：${ev.file}:${ev.line} > ${maxLine}`);
    }
  }
}

/** 檢查文字中是否夾帶金鑰、私鑰標頭、電子郵件或台灣手機號碼。 */
export function scanSensitiveContent(text) {
  const hits = [];
  const raw = String(text ?? '');
  for (const { name, regex } of SENSITIVE_PATTERNS) {
    regex.lastIndex = 0;
    if (regex.test(raw)) hits.push(name);
  }
  return hits;
}

/** 驗證修改清單不得碰觸業務程式目錄（嚴格只讀界線）。 */
export function checkZeroBusinessDiff(changedFiles) {
  const files = Array.isArray(changedFiles) ? changedFiles : [];
  const violations = files.filter((file) => {
    const normalized = String(file).replace(/\\/g, '/').replace(/^\.\//, '');
    return BUSINESS_PREFIXES.some((prefix) => normalized.startsWith(prefix));
  });
  return { ok: violations.length === 0, violations };
}

/** 完整檢核盤點快照結構、證據檔案存在性、#282 動作引用與 #620 階段對齊。 */
export function checkInventory(snapshot, { root = ROOT } = {}) {
  const errors = [];
  const push = (msg) => errors.push(msg);

  if (!snapshot || typeof snapshot !== 'object') {
    return { ok: false, errors: ['snapshot 必須是物件'] };
  }

  const {
    baseline,
    sources = [],
    domainPaths = [],
    journeyPlans = [],
    portableCandidates = [],
    antiExamples = [],
    capabilityPrefixCoverage = {},
  } = snapshot;

  if (!baseline || !nonEmpty(baseline.v2Commit)) push('baseline.v2Commit 缺漏');

  // 驗證 #283 快照算式：budget - lines === headroom。
  for (const entry of baseline?.codeBudget283?.topPinched ?? []) {
    if (
      !Number.isInteger(entry?.lines) ||
      !Number.isInteger(entry?.budget) ||
      !Number.isInteger(entry?.headroom) ||
      entry.budget - entry.lines !== entry.headroom
    ) {
      push(`codeBudget283 算式不一致：${String(entry?.file)} (${entry?.budget} - ${entry?.lines} !== ${entry?.headroom})`);
    }
  }

  // 來源檢查：每項皆需 version/sourceUrl/license/dependencies/usableScope 與布林 verified；已驗證者須附 tests；未驗證者不得宣稱可直接移植。
  const sourceById = new Map();
  for (const src of sources) {
    const id = src?.id ?? '(unknown)';
    sourceById.set(id, src);
    for (const field of ['version', 'sourceUrl', 'license', 'usableScope', 'maintenanceCost', 'exitCost']) {
      if (!nonEmpty(src?.[field])) push(`source ${id} 缺少必要欄位 ${field}`);
    }
    if (!Array.isArray(src?.dependencies) || src.dependencies.length === 0) {
      push(`source ${id} 缺少 dependencies`);
    }
    if (!VALID_DISPOSITIONS.has(src?.disposition)) {
      push(`source ${id} disposition 無效：${String(src?.disposition)}`);
    }
    if (typeof src?.verified !== 'boolean') {
      push(`source ${id} 缺少布林 verified 欄位`);
    } else if (src.verified === true) {
      if (!Array.isArray(src?.tests) || src.tests.length === 0) {
        push(`source ${id} 標為已驗證但缺少 tests 依據`);
      }
    } else {
      if (!nonEmpty(src?.unverifiedReason)) push(`source ${id} 標為未驗證但缺 unverifiedReason`);
      if (CODE_ADOPTION_ACTIONS.has(src?.recommendedAction)) {
        push(`source ${id} 標為未驗證卻宣稱可 ${src.recommendedAction}`);
      }
    }
    if (src?.tenantModel === 'single_tenant' && src?.id !== 'v0' && CODE_ADOPTION_ACTIONS.has(src?.recommendedAction)) {
      push(`source ${id} 為 single_tenant 不可宣稱可 ${src.recommendedAction}`);
    }
  }

  for (const required of ['v2', 'v0', 'pi_core', 'pi_full_app', 'hermes', 'comp_ai_crm', 'gbrain', 'twenty_shared', 'twenty_core']) {
    if (!sourceById.has(required)) push(`缺少必要候選來源：${required}`);
  }

  // 讀取 #282 能力表驗證引用動作與前綴涵蓋。
  let validActions = new Set();
  const capPath = join(root, 'contract/ai-capabilities.json');
  if (existsSync(capPath)) {
    const cap = JSON.parse(readFileSync(capPath, 'utf8'));
    validActions = new Set(cap.actions.map((a) => a.action));
    for (const action of cap.actions) {
      const prefix = action.action.split('.')[0];
      if (!Object.hasOwn(capabilityPrefixCoverage, prefix)) {
        push(`#282 action 前綴未涵蓋：${prefix}`);
      }
    }
  } else {
    push('找不到 contract/ai-capabilities.json');
  }

  // 八類領域路徑檢查。
  const seenDomains = new Set();
  for (const domain of domainPaths) {
    const id = domain?.id ?? '(unknown)';
    if (seenDomains.has(id)) push(`領域重複：${id}`);
    seenDomains.add(id);
    if (!VALID_STATUSES.has(domain?.status)) push(`domain ${id} status 無效：${String(domain?.status)}`);
    if (!VALID_DISPOSITIONS.has(domain?.disposition)) push(`domain ${id} disposition 無效：${String(domain?.disposition)}`);
    for (const listField of ['entryPoints', 'readWritePath', 'receiptPath', 'undoPath', 'impactedTickets']) {
      if (!Array.isArray(domain?.[listField]) || domain[listField].length === 0) {
        push(`domain ${id} 缺少 ${listField}`);
      }
    }
    validateEvidenceList(`domain ${id}`, domain?.evidence, root, push);
    const ladderRungs = new Set((domain?.reuseComparison ?? []).map((r) => r.rung));
    for (const rung of LADDER_WITHOUT_V2) {
      if (!ladderRungs.has(rung)) push(`domain ${id} reuseComparison 缺少階梯 ${rung}`);
    }
    if (!nonEmpty(domain?.maintenanceCost) || !nonEmpty(domain?.exitCost)) {
      push(`domain ${id} 缺少 maintenanceCost 或 exitCost`);
    }
    for (const action of domain?.capabilityActions ?? []) {
      if (validActions.size > 0 && !validActions.has(action)) {
        push(`domain ${id} 引用不存在的 #282 action：${action}`);
      }
    }
  }
  for (const req of REQUIRED_DOMAINS) {
    if (!seenDomains.has(req)) push(`缺少必要領域：${req}`);
  }

  // 三條旅程重構順序檢查。
  const validStages = new Set(STAGE_ORDER.map((s) => s.id));
  const seenJourneys = new Set();
  for (const plan of journeyPlans) {
    const tid = plan?.ticketId;
    seenJourneys.add(tid);
    for (const field of ['title', 'summary', 'frontendStateAudit', 'backendResponsibilityAudit', 'codeBudgetAudit']) {
      if (!nonEmpty(plan?.[field])) push(`journey #${String(tid)} 缺少 ${field}`);
    }
    if (!Array.isArray(plan?.refactorOrder) || plan.refactorOrder.length === 0) {
      push(`journey #${String(tid)} 缺少 refactorOrder`);
    } else {
      for (const step of plan.refactorOrder) {
        if (!validStages.has(step?.stageId)) push(`journey #${String(tid)} 無效 stageId：${String(step?.stageId)}`);
      }
    }
    if (!Array.isArray(plan?.doNotTouch) || plan.doNotTouch.length === 0) {
      push(`journey #${String(tid)} 缺少 doNotTouch`);
    }
    validateEvidenceList(`journey #${String(tid)}`, plan?.evidence, root, push);
  }
  for (const tid of REQUIRED_JOURNEYS) {
    if (!seenJourneys.has(tid)) push(`缺少必要旅程計畫：#${tid}`);
  }

  // 可移植候選與反例各至少一個；候選須回連至已驗證且具測試依據的來源。
  if (!Array.isArray(portableCandidates) || portableCandidates.length === 0) {
    push('portableCandidates 至少需 1 個候選');
  } else {
    for (const c of portableCandidates) {
      if (c?.verified !== true || !nonEmpty(c?.version) || !nonEmpty(c?.license) || !nonEmpty(c?.testPath)) {
        push(`portableCandidate ${String(c?.id)} 缺少完整驗證/授權/測試欄位`);
      }
      const backingSource = sourceById.get(c?.sourceId);
      if (!backingSource) {
        push(`portableCandidate ${String(c?.id)} 找不到對應 source：${String(c?.sourceId)}`);
      } else if (backingSource.verified !== true || !Array.isArray(backingSource.tests) || backingSource.tests.length === 0) {
        push(`portableCandidate ${String(c?.id)} 對應來源 ${String(c?.sourceId)} 未驗證或無測試依據，不可宣稱可移植`);
      }
    }
  }
  if (!Array.isArray(antiExamples) || antiExamples.length === 0) {
    push('antiExamples 至少需 1 個反例');
  } else {
    for (const a of antiExamples) {
      if (!Array.isArray(a?.rejectionEvidence) || a.rejectionEvidence.length === 0) {
        push(`antiExample ${String(a?.id)} 缺少 rejectionEvidence`);
      }
    }
  }

  // 私密資料掃描。
  const serialized = JSON.stringify(snapshot);
  const sensitiveHits = scanSensitiveContent(serialized);
  if (sensitiveHits.length > 0) {
    push(`偵測到疑似敏感資訊樣式：${sensitiveHits.join('、')}`);
  }

  return { ok: errors.length === 0, errors };
}

/** 產出精簡可讀摘要（供 PR / 交接報告直接引用，避免另建漂移的長篇散文檔）。 */
export function formatSummary(snapshot) {
  const lines = [
    `# #640 重構前只讀資產盤點摘要（V2 基準 ${snapshot.baseline.v2Commit}）`,
    '',
    `- #282 能力表：共 ${snapshot.baseline.capabilityMatrix282.total} 筆（supported ${snapshot.baseline.capabilityMatrix282.supported} / human-only ${snapshot.baseline.capabilityMatrix282.humanOnly} / planned ${snapshot.baseline.capabilityMatrix282.planned} / chat ${snapshot.baseline.capabilityMatrix282.chatActions}）`,
    `- #283 最緊行數預算檔：${snapshot.baseline.codeBudget283.topPinched.slice(0, 5).map((f) => `${f.file.split('/').at(-1)}(${f.lines}/${f.budget}, 餘${f.headroom})`).join('、')}`,
    '',
    '## 八類能力路徑',
    ...snapshot.domainPaths.map((d) => {
      const pick = d.reuseComparison.find((r) => r.verdict === 'selected')?.rung ?? 'none';
      return `- ${d.id}（${d.label}）：status=${d.status} / disposition=${d.disposition} / preferred=${pick} / tickets=${d.impactedTickets.map((t) => `#${t}`).join(',')}`;
    }),
    '',
    '## 候選來源',
    ...snapshot.sources.map((s) => `- ${s.id}：${s.version.split(' ')[0].slice(0, 12)}｜${s.license}｜${s.tenantModel}｜${s.verified ? '已驗證' : '未驗證'}｜${s.disposition}→${s.recommendedAction}`),
    '',
    '## 三條旅程重構順序',
    ...snapshot.journeyPlans.map((j) => `- #${j.ticketId} ${j.title}（${j.currentStatus}）：${j.refactorOrder.map((s) => `#${s.ticketId}`).join(' → ')}`),
    '',
    '## 可移植候選與反例',
    ...snapshot.portableCandidates.map((c) => `- [候選] ${c.id}（${c.sourceId}, ${c.version}, ${c.license}, ${c.recommendedAction}）`),
    ...snapshot.antiExamples.map((a) => `- [反例] ${a.id}（${a.sourceId}, ${a.version}, ${a.tenantModel}, 僅 ${a.recommendedAction}）`),
  ];
  return lines.join('\n');
}

const isMain = process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isMain) {
  const arg = process.argv[2];
  if (arg === '--check-diff') {
    const range = process.argv[3];
    if (!nonEmpty(range) || range.startsWith('-')) {
      console.error('用法：node scripts/inventory/check.mjs --check-diff <base...head>');
      process.exit(1);
    }
    const diffOut = execFileSync('git', ['diff', '--name-only', range], { encoding: 'utf8' });
    const changed = diffOut.split(/\r?\n/).map((line) => line.trim()).filter(Boolean);
    const touchesInventory = changed.some((file) => file.startsWith('scripts/inventory/'));
    if (touchesInventory) {
      const guard = checkZeroBusinessDiff(changed);
      if (!guard.ok) {
        console.error(`FAIL 盤點變更不得同時修改業務目錄：${guard.violations.join('、')}`);
        process.exit(1);
      }
    }
    console.log(`inventory-diff-check：${changed.length} 個變更檔通過只讀界線檢查。`);
    process.exit(0);
  }
  const snapshot = {
    baseline: BASELINE,
    sources: SOURCES,
    domainPaths: DOMAIN_PATHS,
    journeyPlans: JOURNEY_PLANS,
    portableCandidates: PORTABLE_CANDIDATES,
    antiExamples: ANTI_EXAMPLES,
    capabilityPrefixCoverage: CAPABILITY_PREFIX_COVERAGE,
  };
  const result = checkInventory(snapshot);
  if (!result.ok) {
    for (const err of result.errors) console.error(`FAIL ${err}`);
    process.exit(1);
  }
  if (arg === '--summary') {
    console.log(formatSummary(snapshot));
  } else if (arg === '--preflight-state') {
    console.log(JSON.stringify(buildPreflightState(), null, 2));
  } else if (arg === '--json') {
    console.log(JSON.stringify(snapshot, null, 2));
  } else {
    console.log(`inventory-check：8 類路徑、9 個來源項、3 條旅程、${PORTABLE_CANDIDATES.length} 個可移植候選、${ANTI_EXAMPLES.length} 個反例皆驗證通過（基準 ${BASELINE.v2Commit}）。`);
  }
}
