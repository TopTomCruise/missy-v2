/**
 * 票 #433：來信記在這個帳號的 SQLite。只存寄件人、日期與一句短句；不是客戶的信只留信件編號
 * （同一封只處理一次用），沒有寄件人、主旨或內容。帳號檢查在 WorkspaceDO。
 */
import { create, toJson } from "@bufbuild/protobuf";
import {
  PendingMailActionKind,
  PendingMailItemSchema,
  PendingMailKind,
  type PendingMailAction,
  type PendingMailItem,
} from "../../contract/gen/ts/missy/v2/brief_pb.js";
import { GmailConnectionState } from "../../contract/gen/ts/missy/v2/gmail_pb.js";
import { MailCircleResponseSchema, MailRecordSchema, type MailRecord } from "../../contract/gen/ts/missy/v2/mail_pb.js";
import { MAX_BRAND_DISPLAY_NAME_CHARS, normalizeBrandDisplayName, UNNAMED_BRAND_DISPLAY_NAME } from "./brands";
import { taipeiDay, textOf, type Row } from "./chatLookups";
import { triggerMailWatches } from "./watches";
import { ApiError } from "./errors";
import { backfillGmailExpiredAt, loadGmailExpiry } from "./gmailStore";
import { cleanMailSummary, type MailJudgeBrand, type MailJudgement } from "./mailJudgement";
import { excerptOf, type MailMessage } from "./mailbox";
import { hasExplicitMailWatchForSender, reconcileSentEvidence, waitingMailsJsonFrom } from "./mailReplies";
import { applyMailFollowUp, resolveMailDeal } from "./mailFollowUp";
import { SENT_BLOCKING_ATTEMPTS } from "./mailSchedule";
import type { SqlExecutor } from "./migrations";

const DAY = 86_400_000;
/** 第一次連接往回讀幾天，也是等你決定的信留幾天。 */
export const MAIL_WINDOW_MS = 30 * DAY;
/** 授權過期超過 30 天沒有重新連接，從信讀來的資料自動刪；刪前 7 天起早報提醒一次。 */
export const GMAIL_EXPIRED_DELETE_MS = 30 * DAY;
export const GMAIL_EXPIRED_REMIND_BEFORE_MS = 7 * DAY;

export interface MailSyncState {
  /** 這個時間以前的「圈內」信都已列進待處理清單；還沒列完第一輪是 0。 */
  readonly cursorMs: number;
  /** 這個時間以前的所有信（含陌生寄件人）都已列進待處理清單；只在早報前那次推進。 */
  readonly earlyCursorMs: number;
  /** 寄件備份已列進待處理清單到這個時間以前（找寄過信的人與串）。 */
  readonly sentCursorMs: number;
  /** 正在列的收件匣時間窗；沒有是 0。 */
  readonly fromMs: number;
  readonly toMs: number;
  readonly pageToken: string;
  /** 正在列的寄件備份時間窗；沒有是 0。 */
  readonly sentFromMs: number;
  readonly sentToMs: number;
  readonly sentPageToken: string;
  /** 下一次鬧鐘要醒來的時間（可能是 1 分鐘後繼續消化清單）。 */
  readonly nextAtMs: number;
  /** 下一個固定時段（06:00／12:00／18:00）列信的時間。 */
  readonly nextSlotAtMs: number;
  /** 第一次連接那一刻：更早收到的信只記往來。 */
  readonly quietBeforeMs: number;
  /** 列信連著幾次失敗（清單還沒消化完不算失敗）。 */
  readonly failures: number;
}

export type MailQueueKind = "inbox" | "sent";

export interface MailQueueItem {
  readonly messageId: string;
  readonly kind: MailQueueKind;
  readonly threadId: string;
  readonly scanAll: boolean;
  readonly attempts: number;
  readonly nextAtMs: number;
  readonly enqueuedMs: number;
  readonly receivedMs: number;
}

const rowsOf = (sql: SqlExecutor, query: string, ...args: (string | number)[]): Row[] => sql.exec(query, ...args).toArray() as Row[];

export function loadMailSync(sql: SqlExecutor): MailSyncState {
  const row = rowsOf(sql, "SELECT * FROM mail_sync WHERE id = 1")[0];
  const number = (key: string): number => Number(row?.[key] ?? 0);
  return {
    cursorMs: number("cursor_ms"),
    earlyCursorMs: number("early_cursor_ms"),
    sentCursorMs: number("sent_cursor_ms"),
    fromMs: number("from_ms"),
    toMs: number("to_ms"),
    pageToken: row === undefined ? "" : textOf(row, "page_token"),
    sentFromMs: number("sent_from_ms"),
    sentToMs: number("sent_to_ms"),
    sentPageToken: row === undefined ? "" : textOf(row, "sent_page_token"),
    nextAtMs: number("next_at"),
    nextSlotAtMs: number("next_slot_at"),
    quietBeforeMs: number("quiet_before_ms"),
    failures: number("failures"),
  };
}

