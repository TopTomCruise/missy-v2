// 唯讀事件重演（純函式、不改動原物件、以 eventId 去重確保冪等）。
// 決定取代／撤回 semantics 沿用 scripts/decisions/queue.mjs。
import { createPendingQueue } from '../decisions/queue.mjs';

function upsertPr(prs, patch) {
  const list = Array.isArray(prs) ? prs.map((p) => ({ ...p })) : [];
  const idx = list.findIndex((p) => p.number === patch.number);
  if (idx === -1) {
    list.push({ ...patch });
  } else {
    list[idx] = { ...list[idx], ...patch };
  }
  return list;
}

function advanceClock(next, nextAt) {
  if (typeof nextAt !== 'string' || !nextAt.trim()) return;
  const nextMs = Date.parse(nextAt);
  if (typeof next.asOf !== 'string' || !next.asOf.trim()) {
    next.asOf = nextAt;
  } else {
    const curMs = Date.parse(next.asOf);
    if (Number.isFinite(curMs) && Number.isFinite(nextMs)) {
      if (nextMs >= curMs) next.asOf = nextAt;
    }
  }
  if (Number.isFinite(nextMs)) {
    const eventDay = new Date(nextMs).toISOString().slice(0, 10);
    if (typeof next.date !== 'string' || !next.date.trim() || eventDay > next.date) {
      next.date = eventDay;
    }
  }
}

function findOrCreateTicket(tickets, ticketId) {
  let ticket = tickets.find((t) => t.id === ticketId);
  if (!ticket) {
    ticket = { id: ticketId, issueState: 'OPEN', acceptance: 'unverified', prs: [], executor: null };
    tickets.push(ticket);
  }
  return ticket;
}

/**
 * 將事件序列純函式重演到即時狀態快照上，重複 eventId 會被略過並記錄在 skippedDuplicates。
 */
