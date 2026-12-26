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
function upsertRepliedSender(
  sql: SqlExecutor,
  input: { email: string; receivedMs: number; messageId: string; sentMessageId: string; threadId: string },
): void {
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
    input.email,
    input.receivedMs,
    input.messageId,
    input.sentMessageId,
    input.threadId,
  );
}

function enqueueUnverified(sql: SqlExecutor, rows: readonly Row[], nowMs: number): void {
  for (const row of rows) {
    const messageId = textOf(row, "message_id");
    sql.exec("DELETE FROM mail_unverified WHERE message_id = ?", messageId);
    sql.exec(
      `INSERT INTO mail_queue (message_id, kind, thread_id, scan_all, attempts, next_at, enqueued_ms)
       VALUES (?, 'inbox', ?, 1, 0, 0, ?)
       ON CONFLICT (message_id, kind) DO UPDATE SET next_at = 0, scan_all = MAX(mail_queue.scan_all, 1)`,
      messageId,
      textOf(row, "thread_id"),
      nowMs,
    );
  }
}

/** 尚未對上寄件證據的圈內收件匣：只留編號、討論串、寄件人與時間，等寄件備份可見再核實。 */
export function recordUnverifiedMail(
  sql: SqlExecutor,
  input: { id: string; threadId: string; senderEmail: string; receivedMs: number },
): void {
  sql.exec(
    `INSERT OR IGNORE INTO mail_unverified (message_id, thread_id, sender_email, received_ms, last_round)
     VALUES (?, ?, ?, ?, COALESCE((SELECT round FROM mail_backfill_state WHERE id = 1), 0))`,
    input.id,
    input.threadId,
    input.senderEmail.trim().toLowerCase(),
    input.receivedMs,
  );
}

export interface UnverifiedTarget {
  readonly email: string;
  readonly messageId: string;
}

/** 有界補查名單：圈內寄件人直接帶信箱；非圈內只給待核實編號，之後暫態讀標頭、不落信箱。 */
export function unverifiedBackfillTargets(sql: SqlExecutor, limit = 20): UnverifiedTarget[] {
  const state = rowsOf(sql, "SELECT round FROM mail_backfill_state WHERE id = 1")[0];
  const round = Number(state?.["round"] ?? 0) + 1;
  const selected = rowsOf(
    sql,
    "SELECT rowid AS target_rowid, message_id, sender_email FROM mail_unverified ORDER BY last_round ASC, rowid ASC LIMIT ?",
    limit,
  );
  if (selected.length === 0) return [];
  sql.exec(
    "INSERT INTO mail_backfill_state (id, round) VALUES (1, ?) ON CONFLICT (id) DO UPDATE SET round = excluded.round",
    round,
  );
  for (const row of selected) {
    sql.exec("UPDATE mail_unverified SET last_round = ? WHERE rowid = ?", round, Number(row["target_rowid"]));
  }
  return selected.map((row) => ({ email: textOf(row, "sender_email"), messageId: textOf(row, "message_id") }));
}

function requeuePendingFrom(sql: SqlExecutor, fromMs: number, nowMs: number): void {
  enqueueUnverified(
    sql,
    rowsOf(sql, "SELECT message_id, thread_id FROM mail_unverified WHERE received_ms >= ? ORDER BY received_ms, message_id", fromMs),
    nowMs,
  );
}

/** 記下最早的真回信並喚醒之後收到、原本缺寄件證據的收件匣。 */
export function recordVerifiedReply(sql: SqlExecutor, mail: MailMessage, nowMs = mail.receivedMs): void {
  const sentMessageId = sentMessageBeforeReply(sql, mail);
  if (sentMessageId === null) return;
  const email = mail.senderEmail.trim().toLowerCase();
  upsertRepliedSender(sql, {
    email,
    receivedMs: mail.receivedMs,
    messageId: mail.id,
    sentMessageId,
    threadId: mail.threadId,
  });
  const first = rowsOf(sql, "SELECT first_reply_ms FROM mail_replied_sender WHERE email = ?", email)[0]?.["first_reply_ms"];
  requeuePendingFrom(sql, typeof first === "number" ? first : mail.receivedMs, nowMs);
}

/**
 * 寄件備份補到證據時：用舊往來核實真回信（只恢復資格，清掉過時等回覆），
 * 並把同串或缺資格期間收到的待核實收件匣重新排入處理。
 */
export function reconcileSentEvidence(
  sql: SqlExecutor,
  input: {
    readonly messageId: string;
    readonly threadId: string;
    readonly sentMs: number;
    readonly recipients: readonly { readonly email: string; readonly name: string }[];
    readonly nowMs: number;
  },
): void {
  let restoredFirstMs: number | null = null;
  if (input.threadId !== "") {
    for (const recipient of input.recipients) {
      const email = recipient.email.trim().toLowerCase();
      if (email === "") continue;
      const row = rowsOf(
        sql,
        `SELECT message_id, thread_id, received_ms FROM mail_record
          WHERE thread_id = ? AND LOWER(TRIM(sender_email)) = ? AND received_ms > ?
          ORDER BY received_ms ASC, message_id ASC LIMIT 1`,
        input.threadId,
        email,
        input.sentMs,
      )[0];
      if (row === undefined) continue;
      const receivedMs = Number(row["received_ms"]);
      upsertRepliedSender(sql, {
        email,
        receivedMs,
        messageId: textOf(row, "message_id"),
        sentMessageId: input.messageId,
        threadId: textOf(row, "thread_id"),
      });
      // 只有升級前既有的歷史待回才抑制通知；本輪新回覆的 waiting 由後來的真實寄件依時序結清。
      sql.exec(
        "UPDATE mail_record SET waiting = 0 WHERE pre_upgrade = 1 AND thread_id = ? AND LOWER(TRIM(sender_email)) = ? AND received_ms > ?",
        input.threadId,
        email,
        input.sentMs,
      );
      restoredFirstMs = restoredFirstMs === null ? receivedMs : Math.min(restoredFirstMs, receivedMs);
    }
  }
  const pending = new Map<string, Row>();
  if (input.threadId !== "") {
    for (const row of rowsOf(
      sql,
      "SELECT message_id, thread_id FROM mail_unverified WHERE thread_id = ? AND received_ms > ? ORDER BY received_ms, message_id",
      input.threadId,
      input.sentMs,
    )) pending.set(textOf(row, "message_id"), row);
  }
  if (restoredFirstMs !== null) {
    for (const row of rowsOf(
      sql,
      "SELECT message_id, thread_id FROM mail_unverified WHERE received_ms >= ? ORDER BY received_ms, message_id",
      restoredFirstMs,
    )) pending.set(textOf(row, "message_id"), row);
  }
  enqueueUnverified(sql, [...pending.values()], input.nowMs);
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
