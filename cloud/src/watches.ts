/**
 * 幫我盯著（票 #434）：資料庫 CRUD、合併去重、聯絡人綁定與復原（上一步還原／整筆取消）。
 * 條件計算、觸發與早報交代見 `./watchRules.ts`。
 */
import { create, toJson } from "@bufbuild/protobuf";

import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import {
  CreateWatchRequestSchema,
  CreateWatchResponseSchema,
  TriggerMeetingWatchRequestSchema,
  UpdateWatchRequestSchema,
  WatchContactCandidateSchema,
  WatchKind,
  WatchMutationRequestSchema,
  WatchRuleSchema,
  WatchState,
  type CreateWatchRequest,
  type UpdateWatchRequest,
  type WatchContactCandidate,
} from "../../contract/gen/ts/missy/v2/watch_pb.js";
import { openBody, type CheckedBody } from "./body";
import { textOf, type Row } from "./chatLookups";
import { isClosedStage } from "./dealExpectedClose";
import { ApiError } from "./errors";
import type { SqlExecutor } from "./migrations";
import {
  clip,
  DEFAULT_WATCH_DAYS,
  isQuietTimeOfDay,
  isValidDate,
  isValidTime,
  loadWatch,
  MAX_LABEL_CHARS,
  MAX_QUIET_DAYS,
  MAX_TEXT_CHARS,
  rowsOf,
  rowToWatch,
  SELECT_WATCH,
  toWatchProto,
  watchCreateNote,
  watchDay,
  addDays,
  type WatchRow,
} from "./watchCore";
import { triggerMeetingWatch } from "./watchRules";

export {
  addDays,
  DEFAULT_WATCH_DAYS,
  isQuietTimeOfDay,
  isValidDate,
  isValidTime,
  loadWatch,
  MAX_QUIET_DAYS,
  toWatchProto,
  watchCreateNote,
  watchDay,
  type WatchRow,
} from "./watchCore";
export {
  evaluateTimeWatches,
  listActiveWatches,
  listWatches,
  listWatchesJson,
  nextWatchAlarmMs,
  pendingWatchBriefNotices,
  settleClosedAndExpiredWatches,
  triggerMailWatches,
  triggerMeetingWatch,
} from "./watchRules";

interface PreviousWatchSnapshot {
  readonly kind: WatchKind;
  readonly quietDays: number;
  readonly targetDate: string;
  readonly timeOfDay: string;
  readonly contactId: string;
  readonly contactLabel: string;
  readonly anySender: boolean;
  readonly reminderText: string;
  readonly expiresOn: string;
  readonly fallbackFromMail: boolean;
  readonly movedToMorning: boolean;
}

function snapshotOf(row: WatchRow): PreviousWatchSnapshot {
  return {
    kind: row.kind,
    quietDays: row.quietDays,
    targetDate: row.targetDate,
    timeOfDay: row.timeOfDay,
    contactId: row.contactId,
    contactLabel: row.contactLabel,
    anySender: row.anySender,
    reminderText: row.reminderText,
    expiresOn: row.expiresOn,
    fallbackFromMail: row.fallbackFromMail,
    movedToMorning: row.movedToMorning,
  };
}

