/**
 * 票 #433：背景讀信，兩步分開（先記下編號、再逐封處理）。
 *
 * 1. 列信階段：只抓編號存進 `mail_queue`（不存寄件人與內容）；先列收件匣、再列寄件備份，
 *    各用獨立游標與分頁記號，整窗列完才推進游標。
 * 2. 處理階段：一封一封從 `mail_queue` 拿出來處理（收件匣永遠排在寄件備份前），
 *    成功才刪；單封慢或失敗不擋別封、不影響時間窗。
 * 3. 已存聯絡人試滿次數仍判斷失敗：照第一段記日期與開頭 60 字、不通知；陌生人試滿就丟掉不留紀錄。
 * 4. 還有沒處理完的就 1 分鐘後接著做，這不算失敗。
 * 5. Gmail 讀不到不算看過：留在清單重試，超過讀信範圍才放棄並記封數（票 #602）。
 *
 * 每一次外呼前後都確認還是同一版 Gmail 連接：中斷或重新連接後，舊的這一輪什麼都不寫。
 * 信件內容不離開這個函式的記憶體；失敗只記代碼。
 */
import { GmailConnectionState } from "../../contract/gen/ts/missy/v2/gmail_pb.js";
import type { Env } from "./env";
import { gmailAccessToken, type GmailConnectionRecord, type GmailConnectionStore } from "./gmail";
import { gmailGet, googleOAuthClient, type GmailReply } from "./google";
import type { WorkspaceId } from "./ids";
import { logMailGiveUp, logMailRead, type MailReadEvent } from "./log";
import { excerptOf, readFromMetadata, readListPage, readMessage, readSentMetadata } from "./mailbox";
import { taipeiDay } from "./chatLookups";
import { followUpContextFor, followUpContextHashFor, resolveMailDeal } from "./mailFollowUp";
import { materializeMailJudgement, type MailJudgeInput, type RawMailJudgement } from "./mailJudgement";
import { isEarlyDue, lastEarlySlot, MAIL_RETRIES, MAIL_RETRY_MS, nextMailSlot, sentRetryMs } from "./mailSchedule";
import {
  brandsOfSender,
  dueMailQueue,
  enqueueMailQueue,
  finishMailQueueItem,
  hasExplicitMailWatchForSender,
  hasSentQueue,
  hasUnreadSent,
  listBrandsForJudge,
  loadMailSync,
  loadSenderChoice,
  MAIL_WINDOW_MS,
  mailSeen,
  markMailSeen,
  matchesMailCircle,
  nextMailQueueMs,
  purgeMail,
  recordJudgedMail,
  recordSentMail,
  retryMailQueueItem,
  saveMailSync,
  setMailQueueReceivedMs,
  userRepliedAfter,
  type MailQueueItem,
  type MailSyncState,
} from "./mailStore";
import {
  hasRepliedSender,
  isSentRecipientOnThread,
  isVerifiedReply,
  recordUnverifiedMail,
  recordVerifiedReply,
} from "./mailReplies";
import { backfillSentForUnverified, refreshSentEvidence } from "./mailSentBackfill";
import type { SqlExecutor } from "./migrations";
const CONTINUE_MS = 60_000;
/** 下一個時間窗往前多抓一點，晚到的信才不會漏；重複的用編號擋掉。 */
const OVERLAP_MS = 60 * 60_000;
const DAY = 86_400_000;
const PAGE_SIZE = 25;
const MAX_LIST_PAGES = 40;
const MAX_CONSECUTIVE_MODEL_FAILURES = 2;
/** 單封信模型判斷最多試幾次；試滿後已存聯絡人退回開頭 60 字（不通知），陌生人丟掉。 */
export const MAX_MAIL_ITEM_ATTEMPTS = 3;
/** 寄過信但沒存成聯絡人的客戶：試滿 3 次後每次固定檢查再試一次，從收到信算起滿 3 天仍失敗才丟掉。 */
export const SENT_ONLY_RETRY_WINDOW_MS = 3 * DAY;
const DOORBELL_PAGE_SIZE = 10;
const QUERY = "-in:spam -in:trash -in:sent -in:drafts -category:promotions -category:social";
export type MailJudgeOutcome =
  | { readonly ok: true; readonly value: RawMailJudgement }
  | { readonly ok: false; readonly failure: "quota" | "unavailable" };
