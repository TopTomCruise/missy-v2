/**
 * 票 #433：來信記在這個帳號的 SQLite。只存寄件人、日期與一句短句；不是客戶的信只留信件編號
 * （同一封只處理一次用），沒有寄件人、主旨或內容。帳號檢查在 WorkspaceDO。
 */
import { create } from "@bufbuild/protobuf";

import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { MailRecordSchema, type MailRecord } from "../../contract/gen/ts/missy/v2/mail_pb.js";
import { taipeiDay, textOf, type Row } from "./chatLookups";
import { isClosedStage } from "./dealExpectedClose";
import { excerptOf, type MailMessage } from "./mailbox";
import type { SqlExecutor } from "./migrations";

const DAY = 86_400_000;
/** 第一次連接往回讀幾天，也是等你決定的信留幾天。 */
export const MAIL_WINDOW_MS = 30 * DAY;

export interface MailSyncState {
  /** 這個時間以前的信都處理完了；還沒讀完第一輪是 0。 */
  readonly cursorMs: number;
  /** 正在讀的時間窗；沒有是 0。 */
  readonly fromMs: number;
  readonly toMs: number;
  readonly pageToken: string;
  readonly nextAtMs: number;
  /** 第一次連接那一刻：更早收到的信只記往來。 */
  readonly quietBeforeMs: number;
}

const rowsOf = (sql: SqlExecutor, query: string, ...args: (string | number)[]): Row[] => sql.exec(query, ...args).toArray() as Row[];

export function loadMailSync(sql: SqlExecutor): MailSyncState {
  const row = rowsOf(sql, "SELECT * FROM mail_sync WHERE id = 1")[0];
  const number = (key: string): number => Number(row?.[key] ?? 0);
  return {
    cursorMs: number("cursor_ms"),
    fromMs: number("from_ms"),
    toMs: number("to_ms"),
    pageToken: row === undefined ? "" : textOf(row, "page_token"),
    nextAtMs: number("next_at"),
    quietBeforeMs: number("quiet_before_ms"),
  };
}

export function saveMailSync(sql: SqlExecutor, state: MailSyncState): void {
  sql.exec(
    `INSERT INTO mail_sync (id, cursor_ms, from_ms, to_ms, page_token, next_at, quiet_before_ms) VALUES (1, ?, ?, ?, ?, ?, ?)
     ON CONFLICT (id) DO UPDATE SET cursor_ms = excluded.cursor_ms, from_ms = excluded.from_ms, to_ms = excluded.to_ms,
       page_token = excluded.page_token, next_at = excluded.next_at, quiet_before_ms = excluded.quiet_before_ms`,
    state.cursorMs,
    state.fromMs,
    state.toMs,
    state.pageToken,
    state.nextAtMs,
    state.quietBeforeMs,
  );
}

export const mailSeen = (sql: SqlExecutor, messageId: string): boolean =>
  rowsOf(sql, "SELECT 1 FROM mail_seen WHERE message_id = ?", messageId).length > 0;

export function markMailSeen(sql: SqlExecutor, messageId: string, receivedMs: number): void {
  sql.exec("INSERT OR IGNORE INTO mail_seen (message_id, received_ms) VALUES (?, ?)", messageId, receivedMs);
}

/** 過期的一次清掉：等你決定的信留 30 天；信件編號超過讀信範圍就用不到。 */
export function purgeMail(sql: SqlExecutor, nowMs: number): void {
  sql.exec("DELETE FROM mail_pending WHERE received_ms <= ?", nowMs - MAIL_WINDOW_MS);
  sql.exec("DELETE FROM mail_seen WHERE received_ms <= ?", nowMs - MAIL_WINDOW_MS - DAY);
}

export function nextMailPurgeMs(sql: SqlExecutor): number | null {
  const value = rowsOf(sql, "SELECT MIN(received_ms) AS at FROM mail_pending")[0]?.["at"];
  return typeof value === "number" ? value + MAIL_WINDOW_MS : null;
}

/**
 * 來信日期抄到別處的兩份：
 * 1. 讀過信那幾家的早報卡（理由寫得出「N 天沒有新往來」）。按過「明天再提」的列只清文字，今天照樣不冒出來。
 * 2. 回執裡存的整包商機：「上次聯絡」改回自己寫的紀錄那天，回執本身留著給重送。
 */
