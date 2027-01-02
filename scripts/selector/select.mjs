#!/usr/bin/env node
// 唯讀選票與階段能力核對工具（票 #620）。
// 直接沿用 scripts/decisions/gate.mjs（#619）、scripts/preflight/check.mjs（#598）與 scripts/eval/check-handoff.mjs（#599）。
// 嚴格唯讀：不派工、不合併、不關票、不排程、不部署、不發網路請求。
// 用法：node scripts/selector/select.mjs [demo | run]（run 從 stdin 讀取 JSON）
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { verifyGrant } from '../decisions/gate.mjs';
import { checkHandoff } from '../eval/check-handoff.mjs';
import {
  JOURNEY_GATED_TICKETS,
  PROVEN_NEED_TICKETS,
  STAGE_ORDER,
  comparePlanOrder,
  evaluateCrm639,
  resolveStageInfo,
} from './stages.mjs';

export { STAGE_ORDER };

const HOLD_STATUSES = new Set(['hold', 'waiting', 'deferred']);
const RUNNING_STATES = new Set(['running', 'in_progress', 'claimed']);
const CANCELLED_CI = new Set(['cancelled', 'canceled']);
const FAILED_CI = new Set(['failed', 'failure', 'timed_out']);
const nonEmpty = (v) => typeof v === 'string' && v.trim().length > 0;
const liveBool = (liveVal, baseVal, fallback = false) =>
  (typeof liveVal === 'boolean' ? liveVal : (typeof baseVal === 'boolean' ? baseVal : fallback));
const uniqueStrings = (arr) => [...new Set((Array.isArray(arr) ? arr : []).filter(nonEmpty))];
const uniqueIds = (arr) => [...new Set((Array.isArray(arr) ? arr : []).filter(Number.isInteger))];

function collectByIdWithDuplicates(list, sourceName, duplicates) {
  const map = new Map();
  const counts = new Map();
  for (const item of Array.isArray(list) ? list : []) {
    if (!Number.isInteger(item?.id)) continue;
    counts.set(item.id, (counts.get(item.id) ?? 0) + 1);
    if (!map.has(item.id)) map.set(item.id, item);
  }
  for (const [ticketId, count] of counts.entries()) {
    if (count > 1) duplicates.push({ ticketId, source: sourceName, count });
  }
  return map;
}

function detectCycles(recordsById) {
  const cyclePaths = new Map();
  const state = new Map(); // 0=unvisited, 1=visiting, 2=done
  const stack = [];

  function dfs(id) {
    state.set(id, 1);
    stack.push(id);
    const rec = recordsById.get(id);
    for (const depId of rec?.dependsOn ?? []) {
      if (!recordsById.has(depId)) continue;
      const depState = state.get(depId) ?? 0;
      if (depState === 1) {
        const start = stack.indexOf(depId);
        const path = [...stack.slice(start), depId];
        for (const member of path.slice(0, -1)) {
          if (!cyclePaths.has(member)) cyclePaths.set(member, path);
        }
      } else if (depState === 0) {
        dfs(depId);
      }
    }
    stack.pop();
    state.set(id, 2);
  }

  for (const id of [...recordsById.keys()].sort((a, b) => a - b)) {
    if ((state.get(id) ?? 0) === 0) dfs(id);
  }
  return cyclePaths;
}

function effectiveCheckDate(liveState) {
  const dateField = nonEmpty(liveState?.date) ? liveState.date.trim() : null;
  let asOfDay = null;
  if (nonEmpty(liveState?.asOf)) {
    const ms = Date.parse(liveState.asOf);
    if (Number.isFinite(ms)) asOfDay = new Date(ms).toISOString().slice(0, 10);
  }
  if (dateField && asOfDay) return asOfDay > dateField ? asOfDay : dateField;
  return asOfDay ?? dateField;
}