export function saveMailSync(sql: SqlExecutor, state: MailSyncState): void {
  sql.exec(
    `INSERT INTO mail_sync (
       id, cursor_ms, early_cursor_ms, sent_cursor_ms,
       from_ms, to_ms, page_token,
       sent_from_ms, sent_to_ms, sent_page_token,
       next_at, next_slot_at, quiet_before_ms, failures
     )
     VALUES (1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT (id) DO UPDATE SET
       cursor_ms = excluded.cursor_ms, early_cursor_ms = excluded.early_cursor_ms, sent_cursor_ms = excluded.sent_cursor_ms,
       from_ms = excluded.from_ms, to_ms = excluded.to_ms, page_token = excluded.page_token,
       sent_from_ms = excluded.sent_from_ms, sent_to_ms = excluded.sent_to_ms, sent_page_token = excluded.sent_page_token,
       next_at = excluded.next_at, next_slot_at = excluded.next_slot_at,
       quiet_before_ms = excluded.quiet_before_ms, failures = excluded.failures`,
    state.cursorMs,
    state.earlyCursorMs,
    state.sentCursorMs,
    state.fromMs,
    state.toMs,
    state.pageToken,
    state.sentFromMs,
    state.sentToMs,
    state.sentPageToken,
    state.nextAtMs,
    state.nextSlotAtMs,
    state.quietBeforeMs,
    state.failures,
  );
}

/** 把列到的信件編號放進待處理清單（不存寄件人與內容）；重複編號不覆蓋試過幾次。 */
export function enqueueMailQueue(
  sql: SqlExecutor,
  items: readonly { readonly messageId: string; readonly kind: MailQueueKind; readonly threadId: string; readonly scanAll: boolean }[],
  nowMs: number,
): void {
  for (const item of items) {
    sql.exec(
      `INSERT INTO mail_queue (message_id, kind, thread_id, scan_all, attempts, next_at, enqueued_ms)
       VALUES (?, ?, ?, ?, 0, 0, ?)
       ON CONFLICT (message_id, kind) DO UPDATE SET
         scan_all = MAX(mail_queue.scan_all, excluded.scan_all),
         thread_id = CASE WHEN excluded.thread_id != '' THEN excluded.thread_id ELSE mail_queue.thread_id END`,
      item.messageId,
      item.kind,
      item.threadId,
      item.scanAll ? 1 : 0,
      nowMs,
    );
  }
}

/** 撈現在到期要處理的信：還沒看過的收件匣 → 寄件備份 → 延後／重試的收件匣（避免陌生信塞滿 50 格餓死寄件備份）。 */
export function dueMailQueue(sql: SqlExecutor, nowMs: number, limit = 50): MailQueueItem[] {
  return rowsOf(
    sql,
    `SELECT message_id, kind, thread_id, scan_all, attempts, next_at, enqueued_ms, received_ms
       FROM mail_queue
      WHERE next_at <= ?
      ORDER BY CASE
        WHEN kind = 'inbox' AND next_at = 0 THEN 0
        WHEN kind = 'sent' THEN 1
        ELSE 2
      END, next_at ASC, enqueued_ms DESC, message_id ASC
      LIMIT ?`,
    nowMs,
    limit,
  ).map((row) => ({
    messageId: textOf(row, "message_id"),
    kind: textOf(row, "kind") as MailQueueKind,
    threadId: textOf(row, "thread_id"),
    scanAll: Number(row["scan_all"]) === 1,
    attempts: Number(row["attempts"]),
    nextAtMs: Number(row["next_at"]),
    enqueuedMs: Number(row["enqueued_ms"]),
    receivedMs: Number(row["received_ms"]),
  }));
}

export function setMailQueueReceivedMs(sql: SqlExecutor, messageId: string, kind: MailQueueKind, receivedMs: number): void {
  sql.exec(
    "UPDATE mail_queue SET received_ms = ? WHERE message_id = ? AND kind = ? AND received_ms = 0",
    receivedMs,
    messageId,
    kind,
  );
}

export function finishMailQueueItem(sql: SqlExecutor, messageId: string, kind: MailQueueKind): void {
  sql.exec("DELETE FROM mail_queue WHERE message_id = ? AND kind = ?", messageId, kind);
}

export function retryMailQueueItem(sql: SqlExecutor, messageId: string, kind: MailQueueKind, attempts: number, nextAtMs: number): void {
  sql.exec("UPDATE mail_queue SET attempts = ?, next_at = ? WHERE message_id = ? AND kind = ?", attempts, nextAtMs, messageId, kind);
}

export function nextMailQueueMs(sql: SqlExecutor): number | null {
  const value = rowsOf(sql, "SELECT MIN(next_at) AS at FROM mail_queue")[0]?.["at"];
  return typeof value === "number" ? value : null;
}

export function mailQueueCount(sql: SqlExecutor): number {
  return Number(rowsOf(sql, "SELECT COUNT(*) AS count FROM mail_queue")[0]?.["count"] ?? 0);
}

/** 還值得讓別人等的寄件備份；一直讀不到的那封不算。 */
export function hasSentQueue(sql: SqlExecutor): boolean {
  return rowsOf(sql, "SELECT 1 FROM mail_queue WHERE kind = 'sent' AND attempts < ? LIMIT 1", SENT_BLOCKING_ATTEMPTS).length > 0;
}

/** 寄件備份還有沒讀到的（含一直讀不到的）：這時對不上的回信不能定案。 */
export function hasUnreadSent(sql: SqlExecutor): boolean {
  return loadMailSync(sql).sentToMs > 0 || rowsOf(sql, "SELECT 1 FROM mail_queue WHERE kind = 'sent' LIMIT 1").length > 0;
}

