/**
 * 幫我盯著（票 #434）：資料庫存取、時間與事件條件計算、合併去重、到期與結案處理。
 * 條件成不成立一律由程式算，不為了盯而定時叫模型；帳號隔離由 WorkspaceDO 的 authorize 把關。
 */
import { create, toJson } from "@bufbuild/protobuf";

import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import {
  CreateWatchResponseSchema,
  WatchBriefNoticeSchema,
  WatchKind,
  WatchListResponseSchema,
  WatchRuleSchema,
  WatchState,
  type CreateWatchRequest,
  type TriggerMeetingWatchRequest,
  type UpdateWatchRequest,
  type WatchBriefNotice,
  type WatchRule,
} from "../../contract/gen/ts/missy/v2/watch_pb.js";
import { lastContacts } from "./chatDirectory";
import { taipeiDay, textOf, type Row } from "./chatLookups";
import { isClosedStage } from "./dealExpectedClose";
import { ApiError } from "./errors";
import type { SqlExecutor } from "./migrations";

const HOUR = 3_600_000;
const DAY = 24 * HOUR;
const QUIET_HOURS_END = "07:30";
const QUIET_HOURS_START = "21:00";
const MORNING_HOUR_MS = 7.5 * HOUR;
export const DEFAULT_WATCH_DAYS = 30;
export const MAX_QUIET_DAYS = 90;
const MAX_TEXT_CHARS = 80;
const MAX_LABEL_CHARS = 40;
const RECENT_TRIGGERED_MS = 7 * DAY;

const rowsOf = (sql: SqlExecutor, query: string, ...args: (string | number)[]): Row[] =>
  sql.exec(query, ...args).toArray() as Row[];

const dayStartMs = (day: string): number => Date.parse(`${day}T00:00:00+08:00`);
export const watchDay = (nowMs: number): string => taipeiDay.format(nowMs);
const daysBetween = (from: string, to: string): number => Math.round((dayStartMs(to) - dayStartMs(from)) / DAY);

export function addDays(day: string, days: number): string {
  return watchDay(dayStartMs(day) + days * DAY);
}

export function isValidDate(value: string): boolean {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const parsed = Date.parse(`${value}T00:00:00Z`);
  return Number.isFinite(parsed) && new Date(parsed).toISOString().startsWith(value);
}

export function isValidTime(value: string): boolean {
  return /^([01]\d|2[0-3]):[0-5]\d$/.test(value);
}

/** 21:00 到隔天 07:30 前為安靜時段。 */
export function isQuietTimeOfDay(timeOfDay: string): boolean {
  if (timeOfDay === "") return false;
  return timeOfDay < QUIET_HOURS_END || timeOfDay >= QUIET_HOURS_START;
}

function clip(raw: string, max: number): string {
  return [...raw.replace(/\s+/g, " ").trim()].slice(0, max).join("");
}

function formatShortDay(day: string): string {
  const parts = day.split("-");
  if (parts.length !== 3) return day;
  return `${Number(parts[1])}/${Number(parts[2])}`;
}

export interface WatchRow {
  readonly watchId: string;
  readonly brandId: string;
  readonly brandName: string;
  readonly dealId: string;
  readonly dealName: string;
  readonly kind: WatchKind;
  readonly state: WatchState;
  readonly quietDays: number;
  readonly targetDate: string;
  readonly timeOfDay: string;
  readonly contactLabel: string;
  readonly reminderText: string;
  readonly expiresOn: string;
  readonly revision: number;
  readonly createdAt: string;
  readonly updatedAt: string;
  readonly triggeredAtMs: number;
  readonly triggerTitle: string;
  readonly triggerBody: string;
  readonly fallbackFromMail: boolean;
  readonly movedToMorning: boolean;
  readonly settledDay: string;
}

const SELECT_WATCH = `
  SELECT w.*, COALESCE(b.display_name, '') AS brand_name, COALESCE(d.short_name, '') AS deal_name
    FROM watch_rule w
    LEFT JOIN brand b ON b.brand_id = w.brand_id
    LEFT JOIN deal d ON d.deal_id = w.deal_id
`;

