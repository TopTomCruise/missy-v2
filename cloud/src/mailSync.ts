/**
 * 票 #433：背景讀信。WorkspaceDO 的鬧鐘與門鈴（#453）呼叫；一次最多一頁，沒讀完很快接著讀。
 *
 * 兩圈讀信：
 * - 寄過信的人（含同一串信裡換別的信箱回）與已存聯絡人：每次都看，只有他們會標 waiting。
 * - 其他寄件人：只在早報前那次（06:00 台北）看；像客戶的放 mail_pending(kind='unknown')，絕不通知。
 *
 * 進度是一個時間窗加翻頁記號：整窗讀完才往前推，任何一步失敗下次從同一個地方接。
 * 每一次外呼前後都確認還是同一版 Gmail 連接：中斷或重新連接後，舊的這一輪什麼都不寫。
 * 信件內容不離開這個函式的記憶體；失敗只記代碼。
 */
import { GmailConnectionState } from "../../contract/gen/ts/missy/v2/gmail_pb.js";
import type { Env } from "./env";
import { gmailAccessToken, type GmailConnectionStore, type GmailConnectionRecord } from "./gmail";
import { gmailGet, googleOAuthClient, type GmailReply } from "./google";
import type { WorkspaceId } from "./ids";
import { logMailRead, type MailReadEvent } from "./log";
import { excerptOf, readFromMetadata, readListPage, readMessage, readSentMetadata } from "./mailbox";
import { materializeMailJudgement, type MailJudgeInput, type RawMailJudgement } from "./mailJudgement";
import { isEarlyDue, lastEarlySlot, MAIL_RETRIES, MAIL_RETRY_MS, nextMailSlot } from "./mailSchedule";
import {
  brandsOfSender,
  isSentRecipient,
  isSentThread,
  listBrandsForJudge,
  loadMailSync,
  MAIL_WINDOW_MS,
  mailSeen,
  markMailSeen,
  matchesMailCircle,
  purgeMail,
  recordJudgedMail,
  recordSentMail,
  saveMailSync,
  userRepliedAfter,
} from "./mailStore";
import type { SqlExecutor } from "./migrations";