/** 重新連接 Gmail：舊那一版讀到一半的時間窗作廢、游標留著，馬上再讀一次。 */
export function resetMailSyncOnConnect(sql: SqlExecutor): void {
  const sync = loadMailSync(sql);
  saveMailSync(sql, {
    ...sync,
    fromMs: 0,
    toMs: 0,
    pageToken: "",
    sentFromMs: 0,
    sentToMs: 0,
    sentPageToken: "",
    nextAtMs: 0,
    nextSlotAtMs: 0,
    failures: 0,
  });
}

/** 下一次要為了讀信或消化佇列叫醒鬧鐘的時間。 */
export function nextMailAlarmMs(sql: SqlExecutor, connected: boolean, nowMs: number): number | null {
  if (!connected) return null;
  const mailSyncNext = loadMailSync(sql).nextAtMs;
  if (mailSyncNext > 0) return mailSyncNext;
  const queueRaw = nextMailQueueMs(sql);
  return queueRaw === null ? nowMs : Math.max(queueRaw, nowMs);
}

export const mailSeen = (sql: SqlExecutor, messageId: string): boolean =>
  rowsOf(sql, "SELECT 1 FROM mail_seen WHERE message_id = ?", messageId).length > 0;

export function markMailSeen(sql: SqlExecutor, messageId: string, receivedMs: number): void {
  sql.exec("INSERT OR IGNORE INTO mail_seen (message_id, received_ms) VALUES (?, ?)", messageId, receivedMs);
}

/** 過期的一次清掉：等你決定的信留 30 天；信件編號超過讀信範圍就用不到。回傳放棄了幾封沒讀成的。 */
export function purgeMail(sql: SqlExecutor, nowMs: number): { readonly inbox: number; readonly sent: number } {
  const dropped = rowsOf(sql, "SELECT SUM(kind = 'inbox') AS inbox, SUM(kind = 'sent') AS sent FROM mail_queue WHERE enqueued_ms <= ?", nowMs - MAIL_WINDOW_MS - DAY)[0];
  sql.exec("DELETE FROM mail_pending WHERE received_ms <= ?", nowMs - MAIL_WINDOW_MS);
  sql.exec("DELETE FROM mail_seen WHERE received_ms <= ?", nowMs - MAIL_WINDOW_MS - DAY);
  sql.exec("DELETE FROM mail_queue WHERE enqueued_ms <= ?", nowMs - MAIL_WINDOW_MS - DAY);
  sql.exec("DELETE FROM mail_sent_recipient WHERE sent_ms <= ?", nowMs - MAIL_WINDOW_MS - DAY);
  sql.exec("DELETE FROM mail_unverified WHERE received_ms <= ?", nowMs - MAIL_WINDOW_MS);
  return { inbox: Number(dropped?.["inbox"] ?? 0), sent: Number(dropped?.["sent"] ?? 0) };
}

export function nextMailPurgeMs(sql: SqlExecutor, workspaceId = ""): number | null {
  const pendingValue = rowsOf(sql, "SELECT MIN(received_ms) AS at FROM mail_pending")[0]?.["at"];
  const pendingAt = typeof pendingValue === "number" ? pendingValue + MAIL_WINDOW_MS : null;
  if (workspaceId === "") return pendingAt;
  const expiry = loadGmailExpiry(sql, workspaceId);
  const expiredAt =
    expiry !== null && expiry.state === GmailConnectionState.EXPIRED && expiry.expiredAtMs > 0 && hasAnyMailData(sql)
      ? expiry.expiredAtMs + GMAIL_EXPIRED_DELETE_MS
      : null;
  if (pendingAt === null) return expiredAt;
  return expiredAt === null ? pendingAt : Math.min(pendingAt, expiredAt);
}

function hasAnyMailData(sql: SqlExecutor): boolean {
  return (
    rowsOf(sql, "SELECT 1 FROM mail_record LIMIT 1").length > 0 ||
    rowsOf(sql, "SELECT 1 FROM mail_pending LIMIT 1").length > 0 ||
    rowsOf(sql, "SELECT 1 FROM mail_known_sender LIMIT 1").length > 0 ||
    rowsOf(sql, "SELECT 1 FROM mail_sender_choice LIMIT 1").length > 0 ||
    rowsOf(sql, "SELECT 1 FROM mail_sent_recipient LIMIT 1").length > 0 ||
    rowsOf(sql, "SELECT 1 FROM mail_replied_sender LIMIT 1").length > 0 ||
    rowsOf(sql, "SELECT 1 FROM mail_unverified LIMIT 1").length > 0
  );
}

/** 授權過期滿 30 天沒有重新連接：自動刪掉從信讀來的所有資料。升級前已過期但沒記時間的，先從這次補記。 */
export function enforceGmailExpiry(sql: SqlExecutor, workspaceId: string, nowMs: number): boolean {
  const expiry = loadGmailExpiry(sql, workspaceId);
  if (expiry === null || expiry.state !== GmailConnectionState.EXPIRED) return false;
  if (expiry.expiredAtMs <= 0) {
    backfillGmailExpiredAt(sql, workspaceId, nowMs);
    return false;
  }
  if (nowMs - expiry.expiredAtMs < GMAIL_EXPIRED_DELETE_MS) return false;
  if (!hasAnyMailData(sql)) return false;
  forgetMail(sql);
  return true;
}

