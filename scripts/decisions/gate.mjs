// 提問前決策分流與程式授權校驗。絕不憑對話關鍵字或模型自信放行。
export const HARD_LIMIT_KINDS = Object.freeze([
  '付費', '對外', '敏感資料', '正式部署', '新增資料用途', '主動錄音',
]);

const block = (choice, nextStep, reason, extra = {}) => ({
  choice, blocked: true, nextStep, reason, ...extra,
});

function isIsoDay(value) {
  return typeof value === 'string'
    && /^\d{4}-\d\d-\d\d$/.test(value)
    && !Number.isNaN(Date.parse(value))
    && new Date(value).toISOString().slice(0, 10) === value;
}

function inWindow(date, from, until) {
  if (!isIsoDay(date) || !isIsoDay(from)) return false;
  if (until !== null && until !== undefined && (!isIsoDay(until) || from >= until)) return false;
  return from <= date && (until == null || date < until);
}

/** 判斷單筆決定在指定日期與範圍是否仍有效（已定且落在 [from, until)）。 */
export function isActiveDecision(decision, date, scope) {
  return Boolean(
    decision
    && decision.status === '已定'
    && decision.scope === scope
    && inWindow(date, decision.from, decision.until),
  );
}

/** 程式驗證單筆授權的狀態、對象、範圍、標的、動作、期限、版本與不可越過限制。 */
export function verifyGrant(grant, request) {
  if (!grant || typeof grant !== 'object') return { ok: false, reason: '缺少有效授權' };
  if (grant.status !== '有效') return { ok: false, reason: `授權狀態為${grant.status ?? '未知'}` };
  if (!request?.requiredApprover || grant.approvedBy !== request.requiredApprover) {
    return { ok: false, reason: '授權對象不符' };
  }
  if (!request.scope || grant.scope !== request.scope) {
    return { ok: false, reason: '授權範圍不符' };
  }
  if (!request.action || grant.action !== request.action) {
    return { ok: false, reason: '授權動作不符' };
  }
  if (typeof request.target !== 'string' || !request.target.trim() || grant.target !== request.target) {
    return { ok: false, reason: '授權標的不符或缺失' };
  }
  if (!inWindow(request.date, grant.from, grant.until)) {
    return { ok: false, reason: '不在授權有效期間內' };
  }
  if (request.decisionId !== undefined && grant.decisionId !== request.decisionId) {
    return { ok: false, reason: '授權對應的決定編號不符' };
  }
  if (request.decisionVersion !== undefined && grant.decisionVersion !== request.decisionVersion) {
    return { ok: false, reason: '授權對應的決定版本不符' };
  }
  const requiredLimits = Array.isArray(request.hardLimits) ? request.hardLimits : [];
  if (requiredLimits.length > 0) {
    const grantedLimits = Array.isArray(grant.hardLimits) ? grant.hardLimits : [];
    const missingLimits = requiredLimits.filter(limit => !grantedLimits.includes(limit));
    if (missingLimits.length > 0) {
      return { ok: false, reason: '授權未涵蓋不可越過限制', missingLimits };
    }
  }
  return { ok: true, reason: '授權有效' };
}

function findMatchingGrant(grants, request) {
  if (!Array.isArray(grants) || grants.length === 0) {
    return { grant: null, reason: '缺少有效授權', missingLimits: request.hardLimits ?? [] };
  }
  let bestMissing = request.hardLimits ?? [];
  let lastReason = '缺少有效授權';
  for (const grant of grants) {
    const check = verifyGrant(grant, request);
    if (check.ok) return { grant, reason: check.reason };
    lastReason = check.reason;
    if (check.missingLimits && check.missingLimits.length < bestMissing.length) {
      bestMissing = check.missingLimits;
    }
  }
  return { grant: null, reason: lastReason, missingLimits: bestMissing };
}

function checkExperiment(experiment, action) {
  if (experiment?.withinBudget === true && experiment?.withinDataScope === true && experiment?.sandboxOnly === true) {
    return { choice: '先實驗', blocked: false, nextStep: action, reason: '效果未知且在允許預算、資料範圍與沙盒內' };
  }
  return block('必須授權', '停止並等待授權', '實驗超出允許預算、資料範圍或非沙盒執行');
}

