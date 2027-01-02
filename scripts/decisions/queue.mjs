// 待答決策佇列：同範圍去重、答覆傳播、取代／撤回失效、版本綁定與非阻塞排程。
function requireText(value, label) {
  if (typeof value !== 'string' || !value.trim()) throw new RangeError(`缺少${label}`);
  return value.trim();
}

const slotKey = (scope, decisionKey) => `${scope}\u0000${decisionKey}`;

export function createPendingQueue() {
  const slots = new Map();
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
    const version = entry.decisionVersion ?? 1;

    const key = slotKey(scope, decisionKey);
    const slot = slots.get(key) ?? { current: null, ticketStates: new Map() };
    const existing = slot.current;

    // 同一張票、同一版本已核准時重送須冪等保留原授權。
    if (existing && existing.status === '有效' && existing.version === version && existing.ticketIds.includes(ticketId)) {
      return structuredClone(existing);
    }
    if (existing && existing.status === '待回覆' && existing.version === version) {
      if (!existing.ticketIds.includes(ticketId)) existing.ticketIds.push(ticketId);
      for (const work of continuableWork) {
        if (!existing.continuableWork.includes(work)) existing.continuableWork.push(work);
      }
      slot.ticketStates.set(ticketId, { version, status: '待回覆' });
      slots.set(key, slot);
      return structuredClone(existing);
    }
    if (existing && version < existing.version) {
      throw new RangeError('不得以舊版本覆蓋較新的決策版本');
    }

    const item = {
      id: `pending-${nextId++}`,
      decisionKey,
      scope,
      status: '待回覆',
      version,
      suggestion,
      evidence,
      impact,
      continuableWork: [...new Set(continuableWork)],
      ticketIds: [ticketId],
      grant: null,
    };
    slot.current = item;
    slot.ticketStates.set(ticketId, { version, status: '待回覆' });
    slots.set(key, slot);
    return structuredClone(item);
  }

  function answer(reply) {
    if (!reply || reply.status !== '已回覆') return { applied: false, propagatedTickets: [] };
    const slot = slots.get(slotKey(reply.scope, reply.decisionKey));
    const item = slot?.current;
    if (!item || item.status !== '待回覆') return { applied: false, propagatedTickets: [] };
    if (reply.decisionVersion !== undefined && reply.decisionVersion !== item.version) {
      return { applied: false, propagatedTickets: [] };
    }
    const approvedBy = requireText(reply.approvedBy, '授權對象');
    const action = requireText(reply.action, '授權動作');
    const from = requireText(reply.from, '生效日');
    item.status = '有效';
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
    for (const tid of item.ticketIds) {
      slot.ticketStates.set(tid, { version: item.version, status: '有效' });
    }
    return { applied: true, propagatedTickets: [...item.ticketIds] };
  }

  function invalidate(scope, decisionKey, status) {
    const slot = slots.get(slotKey(scope, decisionKey));
    const item = slot?.current;
    if (!item || item.status === status) return { invalidated: false, invalidatedTickets: [] };
    item.status = status;
    if (item.grant) item.grant.status = status;
    for (const tid of item.ticketIds) {
      slot.ticketStates.set(tid, { version: item.version, status });
    }
    return { invalidated: true, invalidatedTickets: [...item.ticketIds] };
  }

  function supersede({ decisionKey, scope, newVersion }) {
    const slot = slots.get(slotKey(scope, decisionKey));
    const item = slot?.current;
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
      const slot = work?.scope && work?.decisionKey
        ? slots.get(slotKey(work.scope, work.decisionKey))
        : null;
      let blockedByQueue = false;
      if (slot) {
        const ticketState = slot.ticketStates.get(work.ticketId);
        if (ticketState) {
          blockedByQueue = ticketState.status !== '有效'
            || slot.current?.status !== '有效'
            || ticketState.version !== slot.current.version;
        } else {
          blockedByQueue = slot.current?.status !== '有效';
        }
      }
      if (blockedByQueue || work?.authorized !== true) waiting.push(work);
      else runnable.push(work);
    }
    return { runnable, waiting };
  }

  function pending() {
    return [...slots.values()]
      .map(s => s.current)
      .filter(i => i && i.status === '待回覆')
      .map(i => structuredClone(i));
  }

  function grantFor(ticketId, scope, decisionKey) {
    const slot = slots.get(slotKey(scope, decisionKey));
    const item = slot?.current;
    const ticketState = slot?.ticketStates.get(ticketId);
    if (!item || item.status !== '有效' || !ticketState || ticketState.status !== '有效'
      || ticketState.version !== item.version || !item.ticketIds.includes(ticketId)) {
      return null;
    }
    return item.grant ? structuredClone(item.grant) : null;
  }

  return { enqueue, answer, supersede, revoke, schedule, pending, grantFor };
}
