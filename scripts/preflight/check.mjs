#!/usr/bin/env node
// 提案與派工前核對與重用檢查（票 #598）。
// 以純函式與小型合成快照驗證最新版、現有票、V0／V2 元件與開源重用順序，並輸出誤擋與攔錯統計。
// 用法：node scripts/preflight/check.mjs [demo | check | batch]（check／batch 從 stdin 讀 JSON）
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

export const REUSE_LADDER = [
  'use_v2',
  'direct_reuse',
  'port_with_tests',
  'local_modify',
  'borrow_design',
  'build_custom',
];

export const REQUIRED_REUSE_EVIDENCE = [
  'version',
  'license',
  'dependencies',
  'maintenanceCost',
  'businessBoundary',
];

const VALID_KINDS = new Set(['bug', 'feature', 'ui', 'approved_design']);
const OVERLAPPING_STATUSES = new Set(['open', 'in_progress', 'merged_pending_verify']);
const V0_REUSE_ACTIONS = new Set(['direct_reuse', 'port_with_tests', 'local_modify', 'borrow_design']);
const CODE_ADOPTION_ACTIONS = new Set(['direct_reuse', 'port_with_tests', 'local_modify']);
const LADDER_RANK = new Map(REUSE_LADDER.map((action, index) => [action, index]));

const nonEmpty = (value) => typeof value === 'string' && value.trim().length > 0;
const normalizeKey = (value) => (typeof value === 'string' ? value.trim().toLowerCase() : '');
const hasEvidenceValue = (value) =>
  nonEmpty(value) || (Array.isArray(value) && value.length > 0 && value.every(nonEmpty));
const isSingleTenant = (item) =>
  item?.tenantModel === 'single_tenant' || item?.supportsAccountIsolation === false;
const hasBoundaryBypass = (item) =>
  item?.bypassesAccountIsolation === true ||
  item?.bypassesNativeContract === true ||
  item?.bypassesSemanticJudgment === true;

function buildResult(id, overrides = {}) {
  return {
    id: nonEmpty(id) ? id : null,
    allowed: false,
    decision: 'reject',
    route: 'reject',
    reuseAction: null,
    linkToIssue: null,
    recommendedSource: null,
    skippedChecks: [],
    missingFields: [],
    violations: [],
    reasons: [],
    checkedAtVersion: null,
    ...overrides,
  };
}

function findMatchingIssue(proposal, state) {
  const issues = Array.isArray(state?.issues) ? state.issues : [];
  if (Number.isInteger(proposal.overlapsIssueId)) {
    const direct = issues.find((issue) => issue.id === proposal.overlapsIssueId);
    if (direct) return direct;
  }
  const area = normalizeKey(proposal.area);
  const topic = normalizeKey(proposal.topic);
  if (!area || !topic) return null;
  return (
    issues.find(
      (issue) => normalizeKey(issue.area) === area && normalizeKey(issue.topic) === topic,
    ) ?? null
  );
}

function checkIssueStatus(issue, id, checkedAtVersion) {
  if (!issue) return null;
  if (issue.status === 'fixed') {
    const fixedAt = nonEmpty(issue.fixedInVersion) ? `（${issue.fixedInVersion}）` : '';
    return buildResult(id, {
      allowed: false,
      decision: 'stop',
      route: 'stop',
      linkToIssue: issue.id,
      violations: ['ALREADY_FIXED'],
      reasons: [`票 #${issue.id} 已修復${fixedAt}，停止重開或重複派工`],
      checkedAtVersion,
    });
  }
  if (OVERLAPPING_STATUSES.has(issue.status)) {
    return buildResult(id, {
      allowed: false,
      decision: 'link_existing',
      route: 'link_existing',
      linkToIssue: issue.id,
      violations: ['OVERLAPPING_ISSUE'],
      reasons: [`與現有票 #${issue.id}（${issue.status}）重疊，請連回原票`],
      checkedAtVersion,
    });
  }
  return null;
}