/** 刪前 7 天起的早報單次提醒；讀早報本身不算已看，要使用者實際看到並 ack 後，隔天才不再提醒。 */
export function gmailExpiryNotice(sql: SqlExecutor, workspaceId: string, nowMs: number): string {
  const expiry = loadGmailExpiry(sql, workspaceId);
  if (expiry === null || expiry.state !== GmailConnectionState.EXPIRED) return "";
  if (!hasAnyMailData(sql)) return "";
  const expiredAtMs = expiry.expiredAtMs > 0 ? expiry.expiredAtMs : nowMs;
  if (expiry.expiredAtMs <= 0) backfillGmailExpiredAt(sql, workspaceId, nowMs);
  const remainingMs = expiredAtMs + GMAIL_EXPIRED_DELETE_MS - nowMs;
  if (remainingMs <= 0 || remainingMs > GMAIL_EXPIRED_REMIND_BEFORE_MS) return "";
  const today = taipeiDay.format(nowMs);
  if (expiry.expiryRemindedMs > 0 && taipeiDay.format(expiry.expiryRemindedMs) !== today) {
    return "";
  }
  const daysLeft = Math.max(1, Math.ceil(remainingMs / DAY));
  return `Gmail 授權已過期，${daysLeft} 天後將自動刪除從信讀來的紀錄；重新連接即可保留。`;
}
/**
 * 來信日期抄到別處的兩份：
 * 1. 讀過信那幾家的早報卡（理由寫得出「N 天沒有新往來」）。按過「明天再提」的列只清文字，今天照樣不冒出來。
 * 2. 回執裡存的整包商機：「上次聯絡」改回自己寫的紀錄那天，回執本身留著給重送。
 */
function scrubMailDates(sql: SqlExecutor): void {
  const read = "SELECT deal_id FROM deal WHERE brand_id IN (SELECT brand_id FROM mail_record UNION SELECT brand_id FROM mail_followup)";
  sql.exec(`DELETE FROM morning_brief_item WHERE state != 'snoozed' AND deal_id IN (${read})`);
  sql.exec(
    `UPDATE morning_brief_item SET reason = '', next_step = '', basis_json = CASE todo_id WHEN '' THEN '' ELSE basis_json END
      WHERE deal_id IN (${read})`,
  );
  sql.exec(
    `UPDATE receipt SET receipt_json = json_set(receipt_json, '$.deal.lastNoteOn',
       COALESCE((SELECT MAX(occurred_on) FROM deal_note WHERE deal_id = json_extract(receipt_json, '$.deal.dealId')), ''))
      WHERE json_extract(receipt_json, '$.deal.lastNoteOn') IS NOT NULL`,
  );
}

/**
 * 中斷 Gmail：從信裡讀來的、和由來信日期推出來的一起拿掉（Google 條款 2(d)：中斷後不留取得的資料）。
 * 自己寫的紀錄與待辦不動。
 */
export function forgetMail(sql: SqlExecutor): void {
  scrubMailDates(sql);
  sql.exec("DELETE FROM mail_sync");
  sql.exec("DELETE FROM mail_seen");
  sql.exec("DELETE FROM mail_queue");
  sql.exec("DELETE FROM mail_pending");
  sql.exec("DELETE FROM mail_record");
  sql.exec("DELETE FROM mail_known_sender");
  sql.exec("DELETE FROM mail_sent_thread");
  sql.exec("DELETE FROM mail_sent_recipient");
  sql.exec("DELETE FROM mail_replied_sender");
  sql.exec("DELETE FROM mail_unverified");
  sql.exec("DELETE FROM mail_backfill_state");
  sql.exec("DELETE FROM mail_sender_choice"); sql.exec("DELETE FROM mail_followup"); sql.exec("DELETE FROM followup_eval_state");
}

export { hasExplicitMailWatchForSender } from "./mailReplies";
export type SenderChoice = { readonly choice: "brand"; readonly brandId: string } | { readonly choice: "not_customer" };

export function loadSenderChoice(sql: SqlExecutor, email: string): SenderChoice | null {
  const normalized = email.trim().toLowerCase();
  if (normalized === "") return null;
  const row = rowsOf(sql, "SELECT choice, brand_id FROM mail_sender_choice WHERE email = ?", normalized)[0];
  if (row === undefined) return null;
  if (textOf(row, "choice") === "not_customer") return { choice: "not_customer" };
  const brandId = textOf(row, "brand_id");
  if (brandId === "") return null;
  if (rowsOf(sql, "SELECT 1 FROM brand WHERE brand_id = ?", brandId).length === 0) return null;
  return { choice: "brand", brandId };
}

export function saveSenderChoice(
  sql: SqlExecutor,
  email: string,
  choice: "brand" | "not_customer",
  brandId: string,
  nowMs: number,
): void {
  const normalized = email.trim().toLowerCase();
  if (normalized === "") return;
  sql.exec(
    `INSERT INTO mail_sender_choice (email, choice, brand_id, chosen_ms)
     VALUES (?, ?, ?, ?)
     ON CONFLICT (email) DO UPDATE SET choice = excluded.choice, brand_id = excluded.brand_id, chosen_ms = excluded.chosen_ms`,
    normalized,
    choice,
    brandId,
    nowMs,
  );
}