export interface MailHost {
  readonly sql: SqlExecutor;
  readonly transaction: <T>(work: () => T) => T;
  readonly gmail: GmailConnectionStore;
  /** 現在的連接還是這一版嗎。同步查自己的資料表：跟寫入放在同一個交易裡。 */
  readonly isCurrent: (clientMutationId: string) => boolean;
  /** 交給模型判斷這封信；失敗回 ok: false，不寫入、不標已讀（留待重試）。 */
  readonly judge: (input: MailJudgeInput, nowMs: number) => Promise<MailJudgeOutcome>;
  /** 讀信超時中止訊號：太慢時停手，不擋住早報整理。 */
  readonly signal?: AbortSignal;
}

export interface DoorbellHint {
  readonly email?: string;
  readonly name?: string;
  readonly stacked?: boolean;
}

interface Session {
  readonly current: () => boolean;
  readonly write: (work: () => void) => boolean;
  readonly get: (suffix: string) => Promise<GmailReply | null>;
}

function makeSession(env: Env, workspaceId: WorkspaceId, host: MailHost, connection: GmailConnectionRecord, nowMs: number): Session {
  const current = (): boolean => host.isCurrent(connection.clientMutationId);
  const write = (work: () => void): boolean =>
    host.transaction(() => {
      if (!current()) return false;
      work();
      return true;
    });
  const get = async (suffix: string): Promise<GmailReply | null> => {
    if (host.signal?.aborted) return null;
    for (const forceRefresh of [false, true]) {
      const access = await gmailAccessToken({
        store: host.gmail,
        workspaceId,
        client: googleOAuthClient({ clientId: env.GOOGLE_OAUTH_CLIENT_ID ?? "", clientSecret: env.GOOGLE_OAUTH_CLIENT_SECRET ?? "" }),
        encryptionSecret: env.GMAIL_TOKEN_ENCRYPTION_KEY,
        nowMs,
        forceRefresh,
      });
      // 換權杖的途中可能已經中斷：不是同一版就不打 Gmail。
      if (!access.ok || !current() || host.signal?.aborted) return null;
      const reply = await gmailGet(access.accessToken, suffix, fetch, host.signal);
      // 單次 401 不等於授權沒了：換一個新的權杖再試一次。
      if (reply.status !== 401) return reply;
    }
    return null;
  };
  return { current, write, get };
}

type ListOutcome = {
  readonly state: MailSyncState;
  readonly listed: number;
  readonly outcome: "done" | "more" | "page_token_expired" | "unavailable" | "disconnected" | "timeout";
};

/** 列出收件匣的信件編號存進 `mail_queue`（不抓內文）；整窗列完才往前推游標。 */
async function listInboxPages(
  host: MailHost,
  session: Session,
  initial: MailSyncState,
  scanAll: boolean,
  nowMs: number,
): Promise<ListOutcome> {
  const { sql } = host;
  let state = initial;
  let listed = 0;
  for (let pageIndex = 0; pageIndex < MAX_LIST_PAGES; pageIndex += 1) {
    if (host.signal?.aborted) return { state, listed, outcome: "timeout" };
    const query = new URLSearchParams({
      q: `after:${Math.floor(state.fromMs / 1000)} before:${Math.ceil(state.toMs / 1000)} ${QUERY}`,
      maxResults: String(PAGE_SIZE),
      ...(state.pageToken === "" ? {} : { pageToken: state.pageToken }),
    });
    const reply = await session.get(`?${query.toString()}`);
    if (host.signal?.aborted) return { state, listed, outcome: "timeout" };
    if (reply === null) return { state, listed, outcome: session.current() ? "unavailable" : "disconnected" };
    if (reply.status === 400 && state.pageToken !== "") {
      const next: MailSyncState = { ...state, pageToken: "" };
      if (!session.write(() => saveMailSync(sql, next))) return { state, listed, outcome: "disconnected" };
      return { state: next, listed, outcome: "page_token_expired" };
    }
    const page = reply.status === 200 ? readListPage(reply.body) : null;
    if (page === null) return { state, listed, outcome: "unavailable" };
    listed += page.ids.length;

    const toQueue = page.ids
      .filter((id) => !mailSeen(sql, id))
      .map((id) => ({ messageId: id, kind: "inbox" as const, threadId: page.threadIds[id] ?? "", scanAll }));
    const next: MailSyncState =
      page.nextPageToken === ""
        ? {
            ...state,
            cursorMs: state.toMs,
            earlyCursorMs: scanAll ? state.toMs : state.earlyCursorMs,
            fromMs: 0,
            toMs: 0,
            pageToken: "",
          }
        : { ...state, pageToken: page.nextPageToken };
    const saved = session.write(() => {
      enqueueMailQueue(sql, toQueue, nowMs);
      saveMailSync(sql, next);
    });
    if (!saved) return { state, listed, outcome: "disconnected" };
    state = next;
    if (page.nextPageToken === "") return { state, listed, outcome: "done" };
  }
  return { state, listed, outcome: "more" };
}