function checkBugEvidence(proposal, state) {
  const evidence = proposal.evidence ?? {};
  const missingFields = [];
  const violations = [];
  const reasons = [];

  if (!nonEmpty(state?.latestVersion)) {
    missingFields.push('state.latestVersion');
  }

  if (!nonEmpty(evidence.version)) {
    missingFields.push('version');
  } else if (nonEmpty(state?.latestVersion) && evidence.version.trim() !== state.latestVersion.trim()) {
    violations.push('STALE_VERSION');
    reasons.push(`回報版本 ${evidence.version} 不是最新版 ${state.latestVersion}，請先於最新版重測`);
  }

  const hasReproCount = Number.isInteger(evidence.reproCount) && evidence.reproCount >= 0;
  const hasTotalRuns = Number.isInteger(evidence.totalRuns) && evidence.totalRuns > 0;
  if (!hasReproCount) missingFields.push('reproCount');
  if (!hasTotalRuns) missingFields.push('totalRuns');
  if (hasReproCount && hasTotalRuns && evidence.reproCount > evidence.totalRuns) {
    missingFields.push('reproCount<=totalRuns');
    reasons.push(`重現次數 ${evidence.reproCount} 不可大於總測試次數 ${evidence.totalRuns}`);
  }

  if (!nonEmpty(evidence.rootCause)) missingFields.push('rootCause');

  if (missingFields.length > 0) {
    violations.push('MISSING_BUG_EVIDENCE');
    reasons.push(`修錯缺少必要證據：${missingFields.join('、')}`);
  }

  if (violations.length > 0) {
    return buildResult(proposal.id, {
      allowed: false,
      decision: 'reject',
      route: 'reject',
      missingFields,
      violations,
      reasons,
      checkedAtVersion: state?.latestVersion ?? null,
    });
  }

  if (evidence.reproCount === 0) {
    return buildResult(proposal.id, {
      allowed: false,
      decision: 'stop',
      route: 'stop',
      violations: ['NOT_REPRODUCIBLE'],
      reasons: [`最新版 ${evidence.version} 重現次數 0/${evidence.totalRuns}，停止派工`],
      checkedAtVersion: state?.latestVersion ?? null,
    });
  }

  return null;
}