function resolveMailWatchContact(
  sql: SqlExecutor,
  brandId: string,
  requestedContactId: string,
  contactLabel: string,
): {
  readonly contactId: string;
  readonly contactLabel: string;
  readonly anySender: boolean;
  readonly candidates: WatchContactCandidate[];
} {
  const contacts = rowsOf(
    sql,
    `SELECT c.contact_id, c.name, c.title, c.email_norm
       FROM contact c
       JOIN contact_brand cb ON cb.contact_id = c.contact_id
      WHERE cb.brand_id = ? AND c.state = 1
      ORDER BY c.name, c.contact_id`,
    brandId,
  );
  const reqId = requestedContactId.trim();
  if (reqId !== "") {
    const found = contacts.find((c) => textOf(c, "contact_id") === reqId);
    if (found !== undefined && textOf(found, "email_norm") !== "") {
      const name = textOf(found, "name");
      const label = contactLabel !== "" ? contactLabel : `${name}回信`;
      return { contactId: reqId, contactLabel: label, anySender: false, candidates: [] };
    }
    return { contactId: "", contactLabel: "", anySender: true, candidates: [] };
  }
  const query = contactLabel.replace(/(回信|寄信|來信|回覆)$/, "").trim();
  if (query === "" || query === "對方" || query === "客戶" || query === "任何人") {
    return { contactId: "", contactLabel: "", anySender: true, candidates: [] };
  }
  const exact = contacts.filter((c) => {
    const name = textOf(c, "name").trim();
    const title = textOf(c, "title").trim();
    return name === query || title === query || name + title === query || title + name === query;
  });
  const matches =
    exact.length > 0
      ? exact
      : contacts.filter((c) => {
          const name = textOf(c, "name").trim();
          const title = textOf(c, "title").trim();
          return query.length >= 2 && title !== "" && name.startsWith(query[0]!) && query.slice(1) === title;
        });
  if (matches.length === 1) {
    const one = matches[0]!;
    if (textOf(one, "email_norm") !== "") {
      return { contactId: textOf(one, "contact_id"), contactLabel, anySender: false, candidates: [] };
    }
    return { contactId: "", contactLabel: "", anySender: true, candidates: [] };
  }
  if (matches.length > 1) {
    const candidates = matches.map((c) =>
      create(WatchContactCandidateSchema, {
        contactId: textOf(c, "contact_id"),
        name: textOf(c, "name"),
        title: textOf(c, "title"),
      }),
    );
    return { contactId: "", contactLabel: "", anySender: true, candidates };
  }
  return { contactId: "", contactLabel: "", anySender: true, candidates: [] };
}

function findMergeTarget(
  sql: SqlExecutor,
  brandId: string,
  dealId: string,
  kind: WatchKind,
  targetDate: string,
  contactId: string,
  anySender: boolean,
): WatchRow | null {
  let row: Row | undefined;
  if (kind === WatchKind.AT_TIME) {
    row = rowsOf(
      sql,
      `${SELECT_WATCH}
        WHERE w.brand_id = ? AND w.deal_id = ? AND w.kind = ? AND w.target_date = ? AND w.state = ?
        ORDER BY w.rowid DESC LIMIT 1`,
      brandId,
      dealId,
      kind,
      targetDate,
      WatchState.ACTIVE,
    )[0];
  } else if (kind === WatchKind.MAIL_REPLY) {
    row = rowsOf(
      sql,
      `${SELECT_WATCH}
        WHERE w.brand_id = ? AND w.deal_id = ? AND w.kind = ? AND w.contact_id = ? AND w.any_sender = ? AND w.state = ?
        ORDER BY w.rowid DESC LIMIT 1`,
      brandId,
      dealId,
      kind,
      contactId,
      anySender ? 1 : 0,
      WatchState.ACTIVE,
    )[0];
  } else {
    row = rowsOf(
      sql,
      `${SELECT_WATCH}
        WHERE w.brand_id = ? AND w.deal_id = ? AND w.kind = ? AND w.state = ?
        ORDER BY w.rowid DESC LIMIT 1`,
      brandId,
      dealId,
      kind,
      WatchState.ACTIVE,
    )[0];
  }
  return row === undefined ? null : rowToWatch(row);
}