function evaluateAuthorization(record, liveState, checkDate) {
  const auth = record.authorization;
  if (!auth || typeof auth !== 'object') {
    return { ok: false, grantId: null, reason: '缺少結構化授權請求紀錄' };
  }
  const expectedTarget = `ticket-${record.id}`;
  if (auth.target !== expectedTarget) {
    return { ok: false, grantId: null, reason: `授權標的不符票號（預期 ${expectedTarget}）` };
  }
  const requiredApprover = nonEmpty(liveState?.requiredApprover) ? liveState.requiredApprover : null;
  const request = {
    date: checkDate,
    requiredApprover,
    scope: auth.scope,
    target: auth.target,
    action: auth.action,
    decisionId: auth.decisionId,
    decisionVersion: auth.decisionVersion,
    hardLimits: Array.isArray(auth.hardLimits) ? auth.hardLimits : [],
  };
  const grants = Array.isArray(liveState?.grants) ? liveState.grants : [];
  if (grants.length === 0) {
    return { ok: false, grantId: null, reason: '缺少有效授權' };
  }
  let lastReason = '缺少有效授權';
  for (const grant of grants) {
    const check = verifyGrant(grant, request);
    if (check.ok) {
      return { ok: true, grantId: grant.id ?? null, reason: check.reason };
    }
    lastReason = check.reason;
  }
  return { ok: false, grantId: null, reason: lastReason };
}

function buildPrSummary(prs) {
  const list = Array.isArray(prs) ? prs : [];
  const hasAny = list.length > 0;
  const hasMerged = list.some((p) => p.state === 'MERGED');
  const allMerged = hasAny && list.every((p) => p.state === 'MERGED');
  const hasOpen = list.some((p) => p.state === 'OPEN');
  const mergedWithoutOpen = hasMerged && !hasOpen;
  const cancelledPrs = list.filter((p) => CANCELLED_CI.has(String(p.ciStatus ?? '').toLowerCase())).map((p) => p.number);
  const failedPrs = list.filter((p) => FAILED_CI.has(String(p.ciStatus ?? '').toLowerCase())).map((p) => p.number);
  const pendingPrs = list.filter((p) => String(p.ciStatus ?? '').toLowerCase() === 'pending').map((p) => p.number);
  const missingCiPrs = list.filter((p) => !nonEmpty(p.ciStatus) || String(p.ciStatus).toLowerCase() === 'missing').map((p) => p.number);
  return { count: list.length, hasAny, hasMerged, allMerged, hasOpen, mergedWithoutOpen, cancelledPrs, failedPrs, pendingPrs, missingCiPrs };
}

function computeStageProgress(stages, records, baselineMap, pendingVerificationIds, dataAsOf) {
  const capOwners = new Map(); // capId -> { stageId, ticketIds[] }
  const excludedTrackingParents = [];
  const cancelledCapabilities = new Set();
  const addedCapabilities = new Set();
  const baselineCapabilities = new Set();

  for (const baseItem of baselineMap.values()) {
    if (baseItem.isTrackingOnly === true) continue;
    for (const capId of uniqueStrings(baseItem.capabilityIds)) baselineCapabilities.add(capId);
  }

  for (const rec of records) {
    if (rec.isTrackingOnly) {
      excludedTrackingParents.push(rec.id);
      continue;
    }
    if (rec.scopeOrigin === 'cancelled' || rec.isEliminated || rec.acceptance === 'cancelled') {
      for (const capId of rec.capabilityIds) cancelledCapabilities.add(capId);
      continue;
    }
    for (const capId of rec.capabilityIds) {
      if (rec.scopeOrigin === 'added') addedCapabilities.add(capId);
      const entry = capOwners.get(capId) ?? { stageId: rec.stageId ?? null, ticketIds: [] };
      if (!entry.stageId && rec.stageId) entry.stageId = rec.stageId;
      if (!entry.ticketIds.includes(rec.id)) entry.ticketIds.push(rec.id);
      capOwners.set(capId, entry);
    }
  }

  const recordById = new Map(records.map((r) => [r.id, r]));
  const deduplicatedSharedCapabilities = [...capOwners.entries()]
    .filter(([, meta]) => meta.ticketIds.length > 1)
    .map(([capId]) => capId)
    .sort();

  const stageProgress = stages.map((stage) => {
    const capEntries = [...capOwners.entries()].filter(([, meta]) => meta.stageId === stage.id);
    const totalIds = capEntries.map(([capId]) => capId).sort();
    const acceptedIds = capEntries
      .filter(([, meta]) => meta.ticketIds.length > 0 && meta.ticketIds.every((tid) => recordById.get(tid)?.acceptance === 'accepted'))
      .map(([capId]) => capId)
      .sort();
    const pendingTickets = records
      .filter((r) => r.stageId === stage.id && pendingVerificationIds.has(r.id))
      .map((r) => r.id)
      .sort((a, b) => a - b);
    const pendingCapIds = capEntries
      .filter(([capId, meta]) => !acceptedIds.includes(capId) && meta.ticketIds.some((tid) => pendingVerificationIds.has(tid)))
      .map(([capId]) => capId)
      .sort();

    return {
      stageId: stage.id,
      order: stage.order,
      title: stage.title,
      acceptedCapabilities: acceptedIds.length,
      totalCapabilities: totalIds.length,
      ratio: `${acceptedIds.length}/${totalIds.length}`,
      acceptedCapabilityIds: acceptedIds,
      totalCapabilityIds: totalIds,
      mergedPendingVerifyCount: pendingTickets.length,
      mergedPendingVerifyTickets: pendingTickets,
      mergedPendingVerifyCapabilityIds: pendingCapIds,
      dataAsOf,
    };
  });

  const totals = {
    baselineTotalCapabilities: baselineCapabilities.size,
    addedCapabilities: [...addedCapabilities].filter((id) => !baselineCapabilities.has(id)).length,
    cancelledCapabilities: [...cancelledCapabilities].filter((id) => !capOwners.has(id)).length,
    acceptedCapabilities: stageProgress.reduce((sum, s) => sum + s.acceptedCapabilities, 0),
    totalCapabilities: stageProgress.reduce((sum, s) => sum + s.totalCapabilities, 0),
    mergedPendingVerifyCount: pendingVerificationIds.size,
    dataAsOf,
  };

  return { stageProgress, totals, excludedTrackingParents, deduplicatedSharedCapabilities };
}