/** 早報裡的待確認來信：兩品牌聯絡人與陌生寄件人（新到舊，最多 10 封）。 */
export function listPendingMails(sql: SqlExecutor): PendingMailItem[] {
  const rows = rowsOf(
    sql,
    `SELECT mail_pending.* FROM mail_pending
      JOIN mail_replied_sender ON mail_replied_sender.email = LOWER(TRIM(mail_pending.sender_email))
      WHERE mail_pending.received_ms >= mail_replied_sender.first_reply_ms
      ORDER BY mail_pending.received_ms DESC, mail_pending.message_id LIMIT 10`,
  );
  const brandNames = new Map(
    rowsOf(sql, "SELECT brand_id, display_name FROM brand").map((row) => [textOf(row, "brand_id"), textOf(row, "display_name")]),
  );
  return rows.map((row) => {
    const rawIds = JSON.parse(textOf(row, "brand_ids_json") || "[]") as unknown;
    const ids = Array.isArray(rawIds) ? rawIds.filter((id): id is string => typeof id === "string") : [];
    const candidates = ids.flatMap((brandId) => {
      const brandName = brandNames.get(brandId);
      return brandName === undefined ? [] : [{ brandId, brandName }];
    });
    const summary = textOf(row, "summary");
    return create(PendingMailItemSchema, {
      mailId: textOf(row, "message_id"),
      kind: textOf(row, "kind") === "unknown" ? PendingMailKind.UNKNOWN : PendingMailKind.AMBIGUOUS,
      senderName: textOf(row, "sender_name"),
      senderEmail: textOf(row, "sender_email"),
      receivedOn: textOf(row, "day"),
      excerpt: summary || textOf(row, "excerpt"),
      excerptIsSummary: summary !== "",
      candidates,
    });
  });
}

/** 把寄件人名字整理成合法品牌名：清控制字元、超過 40 字就縮短，避免早報卡死。 */
function senderBrandDisplayName(...candidates: readonly string[]): string {
  for (const raw of candidates) {
    const cleaned = raw.replace(/[\u0000-\u001f\u007f]+/g, " ").trim();
    const shortened = [...cleaned].slice(0, MAX_BRAND_DISPLAY_NAME_CHARS).join("").trim();
    const checked = normalizeBrandDisplayName(shortened);
    if (checked.ok) return checked.value;
  }
  return UNNAMED_BRAND_DISPLAY_NAME;
}

