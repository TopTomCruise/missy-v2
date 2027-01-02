// #622 九階段順序（2027-01-02 最新順序）與 #639 CRM 專用重用核對（沿用 #598 checkPreflight）。
import { checkPreflight } from '../preflight/check.mjs';

export const STAGE_ORDER = Object.freeze([
  Object.freeze({
    id: 'stage-1-factory',
    order: 1,
    title: '開發工廠',
    tickets: Object.freeze([618, 619, 620, 621, 598, 599, 584, 585, 586, 587, 499]),
  }),
  Object.freeze({
    id: 'stage-2-inventory',
    order: 2,
    title: '先盤點',
    tickets: Object.freeze([640, 639]),
  }),
  Object.freeze({
    id: 'stage-3-refactor',
    order: 3,
    title: '前後端重構',
    tickets: Object.freeze([597, 644, 641, 642, 643, 623, 624, 625, 633, 588]),
  }),
  Object.freeze({
    id: 'stage-4-port-tools',
    order: 4,
    title: '移植與補工具',
    tickets: Object.freeze([645]),
  }),
  Object.freeze({
    id: 'stage-5-agent-collab',
    order: 5,
    title: 'Agent 執行與人機協作',
    tickets: Object.freeze([378, 381, 382, 383, 482, 589, 590, 591, 592, 593, 594, 595, 596]),
  }),
  Object.freeze({
    id: 'stage-6-persona-memory',
    order: 6,
    title: '人格、偏好與輕量記憶',
    tickets: Object.freeze([626, 494, 377, 460, 627, 497, 634, 635, 636]),
  }),
  Object.freeze({
    id: 'stage-7-sales-skills',
    order: 7,
    title: '業務經驗與技能',
    tickets: Object.freeze([531, 532, 533, 534, 628, 637, 629, 638]),
  }),
  Object.freeze({
    id: 'stage-8-connectors',
    order: 8,
    title: '連接器與自主工作',
    tickets: Object.freeze([630, 631, 632, 544, 501, 454]),
  }),
  Object.freeze({
    id: 'stage-9-sales-platforms',
    order: 9,
    title: '業務九大階段與雙平台',
    tickets: Object.freeze([502]),
  }),
]);

export const STAGE_INDEX = new Map(STAGE_ORDER.map((s) => [s.id, s]));

export const PROVEN_NEED_TICKETS = Object.freeze(new Set([641, 642, 643, 644]));
export const JOURNEY_GATED_TICKETS = Object.freeze(new Set([645]));

const TICKET_STAGE_POS = new Map();
for (const stage of STAGE_ORDER) {
  stage.tickets.forEach((ticketId, idx) => {
    TICKET_STAGE_POS.set(ticketId, { stageId: stage.id, stageOrder: stage.order, withinOrder: idx });
  });
}

export function resolveStageInfo(stageId, stages = STAGE_ORDER) {
  const list = Array.isArray(stages) && stages.length > 0 ? stages : STAGE_ORDER;
  const match = list.find((s) => s.id === stageId);
  return match ?? null;
}

export function comparePlanOrder(a, b) {
  const orderA = Number.isInteger(a.stageOrder) ? a.stageOrder : Number.MAX_SAFE_INTEGER;
  const orderB = Number.isInteger(b.stageOrder) ? b.stageOrder : Number.MAX_SAFE_INTEGER;
  if (orderA !== orderB) return orderA - orderB;

  const hintA = Number.isInteger(a.priorityRank)
    ? a.priorityRank
    : (TICKET_STAGE_POS.get(a.id)?.stageId === a.stageId ? TICKET_STAGE_POS.get(a.id).withinOrder : 1000);
  const hintB = Number.isInteger(b.priorityRank)
    ? b.priorityRank
    : (TICKET_STAGE_POS.get(b.id)?.stageId === b.stageId ? TICKET_STAGE_POS.get(b.id).withinOrder : 1000);
  if (hintA !== hintB) return hintA - hintB;

  return a.id - b.id;
}

