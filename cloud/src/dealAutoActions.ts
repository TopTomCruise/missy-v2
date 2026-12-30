// 票 #509：把會後草稿直接記到商機的推進項目、階段與預期成交日整理成同一份「Missy 做了什麼」。
import { create } from "@bufbuild/protobuf";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";

import {
  DraftAutoActionKind,
  DraftAutoActionSchema,
  type DraftAutoAction,
} from "../../contract/gen/ts/missy/v2/auto_action_pb.js";
import { DraftAutoState } from "../../contract/gen/ts/missy/v2/auto_state_pb.js";
import { closeVisibility } from "./dealExpectedClose";
import { projectProgress, type AutoState } from "./dealAutoFacts";
import { loadProgressItems, storedTermValue } from "./dealProgressCandidates";
import { draftStageActionState } from "./dealStageAuto";
import { autoEntityActions } from "./entityAutoSql";
import { careItemAutoActions } from "./careItemSql";
import type { SqlExecutor } from "./migrations";
import { maybeText, num } from "./rows";

const quoteAlive = (quote: string, expiresAt: string, nowIso: string): string => (expiresAt <= nowIso ? "" : quote);

const protoState = (state: AutoState): DraftAutoState => {
  switch (state) {
    case "applied":
      return DraftAutoState.APPLIED;
    case "pending":
      return DraftAutoState.PENDING;
    case "undone":
      return DraftAutoState.UNDONE;
    case "kept":
      return DraftAutoState.KEPT;
    case "superseded":
      return DraftAutoState.SUPERSEDED;
    case "unspecified":
      return DraftAutoState.UNSPECIFIED;
  }
};

function progressActions(sql: SqlExecutor, draftId: string, dealId: string | null, nowIso: string): DraftAutoAction[] {
  if (dealId === null) return [];
  const items = loadProgressItems(sql, dealId);
  const actions: DraftAutoAction[] = [];
  for (const data of items.values()) {
    const row = data.rows.find((item) => item.draftId === draftId);
    if (row === undefined) continue;
    const projection = projectProgress(data.facts);
    const meeting = projection.meetings.find((item) => item.draftId === draftId);
    if (meeting === undefined || meeting.autoState === "unspecified") continue;
    const value =
      row.valueJson === null
        ? ({ case: "done", value: true } as const)
        : ({ case: "term", value: storedTermValue(row.valueJson) } as const);
    actions.push(
      create(DraftAutoActionSchema, {
        kind: DraftAutoActionKind.PROGRESS,
        draftId,
        itemId: row.itemId,
        quote: quoteAlive(row.quote, row.expiresAt, nowIso),
        occurredAt: timestampFromDate(new Date(row.occurredAt)),
        state: protoState(meeting.autoState),
        dealId,
        value,
      }),
    );
  }
  return actions.sort((left, right) => {
    const leftAt = left.occurredAt?.seconds ?? 0n;
    const rightAt = right.occurredAt?.seconds ?? 0n;
    return leftAt < rightAt ? -1 : leftAt > rightAt ? 1 : left.itemId.localeCompare(right.itemId);
  });
}

function closeAction(sql: SqlExecutor, draftId: string, dealId: string | null, nowIso: string): DraftAutoAction[] {
  const row = sql.exec("SELECT * FROM draft_close_estimate WHERE draft_id = ?", draftId).toArray()[0];
  if (row === undefined) return [];
  const storedState = num(row, "auto_state") as DraftAutoState;
  if (storedState === DraftAutoState.UNSPECIFIED) return [];
  let state = storedState;
  if (storedState === DraftAutoState.APPLIED && dealId !== null) {
    const view = closeVisibility(sql, dealId);
    const matches =
      !view.humanDateSet &&
      view.ownerDraftId === draftId &&
      view.currentDate === (maybeText(row, "date") ?? "");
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

function stageAction(sql: SqlExecutor, draftId: string, dealId: string | null, nowIso: string): DraftAutoAction[] {
  const result = draftStageActionState(sql, draftId, dealId);
  if (result === null || result.state === DraftAutoState.UNSPECIFIED) return [];
  return [
    create(DraftAutoActionSchema, {
      kind: DraftAutoActionKind.STAGE,
      draftId,
      itemId: "",
      quote: quoteAlive(result.row.quote, result.row.expiresAt, nowIso),
      occurredAt: timestampFromDate(new Date(result.row.occurredAt)),
      state: result.state,
      dealId: dealId ?? "",
      value: { case: "stage", value: result.row.stage },
    }),
  ];
}

/** 一份草稿的自動項目（新建品牌／商機、推進、階段、預期成交日）。 */
export function draftAutoActions(sql: SqlExecutor, draftId: string, nowIso = new Date().toISOString()): DraftAutoAction[] {
  const draft = sql.exec("SELECT deal_id FROM draft WHERE draft_id = ?", draftId).toArray()[0];
  const dealId = draft === undefined ? null : maybeText(draft, "deal_id");
  return [
    ...autoEntityActions(sql, draftId),
    ...progressActions(sql, draftId, dealId, nowIso),
    ...stageAction(sql, draftId, dealId, nowIso),
    ...closeAction(sql, draftId, dealId, nowIso),
    ...careItemAutoActions(sql, draftId),
  ];
}

/** 一個商機目前所有草稿的自動項目。 */
export function dealAutoActions(sql: SqlExecutor, dealId: string, nowIso = new Date().toISOString()): DraftAutoAction[] {
  const drafts = sql
    .exec("SELECT draft_id FROM draft WHERE deal_id = ? ORDER BY rowid", dealId)
    .toArray()
    .map((row) => maybeText(row, "draft_id") ?? "");
  return drafts.flatMap((draftId) => [
    ...progressActions(sql, draftId, dealId, nowIso),
    ...stageAction(sql, draftId, dealId, nowIso),
    ...closeAction(sql, draftId, dealId, nowIso),
    ...careItemAutoActions(sql, draftId),
  ]);
}