function scrubMailDates(sql: SqlExecutor): void {
  const read = "SELECT deal_id FROM deal WHERE brand_id IN (SELECT brand_id FROM mail_record)";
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
  sql.exec("DELETE FROM mail_pending");
  sql.exec("DELETE FROM mail_record");
}

/** 這個寄件人是哪幾個品牌的聯絡人（完整信箱比對，不看網域）。 */
function brandsOfSender(sql: SqlExecutor, email: string): { brandId: string; name: string }[] {
  return rowsOf(
    sql,
    `SELECT contact_brand.brand_id AS brand_id, contact.name AS name FROM contact
       JOIN contact_brand ON contact_brand.contact_id = contact.contact_id
      WHERE contact.state = 1 AND contact.email_norm = ? ORDER BY contact_brand.brand_id`,
    email,
  ).map((row) => ({ brandId: textOf(row, "brand_id"), name: textOf(row, "name") }));
}

/** 這個品牌的信算在哪一案：還沒結束、最近動過的；都沒有案子是空字串。 */
function dealOfBrand(sql: SqlExecutor, brandId: string): string {
  const deals = rowsOf(sql, "SELECT deal_id, stage FROM deal WHERE brand_id = ? ORDER BY updated_at DESC, rowid DESC", brandId);
  const open = deals.find((deal) => !isClosedStage(Number(deal["stage"]) as DealStage));
  const chosen = open ?? deals[0];
  return chosen === undefined ? "" : textOf(chosen, "deal_id");
}

/**
 * 一封認得出不是廣告的信：已知聯絡人只有一個品牌就記成往來；兩個品牌先放著等使用者選；
 * 其他什麼都不留。呼叫端包在交易裡。
 */
export function recordMail(sql: SqlExecutor, mail: MailMessage): void {
  const brands = brandsOfSender(sql, mail.senderEmail);
  const first = brands[0];
  if (first === undefined) return;
  const name = first.name || mail.senderName || mail.senderEmail;
  const day = taipeiDay.format(mail.receivedMs);
  if (brands.length > 1) {
    sql.exec(
      `INSERT OR IGNORE INTO mail_pending (message_id, sender_email, sender_name, received_ms, day, excerpt, brand_ids_json)
       VALUES (?, ?, ?, ?, ?, ?, ?)`,
      mail.id,
      mail.senderEmail,
      name,
      mail.receivedMs,
      day,
      excerptOf(mail),
      JSON.stringify(brands.map((brand) => brand.brandId)),
    );
    return;
  }
  sql.exec(
    `INSERT OR IGNORE INTO mail_record (message_id, brand_id, deal_id, sender_email, sender_name, received_ms, day, excerpt)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
    mail.id,
    first.brandId,
    dealOfBrand(sql, first.brandId),
    mail.senderEmail,
    name,
    mail.receivedMs,
    day,
    excerptOf(mail),
  );
}

/** 歸在這一案的來信（新到舊）。品牌還沒有案子時記下的、或那一案已經不在的，跟著品牌走。 */
const OF_DEAL = `FROM mail_record WHERE deal_id = ?1 OR (brand_id = (SELECT brand_id FROM deal WHERE deal_id = ?1)
  AND deal_id NOT IN (SELECT deal_id FROM deal))`;

export function mailMessages(sql: SqlExecutor, dealId: string): MailRecord[] {
  return rowsOf(sql, `SELECT * ${OF_DEAL} ORDER BY received_ms DESC, message_id`, dealId).map((row) =>
    create(MailRecordSchema, {
      mailId: textOf(row, "message_id"),
      senderName: textOf(row, "sender_name"),
      senderEmail: textOf(row, "sender_email"),
      receivedOn: textOf(row, "day"),
      excerpt: textOf(row, "excerpt"),
    }),
  );
}

export function lastMailOn(sql: SqlExecutor, dealId: string): string {
  const day = rowsOf(sql, `SELECT MAX(day) AS day ${OF_DEAL}`, dealId)[0]?.["day"];
  return typeof day === "string" ? day : "";
}