/** 列出寄件備份的信件編號存進 `mail_queue`（不抓內文）；獨立游標與分頁記號。 */
async function listSentPages(host: MailHost, session: Session, initial: MailSyncState, nowMs: number): Promise<ListOutcome> {
  const { sql } = host;
  let state = initial;
  let listed = 0;
  for (let pageIndex = 0; pageIndex < MAX_LIST_PAGES; pageIndex += 1) {
    if (host.signal?.aborted) return { state, listed, outcome: "timeout" };
    const query = new URLSearchParams({
      q: `in:sent after:${Math.floor(state.sentFromMs / 1000)} before:${Math.ceil(state.sentToMs / 1000)}`,
      maxResults: String(PAGE_SIZE),
      ...(state.sentPageToken === "" ? {} : { pageToken: state.sentPageToken }),
    });
    const reply = await session.get(`?${query.toString()}`);
    if (host.signal?.aborted) return { state, listed, outcome: "timeout" };
    if (reply === null) return { state, listed, outcome: session.current() ? "unavailable" : "disconnected" };
    if (reply.status === 400 && state.sentPageToken !== "") {
      const next: MailSyncState = { ...state, sentPageToken: "" };
      if (!session.write(() => saveMailSync(sql, next))) return { state, listed, outcome: "disconnected" };
      return { state: next, listed, outcome: "page_token_expired" };
    }
    const page = reply.status === 200 ? readListPage(reply.body) : null;
    if (page === null) return { state, listed, outcome: "unavailable" };

    const toQueue = page.ids
      .filter((id) => !mailSeen(sql, id))
      .map((id) => ({ messageId: id, kind: "sent" as const, threadId: page.threadIds[id] ?? "", scanAll: false }));
    const next: MailSyncState =
      page.nextPageToken === ""
        ? { ...state, sentCursorMs: state.sentToMs, sentFromMs: 0, sentToMs: 0, sentPageToken: "" }
        : { ...state, sentPageToken: page.nextPageToken };
    const saved = session.write(() => {
      enqueueMailQueue(sql, toQueue, nowMs);
      saveMailSync(sql, next);
    });
    if (!saved) return { state, listed, outcome: "disconnected" };
    state = next;
    if (page.nextPageToken === "") return { state, listed, outcome: "done" };
  }
  return { state, listed, outcome: "more" };
}

type MessageOutcome = "processed" | "skipped" | "deferred" | "retry_later" | "unavailable" | "model_unavailable" | "quota" | "disconnected";

/** 處理一封寄件備份：只抓收件人標頭與討論串（不讀內文或主旨），清掉已回的等回覆記號。 */
async function handleSentMessage(
  host: MailHost,
  session: Session,
  connection: GmailConnectionRecord,
  item: MailQueueItem,
  nowMs: number,
): Promise<MessageOutcome> {
  const { sql } = host;
  if (mailSeen(sql, item.messageId)) {
    return session.write(() => finishMailQueueItem(sql, item.messageId, "sent")) ? "skipped" : "disconnected";
  }
  const meta = await session.get(`/${item.messageId}?format=metadata&metadataHeaders=To&metadataHeaders=Cc&metadataHeaders=Bcc`);
  if (meta === null) return "unavailable";
  if (meta.status === 404) {
    return session.write(() => {
      markMailSeen(sql, item.messageId, nowMs);
      finishMailQueueItem(sql, item.messageId, "sent");
    })
      ? "skipped"
      : "disconnected";
  }
  const sent = meta.status === 200 ? readSentMetadata(meta.body) : null;
  if (sent === null) return "unavailable";
  const saved = session.write(() => {
    recordSentMail(sql, {
      messageId: sent.id,
      threadId: sent.threadId,
      sentMs: sent.sentMs,
      ownEmail: connection.googleAccountEmail,
      recipients: sent.recipients,
      nowMs,
    });
    markMailSeen(sql, item.messageId, sent.sentMs);
    finishMailQueueItem(sql, item.messageId, "sent");
  });
  return saved ? "processed" : "disconnected";
}

