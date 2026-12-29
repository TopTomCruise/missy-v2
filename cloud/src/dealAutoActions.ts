// 票 #509：把會後草稿直接記到商機的推進項目、階段與預期成交日整理成同一份「Missy 做了什麼」。
import { create } from "@bufbuild/protobuf";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";

import {
  DraftAutoActionKind,
  DraftAutoActionSchema,
  type DraftAutoAction,
} from "../../contract/gen/ts/missy/v2/auto_action_pb.js";
import { DraftAutoState } from "../../contract/gen/ts/missy/v2/auto_state_pb.js";
import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { candidatesOfDraft, effectiveCandidateAutoState, storedTermValue } from "./dealProgressCandidates";
import { stageCandidateOfDraft, stageCandidatesOfDeal } from "./dealStageAuto";
import type { SqlExecutor } from "./migrations";
import { maybeText, num } from "./rows";

const quoteAlive = (quote: string, expiresAt: string, nowIso: string): string => (expiresAt <= nowIso ? "" : quote);

function progressActions(sql: SqlExecutor, draftId: string, dealId: string | null, nowIso: string): DraftAutoAction[] {
  return candidatesOfDraft(sql, draftId).flatMap((row) => {
    if (row.autoState === DraftAutoState.UNSPECIFIED) return [];
    const entry = dealId === null ? null : sql.exec("SELECT revision FROM deal_progress WHERE deal_id = ? AND item_id = ?", dealId, row.itemId).toArray()[0];
    const revision = entry === undefined || entry === null ? row.confirmedRevision : num(entry, "revision");
    const state = effectiveCandidateAutoState(row, revision);
    const value =
      row.valueJson === null
        ? ({ case: "done", value: true } as const)
        : ({ case: "term", value: storedTermValue(row.valueJson) } as const);
    return [
      create(DraftAutoActionSchema, {
        kind: DraftAutoActionKind.PROGRESS,
        draftId,
        itemId: row.itemId,
        quote: quoteAlive(row.quote, row.expiresAt, nowIso),
        occurredAt: timestampFromDate(new Date(row.occurredAt)),
        state,
        dealId: dealId ?? "",
        value,
      }),
    ];
  });
}

function closeAction(sql: SqlExecutor, draftId: string, dealId: string | null, nowIso: string): DraftAutoAction[] {
  const row = sql.exec("SELECT * FROM draft_close_estimate WHERE draft_id = ?", draftId).toArray()[0];
  if (row === undefined) return [];
  const storedState = num(row, "auto_state") as DraftAutoState;
  if (storedState === DraftAutoState.UNSPECIFIED) return [];
  let state = storedState;
  if (storedState === DraftAutoState.APPLIED && dealId !== null) {
    const stored = sql.exec("SELECT date, origin, basis_draft_id, revision FROM deal_expected_close WHERE deal_id = ?", dealId).toArray()[0];
    const storedDate = stored === undefined ? null : maybeText(stored, "date");
    const storedRevision = stored === undefined ? 0 : num(stored, "revision");
    const visible = sql
      .exec(
        `SELECT e.draft_id, e.date FROM draft_close_estimate e JOIN draft d ON d.draft_id = e.draft_id
          WHERE d.deal_id = ? AND e.auto_state <> ? ORDER BY e.occurred_at DESC, e.seq DESC LIMIT 1`,
        dealId,
        DraftAutoState.UNDONE,
      )
      .toArray()[0];
    const visibleDraftId = visible === undefined ? null : maybeText(visible, "draft_id");
    const visibleDate = visible === undefined ? null : maybeText(visible, "date");
    const matches =
      storedDate === null &&
      visibleDraftId === draftId &&
      visibleDate === (maybeText(row, "date") ?? "") &&
      storedRevision === num(row, "auto_revision");
    if (!matches) state = DraftAutoState.KEPT;
  }
  return [
    create(DraftAutoActionSchema, {
      kind: DraftAutoActionKind.EXPECTED_CLOSE,
      draftId,
      itemId: "",
      quote: quoteAlive(maybeText(row, "quote") ?? "", maybeText(row, "expires_at") ?? "", nowIso),
      occurredAt: timestampFromDate(new Date(maybeText(row, "occurred_at") ?? 0)),
      state,
      dealId: dealId ?? "",
      value: { case: "text", value: maybeText(row, "date") ?? "" },
    }),
  ];
}

function stageActionFrom(
  sql: SqlExecutor,
  candidate: NonNullable<ReturnType<typeof stageCandidateOfDraft>>,
  dealId: string | null,
  nowIso: string,
): DraftAutoAction {
  let state = candidate.autoState;
  if (state === DraftAutoState.APPLIED && dealId !== null) {
    const deal = sql.exec("SELECT stage, revision FROM deal WHERE deal_id = ?", dealId).toArray()[0];
    const matches =
      deal !== undefined &&
      (num(deal, "stage") as DealStage) === candidate.stage &&
      num(deal, "revision") === candidate.autoRevision;
    if (!matches) state = DraftAutoState.KEPT;
  }
  return create(DraftAutoActionSchema, {
    kind: DraftAutoActionKind.STAGE,
    draftId: candidate.draftId,
    itemId: "",
    quote: quoteAlive(candidate.quote, candidate.expiresAt, nowIso),
    occurredAt: timestampFromDate(new Date(candidate.occurredAt)),
    state,
    dealId: dealId ?? "",
    value: { case: "stage", value: candidate.stage },
  });
}

/** 一份草稿的自動項目（推進、階段、預期成交日）。 */
export function draftAutoActions(sql: SqlExecutor, draftId: string, nowIso = new Date().toISOString()): DraftAutoAction[] {
  const draft = sql.exec("SELECT deal_id FROM draft WHERE draft_id = ?", draftId).toArray()[0];
  const dealId = draft === undefined ? null : maybeText(draft, "deal_id");
  const stage = stageCandidateOfDraft(sql, draftId);
  return [
    ...progressActions(sql, draftId, dealId, nowIso),
    ...(stage === null || stage.autoState === DraftAutoState.UNSPECIFIED ? [] : [stageActionFrom(sql, stage, dealId, nowIso)]),
    ...closeAction(sql, draftId, dealId, nowIso),
  ];
}

/** 一個商機目前所有草稿的自動項目。 */
export function dealAutoActions(sql: SqlExecutor, dealId: string, nowIso = new Date().toISOString()): DraftAutoAction[] {
  const drafts = sql
    .exec("SELECT draft_id FROM draft WHERE deal_id = ? ORDER BY rowid", dealId)
    .toArray()
    .map((row) => maybeText(row, "draft_id") ?? "");
  const actions = drafts.flatMap((draftId) => {
    const stage = stageCandidateOfDraft(sql, draftId);
    return [
      ...progressActions(sql, draftId, dealId, nowIso),
      ...(stage === null || stage.autoState === DraftAutoState.UNSPECIFIED ? [] : [stageActionFrom(sql, stage, dealId, nowIso)]),
      ...closeAction(sql, draftId, dealId, nowIso),
    ];
  });
  for (const candidate of stageCandidatesOfDeal(sql, dealId)) {
    if (!drafts.includes(candidate.draftId)) actions.push(stageActionFrom(sql, candidate, dealId, nowIso));
  }
  return actions;
}