function checkUiWork(proposal, state, checkedAtVersion) {
  const ui = proposal.ui;
  if (!ui || typeof ui !== 'object') {
    return buildResult(proposal.id, {
      violations: ['INVALID_INPUT'],
      reasons: ['畫面工作缺少 ui 檢查欄位'],
      checkedAtVersion,
    });
  }

  if (ui.minorEdit === true) {
    if (ui.newComponent === true || !nonEmpty(ui.minorEditReason)) {
      return buildResult(proposal.id, {
        violations: ['INVALID_UI_EXCEPTION'],
        reasons: ['畫面小改例外必須附簡短理由，且不得用於新增元件'],
        checkedAtVersion,
      });
    }
    return buildResult(proposal.id, {
      allowed: true,
      decision: 'allow',
      route: 'reuse_exception',
      skippedChecks: ['mock_ui_loop'],
      reasons: [`畫面小改走既有例外：${ui.minorEditReason.trim()}`],
      checkedAtVersion,
    });
  }

  const componentType = normalizeKey(ui.componentType);
  if (!componentType) {
    return buildResult(proposal.id, {
      missingFields: ['ui.componentType'],
      violations: ['INVALID_INPUT'],
      reasons: ['畫面工作必須提供 componentType'],
      checkedAtVersion,
    });
  }

  const v2Components = Array.isArray(state?.v2Components) ? state.v2Components : [];
  const v0Components = Array.isArray(state?.v0Components) ? state.v0Components : [];
  const v2Matches = v2Components.filter((item) => normalizeKey(item.componentType) === componentType);
  if (v2Matches.length > 0) {
    const selectedV2 = nonEmpty(ui.selectedSource)
      ? v2Matches.find((item) => item.id === ui.selectedSource)
      : v2Matches[0];
    if (ui.plannedAction === 'use_v2' && selectedV2) {
      return buildResult(proposal.id, {
        allowed: true,
        decision: 'allow',
        route: 'reuse_existing',
        reuseAction: 'use_v2',
        recommendedSource: selectedV2.id,
        reasons: [`沿用既有 V2 元件 ${selectedV2.id}`],
        checkedAtVersion,
      });
    }
    const recommended = selectedV2 ?? v2Matches[0];
    return buildResult(proposal.id, {
      allowed: false,
      decision: 'reject',
      route: 'reuse_existing',
      recommendedSource: recommended.id,
      violations: ['REINVENT_EXISTING_UI'],
      reasons: [`V2 已有同類元件 ${recommended.id}，應直接沿用而非重造或另畫示意稿`],
      checkedAtVersion,
    });
  }

  const v0Matches = v0Components.filter((item) => normalizeKey(item.componentType) === componentType);
  if (v0Matches.length > 0) {
    const selectedV0 = nonEmpty(ui.selectedSource)
      ? v0Matches.find((item) => item.id === ui.selectedSource)
      : v0Matches[0];
    if (V0_REUSE_ACTIONS.has(ui.plannedAction) && selectedV0) {
      if (hasBoundaryBypass(selectedV0)) {
        return buildResult(proposal.id, {
          allowed: false,
          decision: 'reject',
          route: 'reject',
          recommendedSource: selectedV0.id,
          violations: ['BOUNDARY_BYPASS'],
          reasons: [`V0 元件 ${selectedV0.id} 會繞過帳號隔離、原生端契約或語意判斷原則`],
          checkedAtVersion,
        });
      }
      if (CODE_ADOPTION_ACTIONS.has(ui.plannedAction) && isSingleTenant(selectedV0)) {
        return buildResult(proposal.id, {
          allowed: false,
          decision: 'reject',
          route: 'reject',
          recommendedSource: selectedV0.id,
          violations: ['SINGLE_TENANT_CONFLICT'],
          reasons: [`V0 元件 ${selectedV0.id} 要求單租戶，不可直接移植或修改沿用，只能借設計或自製`],
          checkedAtVersion,
        });
      }
      return buildResult(proposal.id, {
        allowed: true,
        decision: 'allow',
        route: 'reuse_existing',
        reuseAction: ui.plannedAction,
        recommendedSource: selectedV0.id,
        reasons: [`沿用 V0 同類元件 ${selectedV0.id}（${ui.plannedAction}）`],
        checkedAtVersion,
      });
    }
    const recommended = selectedV0 ?? v0Matches[0];
    return buildResult(proposal.id, {
      allowed: false,
      decision: 'reject',
      route: 'reuse_existing',
      recommendedSource: recommended.id,
      violations: ['REINVENT_EXISTING_UI'],
      reasons: [`V0 已有同類元件 ${recommended.id}，應先沿用或移植而非直接重畫或自製`],
      checkedAtVersion,
    });
  }

  if (ui.plannedAction === 'mock_ui') {
    return buildResult(proposal.id, {
      allowed: true,
      decision: 'allow',
      route: 'mock_ui',
      reasons: [`V2 與 V0 皆無 ${ui.componentType}，進入示意稿流程`],
      checkedAtVersion,
    });
  }

  return buildResult(proposal.id, {
    allowed: false,
    decision: 'design_first',
    route: 'mock_ui',
    violations: ['MISSING_MOCK_UI'],
    reasons: [`V2 與 V0 皆無 ${ui.componentType}，應先進示意稿再實作`],
    checkedAtVersion,
  });
}

function missingReuseEvidence(candidate, proposalEvidence) {
  const merged = { ...(candidate ?? {}), ...(proposalEvidence ?? {}) };
  return REQUIRED_REUSE_EVIDENCE.filter((field) => !hasEvidenceValue(merged[field]));
}