function validateWatchFields(
  input: {
    readonly kind: WatchKind;
    readonly quietDays: number;
    readonly targetDate: string;
    readonly timeOfDay: string;
    readonly contactLabel: string;
    readonly expiresOn: string;
  },
  today: string,
): {
  readonly kind: WatchKind;
  readonly quietDays: number;
  readonly targetDate: string;
  readonly timeOfDay: string;
  readonly contactLabel: string;
  readonly expiresOn: string;
  readonly movedToMorning: boolean;
} {
  const { kind } = input;
  if (
    kind !== WatchKind.QUIET_DAYS &&
    kind !== WatchKind.AT_TIME &&
    kind !== WatchKind.MAIL_REPLY &&
    kind !== WatchKind.MEETING_CHANGED
  ) {
    throw ApiError.badRequest("不支援的追蹤條件");
  }
  let quietDays = 0;
  let targetDate = "";
  let timeOfDay = "";
  let contactLabel = "";
  let expiresOn = input.expiresOn.trim();
  let movedToMorning = false;

  if (kind === WatchKind.QUIET_DAYS) {
    if (!Number.isInteger(input.quietDays) || input.quietDays < 1 || input.quietDays > MAX_QUIET_DAYS) {
      throw ApiError.badRequest(`天數需為 1–${MAX_QUIET_DAYS} 天`);
    }
    quietDays = input.quietDays;
    if (expiresOn === "") expiresOn = addDays(today, DEFAULT_WATCH_DAYS);
  } else if (kind === WatchKind.AT_TIME) {
    targetDate = input.targetDate.trim();
    if (!isValidDate(targetDate)) throw ApiError.badRequest("提醒日期格式不正確");
    timeOfDay = input.timeOfDay.trim();
    if (timeOfDay !== "" && !isValidTime(timeOfDay)) throw ApiError.badRequest("提醒時間格式不正確");
    movedToMorning = isQuietTimeOfDay(timeOfDay);
    if (expiresOn === "") expiresOn = targetDate;
  } else if (kind === WatchKind.MAIL_REPLY) {
    contactLabel = clip(input.contactLabel, MAX_LABEL_CHARS);
    if (expiresOn === "") expiresOn = addDays(today, DEFAULT_WATCH_DAYS);
  } else {
    if (expiresOn === "") expiresOn = addDays(today, DEFAULT_WATCH_DAYS);
  }
  if (!isValidDate(expiresOn)) throw ApiError.badRequest("結束日期格式不正確");
  return { kind, quietDays, targetDate, timeOfDay, contactLabel, expiresOn, movedToMorning };
}

function resolveDealId(sql: SqlExecutor, brandId: string, requestedDealId: string): string {
  if (requestedDealId !== "") {
    const deal = rowsOf(sql, "SELECT deal_id, brand_id FROM deal WHERE deal_id = ?", requestedDealId)[0];
    if (deal === undefined || textOf(deal, "brand_id") !== brandId) throw ApiError.notFound("找不到這個商機");
    return requestedDealId;
  }
  const open = rowsOf(
    sql,
    "SELECT deal_id, stage FROM deal WHERE brand_id = ? ORDER BY rowid DESC",
    brandId,
  ).filter((row) => !isClosedStage(Number(row["stage"]) as DealStage));
  return open.length === 1 ? textOf(open[0]!, "deal_id") : "";
}

/**
 * 新增或合併一筆盯著：同一家（同商機）、同一條件已經在盯時不重複建立，改成最新說的。
 */