/** 處理早報上的來信按鈕（冪等）：歸到某品牌／新增品牌／不是客戶，並記住這個寄件人。 */
export function applyPendingMailAction(
  sql: SqlExecutor,
  mailId: string,
  action: PendingMailAction,
  nowMs: number,
  mintBrandId: () => string,
): { readonly ok: true } {
  const row = rowsOf(sql, "SELECT * FROM mail_pending WHERE message_id = ?", mailId)[0];
  if (row === undefined) return { ok: true };
  const senderEmail = textOf(row, "sender_email");
  const normalizedSender = senderEmail.trim().toLowerCase();
  const senderName = textOf(row, "sender_name");
  const relatedRows =
    normalizedSender === ""
      ? [row]
      : rowsOf(sql, "SELECT * FROM mail_pending WHERE LOWER(sender_email) = ?", normalizedSender);

  if (action.kind === PendingMailActionKind.NOT_CUSTOMER) {
    saveSenderChoice(sql, senderEmail, "not_customer", "", nowMs);
    if (normalizedSender === "") {
      sql.exec("DELETE FROM mail_pending WHERE message_id = ?", mailId);
    } else {
      sql.exec("DELETE FROM mail_pending WHERE LOWER(sender_email) = ?", normalizedSender);
    }
    return { ok: true };
  }
  let brandId = action.brandId.trim();
  if (action.kind === PendingMailActionKind.CREATE_BRAND) {
    const displayName = senderBrandDisplayName(action.brandName, senderName, senderEmail);
    brandId = mintBrandId();
    const nowIso = new Date(nowMs).toISOString();
    sql.exec(
      "INSERT INTO brand (brand_id, display_name, revision, created_at, updated_at, listed) VALUES (?, ?, 1, ?, ?, 1)",
      brandId,
      displayName,
      nowIso,
      nowIso,
    );
  } else if (action.kind === PendingMailActionKind.ASSIGN_BRAND) {
    if (brandId === "" || rowsOf(sql, "SELECT 1 FROM brand WHERE brand_id = ?", brandId).length === 0) {
      throw ApiError.notFound("找不到這個品牌");
    }
  } else {
    throw ApiError.badRequest("不支援的來信動作");
  }
  saveSenderChoice(sql, senderEmail, "brand", brandId, nowMs);
  for (const target of relatedRows) {
    const targetMailId = textOf(target, "message_id");
    const dealId = resolveMailDeal(sql, brandId, textOf(target, "thread_id"));
    const inserted = sql.exec(
      `INSERT OR IGNORE INTO mail_record (message_id, brand_id, deal_id, sender_email, sender_name, received_ms, day, excerpt, waiting, thread_id, summary)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)`,
      targetMailId,
      brandId,
      dealId,
      textOf(target, "sender_email"),
      textOf(target, "sender_name"),
      Number(target["received_ms"]),
      textOf(target, "day"),
      textOf(target, "excerpt"),
      textOf(target, "thread_id"),
      textOf(target, "summary"),
    );
    if (inserted.rowsWritten > 0) {
      triggerMailWatches(sql, {
        brandId,
        dealId,
        senderName: textOf(target, "sender_name"),
        senderEmail: textOf(target, "sender_email"),
        receivedMs: Number(target["received_ms"]),
        summary: textOf(target, "summary") || textOf(target, "excerpt"),
        mailId: targetMailId,
        nowMs,
      });
    }
  }
  if (normalizedSender === "") {
    sql.exec("DELETE FROM mail_pending WHERE message_id = ?", mailId);
  } else {
    sql.exec("DELETE FROM mail_pending WHERE LOWER(sender_email) = ?", normalizedSender);
  }
  return { ok: true };
}
/** 只有真的看得到「同一串寄出之後沒有新回信」且目前連著 Gmail，才回天數；否則回 null。 */
export function sentNoReplyDaysForDeal(sql: SqlExecutor, workspaceId: string, dealId: string, today: string): number | null {
  const expiry = loadGmailExpiry(sql, workspaceId);
  if (expiry === null || expiry.state !== GmailConnectionState.CONNECTED) return null;
  const rows = rowsOf(
    sql,
    `SELECT mail_sent_thread.last_sent_ms AS last_sent_ms, MAX(mail_record.received_ms) AS last_received_ms
       FROM mail_record
       JOIN mail_sent_thread ON mail_sent_thread.thread_id = mail_record.thread_id
       JOIN mail_replied_sender ON mail_replied_sender.email = LOWER(TRIM(mail_record.sender_email))
        AND mail_record.received_ms >= mail_replied_sender.first_reply_ms
      WHERE mail_record.deal_id = ? AND mail_record.thread_id != ''
      GROUP BY mail_record.thread_id
      HAVING mail_sent_thread.last_sent_ms > MAX(mail_record.received_ms)
      ORDER BY mail_sent_thread.last_sent_ms DESC
      LIMIT 1`,
    dealId,
  );
  const lastSentMs = Number(rows[0]?.["last_sent_ms"] ?? 0);
  if (lastSentMs <= 0) return null;
  const dealBrand = rowsOf(sql, "SELECT brand_id FROM deal WHERE deal_id = ?", dealId)[0];
  const brandId = dealBrand === undefined ? "" : textOf(dealBrand, "brand_id");
  if (brandId !== "") {
    const latestBrandMailMs = Number(
      rowsOf(sql, "SELECT COALESCE(MAX(received_ms), 0) AS ms FROM mail_record WHERE brand_id = ?", brandId)[0]?.["ms"] ?? 0,
    );
    if (latestBrandMailMs >= lastSentMs) return null;
  }
  const sentDay = taipeiDay.format(lastSentMs);
  const days = Math.round((Date.parse(`${today}T00:00:00+08:00`) - Date.parse(`${sentDay}T00:00:00+08:00`)) / DAY);
  return days >= 1 ? days : null;
}

/** 記下一封自己寄出的信的收件人與討論串（不存主旨或內文）；同時把這串更早的「等你回覆」清掉。 */
export function recordSentMail(
  sql: SqlExecutor,
  input: {
    readonly messageId: string;
    readonly threadId: string;
    readonly sentMs: number;
    readonly ownEmail: string;
    readonly recipients: readonly { readonly email: string; readonly name: string }[];
    readonly nowMs: number;
  },
): void {
  if (input.threadId !== "") {
    sql.exec(
      `INSERT INTO mail_sent_thread (thread_id, last_sent_ms) VALUES (?, ?)
       ON CONFLICT (thread_id) DO UPDATE SET last_sent_ms = MAX(mail_sent_thread.last_sent_ms, excluded.last_sent_ms)`,
      input.threadId,
      input.sentMs,
    );
    // 使用者已經自己回了：同一串更早收到的信不再算「等回覆」。
    sql.exec("UPDATE mail_record SET waiting = 0 WHERE thread_id = ? AND received_ms <= ? AND waiting != 0", input.threadId, input.sentMs);
  }
  const own = input.ownEmail.toLowerCase();
  for (const recipient of input.recipients) {
    const email = recipient.email.toLowerCase();
    if (email === "" || email === own) continue;
    if (input.threadId !== "") {
      sql.exec(
        `INSERT OR IGNORE INTO mail_sent_recipient (sent_message_id, thread_id, recipient_email, sent_ms)
         VALUES (?, ?, ?, ?)`,
        input.messageId,
        input.threadId,
        email,
        input.sentMs,
      );
    }
    sql.exec(
      `INSERT INTO mail_known_sender (email, name, seen_ms) VALUES (?, ?, ?)
       ON CONFLICT (email) DO UPDATE SET
         name = CASE WHEN excluded.name != '' THEN excluded.name ELSE mail_known_sender.name END,
         seen_ms = MAX(mail_known_sender.seen_ms, excluded.seen_ms)`,
      email,
      recipient.name,
      input.sentMs,
    );
  }
  reconcileSentEvidence(sql, {
    messageId: input.messageId,
    threadId: input.threadId,
    sentMs: input.sentMs,
    recipients: input.recipients,
    nowMs: input.nowMs,
  });
}