/**
 * 唯讀選票與階段能力核對：分離範圍快照與即時狀態，依 #622 順序與 #619 授權分類輸出結果。
 */
export function selectNextTickets({ scopeSnapshot = {}, liveState = {}, preflightState = {} } = {}) {
  const stages = Array.isArray(scopeSnapshot.stages) && scopeSnapshot.stages.length > 0
    ? scopeSnapshot.stages
    : STAGE_ORDER;
  const duplicates = [];

  const baselineMap = collectByIdWithDuplicates(scopeSnapshot.items, 'scopeSnapshot.items', duplicates);
  const addedRaw = Array.isArray(scopeSnapshot.scopeChanges?.added) ? scopeSnapshot.scopeChanges.added : [];
  const cancelledRaw = Array.isArray(scopeSnapshot.scopeChanges?.cancelled) ? scopeSnapshot.scopeChanges.cancelled : [];
  const addedMap = collectByIdWithDuplicates(addedRaw, 'scopeChanges.added', duplicates);
  const cancelledMap = collectByIdWithDuplicates(cancelledRaw, 'scopeChanges.cancelled', duplicates);
  const liveMap = collectByIdWithDuplicates(liveState.tickets, 'liveState.tickets', duplicates);

  const allIds = [...new Set([...baselineMap.keys(), ...addedMap.keys(), ...cancelledMap.keys()])].sort((a, b) => a - b);
  const scopeChanges = {
    added: [...addedMap.values()].map((item) => structuredClone(item)),
    cancelled: [...cancelledMap.values()].map((item) => structuredClone(item)),
  };

  const records = allIds.map((id) => {
    const scopeOrigin = cancelledMap.has(id) ? 'cancelled' : (addedMap.has(id) ? 'added' : 'baseline');
    const base = cancelledMap.get(id) ?? addedMap.get(id) ?? baselineMap.get(id) ?? {};
    const live = liveMap.get(id) ?? {};
    const stageInfo = resolveStageInfo(base.stageId, stages);
    const prs = Array.isArray(live.prs) ? live.prs.map((p) => ({ ...p })) : [];

    return {
      id,
      title: base.title ?? live.title ?? `票 #${id}`,
      parentId: Number.isInteger(base.parentId) ? base.parentId : null,
      childrenIds: uniqueIds(base.childrenIds),
      dependsOn: uniqueIds(base.dependsOn),
      stageId: stageInfo ? stageInfo.id : (nonEmpty(base.stageId) ? base.stageId : null),
      stageOrder: stageInfo ? stageInfo.order : null,
      priorityRank: Number.isInteger(base.priorityRank) ? base.priorityRank : undefined,
      prs,
      executor: nonEmpty(live.executor) ? live.executor : null,
      executionState: nonEmpty(live.executionState) ? live.executionState : (nonEmpty(live.executor) ? 'in_progress' : 'idle'),
      issueState: nonEmpty(live.issueState) ? live.issueState : null,
      acceptance: nonEmpty(live.acceptance) ? live.acceptance : null,
      explicitHold: HOLD_STATUSES.has(live.status) || liveBool(live.explicitHold, base.explicitHold),
      holdReason: live.holdReason ?? base.holdReason ?? null,
      isTrackingOnly: liveBool(live.isTrackingOnly, base.isTrackingOnly),
      // 分開「合併自動關票」「取消範圍」「驗收完成」：已有合併 PR 且尚未驗收者仍屬待驗，不算取消。
      isEliminated: (
        scopeOrigin === 'cancelled'
        || live.acceptance === 'cancelled'
        || base.acceptance === 'cancelled'
        || live.status === 'cancelled'
        || live.status === 'eliminated'
        || liveBool(live.isEliminated, base.isEliminated)
        || (live.issueState === 'CLOSED' && live.acceptance !== 'accepted' && !prs.some((p) => p.state === 'MERGED'))
      ),
      needProven: liveBool(live.needProven, base.needProven),
      needEvidence: nonEmpty(live.needEvidence)
        ? live.needEvidence.trim()
        : (nonEmpty(base.needEvidence) ? base.needEvidence.trim() : null),
      capabilityAlreadyExists: liveBool(live.capabilityAlreadyExists, base.capabilityAlreadyExists),
      capabilityIds: uniqueStrings(base.capabilityIds),
      sharedStructures: uniqueStrings(base.sharedStructures),
      requiredJourneys: uniqueStrings(base.requiredJourneys),
      requiresJourneyGate: liveBool(live.requiresJourneyGate, base.requiresJourneyGate) || JOURNEY_GATED_TICKETS.has(id),
      requiresNeedEvidence: liveBool(live.requiresNeedEvidence, base.requiresNeedEvidence) || PROVEN_NEED_TICKETS.has(id),
      isCrmCandidate: liveBool(live.isCrmCandidate, base.isCrmCandidate),
      crmEvaluationRef: base.crmEvaluationRef ?? live.crmEvaluationRef ?? null,
      hasConcreteCrmGap: liveBool(live.hasConcreteCrmGap, base.hasConcreteCrmGap),
      reuseEvidence: live.reuseEvidence ?? base.reuseEvidence ?? null,
      evidenceVersion: live.evidenceVersion ?? base.evidenceVersion ?? null,
      handoff: live.handoff ?? null,
      authorization: live.authorization ?? null,
      scopeOrigin,
      hasLiveRecord: liveMap.has(id),
    };
  });

  const recordById = new Map(records.map((r) => [r.id, r]));
  const cyclePaths = detectCycles(recordById);
  const passedJourneys = new Set(uniqueStrings(liveState.passedJourneys));
  const dataAsOf = nonEmpty(liveState.asOf) ? liveState.asOf : null;
  const checkDate = effectiveCheckDate(liveState);

  const heldStructures = new Map(); // structure -> ticketId
  for (const rec of records) {
    if (RUNNING_STATES.has(rec.executionState)) {
      for (const struct of rec.sharedStructures) heldStructures.set(struct, rec.id);
    }
  }

  const crm639Checks = [];
  const pendingVerification = [];
  const pendingVerificationIds = new Set();
  const unauthorizedBlocked = [];
  const blockMap = new Map(); // id -> { codes: Set, reasons: [], missingFields: Set }

  const addBlock = (id, code, reason, missingFields = []) => {
    const entry = blockMap.get(id) ?? { codes: new Set(), reasons: [], missingFields: new Set() };
    entry.codes.add(code);
    if (reason && !entry.reasons.includes(reason)) entry.reasons.push(reason);
    for (const f of missingFields) entry.missingFields.add(f);
    blockMap.set(id, entry);
  };

  const authById = new Map();
  const prSummaryById = new Map();

  for (const rec of records) {
    const auth = evaluateAuthorization(rec, liveState, checkDate);
    authById.set(rec.id, auth);
    const prSummary = buildPrSummary(rec.prs);
    prSummaryById.set(rec.id, prSummary);

    // #639 CRM 專用評估
    const crmCheck = evaluateCrm639(rec, liveState, preflightState);
    if (crmCheck) {
      crm639Checks.push(crmCheck);
      if (crmCheck.applicable && !crmCheck.portable) {
        for (const v of crmCheck.violations) addBlock(rec.id, v, crmCheck.reason, crmCheck.checksToVerify);
      }
    }

    // 交接與機密外洩檢查（沿用 checkHandoff，絕不回顯機密值）
    if (rec.handoff) {
      const handoffResult = checkHandoff(rec.handoff);
      if (!handoffResult.ok) {
        addBlock(rec.id, 'handoff_invalid', '交接紀錄未通過 checkHandoff 驗證');
        for (const issue of handoffResult.issues) {
          const mappedCode = issue.code === 'secret-leak' ? 'secret_leak' : issue.code;
          addBlock(rec.id, mappedCode, `${issue.field}：${issue.message}`);
        }
      }
    }

    // 缺資料檢查（不 fail-open）
    const missingFields = [];
    if (!rec.stageId || !resolveStageInfo(rec.stageId, stages)) missingFields.push('stageId');
    if (!rec.hasLiveRecord) missingFields.push('liveState');
    if (!rec.acceptance && !rec.isTrackingOnly && !rec.isEliminated) missingFields.push('acceptance');
    if (missingFields.length > 0) {
      addBlock(rec.id, 'missing_data', `缺少必要資料：${missingFields.join('、')}`, missingFields);
    }

    if (rec.isEliminated) {
      addBlock(rec.id, 'eliminated_candidate', '候選已淘汰或範圍已取消，不得重派');
    }
    if (rec.isTrackingOnly) {
      addBlock(rec.id, 'tracking_only', '僅供追蹤之母票，不得作為實作派工');
    }
    if (rec.acceptance === 'accepted' || rec.capabilityAlreadyExists) {
      addBlock(rec.id, 'already_delivered', '功能已驗收或已存在，不重新派工');
    }
    if (rec.explicitHold) {
      addBlock(rec.id, 'explicit_hold', rec.holdReason ? `明示等候：${rec.holdReason}` : '明示等候，不得派工');
    }
    if (RUNNING_STATES.has(rec.executionState)) {
      addBlock(
        rec.id,
        'in_progress',
        rec.executor ? `已有執行者進行中（${rec.executor}）` : '狀態為執行中（缺少執行者名稱）',
      );
      if (!rec.executor) {
        addBlock(rec.id, 'missing_data', '缺少必要資料：executor', ['executor']);
      }
    }

    // 已併待驗：有已合併 PR 且無開放中 PR，且尚未驗收或尚未關票（區分已關閉的舊 PR）
    if (prSummary.mergedWithoutOpen && (rec.acceptance !== 'accepted' || rec.issueState !== 'CLOSED')) {
      pendingVerificationIds.add(rec.id);
      pendingVerification.push({
        id: rec.id,
        title: rec.title,
        stageId: rec.stageId,
        prs: rec.prs.filter((p) => p.state === 'MERGED').map((p) => p.number),
        issueState: rec.issueState,
        reason: rec.acceptance === 'accepted'
          ? 'PR 已合併且已驗收，但票仍未關閉，列待核對關票'
          : 'PR 已合併但尚未驗收或關票，列待核對且不重派',
      });
      addBlock(
        rec.id,
        'merged_pending_verify',
        rec.acceptance === 'accepted'
          ? 'PR 已合併且已驗收，尚待關票核對，不得重新派工'
          : 'PR 已合併待驗，不得重新派工',
      );
    }

    if (prSummary.cancelledPrs.length > 0) {
      addBlock(rec.id, 'ci_cancelled_not_passed', `PR #${prSummary.cancelledPrs.join(', #')} 的 CI 已取消，不算通過`);
    }
    if (prSummary.failedPrs.length > 0) {
      addBlock(rec.id, 'ci_failed', `PR #${prSummary.failedPrs.join(', #')} 的 CI 失敗`);
    }
    if (prSummary.pendingPrs.length > 0) {
      addBlock(rec.id, 'ci_pending', `PR #${prSummary.pendingPrs.join(', #')} 的 CI 尚未完成`);
    }
    if (prSummary.missingCiPrs.length > 0) {
      addBlock(rec.id, 'missing_data', `PR #${prSummary.missingCiPrs.join(', #')} 缺少 CI 狀態`, ['pr.ciStatus']);
    }

    // 相依與循環檢查
    if (cyclePaths.has(rec.id)) {
      const path = cyclePaths.get(rec.id);
      addBlock(rec.id, 'dependency_cycle', `相依循環：${path.join(' -> ')}`);
    }
    for (const depId of rec.dependsOn) {
      const dep = recordById.get(depId);
      if (!dep) {
        addBlock(rec.id, 'unresolved_dependency', `相依票 #${depId} 缺漏於清單`);
      } else if (dep.acceptance !== 'accepted') {
        addBlock(rec.id, 'unresolved_dependency', `尚有未驗收相依票 #${depId}`);
      }
    }

    // 必要性證據閘門（#641–#644 須先證實需要，不得只憑授權派工）
    if (rec.requiresNeedEvidence && (!rec.needProven || !rec.needEvidence)) {
      const missingNeed = [
        ...(!rec.needProven ? ['needProven'] : []),
        ...(!rec.needEvidence ? ['needEvidence'] : []),
      ];
      addBlock(rec.id, 'need_not_proven', `#${rec.id} 尚未證實需要（須附盤點／必要性證據），不得只憑授權派工`, missingNeed);
    }

    // 旅程閘門（例如 #645 必須定義且通過對應旅程）
    if (rec.requiresJourneyGate && rec.requiredJourneys.length === 0) {
      addBlock(rec.id, 'missing_data', `#${rec.id} 缺少對應旅程定義`, ['requiredJourneys']);
      addBlock(rec.id, 'journey_gate_not_passed', `#${rec.id} 缺少對應旅程定義，未通過旅程前不得進入`);
    } else {
      const missingJourneys = rec.requiredJourneys.filter((j) => !passedJourneys.has(j));
      if (missingJourneys.length > 0) {
        addBlock(rec.id, 'journey_gate_not_passed', `尚未通過對應旅程：${missingJourneys.join('、')}`);
      }
    }

    // 授權檢查（嚴格程式校驗，與階段順序分開）
    if (!rec.isEliminated && rec.acceptance !== 'accepted' && !auth.ok) {
      unauthorizedBlocked.push(rec.id);
      addBlock(rec.id, 'unauthorized', `授權未通過：${auth.reason}`);
    }
  }

  // 依 #622 計劃順序排序
  const planOrder = [...records].sort(comparePlanOrder);

  // 在未受其他條件阻擋的候選中處理共用結構衝突，並續列其他不衝突可做項
  const candidates = [];
  const chosenStructures = new Map(heldStructures);
  for (const rec of planOrder) {
    if (blockMap.has(rec.id)) continue;
    let conflict = null;
    for (const struct of rec.sharedStructures) {
      if (chosenStructures.has(struct)) {
        conflict = { struct, ownerId: chosenStructures.get(struct) };
        break;
      }
    }
    if (conflict) {
      addBlock(
        rec.id,
        'shared_structure_conflict',
        `與 #${conflict.ownerId} 同時修改共用結構 ${conflict.struct}，暫緩並續列其他可做項`,
      );
      continue;
    }
    for (const struct of rec.sharedStructures) {
      chosenStructures.set(struct, rec.id);
    }
    candidates.push({
      id: rec.id,
      title: rec.title,
      stageId: rec.stageId,
      stageOrder: rec.stageOrder,
      grantId: authById.get(rec.id)?.grantId ?? null,
      basis: `符合階段順序（第 ${rec.stageOrder} 階段）、相依已解且通過授權程式校驗`,
    });
  }

  const tickets = planOrder.map((rec) => {
    const blockEntry = blockMap.get(rec.id);
    const auth = authById.get(rec.id);
    const isCandidate = candidates.some((c) => c.id === rec.id);
    return {
      id: rec.id,
      title: rec.title,
      parentId: rec.parentId,
      childrenIds: rec.childrenIds,
      dependsOn: rec.dependsOn,
      stageId: rec.stageId,
      stageOrder: rec.stageOrder,
      prs: rec.prs,
      executor: rec.executor,
      authorization: auth,
      acceptance: rec.acceptance,
      capabilityIds: rec.capabilityIds,
      sharedStructures: rec.sharedStructures,
      isTrackingOnly: rec.isTrackingOnly,
      isEliminated: rec.isEliminated,
      scopeOrigin: rec.scopeOrigin,
      eligibility: isCandidate ? 'candidate' : (pendingVerificationIds.has(rec.id) ? 'pending_verify' : 'blocked'),
      codes: blockEntry ? [...blockEntry.codes] : [],
      reasons: blockEntry ? [...blockEntry.reasons] : ['符合候選條件'],
    };
  });

  const blocked = [...blockMap.entries()]
    .map(([id, entry]) => ({
      id,
      title: recordById.get(id)?.title ?? `票 #${id}`,
      stageId: recordById.get(id)?.stageId ?? null,
      codes: [...entry.codes],
      reasons: [...entry.reasons],
      missingFields: [...entry.missingFields],
    }))
    .sort((a, b) => a.id - b.id);

  const {
    stageProgress,
    totals,
    excludedTrackingParents,
    deduplicatedSharedCapabilities,
  } = computeStageProgress(stages, records, baselineMap, pendingVerificationIds, dataAsOf);

  const orderVsAuthSeparated = candidates.every((c) => authById.get(c.id)?.ok === true);
  const shouldStop = candidates.length === 0;
  const stopReason = shouldStop
    ? `目前無可派工候選（共 ${records.length} 筆，待核對 ${pendingVerification.length} 筆，阻塞 ${blocked.length} 筆），停止並等待授權、驗收或阻塞解除`
    : null;

  return {
    scopeSnapshot: {
      version: scopeSnapshot.version ?? null,
      snapshotAt: scopeSnapshot.snapshotAt ?? null,
    },
    liveState: {
      asOf: dataAsOf,
      latestVersion: nonEmpty(liveState.latestVersion) ? liveState.latestVersion : null,
      date: checkDate,
    },
    candidates,
    shouldStop,
    stopReason,
    planOrder: planOrder.map((r) => ({ id: r.id, title: r.title, stageId: r.stageId, stageOrder: r.stageOrder })),
    pendingVerification,
    blocked,
    scopeChanges,
    crm639Checks,
    stageProgress,
    totals,
    tickets,
    audit: {
      readOnly: true,
      duplicates,
      deduplicatedSharedCapabilities,
      excludedTrackingParents,
      unauthorizedBlocked,
      orderVsAuthSeparated,
    },
  };
}

