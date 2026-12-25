/**
 * 票 #434：對話裡的「幫我盯著」查詢與動作解析。純函式＋唯讀查詢；實際寫入一律走 POST /v1/watches。
 */
import { WatchKind } from "../../contract/gen/ts/missy/v2/watch_pb.js";
import type { ChatBrandRef, ChatContext, ChatTarget } from "./chatProtocol";
import type { SqlExecutor } from "./migrations";
import { toTaiwanTraditional } from "./providers/opencc";
import {
  addDays,
  DEFAULT_WATCH_DAYS,
  evaluateTimeWatches,
  isQuietTimeOfDay,
  isValidDate,
  isValidTime,
  listActiveWatches,
  MAX_QUIET_DAYS,
  watchCreateNote,
  watchDay,
  type WatchRow,
} from "./watches";

export interface WatchHit {
  readonly watchId: string;
  readonly brandId: string;
  readonly brandName: string;
  readonly dealId: string;
  readonly dealName: string;
  readonly kind: WatchKind;
  readonly summary: string;
  readonly expiresOn: string;
}

export type WatchPlanned = {
  readonly action: "watch.create";
  readonly brand: ChatBrandRef;
  readonly dealId: string;
  readonly dealName: string;
  readonly kind: WatchKind;
  readonly quietDays: number;
  readonly targetDate: string;
  readonly timeOfDay: string;
  readonly contactLabel: string;
  readonly reminderText: string;
  readonly expiresOn: string;
  readonly fallbackFromMail: boolean;
  readonly movedToMorning: boolean;
};

export type NamedBrandRef = { readonly brandId: string } | { readonly newName: string };
export type DraftedWatch = Omit<WatchPlanned, "brand"> & { readonly brand: NamedBrandRef };

export function summarizeWatch(row: WatchRow): string {
  switch (row.kind) {
    case WatchKind.QUIET_DAYS:
      return `${row.quietDays} 天沒有新往來，就提醒你`;
    case WatchKind.AT_TIME: {
      const when = row.timeOfDay !== "" ? `${row.targetDate} ${row.timeOfDay}` : `${row.targetDate} 早上 7:30`;
      return row.reminderText !== "" ? `${when}，提醒你${row.reminderText}` : `${when}，提醒你`;
    }
    case WatchKind.MAIL_REPLY:
      return row.anySender ? "這家任何人回信都會告訴你" : `${row.contactLabel || "對方回信"}，就馬上告訴你`;
    case WatchKind.MEETING_CHANGED:
      return "會議改時間或取消，就馬上告訴你";
    default:
      return row.reminderText || "追蹤中";
  }
}

export function queryWatches(sql: SqlExecutor, nowMs: number, brandId?: string): WatchHit[] {
  evaluateTimeWatches(sql, nowMs);
  return listActiveWatches(sql)
    .filter((row) => brandId === undefined || row.brandId === brandId)
    .map((row) => ({
      watchId: row.watchId,
      brandId: row.brandId,
      brandName: row.brandName,
      dealId: row.dealId,
      dealName: row.dealName,
      kind: row.kind,
      summary: summarizeWatch(row),
      expiresOn: row.expiresOn,
    }));
}

const KIND_MAP: Readonly<Record<string, WatchKind>> = {
  quiet_days: WatchKind.QUIET_DAYS,
  at_time: WatchKind.AT_TIME,
  mail_reply: WatchKind.MAIL_REPLY,
  meeting_changed: WatchKind.MEETING_CHANGED,
};

const clip = (raw: string, max: number): string => [...raw.replace(/\s+/g, " ").trim()].slice(0, max).join("");

export type WatchMaterialized =
  | { readonly ok: true; readonly action: DraftedWatch; readonly note?: string }
  | { readonly ok: false; readonly reply: string };