export function isSentThread(sql: SqlExecutor, threadId: string): boolean {
  return threadId !== "" && rowsOf(sql, "SELECT 1 FROM mail_sent_thread WHERE thread_id = ?", threadId).length > 0;
}

export function userRepliedAfter(sql: SqlExecutor, threadId: string, receivedMs: number): boolean {
  if (threadId === "") return false;
  const value = rowsOf(sql, "SELECT last_sent_ms FROM mail_sent_thread WHERE thread_id = ?", threadId)[0]?.["last_sent_ms"];
  return typeof value === "number" && value >= receivedMs;
}

export function isSentRecipient(sql: SqlExecutor, email: string): boolean {
  return email !== "" && rowsOf(sql, "SELECT 1 FROM mail_known_sender WHERE email = ?", email.toLowerCase()).length > 0;
}

export function isRememberedBrandSender(sql: SqlExecutor, email: string): boolean {
  return email !== "" && loadSenderChoice(sql, email)?.choice === "brand";
}

/** 給門鈴（#453）比對：已存聯絡人、寄過信的人或已歸品牌的寄件人（比對完整信箱或完整名稱）才值得去查 Gmail。 */
export function matchesMailCircle(sql: SqlExecutor, hint: { readonly email?: string; readonly name?: string }): boolean {
  const email = (hint.email ?? "").trim().toLowerCase();
  if (email !== "") {
    if (brandsOfSender(sql, email).length > 0 || isSentRecipient(sql, email) || isRememberedBrandSender(sql, email)) return true;
  }
  const name = (hint.name ?? "").trim();
  if (name === "") return false;
  const contactHit = rowsOf(sql, "SELECT 1 FROM contact WHERE state = 1 AND lower(trim(name)) = lower(?) LIMIT 1", name).length > 0;
  if (contactHit) return true;
  if (rowsOf(sql, "SELECT 1 FROM mail_known_sender WHERE lower(trim(name)) = lower(?) LIMIT 1", name).length > 0) return true;
  return (
    rowsOf(
      sql,
      `SELECT 1 FROM mail_record
         JOIN mail_sender_choice ON LOWER(mail_record.sender_email) = mail_sender_choice.email
         JOIN brand ON brand.brand_id = mail_sender_choice.brand_id
        WHERE mail_sender_choice.choice = 'brand' AND LOWER(trim(mail_record.sender_name)) = LOWER(?)
        LIMIT 1`,
      name,
    ).length > 0
  );
}

export function listBrandsForJudge(sql: SqlExecutor): MailJudgeBrand[] {
  return rowsOf(sql, "SELECT brand_id, display_name FROM brand ORDER BY brand_id").map((row) => ({
    brandId: textOf(row, "brand_id"),
    name: textOf(row, "display_name"),
  }));
}

/** 這個寄件人是哪幾個品牌的聯絡人（完整信箱比對，不看網域）。 */
export function brandsOfSender(sql: SqlExecutor, email: string): { brandId: string; name: string }[] {
  return rowsOf(
    sql,
    `SELECT contact_brand.brand_id AS brand_id, contact.name AS name FROM contact
       JOIN contact_brand ON contact_brand.contact_id = contact.contact_id
      WHERE contact.state = 1 AND contact.email_norm = ? ORDER BY contact_brand.brand_id`,
    email,
  ).map((row) => ({ brandId: textOf(row, "brand_id"), name: textOf(row, "name") }));
}

/**
 * 存下模型判斷後的來信。不是客戶的信不呼叫這裡（什麼都不留）。
 * - 單一品牌聯絡人（或圈內且模型指得出唯一品牌）：記進 mail_record，依 judgement.waitingForReply 記要不要響。
 * - 兩品牌聯絡人：一定進 mail_pending(kind='ambiguous')，等使用者按按鈕選，絕不自動歸入或響。
 * - 不在圈內的陌生寄件人但像客戶：一定進 mail_pending(kind='unknown')，絕不響，留給早報問（模型的 brandId 僅作候選提示）。
 */