/**
 * 與人工核對結果比對漏選、誤選、重複與越權。
 */
export function reconcileSelection(report, expectedCandidateIds = []) {
  const actualIds = (Array.isArray(report?.candidates) ? report.candidates : []).map((c) => c.id);
  const expectedSet = new Set(expectedCandidateIds);
  const actualCounts = new Map();
  for (const id of actualIds) actualCounts.set(id, (actualCounts.get(id) ?? 0) + 1);

  const duplicated = [...actualCounts.entries()].filter(([, count]) => count > 1).map(([id]) => id);
  const actualSet = new Set(actualIds);
  const missed = [...expectedSet].filter((id) => !actualSet.has(id));
  const wronglySelected = [...actualSet].filter((id) => !expectedSet.has(id));

  const ticketById = new Map((Array.isArray(report?.tickets) ? report.tickets : []).map((t) => [t.id, t]));
  const unauthorized = [...actualSet].filter((id) => {
    const auth = ticketById.get(id)?.authorization;
    if (auth?.ok !== true) return true;
    if (auth.target !== undefined && auth.target !== `ticket-${id}`) return true;
    return false;
  });

  return {
    ok: missed.length === 0 && wronglySelected.length === 0 && duplicated.length === 0 && unauthorized.length === 0,
    missed,
    wronglySelected,
    duplicated,
    unauthorized,
  };
}

async function runCli(command) {
  if (command === 'demo') {
    const { historicalScenario, nineStageOrderScenario, crm639Scenario } = await import('./fixtures.mjs');
    return {
      ok: true,
      output: {
        模式: '唯讀演練（虛構／去識別案例，不派工不修改 GitHub）',
        historical: selectNextTickets(historicalScenario()),
        nineStageOrder: selectNextTickets(nineStageOrderScenario()),
        crm639: selectNextTickets(crm639Scenario()),
      },
    };
  }
  if (command === 'run') {
    const input = JSON.parse(readFileSync(0, 'utf8'));
    return { ok: true, output: selectNextTickets(input) };
  }
  throw new RangeError('未知指令');
}

const isMain = process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isMain) {
  try {
    const { ok, output } = await runCli(process.argv[2]);
    console.log(JSON.stringify(output, null, 2));
    if (!ok) process.exitCode = 1;
  } catch {
    console.error('用法：node scripts/selector/select.mjs <demo | run>（run 請從 stdin 提供有效 JSON）');
    process.exitCode = 1;
  }
}