export function parseWatchCreate(
  fields: Record<string, unknown> | null,
  context: ChatContext,
  brand: NamedBrandRef,
  target: ChatTarget | undefined,
): WatchMaterialized {
  if (fields === null) return { ok: false, reply: "要幫你盯什麼條件？" };
  const rawKind = typeof fields["kind"] === "string" ? fields["kind"].trim() : "";
  const baseKind = KIND_MAP[rawKind];
  if (baseKind === undefined) {
    return { ok: false, reply: "這件事我還盯不了。我能盯幾天沒動靜、某天某時提醒、對方回信、或會議改時間與取消。" };
  }
  const now = context.now ?? new Date();
  const today = watchDay(now.getTime());
  const gmailConnected = context.gmailConnected === true;
  const askedNoReply = fields["askedNoReply"] === true;
  const rawDays = Number(fields["quietDays"]);
  const hasDays = Number.isInteger(rawDays) && rawDays >= 1 && rawDays <= MAX_QUIET_DAYS;

  let kind = baseKind;
  let quietDays = hasDays ? rawDays : 0;
  let targetDate = typeof fields["targetDate"] === "string" ? fields["targetDate"].trim() : "";
  let timeOfDay = typeof fields["timeOfDay"] === "string" ? fields["timeOfDay"].trim() : "";
  let contactLabel = typeof fields["contactLabel"] === "string" ? clip(toTaiwanTraditional(fields["contactLabel"]), 40) : "";
  let reminderText = typeof fields["reminderText"] === "string" ? clip(toTaiwanTraditional(fields["reminderText"]), 80) : "";
  let expiresOn = typeof fields["expiresOn"] === "string" ? fields["expiresOn"].trim() : "";
  let fallbackFromMail = false;
  let movedToMorning = false;

  if (kind === WatchKind.MAIL_REPLY && !gmailConnected) {
    if (hasDays) {
      kind = WatchKind.QUIET_DAYS;
      fallbackFromMail = true;
    } else {
      return { ok: false, reply: "目前還沒連 Gmail，還不能盯對方回信；可以先盯幾天沒有新往來，或到設定連接 Gmail。" };
    }
  } else if (kind === WatchKind.QUIET_DAYS && askedNoReply && !gmailConnected) {
    fallbackFromMail = true;
  }

  if (kind === WatchKind.QUIET_DAYS) {
    if (!hasDays) return { ok: false, reply: "要幾天沒有新往來時提醒你？" };
    quietDays = rawDays;
    targetDate = "";
    timeOfDay = "";
    contactLabel = "";
    if (!isValidDate(expiresOn)) expiresOn = addDays(today, DEFAULT_WATCH_DAYS);
  } else if (kind === WatchKind.AT_TIME) {
    if (!isValidDate(targetDate)) return { ok: false, reply: "要哪一天提醒你？" };
    if (timeOfDay !== "" && !isValidTime(timeOfDay)) return { ok: false, reply: "提醒時間我不確定，要幾點提醒你？" };
    movedToMorning = isQuietTimeOfDay(timeOfDay);
    quietDays = 0;
    contactLabel = "";
    if (!isValidDate(expiresOn)) expiresOn = targetDate;
  } else if (kind === WatchKind.MAIL_REPLY) {
    quietDays = 0;
    targetDate = "";
    timeOfDay = "";
    if (!isValidDate(expiresOn)) expiresOn = addDays(today, DEFAULT_WATCH_DAYS);
  } else {
    quietDays = 0;
    targetDate = "";
    timeOfDay = "";
    contactLabel = "";
    if (!isValidDate(expiresOn)) expiresOn = addDays(today, DEFAULT_WATCH_DAYS);
  }

  const dealName = typeof fields["dealName"] === "string" ? clip(toTaiwanTraditional(fields["dealName"]), 40) : "";
  const brandId = "brandId" in brand ? brand.brandId : "";
  const dealId = target !== undefined && target.brandIds.includes(brandId) && dealName === "" ? target.dealId : "";
  const note = watchCreateNote({ fallbackFromMail, quietDays, movedToMorning });
  const action: DraftedWatch = {
    action: "watch.create",
    brand,
    dealId,
    dealName,
    kind,
    quietDays,
    targetDate,
    timeOfDay,
    contactLabel,
    reminderText,
    expiresOn,
    fallbackFromMail,
    movedToMorning,
  };
  return note === "" ? { ok: true, action } : { ok: true, action, note };
}