export function createOrMergeWatch(
  sql: SqlExecutor,
  workspaceId: string,
  req: CreateWatchRequest,
  nowMs: number,
  gmailConnected: boolean,
): { readonly watch: WatchRow; readonly merged: boolean; readonly note: string; readonly json: string } {
  const brand = rowsOf(sql, "SELECT brand_id, display_name FROM brand WHERE brand_id = ?", req.brandId)[0];
  if (brand === undefined) throw ApiError.notFound("找不到這個品牌");
  const dealId = resolveDealId(sql, req.brandId, req.dealId.trim());
  const today = watchDay(nowMs);
  let kind = req.kind;
  let quietDays = req.quietDays;
  let fallbackFromMail = req.fallbackFromMail;
  if (kind === WatchKind.MAIL_REPLY && !gmailConnected) {
    if (quietDays >= 1) {
      kind = WatchKind.QUIET_DAYS;
      fallbackFromMail = true;
    } else {
      throw ApiError.badRequest("目前還沒連 Gmail，還不能盯回信；可以先盯幾天沒有新往來");
    }
  }
  const checked = validateWatchFields(
    {
      kind,
      quietDays,
      targetDate: req.targetDate,
      timeOfDay: req.timeOfDay,
      contactLabel: req.contactLabel,
      expiresOn: req.expiresOn,
    },
    today,
  );
  const reminderText = clip(req.reminderText, MAX_TEXT_CHARS);
  const mailTarget =
    checked.kind === WatchKind.MAIL_REPLY
      ? resolveMailWatchContact(sql, req.brandId, req.contactId, checked.contactLabel)
      : { contactId: "", contactLabel: "", anySender: false, candidates: [] as WatchContactCandidate[] };
  const contactId = mailTarget.contactId;
  const contactLabel = checked.kind === WatchKind.MAIL_REPLY ? mailTarget.contactLabel : checked.contactLabel;
  const anySender = checked.kind === WatchKind.MAIL_REPLY ? mailTarget.anySender : false;
  const nowIso = new Date(nowMs).toISOString();
  const existing = findMergeTarget(sql, req.brandId, dealId, checked.kind, checked.targetDate, contactId, anySender);
  let watchId: string;
  let merged = false;
  if (existing !== null) {
    watchId = existing.watchId;
    merged = true;
    const previousJson = JSON.stringify(snapshotOf(existing));
    sql.exec(
      `UPDATE watch_rule
          SET quiet_days = ?, target_date = ?, time_of_day = ?, contact_label = ?, contact_id = ?, any_sender = ?,
              reminder_text = ?, expires_on = ?, fallback_from_mail = ?, moved_to_morning = ?, previous_json = ?,
              revision = revision + 1, updated_at = ?
        WHERE watch_id = ?`,
      checked.quietDays,
      checked.targetDate,
      checked.timeOfDay,
      contactLabel,
      contactId,
      anySender ? 1 : 0,
      reminderText,
      checked.expiresOn,
      fallbackFromMail ? 1 : 0,
      checked.movedToMorning ? 1 : 0,
      previousJson,
      nowIso,
      watchId,
    );
  } else {
    watchId = `watch_${crypto.randomUUID().replaceAll("-", "")}`;
    sql.exec(
      `INSERT INTO watch_rule (
         watch_id, brand_id, deal_id, kind, state, quiet_days, target_date, time_of_day,
         contact_label, contact_id, any_sender, reminder_text, expires_on, revision, created_at, updated_at,
         triggered_at_ms, trigger_title, trigger_body, trigger_mail_id, fallback_from_mail, moved_to_morning,
         settled_day, previous_json
       ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, 0, '', '', '', ?, ?, '', '')`,
      watchId,
      req.brandId,
      dealId,
      checked.kind,
      WatchState.ACTIVE,
      checked.quietDays,
      checked.targetDate,
      checked.timeOfDay,
      contactLabel,
      contactId,
      anySender ? 1 : 0,
      reminderText,
      checked.expiresOn,
      nowIso,
      nowIso,
      fallbackFromMail ? 1 : 0,
      checked.movedToMorning ? 1 : 0,
    );
  }
  const watch = loadWatch(sql, watchId)!;
  const note = watchCreateNote({
    fallbackFromMail,
    quietDays: checked.quietDays,
    movedToMorning: checked.movedToMorning,
    anySender,
  });
  const payload = create(CreateWatchResponseSchema, {
    watch: toWatchProto(workspaceId, watch),
    merged,
    note,
    contactCandidates: mailTarget.candidates,
  });
  return { watch, merged, note, json: JSON.stringify(toJson(CreateWatchResponseSchema, payload)) };
}