const nonEmpty = (value) => typeof value === 'string' && value.trim().length > 0;

/**
 * #639 僅對 CRM 候選適用；非 CRM 候選標記不適用且不擋派工。
 * 若 CRM 候選缺乏最新版證據或未過 checkPreflight，列出待查項目，不直接判定可搬。
 */
export function evaluateCrm639(record, liveState, preflightState) {
  const isCrm = record.isCrmCandidate === true || record.id === 639;
  const references639 = record.crmEvaluationRef === 639 || isCrm;
  if (!references639) return null;

  if (!isCrm) {
    return {
      ticketId: record.id,
      applicable: false,
      portable: null,
      checksToVerify: [],
      violations: [],
      reason: '#639 僅對 CRM 候選適用，此票不適用且不阻擋',
    };
  }

  const checksToVerify = [];
  const violations = [];
  const reasons = [];

  if (record.hasConcreteCrmGap !== true) {
    checksToVerify.push('concreteCrmGap');
    violations.push('crm_639_no_gap');
    reasons.push('尚未證實 CRM 存在具體缺口，#639 不得啟動或判定可搬');
  }

  const latestVersion = nonEmpty(liveState?.latestVersion) ? liveState.latestVersion.trim() : null;
  const evidenceVersion = nonEmpty(record.reuseEvidence?.evidence?.version)
    ? record.reuseEvidence.evidence.version.trim()
    : (nonEmpty(record.evidenceVersion) ? record.evidenceVersion.trim() : null);

  if (!latestVersion) {
    checksToVerify.push('state.latestVersion');
    reasons.push('缺少即時最新版號，無法確認是否已對最新版驗證');
  } else if (!evidenceVersion) {
    checksToVerify.push('latestVersionEvidence');
    reasons.push(`缺少最新版（${latestVersion}）驗證證據`);
  } else if (evidenceVersion !== latestVersion) {
    checksToVerify.push(`reverifyAt:${latestVersion}`);
    reasons.push(`現有證據版本（${evidenceVersion}）落後於最新版（${latestVersion}）`);
  }

  if (!record.reuseEvidence || typeof record.reuseEvidence !== 'object') {
    checksToVerify.push('reuse.capability', 'reuse.plannedAction', 'reuse.checkedV2', 'reuse.checkedIssues', 'reuse.checkedCandidates');
    violations.push('crm_639_evidence_missing');
    reasons.push('缺少重用核對資料，不可直接判定可搬');
  } else {
    const stateForCheck = {
      ...(preflightState ?? {}),
      latestVersion: latestVersion ?? preflightState?.latestVersion,
    };
    const result = checkPreflight({
      id: `ticket-${record.id}`,
      kind: 'feature',
      area: 'crm',
      topic: record.reuseEvidence.capability ?? `ticket-${record.id}`,
      reuse: record.reuseEvidence,
    }, stateForCheck);
    if (!result.allowed) {
      violations.push('crm_639_evidence_missing', ...result.violations);
      for (const field of result.missingFields) checksToVerify.push(field);
      reasons.push(...result.reasons);
    }
  }

  const dedupChecks = [...new Set(checksToVerify)];
  const dedupViolations = [...new Set(violations)];
  const hasMissing = dedupChecks.length > 0 || dedupViolations.length > 0;
  if (hasMissing && !dedupViolations.includes('crm_639_no_gap') && !dedupViolations.includes('crm_639_evidence_missing')) {
    dedupViolations.unshift('crm_639_evidence_missing');
  }

  return {
    ticketId: record.id,
    applicable: true,
    portable: !hasMissing,
    checksToVerify: dedupChecks,
    violations: dedupViolations,
    reason: hasMissing
      ? `CRM 候選尚缺證據，不判定可搬：${reasons.join('；')}`
      : `CRM 候選已具備最新版（${latestVersion}）與 #598 重用核對證據`,
  };
}