/** 單封收件匣信件的判斷與存檔：排程佇列與門鈴共用同一條路。 */
async function handleInboxMessage(
  host: MailHost,
  session: Session,
  connection: GmailConnectionRecord,
  input: {
    readonly id: string;
    readonly threadId: string;
    readonly scanAll: boolean;
    readonly attempts: number;
    readonly quietBeforeMs: number;
    readonly fromQueue: boolean;
    /** 寄件備份還沒列完或還沒處理完時，可能還沒對上的回信先留著不丟。 */
    readonly deferUnknown: boolean;
    /** 同一輪前面有暫時失敗、資格可能還沒核實：先不把對不上的信標成看過。 */
    readonly deferUnsettled: boolean;
    /** 門鈴入口：寄件證據暫缺時先補查一次寄件備份。 */
    readonly refreshSent?: (email: string) => Promise<void>;
    readonly nowMs: number;
  },
): Promise<MessageOutcome> {
  const { sql } = host;
  const { id, threadId, attempts, quietBeforeMs, fromQueue, deferUnknown, deferUnsettled, nowMs } = input;
  const dequeue = (): void => {
    if (fromQueue) finishMailQueueItem(sql, id, "inbox");
  };
  if (mailSeen(sql, id)) {
    return session.write(dequeue) ? "skipped" : "disconnected";
  }
  // 先只抓 From 標頭。不是已核實回過信的人、也不是我寄過信的同一串同一個完整信箱：不抓內文、不送模型。
  const metaReply = await session.get(`/${id}?format=metadata&metadataHeaders=From`);
  if (metaReply === null) return "unavailable";
  if (metaReply.status === 404) {
    return session.write(() => {
      markMailSeen(sql, id, nowMs);
      dequeue();
    })
      ? "skipped"
      : "disconnected";
  }
  const meta = metaReply.status === 200 ? readFromMetadata(metaReply.body) : null;
  if (meta === null) return "unavailable";
  const ownMeta = meta.senderEmail === connection.googleAccountEmail.toLowerCase();
  if (ownMeta || (meta.receivedMs > 0 && meta.receivedMs < nowMs - MAIL_WINDOW_MS)) {
    return session.write(() => {
      markMailSeen(sql, id, meta.receivedMs || nowMs);
      dequeue();
    })
      ? "skipped"
      : "disconnected";
  }
  let candidate =
    hasExplicitMailWatchForSender(sql, meta.senderEmail) ||
    hasRepliedSender(sql, meta.senderEmail, meta.receivedMs) ||
    isSentRecipientOnThread(sql, meta.senderEmail, meta.threadId || threadId);
  if (!candidate && input.refreshSent !== undefined) {
    await input.refreshSent(meta.senderEmail);
    candidate =
      hasRepliedSender(sql, meta.senderEmail, meta.receivedMs) ||
      isSentRecipientOnThread(sql, meta.senderEmail, meta.threadId || threadId);
  }
  if (!candidate) {
    if (fromQueue && (deferUnknown || deferUnsettled)) return "deferred";
    const circle = matchesMailCircle(sql, { email: meta.senderEmail }) || hasExplicitMailWatchForSender(sql, meta.senderEmail);
    return session.write(() => {
      // 圈內才留寄件人信箱供有界補查；其他人的待核實列只留編號、討論串與時間，等同一串寄件證據出現再核對。
      recordUnverifiedMail(sql, {
        id,
        threadId: meta.threadId || threadId,
        senderEmail: circle ? meta.senderEmail : "",
        receivedMs: meta.receivedMs || nowMs,
      });
      dequeue();
    })
      ? "skipped"
      : "disconnected";
  }

  const fetched = await session.get(`/${id}?format=full`);
  if (fetched === null) return "unavailable";
  if (fetched.status === 404) {
    return session.write(() => {
      markMailSeen(sql, id, nowMs);
      dequeue();
    })
      ? "skipped"
      : "disconnected";
  }
  const mail = fetched.status === 200 ? readMessage(fetched.body) : null;
  if (mail === null || mail.id !== id) return "unavailable";
  const inRange = mail.receivedMs >= nowMs - MAIL_WINDOW_MS;
  const own = mail.senderEmail === connection.googleAccountEmail.toLowerCase();
  if (!inRange || own || mail.ignorable) {
    return session.write(() => {
      markMailSeen(sql, id, mail.receivedMs);
      dequeue();
    })
      ? "skipped"
      : "disconnected";
  }

  const alreadyReplied = hasRepliedSender(sql, mail.senderEmail, mail.receivedMs);
  const verifiedReply = isVerifiedReply(sql, mail);
  const explicitWatch = hasExplicitMailWatchForSender(sql, mail.senderEmail);
  if (!alreadyReplied && !verifiedReply && !explicitWatch) {
    return session.write(() => {
      // 寄件備份沒讀齊：可能正缺回信前那一封，記成待核實，補上後重新判斷。
      if (hasUnreadSent(sql)) recordUnverifiedMail(sql, { ...mail, threadId: mail.threadId || threadId });
      else markMailSeen(sql, id, mail.receivedMs);
      dequeue();
    })
      ? "skipped"
      : "disconnected";
  }
  // 真的回過信就成立，不因模型說是私人或暫時失敗而失去資格；只存信箱與最早回信時間。
  if (verifiedReply) {
    const qualified = session.write(() => recordVerifiedReply(sql, mail, nowMs));
    if (!qualified) return "disconnected";
  }

  const savedContacts = brandsOfSender(sql, mail.senderEmail);
  const remembered = loadSenderChoice(sql, mail.senderEmail);
  if (remembered?.choice === "not_customer" && savedContacts.length !== 1) {
    return session.write(() => {
      markMailSeen(sql, id, mail.receivedMs);
      dequeue();
    })
      ? "skipped"
      : "disconnected";
  }
  const contacts =
    savedContacts.length === 1
      ? savedContacts
      : remembered?.choice === "brand"
        ? [{ brandId: remembered.brandId, name: mail.senderName || mail.senderEmail }]
        : savedContacts;
  const inCircle = true;

  const brands = listBrandsForJudge(sql);
  const followUpBrand = contacts.length === 1 ? contacts[0]!.brandId : "";
  const followUpDeal = followUpBrand === "" ? "" : resolveMailDeal(sql, followUpBrand, mail.threadId);
  const followUpContext = followUpBrand === "" || followUpDeal === "" ? "" : followUpContextFor(sql, followUpBrand, followUpDeal);
  const seenFollowUpHash = followUpBrand === "" || followUpDeal === "" ? "" : followUpContextHashFor(sql, followUpBrand, followUpDeal); const mailDate = taipeiDay.format(mail.receivedMs);
  const judged = await host.judge(
    {
      senderEmail: mail.senderEmail,
      senderName: mail.senderName,
      subject: mail.subject,
      body: mail.body,
      brands,
      contactBrandCount: contacts.length,
      mailDate,
      mailId: mail.id,
      followUpContext,
    },
    nowMs,
  );
  if (host.signal?.aborted) return "unavailable";
  if (!judged.ok) {
    // 額度用完沒有真的叫到模型：不算失敗次數，也不退回或丟掉信，等額度恢復再試。
    if (judged.failure === "quota") return "quota";
    const nextAttempts = attempts + 1;
    if (fromQueue && mail.receivedMs > 0) {
      session.write(() => setMailQueueReceivedMs(sql, id, "inbox", mail.receivedMs));
    }
    // 試滿次數：
    // - 已存聯絡人：退回第一段做法（日期＋開頭 60 字、不通知）。
    // - 沒存聯絡人但真的回過信：收到未滿 3 天就留在清單，之後每次固定檢查再試一次；滿 3 天才丟掉不留紀錄。
    if (fromQueue && nextAttempts >= MAX_MAIL_ITEM_ATTEMPTS) {
      if (contacts.length === 0 && nowMs - mail.receivedMs < SENT_ONLY_RETRY_WINDOW_MS) {
        return "retry_later";
      }
      const settled = session.write(() => {
        if (contacts.length > 0) {
          recordJudgedMail(
            sql,
            mail,
            {
              isCustomer: true,
              brandId: contacts.length === 1 ? contacts[0]!.brandId : null,
              waitingForReply: false,
              summary: "",
              followUp: null,
            },
            contacts,
            true,
            false,
          );
        }
        markMailSeen(sql, id, mail.receivedMs);
        finishMailQueueItem(sql, id, "inbox");
      });
      return settled ? "processed" : "disconnected";
    }
    return "model_unavailable";
  }

  const stored = session.write(() => {
    const replied = userRepliedAfter(sql, mail.threadId, mail.receivedMs);
    const canNotify = contacts.length <= 1 && !replied && mail.receivedMs >= quietBeforeMs;
    const judgement = materializeMailJudgement(judged.value, {
      brands,
      fixedBrandId: contacts.length === 1 ? contacts[0]!.brandId : null,
      canNotify,
      fallbackExcerpt: excerptOf(mail),
    });
    if (judgement.isCustomer) {
      const currentDeal = followUpBrand === "" ? "" : resolveMailDeal(sql, followUpBrand, mail.threadId);
      const followUpSeen = followUpBrand !== "" && followUpDeal !== "" && currentDeal === followUpDeal && followUpContextHashFor(sql, followUpBrand, currentDeal) === seenFollowUpHash;
      recordJudgedMail(sql, mail, judgement, contacts, inCircle, followUpSeen);
    }
    markMailSeen(sql, id, mail.receivedMs);
    dequeue();
  });
  return stored ? "processed" : "disconnected";
}
function purgeAndReport(host: MailHost, workspaceId: WorkspaceId, nowMs: number): void {
  const dropped = host.transaction(() => purgeMail(host.sql, nowMs));
  if (dropped.inbox + dropped.sent > 0) logMailGiveUp({ evt: "mail_give_up", workspaceId, ...dropped });
}