function isViableCandidate(candidate) {
  return (
    candidate?.verified === true &&
    !isSingleTenant(candidate) &&
    !hasBoundaryBypass(candidate) &&
    LADDER_RANK.has(candidate.recommendedAction)
  );
}

function checkReuse(proposal, state, checkedAtVersion) {
  const reuse = proposal.reuse;
  if (!reuse || typeof reuse !== 'object') {
    return buildResult(proposal.id, {
      violations: ['INVALID_INPUT'],
      reasons: ['重用檢查欄位 reuse 格式錯誤'],
      checkedAtVersion,
    });
  }

  if (hasBoundaryBypass(reuse)) {
    return buildResult(proposal.id, {
      violations: ['BOUNDARY_BYPASS'],
      reasons: ['不得為移植或重用繞過帳號隔離、原生端契約或語意判斷原則'],
      checkedAtVersion,
    });
  }

  const capability = normalizeKey(reuse.capability);
  if (!capability || !LADDER_RANK.has(reuse.plannedAction)) {
    return buildResult(proposal.id, {
      missingFields: [
        ...(!capability ? ['reuse.capability'] : []),
        ...(!LADDER_RANK.has(reuse.plannedAction) ? ['reuse.plannedAction'] : []),
      ],
      violations: ['INVALID_INPUT'],
      reasons: ['重用檢查須提供有效 capability 與符合順序的 plannedAction'],
      checkedAtVersion,
    });
  }

  if (reuse.checkedV2 !== true || reuse.checkedIssues !== true || reuse.checkedCandidates !== true) {
    const unchecked = [
      ...(reuse.checkedV2 !== true ? ['checkedV2'] : []),
      ...(reuse.checkedIssues !== true ? ['checkedIssues'] : []),
      ...(reuse.checkedCandidates !== true ? ['checkedCandidates'] : []),
    ];
    return buildResult(proposal.id, {
      missingFields: unchecked,
      violations: ['UNCHECKED_REUSE'],
      reasons: [`尚未完成重用核對：${unchecked.join('、')}`],
      checkedAtVersion,
    });
  }

  const v2Caps = Array.isArray(state?.v2Capabilities) ? state.v2Capabilities : [];
  const v2CapMatches = v2Caps.filter((item) => normalizeKey(item.capability) === capability);
  if (v2CapMatches.length > 0) {
    const selectedCap = nonEmpty(reuse.selectedCandidateId)
      ? v2CapMatches.find((item) => item.id === reuse.selectedCandidateId)
      : v2CapMatches[0];
    if (reuse.plannedAction === 'use_v2' && selectedCap) {
      return buildResult(proposal.id, {
        allowed: true,
        decision: 'allow',
        route: 'reuse_existing',
        reuseAction: 'use_v2',
        recommendedSource: selectedCap.id,
        reasons: [`V2 已有同功能 ${selectedCap.id}，直接沿用`],
        checkedAtVersion,
      });
    }
    const recommended = selectedCap ?? v2CapMatches[0];
    return buildResult(proposal.id, {
      allowed: false,
      decision: 'stop',
      route: 'reuse_existing',
      recommendedSource: recommended.id,
      violations: ['ALREADY_IN_V2'],
      reasons: [`V2 已有同功能 ${recommended.id}，停止重造或另引外部候選`],
      checkedAtVersion,
    });
  }

  if (reuse.plannedAction === 'use_v2') {
    return buildResult(proposal.id, {
      violations: ['INVALID_INPUT'],
      reasons: [`V2 找不到對應能力 ${reuse.capability}，無法選擇 use_v2`],
      checkedAtVersion,
    });
  }

  const candidates = (Array.isArray(state?.reuseCandidates) ? state.reuseCandidates : [])
    .filter((item) => normalizeKey(item.capability) === capability);
  const plannedRank = LADDER_RANK.get(reuse.plannedAction);
  const rejectionReasons = reuse.rejectionReasons && typeof reuse.rejectionReasons === 'object'
    ? reuse.rejectionReasons
    : {};

  if (CODE_ADOPTION_ACTIONS.has(reuse.plannedAction)) {
    const chosen = candidates.find((item) => item.id === reuse.selectedCandidateId);
    if (!chosen) {
      return buildResult(proposal.id, {
        missingFields: ['reuse.selectedCandidateId'],
        violations: ['UNSUPPORTED_PORT_CLAIM'],
        reasons: ['宣稱可直接沿用或移植，但找不到對應的已登錄候選依據'],
        checkedAtVersion,
      });
    }
    if (hasBoundaryBypass(chosen)) {
      return buildResult(proposal.id, {
        recommendedSource: chosen.id,
        violations: ['BOUNDARY_BYPASS'],
        reasons: [`候選 ${chosen.id} 會繞過帳號隔離、原生端契約或語意判斷原則`],
        checkedAtVersion,
      });
    }
    if (isSingleTenant(chosen)) {
      return buildResult(proposal.id, {
        recommendedSource: chosen.id,
        violations: ['SINGLE_TENANT_CONFLICT'],
        reasons: [`候選 ${chosen.id} 看似相同但要求單租戶，不可直接沿用、移植或局部修改`],
        checkedAtVersion,
      });
    }
    const missing = missingReuseEvidence(chosen, reuse.evidence);
    if (chosen.verified !== true || missing.length > 0) {
      return buildResult(proposal.id, {
        recommendedSource: chosen.id,
        missingFields: missing,
        violations: ['UNSUPPORTED_PORT_CLAIM'],
        reasons: [`候選 ${chosen.id} 缺少完整移植依據${missing.length ? `：${missing.join('、')}` : '（尚未驗證）'}`],
        checkedAtVersion,
      });
    }
    if (
      nonEmpty(reuse.evidence?.version) &&
      nonEmpty(chosen.version) &&
      reuse.evidence.version.trim() !== chosen.version.trim()
    ) {
      return buildResult(proposal.id, {
        recommendedSource: chosen.id,
        missingFields: ['reuse.evidence.version'],
        violations: ['UNSUPPORTED_PORT_CLAIM'],
        reasons: [`提案版本 ${reuse.evidence.version} 與已核對候選 ${chosen.id} 版本 ${chosen.version} 不符，不可沿用舊驗證結果`],
        checkedAtVersion,
      });
    }
    if (LADDER_RANK.has(chosen.recommendedAction)) {
      const chosenRank = LADDER_RANK.get(chosen.recommendedAction);
      if (plannedRank < chosenRank) {
        return buildResult(proposal.id, {
          recommendedSource: chosen.id,
          violations: ['UNSUPPORTED_PORT_CLAIM'],
          reasons: [`候選 ${chosen.id} 僅驗證為 ${chosen.recommendedAction}，不可改稱可直接執行 ${reuse.plannedAction}`],
          checkedAtVersion,
        });
      }
      if (plannedRank > chosenRank && !nonEmpty(rejectionReasons[chosen.id])) {
        return buildResult(proposal.id, {
          recommendedSource: chosen.id,
          missingFields: [`reuse.rejectionReasons.${chosen.id}`],
          violations: ['REINVENT_AVAILABLE'],
          reasons: [`候選 ${chosen.id} 已可 ${chosen.recommendedAction}，改用 ${reuse.plannedAction} 須記明原因`],
          checkedAtVersion,
        });
      }
    }
    if (reuse.plannedAction === 'port_with_tests' && reuse.includeTests !== true) {
      return buildResult(proposal.id, {
        recommendedSource: chosen.id,
        missingFields: ['reuse.includeTests'],
        violations: ['MISSING_PORT_TESTS'],
        reasons: [`移植候選 ${chosen.id} 必須連測試一起搬`],
        checkedAtVersion,
      });
    }
    const better = candidates
      .filter((item) => item.id !== chosen.id && isViableCandidate(item) && LADDER_RANK.get(item.recommendedAction) < plannedRank)
      .find((item) => !nonEmpty(rejectionReasons[item.id]));
    if (better) {
      return buildResult(proposal.id, {
        recommendedSource: better.id,
        violations: ['REINVENT_AVAILABLE'],
        reasons: [`另有較優先的可用候選 ${better.id}（${better.recommendedAction}），未記明放棄原因`],
        checkedAtVersion,
      });
    }
    return buildResult(proposal.id, {
      allowed: true,
      decision: 'allow',
      route: 'reuse_existing',
      reuseAction: reuse.plannedAction,
      recommendedSource: chosen.id,
      reasons: [`已核對版本、授權、相依、維護成本與業務邊界，採用 ${chosen.id}（${reuse.plannedAction}）`],
      checkedAtVersion,
    });
  }

  // borrow_design / build_custom：須確認較優先候選都已交代不能用的理由。
  const ignoredViable = candidates
    .filter((item) => isViableCandidate(item) && LADDER_RANK.get(item.recommendedAction) < plannedRank)
    .find((item) => !nonEmpty(rejectionReasons[item.id]));
  if (ignoredViable) {
    return buildResult(proposal.id, {
      recommendedSource: ignoredViable.id,
      violations: ['REINVENT_AVAILABLE'],
      reasons: [`已有可用候選 ${ignoredViable.id}（${ignoredViable.recommendedAction}），不可未交代理由直接重造或僅借設計`],
      checkedAtVersion,
    });
  }

  const unaccounted = candidates.find((item) => !nonEmpty(rejectionReasons[item.id]));
  if (unaccounted) {
    return buildResult(proposal.id, {
      recommendedSource: unaccounted.id,
      missingFields: [`reuse.rejectionReasons.${unaccounted.id}`],
      violations: ['UNCHECKED_REUSE'],
      reasons: [`候選 ${unaccounted.id} 尚未記明不採用原因`],
      checkedAtVersion,
    });
  }

  return buildResult(proposal.id, {
    allowed: true,
    decision: 'allow',
    route: 'proceed',
    reuseAction: reuse.plannedAction,
    reasons: [candidates.length === 0 ? '確無可用候選，允許自製或借設計' : `已排除不適用候選，允許 ${reuse.plannedAction}`],
    checkedAtVersion,
  });
}