function rowToWatch(row: Row): WatchRow {
  return {
    watchId: textOf(row, "watch_id"),
    brandId: textOf(row, "brand_id"),
    brandName: textOf(row, "brand_name"),
    dealId: textOf(row, "deal_id"),
    dealName: textOf(row, "deal_name"),
    kind: Number(row["kind"]) as WatchKind,
    state: Number(row["state"]) as WatchState,
    quietDays: Number(row["quiet_days"]),
    targetDate: textOf(row, "target_date"),
    timeOfDay: textOf(row, "time_of_day"),
    contactLabel: textOf(row, "contact_label"),
    reminderText: textOf(row, "reminder_text"),
    expiresOn: textOf(row, "expires_on"),
    revision: Number(row["revision"]),
    createdAt: textOf(row, "created_at"),
    updatedAt: textOf(row, "updated_at"),
    triggeredAtMs: Number(row["triggered_at_ms"]),
    triggerTitle: textOf(row, "trigger_title"),
    triggerBody: textOf(row, "trigger_body"),
    fallbackFromMail: Number(row["fallback_from_mail"]) === 1,
    movedToMorning: Number(row["moved_to_morning"]) === 1,
    settledDay: textOf(row, "settled_day"),
  };
}

export function toWatchProto(workspaceId: string, row: WatchRow): WatchRule {
  return create(WatchRuleSchema, {
    watchId: row.watchId,
    workspaceId,
    brandId: row.brandId,
    brandName: row.brandName,
    dealId: row.dealId,
    dealName: row.dealName,
    kind: row.kind,
    state: row.state,
    quietDays: row.quietDays,
    targetDate: row.targetDate,
    timeOfDay: row.timeOfDay,
    contactLabel: row.contactLabel,
    reminderText: row.reminderText,
    expiresOn: row.expiresOn,
    revision: BigInt(row.revision),
    createdAt: row.createdAt,
    updatedAt: row.updatedAt,
    triggeredAtMs: BigInt(row.triggeredAtMs),
    triggerTitle: row.triggerTitle,
    triggerBody: row.triggerBody,
    fallbackFromMail: row.fallbackFromMail,
    movedToMorning: row.movedToMorning,
  });
}

export function loadWatch(sql: SqlExecutor, watchId: string): WatchRow | null {
  const row = rowsOf(sql, `${SELECT_WATCH} WHERE w.watch_id = ?`, watchId)[0];
  return row === undefined ? null : rowToWatch(row);
}