const CONTINUE_MS = 60_000;
/** 下一個時間窗往前多抓一點，晚到的信才不會漏；重複的用編號擋掉。 */
const OVERLAP_MS = 60 * 60_000;
const DAY = 86_400_000;
const PAGE_SIZE = 25;
const MAX_SENT_PAGES = 20;
const MAX_CONSECUTIVE_MODEL_FAILURES = 2;
const DOORBELL_PAGE_SIZE = 10;
const QUERY = "-in:spam -in:trash -in:sent -in:drafts -category:promotions -category:social";
const SAFE_EMAIL_QUERY = /^[a-z0-9._%+'-]+@[a-z0-9.-]+\.[a-z]{2,}$/;

export type MailJudgeOutcome =
  | { readonly ok: true; readonly value: RawMailJudgement }
  | { readonly ok: false; readonly failure: "quota" | "unavailable" };

export interface MailHost {
  readonly sql: SqlExecutor;
  readonly transaction: <T>(work: () => T) => T;
  readonly gmail: GmailConnectionStore;
  /** 現在的連接還是這一版嗎。同步查自己的資料表：跟寫入放在同一個交易裡。 */
  readonly isCurrent: (clientMutationId: string) => boolean;
  /** 交給模型判斷這封信；失敗回 ok: false，不寫入、不標已讀（下次重試）。 */
  readonly judge: (input: MailJudgeInput, nowMs: number) => Promise<MailJudgeOutcome>;
  /** 讀信超時中止訊號：太慢時停手，不擋住早報整理。 */
  readonly signal?: AbortSignal;
}

export interface DoorbellHint {
  readonly email?: string;
  readonly name?: string;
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

/** 掃最近寄出的信（只抓收件人標頭與討論串，不讀內文或主旨），更新「寄過信的人／串」並清掉已回的等回覆記號。 */
async function refreshSentCircle(
  sql: SqlExecutor,
  session: Session,
  ownEmail: string,
  sentCursorMs: number,
  nowMs: number,
  signal?: AbortSignal,
): Promise<number | null> {
  const fromMs = Math.max(sentCursorMs - OVERLAP_MS, nowMs - MAIL_WINDOW_MS);
  let pageToken = "";
  for (let pageIndex = 0; pageIndex < MAX_SENT_PAGES; pageIndex += 1) {
    if (signal?.aborted) return null;
    const query = new URLSearchParams({
      q: `in:sent after:${Math.floor(fromMs / 1000)} before:${Math.ceil(nowMs / 1000)}`,
      maxResults: String(PAGE_SIZE),
      ...(pageToken === "" ? {} : { pageToken }),
    });
    const reply = await session.get(`?${query.toString()}`);
    if (reply === null || reply.status !== 200) return null;
    const page = readListPage(reply.body);
    if (page === null) return null;
    for (const id of page.ids) {
      if (signal?.aborted) return null;
      const meta = await session.get(`/${id}?format=metadata&metadataHeaders=To&metadataHeaders=Cc&metadataHeaders=Bcc`);
      if (meta === null) return null;
      if (meta.status === 404) continue;
      const sent = meta.status === 200 ? readSentMetadata(meta.body) : null;
      if (sent === null) return null;
      const saved = session.write(() =>
        recordSentMail(sql, { threadId: sent.threadId, sentMs: sent.sentMs, ownEmail, recipients: sent.recipients }),
      );
      if (!saved) return null;
    }
    if (page.nextPageToken === "") return nowMs;
    pageToken = page.nextPageToken;
  }
  return sentCursorMs;
}

type MessageOutcome = "processed" | "skipped" | "unavailable" | "model_unavailable" | "quota" | "disconnected";

/** 單封信的判斷與存檔：排程與門鈴共用同一條路。 */
async function handleMessage(
  host: MailHost,
  session: Session,
  connection: GmailConnectionRecord,
  input: { readonly id: string; readonly threadId: string; readonly scanAll: boolean; readonly quietBeforeMs: number; readonly nowMs: number },
): Promise<MessageOutcome> {
  const { sql } = host;
  const { id, threadId, scanAll, quietBeforeMs, nowMs } = input;
  if (mailSeen(sql, id)) return "skipped";
  // 不在早報前時段且串不在寄過清單：先只抓 From 標頭，陌生寄件人連內文都不下載、也不標已讀。
  if (!scanAll && !isSentThread(sql, threadId)) {
    const metaReply = await session.get(`/${id}?format=metadata&metadataHeaders=From`);
    if (metaReply === null) return "unavailable";
    if (metaReply.status === 404) {
      return session.write(() => markMailSeen(sql, id, nowMs)) ? "skipped" : "disconnected";
    }
    const meta = metaReply.status === 200 ? readFromMetadata(metaReply.body) : null;
    if (meta === null) return "unavailable";
    const knownMeta =
      (meta.senderEmail !== "" && (brandsOfSender(sql, meta.senderEmail).length > 0 || isSentRecipient(sql, meta.senderEmail))) ||
      isSentThread(sql, meta.threadId);
    if (!knownMeta) return "skipped";
  }

  const fetched = await session.get(`/${id}?format=full`);
  if (fetched === null) return "unavailable";
  if (fetched.status === 404) {
    return session.write(() => markMailSeen(sql, id, nowMs)) ? "skipped" : "disconnected";
  }
  const mail = fetched.status === 200 ? readMessage(fetched.body) : null;
  if (mail === null || mail.id !== id) return "unavailable";
  const inRange = mail.receivedMs >= nowMs - MAIL_WINDOW_MS;
  const own = mail.senderEmail === connection.googleAccountEmail.toLowerCase();
  if (!inRange || own || mail.ignorable) {
    return session.write(() => markMailSeen(sql, id, mail.receivedMs)) ? "skipped" : "disconnected";
  }

  const contacts = brandsOfSender(sql, mail.senderEmail);
  const inSent = isSentRecipient(sql, mail.senderEmail) || isSentThread(sql, mail.threadId);
  const inCircle = contacts.length > 0 || inSent;
  if (!scanAll && !inCircle) return "skipped";

  const brands = listBrandsForJudge(sql);
  const judged = await host.judge(
    {
      senderEmail: mail.senderEmail,
      senderName: mail.senderName,
      subject: mail.subject,
      body: mail.body,
      brands,
      contactBrandCount: contacts.length,
    },
    nowMs,
  );
  if (!judged.ok) return judged.failure === "quota" ? "quota" : "model_unavailable";
  if (host.signal?.aborted) return "unavailable";

  const stored = session.write(() => {
    const replied = userRepliedAfter(sql, mail.threadId, mail.receivedMs);
    const canNotify = inCircle && contacts.length <= 1 && !replied && mail.receivedMs >= quietBeforeMs;
    const judgement = materializeMailJudgement(judged.value, {
      brands,
      fixedBrandId: contacts.length === 1 ? contacts[0]!.brandId : null,
      canNotify,
      fallbackExcerpt: excerptOf(mail),
    });
    if (judgement.isCustomer) recordJudgedMail(sql, mail, judgement, contacts, inCircle);
    markMailSeen(sql, id, mail.receivedMs);
  });
  return stored ? "processed" : "disconnected";
}

export async function runMailRead(env: Env, workspaceId: WorkspaceId, host: MailHost, nowMs: number): Promise<void> {
  const { sql, transaction, gmail } = host;
  let listed = 0;
  let read = 0;
  const log = (outcome: MailReadEvent["outcome"]): void => logMailRead({ evt: "mail_read", workspaceId, outcome, listed, read });
  try {
    transaction(() => purgeMail(sql, nowMs));
    const connection = await gmail.connection();
    if (connection === null || connection.state !== GmailConnectionState.CONNECTED) return;
    const previous = loadMailSync(sql);
    if (nowMs < previous.nextAtMs) return;

    const firstConnect = previous.quietBeforeMs === 0;
    const initialEarlyCursor = firstConnect ? lastEarlySlot(nowMs) : previous.earlyCursorMs;
    const scanAll = isEarlyDue(initialEarlyCursor, nowMs);
    const baseCursor = scanAll ? initialEarlyCursor : previous.cursorMs;

    const open = previous.toMs > 0;
    // 早報前要看所有寄件人：如果之前卡在一個較晚才開始的白天時間窗，就把起點拉回早報前進度並從第一頁重列。
    const earlyFromMs = Math.max(initialEarlyCursor - OVERLAP_MS, nowMs - MAIL_WINDOW_MS);
    const expanding = open && scanAll && earlyFromMs < previous.fromMs;
    // 上一次沒讀完：時間窗拉到現在、從第一頁列起（讀過的用編號擋掉），這幾小時的新信才不用再等一個時段。
    const resume = open && previous.failures === 0 && !expanding;
    const failures = previous.failures > MAIL_RETRIES ? 0 : previous.failures;
    const nextSlot = nextMailSlot(nowMs);
    const state = {
      ...previous,
      earlyCursorMs: initialEarlyCursor,
      fromMs: open ? (expanding ? earlyFromMs : previous.fromMs) : Math.max(baseCursor - OVERLAP_MS, nowMs - MAIL_WINDOW_MS),
      toMs: resume ? previous.toMs : nowMs,
      pageToken: resume ? previous.pageToken : "",
      quietBeforeMs: previous.quietBeforeMs || nowMs,
      // 先記成「這次沒讀完」，讀完才改掉：中途被系統中斷也接得上。
      failures: failures + 1,
      nextAtMs: failures < MAIL_RETRIES ? Math.min(nowMs + MAIL_RETRY_MS, nextSlot) : nextSlot,
    };
    transaction(() => saveMailSync(sql, state));

    const session = makeSession(env, workspaceId, host, connection, nowMs);
    // 先更新「寄過信的人與串」；失敗不擋收信，下次再試。
    const nextSentCursor = await refreshSentCircle(sql, session, connection.googleAccountEmail, state.sentCursorMs, nowMs, host.signal);
    if (host.signal?.aborted) return log("timeout");
    if (nextSentCursor !== null && nextSentCursor !== state.sentCursorMs) {
      session.write(() => saveMailSync(sql, { ...state, sentCursorMs: nextSentCursor }));
    }
    const sentCursorMs = nextSentCursor ?? state.sentCursorMs;

    const query = new URLSearchParams({
      q: `after:${Math.floor(state.fromMs / 1000)} before:${Math.ceil(state.toMs / 1000)} ${QUERY}`,
      maxResults: String(PAGE_SIZE),
      ...(state.pageToken === "" ? {} : { pageToken: state.pageToken }),
    });
    const reply = await session.get(`?${query.toString()}`);
    if (host.signal?.aborted) return log("timeout");
    if (reply === null) return log("unavailable");
    if (reply.status === 400 && state.pageToken !== "") {
      // 翻頁記號失效：同一個時間窗從第一頁重來。
      session.write(() => saveMailSync(sql, { ...state, sentCursorMs, pageToken: "", failures: 0, nextAtMs: nowMs + CONTINUE_MS }));
      return log("page_token_expired");
    }
    const page = reply.status === 200 ? readListPage(reply.body) : null;
    if (page === null) return log("unavailable");
    listed = page.ids.length;

    let hadModelFailure = false;
    let consecutiveModelFailures = 0;
    for (const id of page.ids) {
      if (host.signal?.aborted) return log("timeout");
      const outcome = await handleMessage(host, session, connection, {
        id,
        threadId: page.threadIds[id] ?? "",
        scanAll,
        quietBeforeMs: state.quietBeforeMs,
        nowMs,
      });
      if (outcome === "disconnected") return log("disconnected");
      if (outcome === "quota") return log("model_unavailable");
      if (outcome === "model_unavailable") {
        // 單封壞掉不卡住後面的信；連著壞太多可能是整個模型掛了，先停下來省配額。
        hadModelFailure = true;
        consecutiveModelFailures += 1;
        if (consecutiveModelFailures >= MAX_CONSECUTIVE_MODEL_FAILURES) return log("model_unavailable");
        continue;
      }
      if (outcome === "unavailable") return log(host.signal?.aborted ? "timeout" : "unavailable");
      if (outcome === "processed") {
        consecutiveModelFailures = 0;
        read += 1;
      }
    }

    const advanced = session.write(() =>
      saveMailSync(
        sql,
        page.nextPageToken === ""
          ? hadModelFailure
            ? { ...state, sentCursorMs }
            : {
                ...state,
                sentCursorMs,
                cursorMs: state.toMs,
                earlyCursorMs: scanAll ? state.toMs : state.earlyCursorMs,
                fromMs: 0,
                toMs: 0,
                pageToken: "",
                failures: 0,
                nextAtMs: nextSlot,
              }
          : { ...state, sentCursorMs, pageToken: page.nextPageToken, failures: 0, nextAtMs: nowMs + CONTINUE_MS },
      ),
    );
    log(!advanced ? "disconnected" : hadModelFailure ? "model_unavailable" : "read");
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
  const { sql, transaction, gmail } = host;
  let listed = 0;
  let read = 0;
  const log = (outcome: MailReadEvent["outcome"]): void => logMailRead({ evt: "mail_read", workspaceId, outcome, listed, read });
  try {
    transaction(() => purgeMail(sql, nowMs));
    const connection = await gmail.connection();
    if (connection === null || connection.state !== GmailConnectionState.CONNECTED) return { checked: false, read: 0 };
    if (!matchesMailCircle(sql, hint)) return { checked: false, read: 0 };

    const session = makeSession(env, workspaceId, host, connection, nowMs);
    const sync = loadMailSync(sql);
    await refreshSentCircle(sql, session, connection.googleAccountEmail, Math.max(sync.sentCursorMs, nowMs - DAY), nowMs, host.signal);

    const normalizedEmail = (hint.email ?? "").trim().toLowerCase();
    const fromFilter = SAFE_EMAIL_QUERY.test(normalizedEmail) ? ` from:${normalizedEmail}` : "";
    const query = new URLSearchParams({
      q: `after:${Math.floor((nowMs - DAY) / 1000)}${fromFilter} ${QUERY}`,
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
    for (const id of page.ids) {
      const outcome = await handleMessage(host, session, connection, {
        id,
        threadId: page.threadIds[id] ?? "",
        scanAll: false,
        quietBeforeMs: sync.quietBeforeMs || nowMs,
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