/**
 * 核對單筆提案或派工請求是否符合最新版、現有票、UI 重用與軟體重用邊界。
 * @param {object} proposal 提案或派工輸入
 * @param {object} state 快照（最新版、現有票、V2 能力、V2／V0 元件與重用候選）
 */
export function checkPreflight(proposal, state = {}) {
  const checkedAtVersion = nonEmpty(state?.latestVersion) ? state.latestVersion : null;
  if (!proposal || typeof proposal !== 'object' || !nonEmpty(proposal.id) || !VALID_KINDS.has(proposal.kind)) {
    return buildResult(proposal?.id, {
      violations: ['INVALID_INPUT'],
      reasons: ['提案缺少有效 id 或 kind'],
      checkedAtVersion,
    });
  }

  if (hasBoundaryBypass(proposal)) {
    return buildResult(proposal.id, {
      violations: ['BOUNDARY_BYPASS'],
      reasons: ['不得繞過帳號隔離、原生端契約或語意判斷原則'],
      checkedAtVersion,
    });
  }

  const issueHit = checkIssueStatus(findMatchingIssue(proposal, state), proposal.id, checkedAtVersion);
  if (issueHit) return issueHit;

  if (proposal.kind === 'approved_design') {
    if (!nonEmpty(proposal.approvedDesignRef)) {
      return buildResult(proposal.id, {
        violations: ['INVALID_INPUT'],
        reasons: ['已核准設計必須提供 approvedDesignRef'],
        checkedAtVersion,
      });
    }
    const skippedChecks = ['ui_component_lookup', 'bug_repro'];
    const baseReason = `已核准設計（${proposal.approvedDesignRef}），跳過無關前置流程`;
    if (proposal.reuse !== undefined) {
      const reuseResult = checkReuse(proposal, state, checkedAtVersion);
      if (!reuseResult.allowed) return reuseResult;
      return {
        ...reuseResult,
        skippedChecks: [...new Set([...skippedChecks, ...reuseResult.skippedChecks])],
        reasons: [baseReason, ...reuseResult.reasons],
      };
    }
    return buildResult(proposal.id, {
      allowed: true,
      decision: 'allow',
      route: 'proceed',
      skippedChecks,
      reasons: [baseReason],
      checkedAtVersion,
    });
  }

  if (proposal.kind === 'bug') {
    const bugFailure = checkBugEvidence(proposal, state);
    if (bugFailure) return bugFailure;
  }

  let uiResult = null;
  if (proposal.kind === 'ui' || proposal.ui !== undefined) {
    uiResult = checkUiWork(proposal, state, checkedAtVersion);
    if (!uiResult.allowed) return uiResult;
  }

  if (proposal.reuse !== undefined) {
    const reuseResult = checkReuse(proposal, state, checkedAtVersion);
    if (!reuseResult.allowed || !uiResult) return reuseResult;
    const keepUiRoute = uiResult.route !== 'proceed';
    return {
      ...reuseResult,
      route: keepUiRoute ? uiResult.route : reuseResult.route,
      recommendedSource: keepUiRoute && uiResult.recommendedSource !== null
        ? uiResult.recommendedSource
        : reuseResult.recommendedSource,
      skippedChecks: [...new Set([...uiResult.skippedChecks, ...reuseResult.skippedChecks])],
      reasons: [...uiResult.reasons, ...reuseResult.reasons],
    };
  }

  if (uiResult) return uiResult;

  return buildResult(proposal.id, {
    allowed: true,
    decision: 'allow',
    route: 'proceed',
    reasons: ['通過前置核對'],
    checkedAtVersion,
  });
}