/** 建立這筆盯著的補充說明（未連 Gmail 改盯／落在安靜時段改早上）。 */
export function watchCreateNote(input: {
  readonly fallbackFromMail: boolean;
  readonly quietDays: number;
  readonly movedToMorning: boolean;
}): string {
  if (input.fallbackFromMail) {
    return `目前還沒連 Gmail，先改盯 ${input.quietDays} 天沒有新往來。`;
  }
  if (input.movedToMorning) {
    return "這個時間在安靜時段，會改到早上 7:30 提醒你。";
  }
  return "";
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
  const nowIso = new Date(nowMs).toISOString();
  const existing = rowsOf(
    sql,
    `SELECT watch_id, revision FROM watch_rule
      WHERE brand_id = ? AND deal_id = ? AND kind = ? AND state = ?
      ORDER BY rowid DESC LIMIT 1`,
    req.brandId,
    dealId,
    checked.kind,
    WatchState.ACTIVE,
  )[0];
  let watchId: string;
  let merged = false;
  if (existing !== undefined) {
    watchId = textOf(existing, "watch_id");
    merged = true;
    sql.exec(
      `UPDATE watch_rule
          SET quiet_days = ?, target_date = ?, time_of_day = ?, contact_label = ?,
              reminder_text = ?, expires_on = ?, fallback_from_mail = ?, moved_to_morning = ?,
              revision = revision + 1, updated_at = ?
        WHERE watch_id = ?`,
      checked.quietDays,
      checked.targetDate,
      checked.timeOfDay,
      checked.contactLabel,
      reminderText,
      checked.expiresOn,
      fallbackFromMail ? 1 : 0,
      checked.movedToMorning ? 1 : 0,
      nowIso,
      watchId,
    );
  } else {
    watchId = `watch_${crypto.randomUUID().replaceAll("-", "")}`;
    sql.exec(
      `INSERT INTO watch_rule (
         watch_id, brand_id, deal_id, kind, state, quiet_days, target_date, time_of_day,
         contact_label, reminder_text, expires_on, revision, created_at, updated_at,
         triggered_at_ms, trigger_title, trigger_body, fallback_from_mail, moved_to_morning, settled_day
       ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, 0, '', '', ?, ?, '')`,
      watchId,
      req.brandId,
      dealId,
      checked.kind,
      WatchState.ACTIVE,
      checked.quietDays,
      checked.targetDate,
      checked.timeOfDay,
      checked.contactLabel,
      reminderText,
      checked.expiresOn,
      nowIso,
      nowIso,
      fallbackFromMail ? 1 : 0,
      checked.movedToMorning ? 1 : 0,
    );
  }
  const watch = loadWatch(sql, watchId)!;
  const note = watchCreateNote({ fallbackFromMail, quietDays: checked.quietDays, movedToMorning: checked.movedToMorning });
  const payload = create(CreateWatchResponseSchema, { watch: toWatchProto(workspaceId, watch), merged, note });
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
  sql.exec(
    `UPDATE watch_rule
        SET kind = ?, quiet_days = ?, target_date = ?, time_of_day = ?, contact_label = ?,
            expires_on = ?, moved_to_morning = ?, revision = revision + 1, updated_at = ?
      WHERE watch_id = ?`,
    checked.kind,
    checked.quietDays,
    checked.targetDate,
    checked.timeOfDay,
    checked.contactLabel,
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
  if (current.state === WatchState.ACTIVE || current.state === WatchState.STOPPED) {
    sql.exec(
      "UPDATE watch_rule SET state = ?, revision = revision + 1, updated_at = ? WHERE watch_id = ?",
      WatchState.UNDONE,
      new Date(nowMs).toISOString(),
      watchId,
    );
  }
  return JSON.stringify(toJson(WatchRuleSchema, toWatchProto(workspaceId, loadWatch(sql, watchId)!)));
}

function lastActivitySummary(sql: SqlExecutor, brandId: string, dealId: string, lastDay: string): string {
  if (lastDay === "") return "這段期間沒有新的會議、紀錄或來信。";
  const note = rowsOf(
    sql,
    `SELECT n.text FROM deal_note n JOIN deal d ON d.deal_id = n.deal_id
      WHERE d.brand_id = ? AND (? = '' OR n.deal_id = ?) AND n.occurred_on = ?
      ORDER BY n.rowid DESC LIMIT 1`,
    brandId,
    dealId,
    dealId,
    lastDay,
  )[0];
  if (note !== undefined) return `上次是 ${formatShortDay(lastDay)} ${clip(textOf(note, "text"), 40)}。`;
  const mail = rowsOf(
    sql,
    `SELECT sender_name, summary, excerpt FROM mail_record
      WHERE brand_id = ? AND day = ?
      ORDER BY received_ms DESC LIMIT 1`,
    brandId,
    lastDay,
  )[0];
  if (mail !== undefined) {
    const snippet = clip(textOf(mail, "summary") || textOf(mail, "excerpt"), 36);
    return snippet === "" ? `上次是 ${formatShortDay(lastDay)} 有來信往來。` : `上次是 ${formatShortDay(lastDay)} 來信：${snippet}`;
  }
  return `上次往來是 ${formatShortDay(lastDay)}。`;
}

/** 結束已成交／未成交／已刪除商機的追蹤，以及已超過結束日仍未發生的追蹤（早報說一句）。 */
export function settleClosedAndExpiredWatches(sql: SqlExecutor, nowMs: number): number {
  const today = watchDay(nowMs);
  const nowIso = new Date(nowMs).toISOString();
  const active = rowsOf(sql, `${SELECT_WATCH} WHERE w.state = ?`, WatchState.ACTIVE).map(rowToWatch);
  let settled = 0;
  for (const watch of active) {
    if (watch.dealId !== "") {
      const deal = rowsOf(sql, "SELECT stage FROM deal WHERE deal_id = ?", watch.dealId)[0];
      if (deal === undefined || isClosedStage(Number(deal["stage"]) as DealStage)) {
        sql.exec(
          "UPDATE watch_rule SET state = ?, settled_day = ?, revision = revision + 1, updated_at = ? WHERE watch_id = ?",
          WatchState.DEAL_CLOSED,
          today,
          nowIso,
          watch.watchId,
        );
        settled += 1;
        continue;
      }
    }
    const brandExists = rowsOf(sql, "SELECT brand_id FROM brand WHERE brand_id = ?", watch.brandId)[0];
    if (brandExists === undefined) {
      sql.exec(
        "UPDATE watch_rule SET state = ?, settled_day = ?, revision = revision + 1, updated_at = ? WHERE watch_id = ?",
        WatchState.DEAL_CLOSED,
        today,
        nowIso,
        watch.watchId,
      );
      settled += 1;
      continue;
    }
    if (watch.kind !== WatchKind.AT_TIME && watch.expiresOn !== "" && today > watch.expiresOn) {
      sql.exec(
        "UPDATE watch_rule SET state = ?, settled_day = ?, revision = revision + 1, updated_at = ? WHERE watch_id = ?",
        WatchState.EXPIRED,
        today,
        nowIso,
        watch.watchId,
      );
      settled += 1;
      continue;
    }
    if (watch.kind === WatchKind.AT_TIME && watch.timeOfDay === "" && today > watch.targetDate) {
      sql.exec(
        "UPDATE watch_rule SET state = ?, settled_day = ?, revision = revision + 1, updated_at = ? WHERE watch_id = ?",
        WatchState.EXPIRED,
        today,
        nowIso,
        watch.watchId,
      );
      settled += 1;
    }
  }
  return settled;
}

/** 計算時間類追蹤（幾天沒動靜、指定日期與時間）；完全不用模型，可重複呼叫。 */
export function evaluateTimeWatches(sql: SqlExecutor, nowMs: number): number {
  settleClosedAndExpiredWatches(sql, nowMs);
  const today = watchDay(nowMs);
  const nowIso = new Date(nowMs).toISOString();
  const active = rowsOf(
    sql,
    `${SELECT_WATCH} WHERE w.state = ? AND w.kind IN (?, ?)`,
    WatchState.ACTIVE,
    WatchKind.QUIET_DAYS,
    WatchKind.AT_TIME,
  ).map(rowToWatch);
  if (active.length === 0) return 0;
  const contacts = lastContacts(sql, nowMs);
  let triggered = 0;
  for (const watch of active) {
    const label = watch.brandName || "這一家";
    if (watch.kind === WatchKind.QUIET_DAYS) {
      const last = contacts.get(watch.brandId) ?? "";
      const baseline = last !== "" ? last : watchDay(Date.parse(watch.createdAt));
      const elapsed = daysBetween(baseline, today);
      if (elapsed >= watch.quietDays) {
        const title = `${label} ${elapsed} 天沒有新往來`;
        const body = lastActivitySummary(sql, watch.brandId, watch.dealId, last);
        sql.exec(
          `UPDATE watch_rule
              SET state = ?, triggered_at_ms = ?, trigger_title = ?, trigger_body = ?,
                  revision = revision + 1, updated_at = ?
            WHERE watch_id = ? AND state = ?`,
          WatchState.TRIGGERED,
          nowMs,
          title,
          body,
          nowIso,
          watch.watchId,
          WatchState.ACTIVE,
        );
        triggered += 1;
      }
      continue;
    }
    if (watch.kind === WatchKind.AT_TIME) {
      if (watch.timeOfDay === "") {
        // 只說日期沒說幾點：當天 07:30 起觸發，手機併進早報那一則，不多響一次。
        const morningMs = dayStartMs(watch.targetDate) + MORNING_HOUR_MS;
        if (today === watch.targetDate && nowMs >= morningMs) {
          const title = label;
          const body = watch.reminderText || "今天有排定的提醒";
          sql.exec(
            `UPDATE watch_rule
                SET state = ?, triggered_at_ms = ?, trigger_title = ?, trigger_body = ?,
                    revision = revision + 1, updated_at = ?
              WHERE watch_id = ? AND state = ?`,
            WatchState.TRIGGERED,
            morningMs,
            title,
            body,
            nowIso,
            watch.watchId,
            WatchState.ACTIVE,
          );
          triggered += 1;
        }
        continue;
      }
      const targetMs = Date.parse(`${watch.targetDate}T${watch.timeOfDay}:00+08:00`);
      if (Number.isFinite(targetMs) && nowMs >= targetMs) {
        const title = label;
        const body = watch.reminderText || "提醒時間到了";
        sql.exec(
          `UPDATE watch_rule
              SET state = ?, triggered_at_ms = ?, trigger_title = ?, trigger_body = ?,
                  revision = revision + 1, updated_at = ?
            WHERE watch_id = ? AND state = ?`,
          WatchState.TRIGGERED,
          targetMs,
          title,
          body,
          nowIso,
          watch.watchId,
          WatchState.ACTIVE,
        );
        triggered += 1;
      }
    }
  }
  return triggered;
}

/** 既有來信同步寫入客戶信時順手檢查（不另開輪詢）：只在來信晚於建立時間才觸發。 */
export function triggerMailWatches(
  sql: SqlExecutor,
  event: {
    readonly brandId: string;
    readonly dealId: string;
    readonly senderName: string;
    readonly senderEmail: string;
    readonly receivedMs: number;
    readonly summary: string;
    readonly nowMs: number;
  },
): number {
  const watches = rowsOf(
    sql,
    `${SELECT_WATCH} WHERE w.state = ? AND w.kind = ? AND w.brand_id = ? AND (w.deal_id = '' OR w.deal_id = ?)`,
    WatchState.ACTIVE,
    WatchKind.MAIL_REPLY,
    event.brandId,
    event.dealId,
  ).map(rowToWatch);
  let count = 0;
  const nowIso = new Date(event.nowMs).toISOString();
  for (const watch of watches) {
    const createdMs = Date.parse(watch.createdAt);
    if (Number.isFinite(createdMs) && event.receivedMs < createdMs) continue;
    const label = watch.brandName || "客戶";
    const who = watch.contactLabel !== "" ? watch.contactLabel : "回信了";
    const title = who.includes("回信") ? `${label}：${who}` : `${label}回信了`;
    const body = clip(event.summary, MAX_TEXT_CHARS) || `${event.senderName || event.senderEmail} 剛回信。`;
    sql.exec(
      `UPDATE watch_rule
          SET state = ?, triggered_at_ms = ?, trigger_title = ?, trigger_body = ?,
              revision = revision + 1, updated_at = ?
        WHERE watch_id = ? AND state = ?`,
      WatchState.TRIGGERED,
      event.receivedMs,
      title,
      body,
      nowIso,
      watch.watchId,
      WatchState.ACTIVE,
    );
    count += 1;
  }
  return count;
}

/** 手機行事曆偵測到會議改時間或取消時上報（只收短摘要，不收地點、參加者、備註）。 */
export function triggerMeetingWatch(
  sql: SqlExecutor,
  workspaceId: string,
  watchId: string,
  req: TriggerMeetingWatchRequest,
  nowMs: number,
): string {
  const current = loadWatch(sql, watchId);
  if (current === null) throw ApiError.notFound("找不到這筆追蹤");
  if (current.kind !== WatchKind.MEETING_CHANGED) throw ApiError.badRequest("這筆追蹤不是會議異動類型");
  if (current.state === WatchState.ACTIVE) {
    const cancelled = req.changeKind === "cancelled";
    const label = current.brandName || "這一家";
    const title = cancelled ? `${label}會議已取消` : `${label}會議改時間`;
    const body = clip(req.changeSummary, MAX_TEXT_CHARS) || (cancelled ? "這場會議已經取消。" : "這場會議的時間有異動。");
    const atMs = Number(req.occurredAtMs) > 0 ? Number(req.occurredAtMs) : nowMs;
    sql.exec(
      `UPDATE watch_rule
          SET state = ?, triggered_at_ms = ?, trigger_title = ?, trigger_body = ?,
              revision = revision + 1, updated_at = ?
        WHERE watch_id = ? AND state = ?`,
      WatchState.TRIGGERED,
      atMs,
      title,
      body,
      new Date(nowMs).toISOString(),
      watchId,
      WatchState.ACTIVE,
    );
  }
  return JSON.stringify(toJson(WatchRuleSchema, toWatchProto(workspaceId, loadWatch(sql, watchId)!)));
}

/** 列出正在盯、以及最近 7 天剛觸發的（讓手機不漏通知，用共用 ToldNotices 去重）。 */
export function listWatches(sql: SqlExecutor, workspaceId: string, nowMs: number): WatchRow[] {
  evaluateTimeWatches(sql, nowMs);
  const cutoff = nowMs - RECENT_TRIGGERED_MS;
  return rowsOf(
    sql,
    `${SELECT_WATCH}
      WHERE w.state = ? OR (w.state = ? AND w.triggered_at_ms >= ?)
      ORDER BY CASE WHEN w.state = ? THEN 0 ELSE 1 END, w.rowid DESC`,
    WatchState.ACTIVE,
    WatchState.TRIGGERED,
    cutoff,
    WatchState.ACTIVE,
  ).map(rowToWatch);
}

export function listWatchesJson(sql: SqlExecutor, workspaceId: string, nowMs: number): string {
  const watches = listWatches(sql, workspaceId, nowMs).map((row) => toWatchProto(workspaceId, row));
  return JSON.stringify(toJson(WatchListResponseSchema, create(WatchListResponseSchema, { workspaceId, watches })));
}

export function listActiveWatches(sql: SqlExecutor): WatchRow[] {
  return rowsOf(sql, `${SELECT_WATCH} WHERE w.state = ? ORDER BY w.rowid DESC`, WatchState.ACTIVE).map(rowToWatch);
}

/** 早報要交代的盯著結果：今天到期沒發生、商機結束自動停掉。 */
export function pendingWatchBriefNotices(sql: SqlExecutor, nowMs: number): WatchBriefNotice[] {
  evaluateTimeWatches(sql, nowMs);
  const today = watchDay(nowMs);
  const rows = rowsOf(
    sql,
    `${SELECT_WATCH} WHERE w.state IN (?, ?) AND w.settled_day = ? ORDER BY w.rowid`,
    WatchState.EXPIRED,
    WatchState.DEAL_CLOSED,
    today,
  ).map(rowToWatch);
  return rows.map((watch) => {
    const label = watch.brandName || "這一家";
    const message =
      watch.state === WatchState.DEAL_CLOSED
        ? `${label}商機已結束，已停止追蹤。`
        : `${label}盯到今天，沒有發生。`;
    return create(WatchBriefNoticeSchema, {
      watchId: watch.watchId,
      brandName: watch.brandName,
      dealName: watch.dealName,
      reason: watch.state,
      message,
    });
  });
}

/** 下一次時間類追蹤需要醒來的時間；沒 active 追蹤回 null。 */
export function nextWatchAlarmMs(sql: SqlExecutor, nowMs: number): number | null {
  const active = listActiveWatches(sql);
  if (active.length === 0) return null;
  const today = watchDay(nowMs);
  let earliest: number | null = null;
  const consider = (ms: number): void => {
    if (!Number.isFinite(ms)) return;
    const target = Math.max(nowMs + 1000, ms);
    earliest = earliest === null ? target : Math.min(earliest, target);
  };
  for (const watch of active) {
    if (watch.kind === WatchKind.AT_TIME) {
      if (watch.timeOfDay !== "") {
        consider(Date.parse(`${watch.targetDate}T${watch.timeOfDay}:00+08:00`));
      } else {
        consider(dayStartMs(watch.targetDate) + MORNING_HOUR_MS);
      }
    } else {
      const morning = dayStartMs(today) + MORNING_HOUR_MS;
      consider(nowMs < morning ? morning : morning + DAY);
    }
  }
  return earliest;
}
