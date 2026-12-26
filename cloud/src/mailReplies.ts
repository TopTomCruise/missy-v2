/**
 * 票 #473：自動跟進只看真正回過我信的人。
 * 用同一授權帳號實際寄出的收件人、討論串與時間核實；只存寄件人與時間，不存回信內容。
 */
import { create, toJson } from "@bufbuild/protobuf";

import { WaitingMailsResponseSchema } from "../../contract/gen/ts/missy/v2/mail_pb.js";
import { WatchKind, WatchState } from "../../contract/gen/ts/missy/v2/watch_pb.js";
import { textOf, type Row } from "./chatLookups";
import type { MailMessage } from "./mailbox";
import type { SqlExecutor } from "./migrations";

const rowsOf = (sql: SqlExecutor, query: string, ...args: (string | number)[]): Row[] =>
  sql.exec(query, ...args).toArray() as Row[];

const stringOf = (row: Row | undefined, key: string): string => {
  const value = row?.[key];
  return typeof value === "string" ? value : "";
};

/**
 * 這個信箱是否真的回過我寄出的信；給了 [receivedMs] 時，只認在首次回信之後收到的信，
 * 不讓核實前收到的陌生首信被追記。
 */
export function hasRepliedSender(sql: SqlExecutor, email: string, receivedMs?: number): boolean {
  const normalized = email.trim().toLowerCase();
  if (normalized === "") return false;
  const row = rowsOf(sql, "SELECT first_reply_ms FROM mail_replied_sender WHERE email = ?", normalized)[0];
  if (row === undefined) return false;
  return receivedMs === undefined || Number(row["first_reply_ms"] ?? 0) <= receivedMs;
}

/** 我是不是在這一串寄給這個完整信箱；只用來決定要不要抓內文核實，不直接等於回過信。 */
export function isSentRecipientOnThread(sql: SqlExecutor, email: string, threadId: string): boolean {
  const normalized = email.trim().toLowerCase();
  return (
    normalized !== "" &&
    threadId !== "" &&
    rowsOf(sql, "SELECT 1 FROM mail_sent_recipient WHERE thread_id = ? AND recipient_email = ? LIMIT 1", threadId, normalized).length > 0
  );
}

function sentMessageBeforeReply(sql: SqlExecutor, mail: MailMessage): string | null {
  const sender = mail.senderEmail.trim().toLowerCase();
  if (mail.ignorable || mail.threadId === "" || sender === "" || mail.body.trim() === "") return null;
  const row = rowsOf(
    sql,
    `SELECT sent_message_id FROM mail_sent_recipient
      WHERE thread_id = ? AND recipient_email = ? AND sent_ms < ?
      ORDER BY sent_ms DESC, sent_message_id LIMIT 1`,
    mail.threadId,
    sender,
    mail.receivedMs,
  )[0];
  return row === undefined ? null : stringOf(row, "sent_message_id");
}

/** 這一封是同一帳號實際寄出後、同一個完整信箱在同一串寫了新內容的回覆。 */
export function isVerifiedReply(sql: SqlExecutor, mail: MailMessage): boolean {
  return sentMessageBeforeReply(sql, mail) !== null;
}

/** 只記寄件人與最早一次回信時間；不存回信內容。亂序處理時也收斂到最早那封。 */
export function recordVerifiedReply(sql: SqlExecutor, mail: MailMessage): void {
  const sentMessageId = sentMessageBeforeReply(sql, mail);
  if (sentMessageId === null) return;
  const email = mail.senderEmail.trim().toLowerCase();
  sql.exec(
    `INSERT INTO mail_replied_sender (email, first_reply_ms, first_reply_message_id, sent_message_id, thread_id)
     VALUES (?, ?, ?, ?, ?)
     ON CONFLICT (email) DO UPDATE SET
       first_reply_ms = CASE WHEN excluded.first_reply_ms < mail_replied_sender.first_reply_ms
         THEN excluded.first_reply_ms ELSE mail_replied_sender.first_reply_ms END,
       first_reply_message_id = CASE WHEN excluded.first_reply_ms < mail_replied_sender.first_reply_ms
         THEN excluded.first_reply_message_id ELSE mail_replied_sender.first_reply_message_id END,
       sent_message_id = CASE WHEN excluded.first_reply_ms < mail_replied_sender.first_reply_ms
         THEN excluded.sent_message_id ELSE mail_replied_sender.sent_message_id END,
       thread_id = CASE WHEN excluded.first_reply_ms < mail_replied_sender.first_reply_ms
         THEN excluded.thread_id ELSE mail_replied_sender.thread_id END`,
    email,
    mail.receivedMs,
    mail.id,
    sentMessageId,
    mail.threadId,
  );
}