export function updateWatch(
  sql: SqlExecutor,
  workspaceId: string,
  watchId: string,
  req: UpdateWatchRequest,
  nowMs: number,
  gmailConnected: boolean,
): string {
  const current = loadWatch(sql, watchId);
  if (current === null) throw ApiError.notFound("找不到這筆追蹤");
  if (current.state !== WatchState.ACTIVE) throw ApiError.conflict("這筆追蹤已經結束，不能修改");
  if (Number(req.baseRevision) > 0 && Number(req.baseRevision) !== current.revision) {
    throw ApiError.conflict("這筆追蹤已在別處更新，請重新整理後再改");
  }
  const targetKind = req.kind === WatchKind.UNSPECIFIED ? current.kind : req.kind;
  if (targetKind === WatchKind.MAIL_REPLY && !gmailConnected) {
    throw ApiError.badRequest("目前還沒連 Gmail，還不能改成盯回信");
  }
  const checked = validateWatchFields(
    {
      kind: targetKind,
      quietDays: req.quietDays > 0 ? req.quietDays : current.quietDays,
      targetDate: req.targetDate !== "" ? req.targetDate : current.targetDate,
      timeOfDay: req.timeOfDay,
      contactLabel: req.contactLabel !== "" ? req.contactLabel : current.contactLabel,
      expiresOn: req.expiresOn !== "" ? req.expiresOn : current.expiresOn,
    },
    watchDay(nowMs),
  );
  const mailTarget =
    checked.kind === WatchKind.MAIL_REPLY
      ? resolveMailWatchContact(sql, current.brandId, req.contactId || current.contactId, checked.contactLabel)
      : { contactId: "", contactLabel: "", anySender: false, candidates: [] as WatchContactCandidate[] };
  sql.exec(
    `UPDATE watch_rule
        SET kind = ?, quiet_days = ?, target_date = ?, time_of_day = ?, contact_label = ?, contact_id = ?, any_sender = ?,
            expires_on = ?, moved_to_morning = ?, previous_json = '', revision = revision + 1, updated_at = ?
      WHERE watch_id = ?`,
    checked.kind,
    checked.quietDays,
    checked.targetDate,
    checked.timeOfDay,
    checked.kind === WatchKind.MAIL_REPLY ? mailTarget.contactLabel : checked.contactLabel,
    mailTarget.contactId,
    checked.kind === WatchKind.MAIL_REPLY && mailTarget.anySender ? 1 : 0,
    checked.expiresOn,
    checked.movedToMorning ? 1 : 0,
    new Date(nowMs).toISOString(),
    watchId,
  );
  return JSON.stringify(toJson(WatchRuleSchema, toWatchProto(workspaceId, loadWatch(sql, watchId)!)));
}

export function stopWatch(sql: SqlExecutor, workspaceId: string, watchId: string, nowMs: number): string {
  const current = loadWatch(sql, watchId);
  if (current === null) throw ApiError.notFound("找不到這筆追蹤");
  if (current.state === WatchState.ACTIVE) {
    sql.exec(
      "UPDATE watch_rule SET state = ?, revision = revision + 1, updated_at = ? WHERE watch_id = ?",
      WatchState.STOPPED,
      new Date(nowMs).toISOString(),
      watchId,
    );
  }
  return JSON.stringify(toJson(WatchRuleSchema, toWatchProto(workspaceId, loadWatch(sql, watchId)!)));
}

export function resumeWatch(sql: SqlExecutor, workspaceId: string, watchId: string, nowMs: number): string {
  const current = loadWatch(sql, watchId);
  if (current === null) throw ApiError.notFound("找不到這筆追蹤");
  if (current.state === WatchState.STOPPED) {
    sql.exec(
      "UPDATE watch_rule SET state = ?, revision = revision + 1, updated_at = ? WHERE watch_id = ?",
      WatchState.ACTIVE,
      new Date(nowMs).toISOString(),
      watchId,
    );
  }
  return JSON.stringify(toJson(WatchRuleSchema, toWatchProto(workspaceId, loadWatch(sql, watchId)!)));
}

