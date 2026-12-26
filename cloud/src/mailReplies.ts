/**
 * 票 #473：自動跟進只看真正回過我信的人。
 * 用同一授權帳號實際寄出的收件人、討論串與時間核實；只存寄件人與時間，不存回信內容。
 */
import type { MailMessage } from "./mailbox";
import type { SqlExecutor } from "./migrations";

const rowsOf = (sql: SqlExecutor, query: string, ...args: (string | number)[]): Record<string, unknown>[] =>
  sql.exec(query, ...args).toArray() as Record<string, unknown>[];

const stringOf = (row: Record<string, unknown> | undefined, key: string): string => {
  const value = row?.[key];
  return typeof value === "string" ? value : "";
};

/** 這個信箱是否真的回過我寄出的信。 */
export function hasRepliedSender(sql: SqlExecutor, email: string): boolean {
  const normalized = email.trim().toLowerCase();
  return normalized !== "" && rowsOf(sql, "SELECT 1 FROM mail_replied_sender WHERE email = ?", normalized).length > 0;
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

/** 只記寄件人與時間；不存回信內容。重複呼叫只留第一次。 */
export function recordVerifiedReply(sql: SqlExecutor, mail: MailMessage): void {
  const sentMessageId = sentMessageBeforeReply(sql, mail);
  if (sentMessageId === null) return;
  const email = mail.senderEmail.trim().toLowerCase();
  sql.exec(
    `INSERT OR IGNORE INTO mail_replied_sender (email, first_reply_ms, first_reply_message_id, sent_message_id, thread_id)
     VALUES (?, ?, ?, ?, ?)`,
    email,
    mail.receivedMs,
    mail.id,
    sentMessageId,
    mail.threadId,
  );
}