/** 票 #434／#473：使用者明確交代「幫我盯著」的來信對象，維持原本的來信判斷與觸發。 */
export function hasExplicitMailWatchForSender(sql: SqlExecutor, email: string): boolean {
  const normalized = email.trim().toLowerCase();
  if (normalized === "") return false;
  const direct = rowsOf(
    sql,
    `SELECT 1 FROM watch_rule w
       JOIN contact c ON c.contact_id = w.contact_id AND c.state = 1
      WHERE w.state = ? AND w.kind = ? AND w.contact_id != '' AND c.email_norm = ? LIMIT 1`,
    WatchState.ACTIVE,
    WatchKind.MAIL_REPLY,
    normalized,
  ).length > 0;
  if (direct) return true;
  return (
    rowsOf(
      sql,
      `SELECT 1 FROM watch_rule w
        WHERE w.state = ? AND w.kind = ? AND w.any_sender = 1
          AND w.brand_id IN (
            SELECT cb.brand_id FROM contact c JOIN contact_brand cb ON cb.contact_id = c.contact_id
             WHERE c.state = 1 AND c.email_norm = ?
          ) LIMIT 1`,
      WatchState.ACTIVE,
      WatchKind.MAIL_REPLY,
      normalized,
    ).length > 0
  );
}

/** 給手機通知用的「正在等回覆的客戶來信」：只回已核實寄件人的那幾封。 */
export function waitingMailsJsonFrom(sql: SqlExecutor, blocked: boolean): string {
  if (blocked) {
    return JSON.stringify(toJson(WaitingMailsResponseSchema, create(WaitingMailsResponseSchema, { mails: [] })));
  }
  const rows = rowsOf(
    sql,
    `SELECT mail_record.message_id, mail_record.brand_id, brand.display_name AS brand_name,
            mail_record.deal_id, mail_record.sender_name, mail_record.day,
            mail_record.received_ms, mail_record.summary, mail_record.excerpt, mail_record.thread_id
       FROM mail_record
       JOIN brand ON brand.brand_id = mail_record.brand_id
       JOIN deal ON deal.deal_id = mail_record.deal_id
       JOIN mail_replied_sender ON mail_replied_sender.email = LOWER(TRIM(mail_record.sender_email))
        AND mail_record.received_ms >= mail_replied_sender.first_reply_ms
      WHERE mail_record.waiting = 1
      ORDER BY mail_record.received_ms DESC, mail_record.message_id`,
  );
  const mails = rows
    .filter((row) => {
      const threadId = textOf(row, "thread_id");
      if (threadId === "") return true;
      const last = rowsOf(sql, "SELECT last_sent_ms FROM mail_sent_thread WHERE thread_id = ?", threadId)[0]?.["last_sent_ms"];
      return !(typeof last === "number" && last >= Number(row["received_ms"]));
    })
    .map((row) => ({
      mailId: textOf(row, "message_id"),
      brandId: textOf(row, "brand_id"),
      brandDisplayName: textOf(row, "brand_name"),
      dealId: textOf(row, "deal_id"),
      senderName: textOf(row, "sender_name"),
      receivedOn: textOf(row, "day"),
      receivedAtMs: BigInt(Number(row["received_ms"])),
      excerpt: textOf(row, "summary") || textOf(row, "excerpt"),
    }));
  return JSON.stringify(toJson(WaitingMailsResponseSchema, create(WaitingMailsResponseSchema, { mails })));
}
