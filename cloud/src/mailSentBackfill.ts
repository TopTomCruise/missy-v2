/**
 * 票 #473：寄件證據暫缺時的有界補查。只查指定收件人、既有 30 天窗口、固定頁數，
 * 沿用原本的寄件備份處理與資格核對，不新增輪詢也不改固定排程。
 */
import { readFromMetadata, readListPage } from "./mailbox";
import { unverifiedBackfillTargets } from "./mailReplies";
import { loadMailSync, MAIL_WINDOW_MS } from "./mailStore";
import type { GmailReply } from "./google";
import type { SqlExecutor } from "./migrations";

const OVERLAP_MS = 60 * 60_000;

interface BackfillHost {
  readonly sql: SqlExecutor;
  readonly signal?: AbortSignal;
}

interface BackfillSession {
  get(suffix: string): Promise<GmailReply | null>;
}

export async function refreshSentEvidence(
  host: BackfillHost,
  session: BackfillSession,
  nowMs: number,
  options: { readonly toEmail?: string; readonly fullWindow?: boolean },
  onSent: (id: string, threadId: string) => Promise<void>,
): Promise<void> {
  const sync = loadMailSync(host.sql);
  const normalFrom = Math.max(nowMs - MAIL_WINDOW_MS, sync.sentCursorMs > 0 ? sync.sentCursorMs - OVERLAP_MS : nowMs - MAIL_WINDOW_MS);
  const fromMs = options.fullWindow === true ? Math.max(0, nowMs - MAIL_WINDOW_MS) : normalFrom;
  const toQuery = options.toEmail !== undefined && options.toEmail !== "" ? ` to:${options.toEmail}` : "";
  let pageToken = "";
  for (let pageIndex = 0; pageIndex < 4; pageIndex += 1) {
    if (host.signal?.aborted) return;
    const query = new URLSearchParams({
      q: `in:sent${toQuery} after:${Math.floor(fromMs / 1000)} before:${Math.ceil((nowMs + 1) / 1000)}`,
      maxResults: "25",
      ...(pageToken === "" ? {} : { pageToken }),
    });
    const reply = await session.get(`?${query.toString()}`);
    if (reply === null || reply.status !== 200) return;
    const page = readListPage(reply.body);
    if (page === null) return;
    for (const id of page.ids) {
      if (host.signal?.aborted) return;
      await onSent(id, page.threadIds[id] ?? "");
    }
    if (page.nextPageToken === "") return;
    pageToken = page.nextPageToken;
  }
}

/** 既有同步時，有界補查待核實收件匣的寄件證據：圈內人直接查，未建檔者暫態讀標頭取得信箱再查。 */
export async function backfillSentForUnverified(
  host: BackfillHost,
  session: BackfillSession,
  nowMs: number,
  onSent: (id: string, threadId: string) => Promise<void>,
): Promise<void> {
  const queried = new Set<string>();
  for (const target of unverifiedBackfillTargets(host.sql, 20)) {
    if (host.signal?.aborted) return;
    let email = target.email;
    if (email === "" && target.messageId !== "") {
      const metaReply = await session.get(`/${target.messageId}?format=metadata&metadataHeaders=From`);
      if (metaReply === null || metaReply.status !== 200) continue;
      const meta = readFromMetadata(metaReply.body);
      if (meta === null) continue;
      email = meta.senderEmail.trim().toLowerCase();
    }
    if (email === "" || queried.has(email)) continue;
    queried.add(email);
    await refreshSentEvidence(host, session, nowMs, { toEmail: email, fullWindow: true }, onSent);
  }
}