export function applyEvents(liveState, events = []) {
  const next = structuredClone(liveState ?? {});
  next.tickets = Array.isArray(next.tickets) ? next.tickets : [];
  next.grants = Array.isArray(next.grants) ? next.grants : [];
  next.passedJourneys = Array.isArray(next.passedJourneys) ? next.passedJourneys : [];

  const processed = new Set(Array.isArray(next.processedEventIds) ? next.processedEventIds : []);
  const skippedDuplicates = [];
  const appliedEventIds = [];

  const queue = createPendingQueue();
  const pendingDecisions = Array.isArray(next.pendingDecisions)
    ? next.pendingDecisions.map((entry) => ({ ...entry }))
    : [];
  for (const entry of pendingDecisions) {
    if (entry?.status && entry.status !== '待回覆') continue;
    if (entry?.decisionKey && entry?.scope && entry?.ticketId) {
      queue.enqueue({
        decisionKey: entry.decisionKey,
        scope: entry.scope,
        ticketId: String(entry.ticketId),
        suggestion: entry.suggestion ?? '等待回覆',
        evidence: entry.evidence ?? '快照紀錄',
        impact: entry.impact ?? '待決策',
        continuableWork: Array.isArray(entry.continuableWork) ? entry.continuableWork : [],
        decisionVersion: entry.decisionVersion ?? 1,
      });
    }
  }

  for (const event of Array.isArray(events) ? events : []) {
    if (!event || typeof event !== 'object') continue;
    const eventId = typeof event.eventId === 'string' && event.eventId.trim() ? event.eventId.trim() : null;
    if (eventId && processed.has(eventId)) {
      skippedDuplicates.push(eventId);
      continue;
    }

    advanceClock(next, event.at);

    switch (event.type) {
      case 'pr_merged': {
        const ticket = findOrCreateTicket(next.tickets, event.ticketId);
        const existing = (Array.isArray(ticket.prs) ? ticket.prs : []).find((p) => p.number === event.pr?.number);
        const incomingCommit = typeof event.pr?.headCommit === 'string' && event.pr.headCommit.trim()
          ? event.pr.headCommit.trim()
          : null;
        const existingCommit = typeof existing?.headCommit === 'string' && existing.headCommit.trim()
          ? existing.headCommit.trim()
          : null;
        const sameCommit = incomingCommit === null || (existingCommit !== null && incomingCommit === existingCommit);
        const explicitCi = typeof event.pr?.ciStatus === 'string' && event.pr.ciStatus.trim()
          ? event.pr.ciStatus.trim()
          : null;
        // 只有 headCommit 相同（或事件未指定不同 commit）才沿用既有 ciStatus；新 commit 未附 CI 一律設為 missing。
        const nextCiStatus = explicitCi
          ?? (sameCommit && typeof existing?.ciStatus === 'string' && existing.ciStatus.trim()
            ? existing.ciStatus.trim()
            : 'missing');
        ticket.prs = upsertPr(ticket.prs, {
          number: event.pr?.number,
          headCommit: incomingCommit ?? existingCommit ?? undefined,
          state: 'MERGED',
          ciStatus: nextCiStatus,
          ...(sameCommit ? {} : { failureReason: undefined }),
        });
        // PR 合併不等於驗收完成或自動關票。
        if (ticket.acceptance !== 'accepted') ticket.acceptance = 'unverified';
        if (ticket.issueState !== 'CLOSED') ticket.issueState = 'OPEN';
        break;
      }
      case 'pr_failed': {
        const ticket = findOrCreateTicket(next.tickets, event.ticketId);
        ticket.prs = upsertPr(ticket.prs, {
          number: event.pr?.number,
          headCommit: event.pr?.headCommit,
          state: event.pr?.state ?? 'OPEN',
          ciStatus: 'failed',
          failureReason: event.reason ?? 'CI 失敗',
        });
        break;
      }
      case 'ci_cancelled': {
        const ticket = findOrCreateTicket(next.tickets, event.ticketId);
        ticket.prs = upsertPr(ticket.prs, {
          number: event.pr?.number,
          headCommit: event.pr?.headCommit,
          state: event.pr?.state ?? 'OPEN',
          ciStatus: 'cancelled',
        });
        break;
      }
      case 'grant_revoked': {
        for (const g of next.grants) {
          if ((event.grantId && g.id === event.grantId)
            || (event.decisionKey && event.scope && g.decisionId === event.decisionKey && g.scope === event.scope)) {
            g.status = '已撤回';
          }
        }
        if (event.decisionKey && event.scope) {
          queue.revoke({ decisionKey: event.decisionKey, scope: event.scope });
          for (const entry of pendingDecisions) {
            if (entry?.decisionKey === event.decisionKey && entry?.scope === event.scope) {
              entry.status = '已撤回';
            }
          }
        }
        break;
      }
      case 'grant_superseded': {
        for (const g of next.grants) {
          if ((event.grantId && g.id === event.grantId)
            || (event.decisionKey && event.scope && g.decisionId === event.decisionKey && g.scope === event.scope)) {
            g.status = '已取代';
          }
        }
        if (event.decisionKey && event.scope) {
          queue.supersede({
            decisionKey: event.decisionKey,
            scope: event.scope,
            newVersion: event.newVersion,
          });
          for (const entry of pendingDecisions) {
            if (entry?.decisionKey === event.decisionKey && entry?.scope === event.scope) {
              entry.status = '已取代';
            }
          }
        }
        break;
      }
      case 'grant_approved': {
        if (event.grant && typeof event.grant === 'object' && event.grant.id) {
          const idx = next.grants.findIndex((g) => g.id === event.grant.id);
          if (idx === -1) next.grants.push(structuredClone(event.grant));
          else next.grants[idx] = structuredClone(event.grant);
        }
        break;
      }
      case 'ticket_accepted': {
        const ticket = findOrCreateTicket(next.tickets, event.ticketId);
        ticket.acceptance = 'accepted';
        ticket.issueState = 'CLOSED';
        ticket.executor = null;
        ticket.executionState = 'idle';
        break;
      }
      case 'executor_started': {
        const ticket = findOrCreateTicket(next.tickets, event.ticketId);
        ticket.executor = event.executor ?? 'unknown-worker';
        ticket.executionState = 'in_progress';
        break;
      }
      case 'executor_cleared': {
        const ticket = findOrCreateTicket(next.tickets, event.ticketId);
        ticket.executor = null;
        ticket.executionState = 'idle';
        break;
      }
      case 'journey_passed': {
        if (typeof event.journeyId === 'string' && event.journeyId.trim()) {
          if (!next.passedJourneys.includes(event.journeyId.trim())) {
            next.passedJourneys.push(event.journeyId.trim());
          }
        }
        break;
      }
      default:
        break;
    }

    if (eventId) {
      processed.add(eventId);
      appliedEventIds.push(eventId);
    }
  }

  next.processedEventIds = [...processed];
  next.appliedEventIds = appliedEventIds;
  next.skippedDuplicates = skippedDuplicates;
  next.pendingDecisions = pendingDecisions;
  next.pendingDecisionCount = queue.pending().length;
  return next;
}
