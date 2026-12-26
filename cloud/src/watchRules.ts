/**
 * 幫我盯著（票 #434）：條件計算、來信／會議觸發、結案與到期、早報交代與鬧鐘排程。
 * 條件成不成立一律由程式算，不為了盯而定時叫模型。
 */
import { create, toJson } from "@bufbuild/protobuf";

import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import {
  WatchBriefNoticeSchema,
  WatchKind,
  WatchListResponseSchema,
  WatchRuleSchema,
  WatchState,
  type TriggerMeetingWatchRequest,
  type WatchBriefNotice,
} from "../../contract/gen/ts/missy/v2/watch_pb.js";
import { lastContacts } from "./chatDirectory";
import { textOf } from "./chatLookups";
import { isClosedStage } from "./dealExpectedClose";
import { ApiError } from "./errors";
import type { SqlExecutor } from "./migrations";
import {
  briefDayForSettlement,
  clip,
  DAY,
  dayStartMs,
  daysBetween,
  formatShortDay,
  loadWatch,
  MAX_LABEL_CHARS,
  MAX_TEXT_CHARS,
  MORNING_HOUR_MS,
  RECENT_TRIGGERED_MS,
  rowsOf,
  rowToWatch,
  SELECT_WATCH,
  toWatchProto,
  watchDay,
  type WatchRow,
} from "./watchCore";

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
  const briefDay = briefDayForSettlement(nowMs);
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
          briefDay,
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
        briefDay,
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
        briefDay,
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
        briefDay,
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
          const body = watch.reminderText || "今天有排定的提醒";
          sql.exec(
            `UPDATE watch_rule
                SET state = ?, triggered_at_ms = ?, trigger_title = ?, trigger_body = ?,
                    revision = revision + 1, updated_at = ?
              WHERE watch_id = ? AND state = ?`,
            WatchState.TRIGGERED,
            morningMs,
            label,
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
        const body = watch.reminderText || "提醒時間到了";
        sql.exec(
          `UPDATE watch_rule
              SET state = ?, triggered_at_ms = ?, trigger_title = ?, trigger_body = ?,
                  revision = revision + 1, updated_at = ?
            WHERE watch_id = ? AND state = ?`,
          WatchState.TRIGGERED,
          targetMs,
          label,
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

/** 既有來信同步寫入客戶信時順手檢查（不另開輪詢）：只在來信晚於建立時間且對象符合時觸發。 */
export function triggerMailWatches(
  sql: SqlExecutor,
  event: {
    readonly brandId: string;
    readonly dealId: string;
    readonly senderName: string;
    readonly senderEmail: string;
    readonly receivedMs: number;
    readonly summary: string;
    readonly mailId?: string;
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
  const senderNorm = event.senderEmail.trim().toLowerCase();
  const actualWho = clip(event.senderName || event.senderEmail, MAX_LABEL_CHARS) || "客戶";
  for (const watch of watches) {
    const createdMs = Date.parse(watch.createdAt);
    if (Number.isFinite(createdMs) && event.receivedMs < createdMs) continue;
    const label = watch.brandName || "客戶";
    let matchedSpecificContact = false;
    if (watch.contactId !== "") {
      const contact = rowsOf(sql, "SELECT email_norm, state FROM contact WHERE contact_id = ?", watch.contactId)[0];
      const activeEmail = contact !== undefined && Number(contact["state"]) === 1 ? textOf(contact, "email_norm") : "";
      if (activeEmail !== "") {
        if (senderNorm !== activeEmail) continue;
        matchedSpecificContact = true;
      }
      // 聯絡人已刪或信箱已清空：照第 2／4 條回到盯這家任何人，標題寫實際寄件人。
    }
    const title =
      matchedSpecificContact && watch.contactLabel !== ""
        ? watch.contactLabel.includes("回信")
          ? `${label}：${watch.contactLabel}`
          : `${label}：${watch.contactLabel}回信`
        : `${label}：${actualWho}回信`;
    const body = clip(event.summary, MAX_TEXT_CHARS) || `${actualWho} 剛回信。`;
    sql.exec(
      `UPDATE watch_rule
          SET state = ?, triggered_at_ms = ?, trigger_title = ?, trigger_body = ?, trigger_mail_id = ?,
              revision = revision + 1, updated_at = ?
        WHERE watch_id = ? AND state = ?`,
      WatchState.TRIGGERED,
      event.receivedMs,
      title,
      body,
      event.mailId ?? "",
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
export function listWatches(sql: SqlExecutor, _workspaceId: string, nowMs: number): WatchRow[] {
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