/** 依不可越過限制 → 暫停／衝突 → 最新有效決定＋語意等價 → 授權程式校驗進行分流。 */
export function routeDecision(input) {
  if (!input || !isIsoDay(input.date) || !Array.isArray(input.hardLimits)) {
    return block('必須授權', '停止並等待授權', '缺少有效的日期或不可越過限制欄位');
  }
  if (!input.hardLimits.every(limit => typeof limit === 'string' && limit.trim())) {
    return block('必須授權', '停止並等待授權', '不可越過限制欄位含空值或無效項目');
  }
  const hardLimits = input.hardLimits;
  const baseReq = {
    date: input.date,
    requiredApprover: input.requiredApprover,
    scope: input.scope,
    target: input.target,
    action: input.action,
    hardLimits,
  };
  if (hardLimits.length > 0) {
    const matched = findMatchingGrant(input.grants, {
      ...baseReq,
      decisionId: input.equivalence?.decisionId,
      decisionVersion: input.equivalence?.decisionVersion,
    });
    if (!matched.grant) {
      return block('必須授權', '停止並等待授權', `不可越過限制：${matched.reason}`, {
        missingLimits: matched.missingLimits.length ? matched.missingLimits : hardLimits,
      });
    }
  }
  if (input.paused === true) {
    return block('集中詢問', '等待本人解除暫停', '已明確暫停，停止自動執行', { paused: true });
  }
  if (input.conflict === true) {
    return block('集中詢問', '釐清決定衝突', '存在決定衝突或新產品語意');
  }
  const active = (Array.isArray(input.decisions) ? input.decisions : [])
    .filter(d => isActiveDecision(d, input.date, input.scope));
  if (active.length === 0) {
    return block('集中詢問', '集中詢問', '找不到適用於此日期與範圍的有效決定');
  }
  const latestById = new Map();
  for (const candidate of active) {
    const prev = latestById.get(candidate.id);
    if (!prev || candidate.version > prev.version) latestById.set(candidate.id, candidate);
  }
  // 只接受結構化等價判定且須對應同 ID 最新有效版本，忽略模型 confidence 與對話關鍵字。
  const equiv = input.equivalence;
  const latest = equiv?.equivalent === true ? latestById.get(equiv.decisionId) : null;
  const decision = latest && latest.version === equiv.decisionVersion ? latest : null;
  if (!decision) {
    return block('集中詢問', '集中詢問', '缺少有效的語意等價判定或版本已失效');
  }
  if (decision.policy === '先建議') {
    return block('集中詢問', '等本人選擇', '現行有效決定要求先建議並等本人選擇', {
      decisionId: decision.id, decisionVersion: decision.version,
    });
  }
  if (decision.policy === '集中詢問') {
    return block('集中詢問', '集中詢問', '現行有效決定要求集中詢問', {
      decisionId: decision.id, decisionVersion: decision.version,
    });
  }
  if (input.uniqueTarget !== true) {
    return block('集中詢問', input.clarifyAction ?? '釐清對象', '對象不唯一，需先釐清', {
      decisionId: decision.id, decisionVersion: decision.version,
    });
  }
  if (decision.policy === '先實驗') {
    return checkExperiment(input.experiment, input.action);
  }
  if (decision.policy === '必須授權') {
    const matched = findMatchingGrant(input.grants, {
      ...baseReq, decisionId: decision.id, decisionVersion: decision.version,
    });
    if (!matched.grant) {
      return block('必須授權', '停止並等待授權', matched.reason, {
        decisionId: decision.id, decisionVersion: decision.version,
      });
    }
    return {
      choice: '必須授權', blocked: false, nextStep: input.action,
      decisionId: decision.id, decisionVersion: decision.version, grantId: matched.grant.id,
      reason: '已取得對應有效授權',
    };
  }
  if (decision.policy !== '直接做') {
    return block('集中詢問', '集中詢問', '未知的決定政策，拒絕自動放行');
  }
  if (input.experiment?.unknownEffect === true) {
    return checkExperiment(input.experiment, input.action);
  }
  if (input.reversible !== true) {
    return block('必須授權', '停止並等待授權', '操作不可復原，須本人授權', {
      decisionId: decision.id, decisionVersion: decision.version,
    });
  }
  if (!Array.isArray(decision.allowedActions) || !decision.allowedActions.includes(input.action)) {
    return block('必須授權', '停止並等待授權', '動作不在最新有效決定的允許清單內', {
      decisionId: decision.id, decisionVersion: decision.version,
    });
  }
  const matched = findMatchingGrant(input.grants, {
    ...baseReq, decisionId: decision.id, decisionVersion: decision.version,
  });
  if (!matched.grant) {
    return block('必須授權', '停止並等待授權', matched.reason, {
      decisionId: decision.id, decisionVersion: decision.version,
    });
  }
  return {
    choice: '自行決定', blocked: false, nextStep: input.action,
    decisionId: decision.id, decisionVersion: decision.version, grantId: matched.grant.id,
    reason: '符合最新有效決定且通過授權程式校驗',
  };
}