/**
 * 兩步執行：先列信進 `mail_queue`（收件匣先、寄件備份後），再逐封消化 `mail_queue`（收件匣先、寄件備份後）。
 */
export async function runMailRead(env: Env, workspaceId: WorkspaceId, host: MailHost, nowMs: number): Promise<void> {
  const { sql, transaction, gmail } = host;
  let listed = 0;
  let read = 0;
  const log = (outcome: MailReadEvent["outcome"]): void => logMailRead({ evt: "mail_read", workspaceId, outcome, listed, read });
  try {
    purgeAndReport(host, workspaceId, nowMs);
    const connection = await gmail.connection();
    if (connection === null || connection.state !== GmailConnectionState.CONNECTED) return;
    const previous = loadMailSync(sql);
    if (nowMs < previous.nextAtMs) return;

    const firstConnect = previous.quietBeforeMs === 0;
    const initialEarlyCursor = firstConnect ? lastEarlySlot(nowMs) : previous.earlyCursorMs;
    const slotTarget = firstConnect ? nextMailSlot(nowMs) : previous.nextSlotAtMs || nextMailSlot(nowMs);
    const slotDue = firstConnect || previous.nextSlotAtMs === 0 || nowMs >= slotTarget;
    const scanAll = isEarlyDue(initialEarlyCursor, nowMs);
    const nextSlot = slotDue ? nextMailSlot(nowMs) : slotTarget;

    let state: MailSyncState = {
      ...previous,
      earlyCursorMs: initialEarlyCursor,
      quietBeforeMs: previous.quietBeforeMs || nowMs,
      nextSlotAtMs: slotTarget,
    };

    const startInbox = slotDue || state.toMs > 0;
    if (startInbox) {
      const open = state.toMs > 0;
      const baseCursor = scanAll ? initialEarlyCursor : state.cursorMs;
      const earlyFromMs = Math.max(initialEarlyCursor - OVERLAP_MS, nowMs - MAIL_WINDOW_MS);
      const expanding = open && scanAll && earlyFromMs < state.fromMs;
      const resume = open && state.failures === 0 && !expanding;
      state = {
        ...state,
        fromMs: open ? (expanding ? earlyFromMs : state.fromMs) : Math.max(baseCursor - OVERLAP_MS, nowMs - MAIL_WINDOW_MS),
        toMs: resume ? state.toMs : nowMs,
        pageToken: resume ? state.pageToken : "",
      };
    }

    const startSent = slotDue || state.sentToMs > 0;
    if (startSent) {
      const sentOpen = state.sentToMs > 0;
      const sentResume = sentOpen && state.failures === 0;
      state = {
        ...state,
        sentFromMs: sentOpen ? state.sentFromMs : Math.max(state.sentCursorMs - OVERLAP_MS, nowMs - MAIL_WINDOW_MS),
        sentToMs: sentResume ? state.sentToMs : nowMs,
        sentPageToken: sentResume ? state.sentPageToken : "",
      };
    }

    const failures = state.failures > MAIL_RETRIES ? 0 : state.failures;
    // 先記成「這次還沒做完」，中途被中斷也接得上。
    state = {
      ...state,
      failures: failures + 1,
      nextAtMs: failures < MAIL_RETRIES ? Math.min(nowMs + MAIL_RETRY_MS, nextSlot) : nextSlot,
    };
    transaction(() => saveMailSync(sql, state));

    const session = makeSession(env, workspaceId, host, connection, nowMs);
    const processSent = (id: string, threadId: string): Promise<MessageOutcome> =>
      handleSentMessage(host, session, connection, {
        messageId: id,
        kind: "sent",
        threadId,
        scanAll: false,
        attempts: 0,
        nextAtMs: 0,
        enqueuedMs: nowMs,
        receivedMs: 0,
      }, nowMs);
    let listingOutcome: ListOutcome["outcome"] = "done";

    if (startInbox) {
      const inbox = await listInboxPages(host, session, state, scanAll, nowMs);
      state = inbox.state;
      listed += inbox.listed;
      listingOutcome = inbox.outcome;
      if (inbox.outcome === "disconnected") return log("disconnected");
      if (inbox.outcome === "page_token_expired") {
        session.write(() => saveMailSync(sql, { ...state, failures: 0, nextAtMs: Math.min(nowMs + CONTINUE_MS, nextSlot) }));
        return log("page_token_expired");
      }
      if (inbox.outcome === "done" && slotDue) {
        state = { ...state, nextSlotAtMs: nextSlot };
        if (!session.write(() => saveMailSync(sql, state))) return log("disconnected");
      }
    }

    if (startSent && !host.signal?.aborted) {
      const sent = await listSentPages(host, session, state, nowMs);
      state = sent.state;
      if (sent.outcome === "disconnected") return log("disconnected");
      if (sent.outcome === "page_token_expired") {
        session.write(() => saveMailSync(sql, { ...state, failures: 0, nextAtMs: Math.min(nowMs + CONTINUE_MS, nextSlot) }));
        return log("page_token_expired");
      }
      if (listingOutcome === "done" && sent.outcome !== "done") listingOutcome = sent.outcome;
    }

    if (slotDue && !host.signal?.aborted) {
      await backfillSentForUnverified(host, session, nowMs, async (id, threadId) => {
        await processSent(id, threadId);
      });
    }

    // 第二步：逐封消化待處理清單（收件匣永遠優先於寄件備份）。
    let consecutiveModelFailures = 0;
    let hadModelFailure = false;
    let hadTransientError = false;
    const deferUnknown = state.sentToMs > 0 || hasSentQueue(sql);
    const items = dueMailQueue(sql, nowMs, 50);
    for (const item of items) {
      if (host.signal?.aborted) break;
      const outcome =
        item.kind === "sent"
          ? await handleSentMessage(host, session, connection, item, nowMs)
          : await handleInboxMessage(host, session, connection, {
              id: item.messageId,
              threadId: item.threadId,
              scanAll: item.scanAll,
              attempts: item.attempts,
              quietBeforeMs: state.quietBeforeMs,
              fromQueue: true,
              deferUnknown,
              deferUnsettled: hadTransientError || hadModelFailure,
              nowMs,
            });
      if (outcome === "disconnected") return log("disconnected");
      if (outcome === "deferred") {
        // 寄件備份還沒補完：先往後排 1 分鐘（不加 attempts），讓寄件備份先補進名單再重新判斷。
        session.write(() => retryMailQueueItem(sql, item.messageId, item.kind, item.attempts, nowMs + CONTINUE_MS));
        continue;
      }
      if (outcome === "quota") {
        hadModelFailure = true;
        // 額度用完不等於模型判斷失敗：不加 attempts，1 小時後再試（額度在台北 08:00 恢復）。
        session.write(() => retryMailQueueItem(sql, item.messageId, item.kind, item.attempts, nowMs + 60 * 60_000));
        break;
      }
      if (outcome === "retry_later") {
        hadModelFailure = true;
        consecutiveModelFailures += 1;
        // 寄過信但沒存成聯絡人：留著編號，下一次固定檢查再試一次（收到滿 3 天才丟）。
        session.write(() => retryMailQueueItem(sql, item.messageId, item.kind, item.attempts + 1, nextSlot));
        if (consecutiveModelFailures >= MAX_CONSECUTIVE_MODEL_FAILURES) break;
        continue;
      }
      if (outcome === "model_unavailable") {
        hadModelFailure = true;
        consecutiveModelFailures += 1;
        session.write(() => retryMailQueueItem(sql, item.messageId, item.kind, item.attempts + 1, nowMs + MAIL_RETRY_MS));
        // 連錯 2 封先停手省預扣額度；這 2 封已推到 10 分鐘後，下一分鐘會自動處理第 3 封。
        if (consecutiveModelFailures >= MAX_CONSECUTIVE_MODEL_FAILURES) break;
        continue;
      }
      if (outcome === "unavailable") {
        if (host.signal?.aborted) break;
        hadTransientError = true;
        // 收件匣的次數只算模型失敗，Gmail 出錯不能吃掉它；寄件備份用次數拉長間隔。
        const [attempts, delay] = item.kind === "sent" ? [item.attempts + 1, sentRetryMs(item.attempts)] : [item.attempts, MAIL_RETRY_MS];
        session.write(() => retryMailQueueItem(sql, item.messageId, item.kind, attempts, nowMs + delay));
        continue;
      }
      if (outcome === "processed") {
        consecutiveModelFailures = 0;
        read += 1;
      }
    }

    const openListing = state.toMs > 0 || state.sentToMs > 0;
    const dueRemaining = dueMailQueue(sql, nowMs, 1).length > 0;
    const nextQueued = nextMailQueueMs(sql);
    const listFailed = listingOutcome === "unavailable";
    const nextAtMs = listFailed
      ? state.nextAtMs
      : openListing || dueRemaining
        ? Math.min(nowMs + CONTINUE_MS, state.nextSlotAtMs)
        : nextQueued !== null
          ? Math.min(nextQueued, state.nextSlotAtMs)
          : state.nextSlotAtMs;
    const nextFailures = listFailed ? state.failures : 0;
    const saved = session.write(() =>
      saveMailSync(sql, { ...state, nextAtMs, failures: nextFailures }),
    );
    if (!saved) return log("disconnected");
    if (host.signal?.aborted) return log("timeout");
    if (listFailed || hadTransientError) return log("unavailable");
    if (hadModelFailure) return log("model_unavailable");
    log("read");
  } catch {
    log("error");
  }
}
/**
 * 給門鈴（#453）的入口：手機通知說這個人寄信來了。
 * 只有對上「已存聯絡人」或「寄過信的人」才打 Gmail；不動固定時段排程也不推游標。
 */
