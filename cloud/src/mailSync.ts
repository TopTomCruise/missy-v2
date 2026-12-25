/**
 * 票 #433：背景讀信。WorkspaceDO 的鬧鐘呼叫；一次最多一頁，沒讀完很快接著讀。
 *
 * 進度是一個時間窗加翻頁記號：整窗讀完才往前推，任何一步失敗下次從同一個地方接。
 * 每一次外呼前後都確認還是同一版 Gmail 連接：中斷或重新連接後，舊的這一輪什麼都不寫。
 * 信件內容不離開這個函式的記憶體；失敗只記代碼。
 */
import { GmailConnectionState } from "../../contract/gen/ts/missy/v2/gmail_pb.js";
import type { Env } from "./env";
import { gmailAccessToken, type GmailConnectionStore } from "./gmail";
import { gmailGet, googleOAuthClient, type GmailReply } from "./google";
import type { WorkspaceId } from "./ids";
import { logMailRead, type MailReadEvent } from "./log";
import { readListPage, readMessage } from "./mailbox";
import { loadMailSync, MAIL_WINDOW_MS, mailSeen, markMailSeen, purgeMail, recordMail, saveMailSync } from "./mailStore";
import type { SqlExecutor } from "./migrations";

/** 多久看一次有沒有新信。 */
export const MAIL_INTERVAL_MS = 10 * 60_000;
const CONTINUE_MS = 60_000;
/** 下一個時間窗往前多抓一點，晚到的信才不會漏；重複的用編號擋掉。 */
const OVERLAP_MS = 60 * 60_000;
const PAGE_SIZE = 25;
const QUERY = "-in:spam -in:trash -in:sent -in:drafts -category:promotions -category:social";

export interface MailHost {
  readonly sql: SqlExecutor;
  readonly transaction: <T>(work: () => T) => T;
  readonly gmail: GmailConnectionStore;
  /** 現在的連接還是這一版嗎。同步查自己的資料表：跟寫入放在同一個交易裡。 */
  readonly isCurrent: (clientMutationId: string) => boolean;
}

export async function runMailRead(env: Env, workspaceId: WorkspaceId, host: MailHost, nowMs: number): Promise<void> {
  const { sql, transaction, gmail, isCurrent } = host;
  let listed = 0;
  let read = 0;
  const log = (outcome: MailReadEvent["outcome"]): void => logMailRead({ evt: "mail_read", workspaceId, outcome, listed, read });
  try {
    transaction(() => purgeMail(sql, nowMs));
    const connection = await gmail.connection();
    if (connection === null || connection.state !== GmailConnectionState.CONNECTED) return;
    const previous = loadMailSync(sql);
    if (nowMs < previous.nextAtMs) return;

    const open = previous.toMs > 0;
    const state = {
      ...previous,
      fromMs: open ? previous.fromMs : Math.max(previous.cursorMs - OVERLAP_MS, nowMs - MAIL_WINDOW_MS),
      toMs: open ? previous.toMs : nowMs,
      pageToken: open ? previous.pageToken : "",
      quietBeforeMs: previous.quietBeforeMs || nowMs,
      nextAtMs: nowMs + MAIL_INTERVAL_MS,
    };
    transaction(() => saveMailSync(sql, state));

    const current = (): boolean => isCurrent(connection.clientMutationId);
    /** 只在還是同一版連接時寫。 */
    const write = (work: () => void): boolean =>
      transaction(() => {
        if (!current()) return false;
        work();
        return true;
      });
    const get = async (suffix: string): Promise<GmailReply | null> => {
      for (const forceRefresh of [false, true]) {
        const access = await gmailAccessToken({
          store: gmail,
          workspaceId,
          client: googleOAuthClient({ clientId: env.GOOGLE_OAUTH_CLIENT_ID ?? "", clientSecret: env.GOOGLE_OAUTH_CLIENT_SECRET ?? "" }),
          encryptionSecret: env.GMAIL_TOKEN_ENCRYPTION_KEY,
          nowMs,
          forceRefresh,
        });
        // 換權杖的途中可能已經中斷：不是同一版就不打 Gmail。
        if (!access.ok || !current()) return null;
        const reply = await gmailGet(access.accessToken, suffix);
        // 單次 401 不等於授權沒了：換一個新的權杖再試一次。
        if (reply.status !== 401) return reply;
      }
      return null;
    };

    const query = new URLSearchParams({
      q: `after:${Math.floor(state.fromMs / 1000)} before:${Math.ceil(state.toMs / 1000)} ${QUERY}`,
      maxResults: String(PAGE_SIZE),
      ...(state.pageToken === "" ? {} : { pageToken: state.pageToken }),
    });
    const reply = await get(`?${query.toString()}`);
    if (reply === null) return log("unavailable");
    if (reply.status === 400 && state.pageToken !== "") {
      // 翻頁記號失效：同一個時間窗從第一頁重來。
      write(() => saveMailSync(sql, { ...state, pageToken: "", nextAtMs: nowMs + CONTINUE_MS }));
      return log("page_token_expired");
    }
    const page = reply.status === 200 ? readListPage(reply.body) : null;
    if (page === null) return log("unavailable");
    listed = page.ids.length;

    for (const id of page.ids) {
      if (mailSeen(sql, id)) continue;
      const fetched = await get(`/${id}?format=full`);
      if (fetched === null) return log("unavailable");
      if (fetched.status === 404) {
        write(() => markMailSeen(sql, id, nowMs));
        continue;
      }
      const mail = fetched.status === 200 ? readMessage(fetched.body) : null;
      if (mail === null || mail.id !== id) return log("unavailable");
      const stored = write(() => {
        const inRange = mail.receivedMs >= nowMs - MAIL_WINDOW_MS;
        const own = mail.senderEmail === connection.googleAccountEmail.toLowerCase();
        if (inRange && !own && !mail.ignorable) recordMail(sql, mail);
        markMailSeen(sql, id, mail.receivedMs);
      });
      if (!stored) return log("disconnected");
      read += 1;
    }

    const advanced = write(() =>
      saveMailSync(
        sql,
        page.nextPageToken === ""
          ? { ...state, cursorMs: state.toMs, fromMs: 0, toMs: 0, pageToken: "" }
          : { ...state, pageToken: page.nextPageToken, nextAtMs: nowMs + CONTINUE_MS },
      ),
    );
    log(advanced ? "read" : "disconnected");
  } catch {
    log("error");
  }
}