export function undoCreateWatch(sql: SqlExecutor, workspaceId: string, watchId: string, nowMs: number): string {
  const current = loadWatch(sql, watchId);
  if (current === null) throw ApiError.notFound("找不到這筆追蹤");
  if (current.state === WatchState.ACTIVE && current.previousJson !== "") {
    const prev = JSON.parse(current.previousJson) as PreviousWatchSnapshot;
    sql.exec(
      `UPDATE watch_rule
          SET kind = ?, quiet_days = ?, target_date = ?, time_of_day = ?, contact_id = ?, contact_label = ?,
              any_sender = ?, reminder_text = ?, expires_on = ?, fallback_from_mail = ?, moved_to_morning = ?,
              previous_json = '', revision = revision + 1, updated_at = ?
        WHERE watch_id = ?`,
      prev.kind,
      prev.quietDays,
      prev.targetDate,
      prev.timeOfDay,
      prev.contactId,
      prev.contactLabel,
      prev.anySender ? 1 : 0,
      prev.reminderText,
      prev.expiresOn,
      prev.fallbackFromMail ? 1 : 0,
      prev.movedToMorning ? 1 : 0,
      new Date(nowMs).toISOString(),
      watchId,
    );
    return JSON.stringify(toJson(WatchRuleSchema, toWatchProto(workspaceId, loadWatch(sql, watchId)!)));
  }
  if (current.state === WatchState.ACTIVE || current.state === WatchState.STOPPED) {
    sql.exec(
      "UPDATE watch_rule SET state = ?, previous_json = '', revision = revision + 1, updated_at = ? WHERE watch_id = ?",
      WatchState.UNDONE,
      new Date(nowMs).toISOString(),
      watchId,
    );
  }
  return JSON.stringify(toJson(WatchRuleSchema, toWatchProto(workspaceId, loadWatch(sql, watchId)!)));
}

export type WatchOpKind = "create" | "update" | "stop" | "resume" | "undo" | "meeting";
export type WatchOpReceiptName =
  | "watch_create"
  | "watch_update"
  | "watch_stop"
  | "watch_resume"
  | "watch_undo_create"
  | "watch_trigger_meeting";
export type WatchOpBody =
  | CheckedBody<typeof CreateWatchRequestSchema>
  | CheckedBody<typeof UpdateWatchRequestSchema>
  | CheckedBody<typeof WatchMutationRequestSchema>
  | CheckedBody<typeof TriggerMeetingWatchRequestSchema>;

/** 統一分派六種幫我盯著寫入，讓 WorkspaceDO 保持精簡可讀。 */
export function runWatchOp(
  sql: SqlExecutor,
  workspaceId: string,
  op: WatchOpKind,
  watchId: string,
  raw: WatchOpBody,
  nowMs: number,
  gmailConnected: () => boolean,
  withReceipt: (name: WatchOpReceiptName, clientMutationId: string, entityId: string, baseRev: number, fn: () => string) => string,
): string {
  switch (op) {
    case "create": {
      const req = openBody(CreateWatchRequestSchema, raw as CheckedBody<typeof CreateWatchRequestSchema>);
      return withReceipt("watch_create", req.clientMutationId, req.brandId, 0, () =>
        createOrMergeWatch(sql, workspaceId, req, nowMs, gmailConnected()).json,
      );
    }
    case "update": {
      const req = openBody(UpdateWatchRequestSchema, raw as CheckedBody<typeof UpdateWatchRequestSchema>);
      return withReceipt("watch_update", req.clientMutationId, watchId, Number(req.baseRevision), () =>
        updateWatch(sql, workspaceId, watchId, req, nowMs, gmailConnected()),
      );
    }
    case "stop": {
      const req = openBody(WatchMutationRequestSchema, raw as CheckedBody<typeof WatchMutationRequestSchema>);
      return withReceipt("watch_stop", req.clientMutationId, watchId, 0, () =>
        stopWatch(sql, workspaceId, watchId, nowMs),
      );
    }
    case "resume": {
      const req = openBody(WatchMutationRequestSchema, raw as CheckedBody<typeof WatchMutationRequestSchema>);
      return withReceipt("watch_resume", req.clientMutationId, watchId, 0, () =>
        resumeWatch(sql, workspaceId, watchId, nowMs),
      );
    }
    case "undo": {
      const req = openBody(WatchMutationRequestSchema, raw as CheckedBody<typeof WatchMutationRequestSchema>);
      return withReceipt("watch_undo_create", req.clientMutationId, watchId, 0, () =>
        undoCreateWatch(sql, workspaceId, watchId, nowMs),
      );
    }
    case "meeting": {
      const req = openBody(TriggerMeetingWatchRequestSchema, raw as CheckedBody<typeof TriggerMeetingWatchRequestSchema>);
      return withReceipt("watch_trigger_meeting", req.clientMutationId, watchId, 0, () =>
        triggerMeetingWatch(sql, workspaceId, watchId, req, nowMs),
      );
    }
  }
}