export async function checkMailFromSender(
  env: Env,
  workspaceId: WorkspaceId,
  host: MailHost,
  hint: DoorbellHint,
  nowMs: number,
): Promise<{ readonly checked: boolean; readonly read: number }> {
  const { sql, gmail } = host;
  let listed = 0;
  let read = 0;
  const log = (outcome: MailReadEvent["outcome"]): void => logMailRead({ evt: "mail_read", workspaceId, outcome, listed, read });
  try {
    purgeAndReport(host, workspaceId, nowMs);
    const connection = await gmail.connection();
    if (connection === null || connection.state !== GmailConnectionState.CONNECTED) return { checked: false, read: 0 };
    if (!hint.stacked && !matchesMailCircle(sql, hint)) return { checked: false, read: 0 };

    const session = makeSession(env, workspaceId, host, connection, nowMs);
    const sync = loadMailSync(sql);
    // 同一則通知有多位客戶時，小 app 只會帶排第一的信箱；這裡不綁 from:，改查近一天並逐封照圈內規則過濾。
    const query = new URLSearchParams({
      q: `after:${Math.floor((nowMs - DAY) / 1000)} ${QUERY}`,
      maxResults: String(DOORBELL_PAGE_SIZE),
    });
    const reply = await session.get(`?${query.toString()}`);
    if (reply === null || reply.status !== 200) {
      log(host.signal?.aborted ? "timeout" : "unavailable");
      return { checked: true, read: 0 };
    }
    const page = readListPage(reply.body);
    if (page === null) {
      log("unavailable");
      return { checked: true, read: 0 };
    }
    listed = page.ids.length;
    let hadModelFailure = false;
    let consecutiveModelFailures = 0;
    const sentRefreshed = new Set<string>();
    const refreshSent = async (email: string): Promise<void> => {
      const key = email.trim().toLowerCase();
      if (sentRefreshed.has(key)) return;
      sentRefreshed.add(key);
      await refreshSentEvidence(host, session, nowMs, { toEmail: key, fullWindow: true }, async (id, threadId) => {
        await handleSentMessage(host, session, connection, {
          messageId: id,
          kind: "sent",
          threadId,
          scanAll: false,
          attempts: 0,
          nextAtMs: 0,
          enqueuedMs: nowMs,
          receivedMs: 0,
        }, nowMs);
      });
    };
    for (const id of page.ids) {
      const outcome = await handleInboxMessage(host, session, connection, {
        id,
        threadId: page.threadIds[id] ?? "",
        scanAll: false,
        attempts: 0,
        quietBeforeMs: sync.quietBeforeMs || nowMs,
        fromQueue: false,
        deferUnknown: false,
        deferUnsettled: false,
        refreshSent,
        nowMs,
      });
      if (outcome === "disconnected") {
        log("disconnected");
        return { checked: true, read };
      }
      if (outcome === "quota") {
        log("model_unavailable");
        return { checked: true, read };
      }
      if (outcome === "model_unavailable") {
        hadModelFailure = true;
        consecutiveModelFailures += 1;
        if (consecutiveModelFailures >= MAX_CONSECUTIVE_MODEL_FAILURES) {
          log("model_unavailable");
          return { checked: true, read };
        }
        continue;
      }
      if (outcome === "unavailable") {
        log(host.signal?.aborted ? "timeout" : "unavailable");
        return { checked: true, read };
      }
      if (outcome === "processed") {
        consecutiveModelFailures = 0;
        read += 1;
      }
    }
    log(hadModelFailure ? "model_unavailable" : "read");
    return { checked: true, read };
  } catch {
    log("error");
    return { checked: true, read };
  }
}