function emptyBucket() {
  return {
    total: 0,
    expectedAllow: 0,
    expectedBlock: 0,
    truePass: 0,
    falseBlock: 0,
    caughtError: 0,
    missedError: 0,
  };
}

function finalizeRates(bucket) {
  return {
    ...bucket,
    falseBlockRate: bucket.expectedAllow > 0 ? Number((bucket.falseBlock / bucket.expectedAllow).toPrecision(12)) : null,
    catchRate: bucket.expectedBlock > 0 ? Number((bucket.caughtError / bucket.expectedBlock).toPrecision(12)) : null,
  };
}

/**
 * 計算誤擋（falseBlock）、攔錯（caughtError）、漏攔（missedError）與違規命中統計，供 #621 衡量。
 * @param {Array<{id: string, category?: string, expectedAllowed: boolean, expectedViolations?: string[]}>} cases 標註案例
 * @param {Array<{id: string, allowed: boolean, violations?: string[]}>} results 實際檢核結果
 */
export function measureStats(cases, results) {
  if (!Array.isArray(cases) || !Array.isArray(results)) {
    throw new RangeError('cases 與 results 必須是陣列');
  }
  const caseById = new Map();
  for (const item of cases) {
    if (!nonEmpty(item?.id) || typeof item.expectedAllowed !== 'boolean' || caseById.has(item.id)) {
      throw new RangeError(`案例無效或重複：${String(item?.id)}`);
    }
    caseById.set(item.id, item);
  }
  const resultById = new Map();
  for (const result of results) {
    if (!nonEmpty(result?.id) || typeof result.allowed !== 'boolean' || resultById.has(result.id)) {
      throw new RangeError(`結果無效或重複：${String(result?.id)}`);
    }
    resultById.set(result.id, result);
  }
  if (caseById.size !== resultById.size) {
    throw new RangeError('案例與結果數量不一致');
  }

  const totalBucket = emptyBucket();
  const byCategoryRaw = new Map();
  const byViolation = {};
  const details = [];
  let exactRuleMatch = 0;

  for (const item of cases) {
    const result = resultById.get(item.id);
    if (!result) throw new RangeError(`缺少結果：${item.id}`);

    const category = nonEmpty(item.category) ? item.category : 'uncategorized';
    if (!byCategoryRaw.has(category)) byCategoryRaw.set(category, emptyBucket());
    const catBucket = byCategoryRaw.get(category);

    const expectedViolations = Array.isArray(item.expectedViolations) ? item.expectedViolations : [];
    const actualViolations = Array.isArray(result.violations) ? result.violations : [];

    let outcome;
    totalBucket.total += 1;
    catBucket.total += 1;
    if (item.expectedAllowed) {
      totalBucket.expectedAllow += 1;
      catBucket.expectedAllow += 1;
      if (result.allowed) {
        totalBucket.truePass += 1;
        catBucket.truePass += 1;
        outcome = 'true_pass';
      } else {
        totalBucket.falseBlock += 1;
        catBucket.falseBlock += 1;
        outcome = 'false_block';
      }
    } else {
      totalBucket.expectedBlock += 1;
      catBucket.expectedBlock += 1;
      if (result.allowed) {
        totalBucket.missedError += 1;
        catBucket.missedError += 1;
        outcome = 'missed_error';
      } else {
        totalBucket.caughtError += 1;
        catBucket.caughtError += 1;
        outcome = 'caught_error';
        if (expectedViolations.length > 0 && expectedViolations.every((code) => actualViolations.includes(code))) {
          exactRuleMatch += 1;
        }
      }
    }

    for (const code of expectedViolations) {
      byViolation[code] ??= { expected: 0, caught: 0, extra: 0 };
      byViolation[code].expected += 1;
      if (actualViolations.includes(code)) byViolation[code].caught += 1;
    }
    for (const code of actualViolations) {
      if (!expectedViolations.includes(code)) {
        byViolation[code] ??= { expected: 0, caught: 0, extra: 0 };
        byViolation[code].extra += 1;
      }
    }

    details.push({
      id: item.id,
      category,
      expectedAllowed: item.expectedAllowed,
      actualAllowed: result.allowed,
      outcome,
      expectedViolations,
      actualViolations,
    });
  }

  const byCategory = {};
  for (const [name, bucket] of [...byCategoryRaw.entries()].sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0))) {
    byCategory[name] = finalizeRates(bucket);
  }

  return {
    ...finalizeRates(totalBucket),
    exactRuleMatch,
    byCategory,
    byViolation,
    details,
  };
}

function runBatch(cases, state) {
  if (!Array.isArray(cases)) throw new RangeError('cases 必須是陣列');
  const results = cases.map((item) => checkPreflight(item?.proposal ?? item, state));
  const labeled = cases.every((item) => typeof item?.expectedAllowed === 'boolean');
  const stats = labeled ? measureStats(cases, results) : null;
  const ok = stats
    ? stats.falseBlock === 0 && stats.missedError === 0
    : results.every((result) => result.allowed);
  return { ok, output: { results, stats } };
}

async function runCli(command) {
  if (command === 'demo') {
    const { demoCases, demoState } = await import('./fixtures.mjs');
    const { ok, output } = runBatch(demoCases, demoState);
    return { ok, output: { 資料: '虛構小型案例', ...output } };
  }
  if (command === 'check') {
    const input = JSON.parse(readFileSync(0, 'utf8'));
    const result = checkPreflight(input?.proposal, input?.state);
    return { ok: result.allowed, output: result };
  }
  if (command === 'batch') {
    const input = JSON.parse(readFileSync(0, 'utf8'));
    return runBatch(input?.cases, input?.state);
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
    console.error('用法：demo | check | batch（check／batch 請從 stdin 提供有效 JSON）');
    process.exitCode = 1;
  }
}
