// 待答決策佇列：同範圍去重、答覆傳播、無回覆不批准。
function requireText(value, label) {
  if (typeof value !== 'string' || !value.trim()) throw new RangeError(`缺少${label}`);
  return value.trim();
}

const slotKey = (scope, decisionKey) => `${scope}\u0000${decisionKey}`;

export function createPendingQueue() {
  const items = new Map();
  let nextId = 1;

  function enqueue(entry) {
    const decisionKey = requireText(entry?.decisionKey, '決策識別');
    const scope = requireText(entry?.scope, '適用範圍');
    const ticketId = requireText(entry?.ticketId, '票號');
    const suggestion = requireText(entry?.suggestion, '建議');
    const evidence = requireText(entry?.evidence, '證據');
    const impact = requireText(entry?.impact, '影響');
    if (!Array.isArray(entry?.continuableWork)) throw new RangeError('缺少可繼續工作清單');
    const continuableWork = entry.continuableWork.filter(w => typeof w === 'string' && w.trim());

    const key = slotKey(scope, decisionKey);
    const existing = items.get(key);
    if (existing && existing.status === '待回覆') {
      if (!existing.ticketIds.includes(ticketId)) existing.ticketIds.push(ticketId);
      for (const work of continuableWork) {
        if (!existing.continuableWork.includes(work)) existing.continuableWork.push(work);
      }
      return structuredClone(existing);
    }
    const item = {
      id: `pending-${nextId++}`,
      decisionKey,
      scope,
      status: '待回覆',
      version: entry.decisionVersion ?? 1,
      suggestion,
      evidence,
      impact,
      continuableWork: [...new Set(continuableWork)],
      ticketIds: [ticketId],
      grant: null,
    };
    items.set(key, item);
    return structuredClone(item);
  }

  function answer(reply) {
    if (!reply || reply.status !== '已回覆') return { applied: false, propagatedTickets: [] };
    const key = slotKey(reply.scope, reply.decisionKey);
    const item = items.get(key);
    if (!item || item.status !== '待回覆') return { applied: false, propagatedTickets: [] };
    const approvedBy = requireText(reply.approvedBy, '授權對象');
    const action = requireText(reply.action, '授權動作');
    const from = requireText(reply.from, '生效日');
    item.status = '有效';
    item.version = reply.decisionVersion ?? item.version;
    item.grant = {
      id: `grant-${item.id}-v${item.version}`,
      decisionId: item.decisionKey,
      decisionVersion: item.version,
      status: '有效',
      approvedBy,
      scope: item.scope,
      target: reply.target,
      action,
      from,
      until: reply.until ?? null,
      hardLimits: Array.isArray(reply.hardLimits) ? [...reply.hardLimits] : [],
    };
    return { applied: true, propagatedTickets: [...item.ticketIds] };
  }

  function invalidate(scope, decisionKey, status) {
    const item = items.get(slotKey(scope, decisionKey));
    if (!item || item.status === status) return { invalidated: false, invalidatedTickets: [] };
    item.status = status;
    if (item.grant) item.grant.status = status;
    return { invalidated: true, invalidatedTickets: [...item.ticketIds] };
  }

  function supersede({ decisionKey, scope, newVersion }) {
    const item = items.get(slotKey(scope, decisionKey));
    if (!item || (newVersion !== undefined && newVersion <= item.version)) {
      return { invalidated: false, invalidatedTickets: [] };
    }
    return invalidate(scope, decisionKey, '已取代');
  }

  function revoke({ decisionKey, scope }) {
    return invalidate(scope, decisionKey, '已撤回');
  }

  function schedule(workItems) {
    const runnable = [];
    const waiting = [];
    for (const work of Array.isArray(workItems) ? workItems : []) {
      const item = work?.scope && work?.decisionKey
        ? items.get(slotKey(work.scope, work.decisionKey))
        : null;
      const blockedByQueue = item && item.status !== '有效';
      if (blockedByQueue || work?.authorized !== true) waiting.push(work);
      else runnable.push(work);
    }
    return { runnable, waiting };
  }

  function pending() {
    return [...items.values()].filter(i => i.status === '待回覆').map(i => structuredClone(i));
  }

  function grantFor(ticketId, scope, decisionKey) {
    const item = items.get(slotKey(scope, decisionKey));
    if (!item || item.status !== '有效' || !item.ticketIds.includes(ticketId)) return null;
    return item.grant ? structuredClone(item.grant) : null;
  }

  return { enqueue, answer, supersede, revoke, schedule, pending, grantFor };
}
