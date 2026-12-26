/**
 * 幫我盯著（票 #434）：共用常數、型別、日期時間驗證與資料庫列轉換。
 */
import { create } from "@bufbuild/protobuf";

import {
  WatchKind,
  WatchRuleSchema,
  WatchState,
  type WatchRule,
} from "../../contract/gen/ts/missy/v2/watch_pb.js";
import { taipeiDay, textOf, type Row } from "./chatLookups";
import type { SqlExecutor } from "./migrations";

export const HOUR = 3_600_000;
export const DAY = 24 * HOUR;
export const QUIET_HOURS_END = "07:30";
export const QUIET_HOURS_START = "21:00";
export const MORNING_HOUR_MS = 7.5 * HOUR;
export const DEFAULT_WATCH_DAYS = 30;
export const MAX_QUIET_DAYS = 90;
export const MAX_TEXT_CHARS = 80;
export const MAX_LABEL_CHARS = 40;
export const RECENT_TRIGGERED_MS = 7 * DAY;

export const rowsOf = (sql: SqlExecutor, query: string, ...args: (string | number)[]): Row[] =>
  sql.exec(query, ...args).toArray() as Row[];

export const dayStartMs = (day: string): number => Date.parse(`${day}T00:00:00+08:00`);
export const watchDay = (nowMs: number): string => taipeiDay.format(nowMs);
export const daysBetween = (from: string, to: string): number => Math.round((dayStartMs(to) - dayStartMs(from)) / DAY);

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

export function clip(raw: string, max: number): string {
  return [...raw.replace(/\s+/g, " ").trim()].slice(0, max).join("");
}

export function formatShortDay(day: string): string {
  const parts = day.split("-");
  if (parts.length !== 3) return day;
  return `${Number(parts[1])}/${Number(parts[2])}`;
}

export function briefDayForSettlement(nowMs: number): string {
  const today = watchDay(nowMs);
  const morningMs = dayStartMs(today) + MORNING_HOUR_MS;
  return nowMs > morningMs ? addDays(today, 1) : today;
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
  readonly contactId: string;
  readonly anySender: boolean;
  readonly reminderText: string;
  readonly expiresOn: string;
  readonly revision: number;
  readonly createdAt: string;
  readonly updatedAt: string;
  readonly triggeredAtMs: number;
  readonly triggerTitle: string;
  readonly triggerBody: string;
  readonly triggerMailId: string;
  readonly fallbackFromMail: boolean;
  readonly movedToMorning: boolean;
  readonly settledDay: string;
  readonly previousJson: string;
}

export const SELECT_WATCH = `
  SELECT w.*, COALESCE(b.display_name, '') AS brand_name, COALESCE(d.short_name, '') AS deal_name
    FROM watch_rule w
    LEFT JOIN brand b ON b.brand_id = w.brand_id
    LEFT JOIN deal d ON d.deal_id = w.deal_id
`;

export function rowToWatch(row: Row): WatchRow {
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
    contactId: textOf(row, "contact_id"),
    anySender: Number(row["any_sender"]) === 1,
    reminderText: textOf(row, "reminder_text"),
    expiresOn: textOf(row, "expires_on"),
    revision: Number(row["revision"]),
    createdAt: textOf(row, "created_at"),
    updatedAt: textOf(row, "updated_at"),
    triggeredAtMs: Number(row["triggered_at_ms"]),
    triggerTitle: textOf(row, "trigger_title"),
    triggerBody: textOf(row, "trigger_body"),
    triggerMailId: textOf(row, "trigger_mail_id"),
    fallbackFromMail: Number(row["fallback_from_mail"]) === 1,
    movedToMorning: Number(row["moved_to_morning"]) === 1,
    settledDay: textOf(row, "settled_day"),
    previousJson: textOf(row, "previous_json"),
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
    contactId: row.contactId,
    anySender: row.anySender,
    reminderText: row.reminderText,
    expiresOn: row.expiresOn,
    revision: BigInt(row.revision),
    createdAt: row.createdAt,
    updatedAt: row.updatedAt,
    triggeredAtMs: BigInt(row.triggeredAtMs),
    triggerTitle: row.triggerTitle,
    triggerBody: row.triggerBody,
    triggerMailId: row.triggerMailId,
    fallbackFromMail: row.fallbackFromMail,
    movedToMorning: row.movedToMorning,
  });
}

export function loadWatch(sql: SqlExecutor, watchId: string): WatchRow | null {
  const row = rowsOf(sql, `${SELECT_WATCH} WHERE w.watch_id = ?`, watchId)[0];
  return row === undefined ? null : rowToWatch(row);
}

/** 建立這筆盯著的補充說明（未連 Gmail 改盯／落在安靜時段改早上／改盯任何人）。 */
export function watchCreateNote(input: {
  readonly fallbackFromMail: boolean;
  readonly quietDays: number;
  readonly movedToMorning: boolean;
  readonly anySender?: boolean;
}): string {
  if (input.fallbackFromMail) {
    return `目前還沒連 Gmail，先改盯 ${input.quietDays} 天沒有新往來。`;
  }
  if (input.movedToMorning) {
    return "這個時間在安靜時段，會改到早上 7:30 提醒你。";
  }
  if (input.anySender) {
    return "這家任何人回信都會告訴你。";
  }
  return "";
}