export function recordJudgedMail(
  sql: SqlExecutor,
  mail: MailMessage,
  judgement: MailJudgement,
  contacts: readonly { readonly brandId: string; readonly name: string }[],
  inCircle = contacts.length > 0,
  applyFollowUp = true,
): void {
  if (!judgement.isCustomer) return;
  const senderName = contacts[0]?.name || mail.senderName || mail.senderEmail;
  const day = taipeiDay.format(mail.receivedMs);
  const summary = judgement.summary;
  const excerpt = summary !== "" ? "" : cleanMailSummary(excerptOf(mail));
  if (contacts.length > 1) {
    sql.exec(
      `INSERT OR IGNORE INTO mail_pending (message_id, sender_email, sender_name, received_ms, day, excerpt, brand_ids_json, kind, thread_id, summary, waiting)
       VALUES (?, ?, ?, ?, ?, ?, ?, 'ambiguous', ?, ?, 0)`,
      mail.id,
      mail.senderEmail,
      senderName,
      mail.receivedMs,
      day,
      excerpt,
      JSON.stringify(contacts.map((brand) => brand.brandId)),
      mail.threadId,
      summary,
    );
    return;
  }
  const brandId = contacts.length === 1 ? contacts[0]!.brandId : inCircle ? judgement.brandId : null;
  if (brandId === null) {
    const hints = judgement.brandId === null ? [] : [judgement.brandId];
    sql.exec(
      `INSERT OR IGNORE INTO mail_pending (message_id, sender_email, sender_name, received_ms, day, excerpt, brand_ids_json, kind, thread_id, summary, waiting)
       VALUES (?, ?, ?, ?, ?, ?, ?, 'unknown', ?, ?, 0)`,
      mail.id,
      mail.senderEmail,
      senderName,
      mail.receivedMs,
      day,
      excerpt,
      JSON.stringify(hints),
      mail.threadId,
      summary,
    );
    return;
  }
  const dealId = resolveMailDeal(sql, brandId, mail.threadId);
  const inserted = sql.exec(
    `INSERT OR IGNORE INTO mail_record (message_id, brand_id, deal_id, sender_email, sender_name, received_ms, day, excerpt, waiting, thread_id, summary)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    mail.id,
    brandId,
    dealId,
    mail.senderEmail,
    senderName,
    mail.receivedMs,
    day,
    excerpt,
    judgement.waitingForReply ? 1 : 0,
    mail.threadId,
    summary,
  );
  if (inserted.rowsWritten > 0) {
    if (applyFollowUp) applyMailFollowUp(sql, { brandId, dealId, threadId: mail.threadId, messageId: mail.id, receivedMs: mail.receivedMs, followUp: judgement.followUp ?? null, nowMs: mail.receivedMs });
    triggerMailWatches(sql, {
      brandId,
      dealId,
      senderName,
      senderEmail: mail.senderEmail,
      receivedMs: mail.receivedMs,
      summary: summary || excerpt,
      mailId: mail.id,
      nowMs: mail.receivedMs,
    });
  }
}

/**
 * 一封認得出不是廣告的信：已知聯絡人只有一個品牌就記成往來；兩個品牌先放著等使用者選；
 * 其他什麼都不留。呼叫端包在交易裡。
 */
export function recordMail(sql: SqlExecutor, mail: MailMessage): void {
  const brands = brandsOfSender(sql, mail.senderEmail);
  const first = brands[0];
  if (first === undefined) return;
  recordJudgedMail(
    sql,
    mail,
    { isCustomer: true, brandId: brands.length === 1 ? first.brandId : null, waitingForReply: false, summary: "", followUp: null },
    brands,
  );
}

/** 歸在這一案的來信（新到舊）。品牌還沒有案子時記下的、或那一案已經不在的，跟著品牌走。 */
const OF_DEAL = `FROM mail_record WHERE deal_id = ?1 OR (brand_id = (SELECT brand_id FROM deal WHERE deal_id = ?1)
  AND deal_id NOT IN (SELECT deal_id FROM deal))`;

export function mailMessages(sql: SqlExecutor, dealId: string): MailRecord[] {
  return rowsOf(sql, `SELECT * ${OF_DEAL} ORDER BY received_ms DESC, message_id`, dealId).map((row) => {
    const summary = textOf(row, "summary");
    return create(MailRecordSchema, {
      mailId: textOf(row, "message_id"),
      senderName: textOf(row, "sender_name"),
      senderEmail: textOf(row, "sender_email"),
      receivedOn: textOf(row, "day"),
      excerpt: summary || textOf(row, "excerpt"),
      excerptIsSummary: summary !== "",
      waitingForReply: Number(row["waiting"]) === 1,
    });
  });
}

/** 給手機通知用的「正在等回覆的客戶來信」；寄件備份還沒消化完時回空。 */
export function waitingMailsJson(sql: SqlExecutor): string {
  const blocked = hasSentQueue(sql) || loadMailSync(sql).sentToMs > 0;
  return waitingMailsJsonFrom(sql, blocked);
}

export function lastMailOn(sql: SqlExecutor, dealId: string): string {
  const day = rowsOf(sql, `SELECT MAX(day) AS day ${OF_DEAL}`, dealId)[0]?.["day"];
  return typeof day === "string" ? day : "";
}
/** 票 #453：使用者寄過信的人（給手機送進小 app 的門鈴名單；中斷或過期就回空）。 */
export function mailCircleJson(sql: SqlExecutor, workspaceId: string): string {
  const expiry = loadGmailExpiry(sql, workspaceId);
  if (expiry === null || expiry.state !== GmailConnectionState.CONNECTED) {
    return JSON.stringify(toJson(MailCircleResponseSchema, create(MailCircleResponseSchema, { emails: [], names: [] })));
  }
  const rows = rowsOf(sql, "SELECT email, name FROM mail_known_sender ORDER BY seen_ms DESC, email");
  const emails = rows.map((row) => textOf(row, "email")).filter((email) => email !== "");
  const names = [...new Set(rows.map((row) => textOf(row, "name").trim()).filter((name) => name !== ""))];
  return JSON.stringify(toJson(MailCircleResponseSchema, create(MailCircleResponseSchema, { emails, names })));
}
