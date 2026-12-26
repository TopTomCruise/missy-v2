/**
 * 票 #433：Gmail API 回應的解讀。純函式，不讀資料庫、不外呼。
 * 信件內容只在這裡與呼叫端的記憶體裡；回給呼叫端的只有寄件人、主旨、本文與分類。
 */
import { base64UrlDecode } from "./auth";

export const MAX_EXCERPT_CHARS = 60;

export interface ListPage {
  readonly ids: readonly string[];
  /** id → threadId（Gmail 沒有帶時是空字串）。 */
  readonly threadIds: Readonly<Record<string, string>>;
  /** 沒有下一頁是空字串。 */
  readonly nextPageToken: string;
}

export interface MailMessage {
  readonly id: string;
  readonly threadId: string;
  readonly receivedMs: number;
  /** 小寫；From 認不出來是空字串。 */
  readonly senderEmail: string;
  readonly senderName: string;
  readonly subject: string;
  /** 純文字本文（引用的舊信已去掉）。 */
  readonly body: string;
  /** 程式認得出來的廣告、電子報、自動回覆、行事曆邀請等：不記、不送模型。 */
  readonly ignorable: boolean;
}

type Json = Record<string, unknown>;

const isRecord = (value: unknown): value is Json => typeof value === "object" && value !== null && !Array.isArray(value);
const stringOf = (value: unknown): string => (typeof value === "string" ? value : "");

/**
 * `messages.list` 的回應。形狀不對回 null：呼叫端當作這次沒讀到，不能當成「沒有更多信」往前推進。
 * 空清單時 Gmail 只回 `resultSizeEstimate`。
 */
export function readListPage(body: unknown): ListPage | null {
  if (!isRecord(body)) return null;
  const messages = body["messages"];
  if (messages === undefined) {
    return typeof body["resultSizeEstimate"] === "number" && body["nextPageToken"] === undefined
      ? { ids: [], threadIds: {}, nextPageToken: "" }
      : null;
  }
  if (!Array.isArray(messages)) return null;
  const ids: string[] = [];
  const threadIds: Record<string, string> = {};
  for (const message of messages) {
    const id = isRecord(message) ? stringOf(message["id"]) : "";
    if (!/^[A-Za-z0-9_-]{1,64}$/.test(id)) return null;
    ids.push(id);
    if (isRecord(message)) threadIds[id] = stringOf(message["threadId"]);
  }
  return { ids, threadIds, nextPageToken: stringOf(body["nextPageToken"]) };
}

const IGNORED_LABELS = new Set(["SPAM", "TRASH", "SENT", "DRAFT", "CATEGORY_PROMOTIONS", "CATEGORY_SOCIAL"]);
const ROBOT_SENDER = /^(?:no-?reply|do-?not-?reply|mailer-daemon|postmaster)(?:[+._-]|@)/;
const AUTO_SUBJECT = /^(?:自動回覆|自动回复|automatic reply|auto[- ]?reply|out of office)/i;

interface Headers {
  readonly get: (name: string) => string;
}

function headersOf(part: Json): Headers {
  const list = Array.isArray(part["headers"]) ? part["headers"] : [];
  const map = new Map<string, string>();
  for (const header of list) {
    if (!isRecord(header)) continue;
    const name = stringOf(header["name"]).toLowerCase();
    if (!map.has(name)) map.set(name, stringOf(header["value"]));
  }
  return { get: (name) => map.get(name) ?? "" };
}

interface Bodies {
  plain: string;
  html: string;
  calendar: boolean;
}

/** base64url；Gmail 可能帶填補字元。解不開回空字串。 */
function decodeData(data: string, contentType: string): string {
  const bytes = base64UrlDecode(data.replace(/[\s=]/g, ""));
  if (bytes === null) return "";
  const charset = /charset="?([\w-]+)/i.exec(contentType)?.[1] ?? "utf-8";
  try {
    return new TextDecoder(charset).decode(bytes);
  } catch {
    return new TextDecoder().decode(bytes);
  }
}

/** 只取信的本文：附件（有檔名或標成 attachment）整段不看。 */
function collect(part: unknown, into: Bodies, depth: number): void {
  if (!isRecord(part) || depth > 8) return;
  const mimeType = stringOf(part["mimeType"]).toLowerCase();
  if (mimeType === "text/calendar" || mimeType === "application/ics") into.calendar = true;
  const headers = headersOf(part);
  if (stringOf(part["filename"]) !== "" || /^\s*attachment/i.test(headers.get("content-disposition"))) return;
  if (mimeType === "message/rfc822") return;
  const data = isRecord(part["body"]) ? stringOf(part["body"]["data"]) : "";
  if (data !== "" && (mimeType === "text/plain" || mimeType === "text/html")) {
    const decoded = decodeData(data, headers.get("content-type"));
    if (mimeType === "text/plain") into.plain += into.plain === "" ? decoded : `\n${decoded}`;
    else into.html += decoded;
  }
  if (Array.isArray(part["parts"])) for (const child of part["parts"]) collect(child, into, depth + 1);
}

const ENTITIES: Readonly<Record<string, string>> = { nbsp: " ", amp: "&", lt: "<", gt: ">", quot: '"', apos: "'" };

function htmlToText(html: string): string {
  return html
    .replace(/<(style|script|head)\b[\s\S]*?<\/\1>/gi, "")
    .replace(/<blockquote\b[\s\S]*<\/blockquote>/gi, "")
    .replace(/<br\s*\/?>|<\/(?:p|div|li|tr|h\d)>/gi, "\n")
    .replace(/<[^>]*>/g, "")
    .replace(/&(#x?[0-9a-f]+|[a-z]+);/gi, (whole, entity: string) => {
      if (!entity.startsWith("#")) return ENTITIES[entity.toLowerCase()] ?? whole;
      const code = entity[1]?.toLowerCase() === "x" ? Number.parseInt(entity.slice(2), 16) : Number(entity.slice(1));
      return Number.isInteger(code) && code > 0 && code <= 0x10ffff ? String.fromCodePoint(code) : whole;
    });
}

/** 回信裡引用的舊內容從這裡開始。 */
const QUOTE_HEAD =
  /^(?:>|_{10,}$|-{2,} ?(?:Original [Mm]essage|Forwarded message|原始郵件|轉寄郵件)|Begin forwarded message:|On .+ wrote:$|.+(?:於|于).+(?:寫道|写道)[:：]$|(?:From|寄件者|寄件人|发件人)\s*[:：] ?\S)/;
const CHINESE_WRAPPED_HEAD = /(?:於|于).+(?:寫道|写道)[:：]$/;

function newText(body: string): string {
  const lines = body.replace(/\r\n?/g, "\n").split("\n");
  const cut = lines.findIndex((line, index) => {
    const head = line.trim();
    const next = lines[index + 1]?.trim() ?? "";
    const joined = `${head} ${next}`;
    // 長的「On … wrote:」或中文「… 於 … 寫道：」會被信件軟體折成兩行；下一行本身已經是完整引用開頭時，不要把這一行一起切掉。
    return (
      QUOTE_HEAD.test(head) ||
      (next !== "" && !QUOTE_HEAD.test(next) && ((head.startsWith("On ") && QUOTE_HEAD.test(joined)) || CHINESE_WRAPPED_HEAD.test(joined)))
    );
  });
  return (cut < 0 ? lines : lines.slice(0, cut)).join("\n").trim();
}

/** RFC 2047 的 `=?charset?B|Q?…?=`（寄件人名稱與主旨可能這樣送）。 */
function decodeWords(value: string): string {
  return value
    .replace(/(\?=)\s+(=\?)/g, "$1$2")
    .replace(/=\?([\w-]+)\?([bq])\?([^?]*)\?=/gi, (whole, charset: string, kind: string, data: string) => {
      try {
        const binary =
          kind.toLowerCase() === "b"
            ? atob(data)
            : data.replace(/_/g, " ").replace(/=([0-9a-f]{2})/gi, (_hex, code: string) => String.fromCharCode(Number.parseInt(code, 16)));
        return new TextDecoder(charset).decode(Uint8Array.from(binary, (char) => char.charCodeAt(0)));
      } catch {
        return whole;
      }
    });
}

const ADDRESS = /^[a-z0-9._%+'-]+@[a-z0-9.-]+\.[a-z]{2,}$/;

function sender(from: string): { email: string; name: string } {
  const angled = /<([^<>]*)>\s*$/.exec(from);
  const email = (angled?.[1] ?? from).trim().toLowerCase();
  const name = angled === null ? "" : decodeWords(from.slice(0, angled.index)).trim().replace(/^"|"$/g, "").trim();
  return ADDRESS.test(email) ? { email, name } : { email: "", name: "" };
}

/** 寄出信件的 To/Cc/Bcc 解析：只取合法信箱與顯示名稱，不讀內文。 */
export function readSentMetadata(body: unknown): {
  readonly id: string;
  readonly threadId: string;
  readonly sentMs: number;
  readonly recipients: readonly { readonly email: string; readonly name: string }[];
} | null {
  if (!isRecord(body)) return null;
  const id = stringOf(body["id"]);
  const threadId = stringOf(body["threadId"]);
  const sentMs = Number(stringOf(body["internalDate"]));
  const payload = body["payload"];
  if (id === "" || !(sentMs > 0) || !isRecord(payload) || !Array.isArray(payload["headers"])) return null;
  const headers = headersOf(payload);
  const recipients: { email: string; name: string }[] = [];
  const seen = new Set<string>();
  for (const field of ["to", "cc", "bcc"]) {
    const raw = headers.get(field);
    if (raw === "") continue;
    for (const part of raw.split(/,(?=(?:[^"]*"[^"]*")*[^"]*$)/)) {
      const parsed = sender(part);
      if (parsed.email === "" || seen.has(parsed.email)) continue;
      seen.add(parsed.email);
      recipients.push(parsed);
    }
  }
  return { id, threadId, sentMs, recipients };
}

/** `messages.get?format=metadata&metadataHeaders=From` 的回應：只看寄件人，不下載內文。 */
export function readFromMetadata(body: unknown): {
  readonly id: string;
  readonly threadId: string;
  readonly senderEmail: string;
  readonly senderName: string;
  readonly receivedMs: number;
} | null {
  if (!isRecord(body)) return null;
  const id = stringOf(body["id"]);
  const payload = body["payload"];
  if (id === "" || !isRecord(payload) || !Array.isArray(payload["headers"])) return null;
  const from = sender(headersOf(payload).get("from"));
  const receivedMs = Number(stringOf(body["internalDate"]));
  return {
    id,
    threadId: stringOf(body["threadId"]),
    senderEmail: from.email,
    senderName: from.name,
    receivedMs: Number.isFinite(receivedMs) ? receivedMs : 0,
  };
}

/** `messages.get?format=full` 的回應。形狀不對回 null（這次沒讀到，下次再讀）。 */
export function readMessage(body: unknown): MailMessage | null {
  if (!isRecord(body)) return null;
  const id = stringOf(body["id"]);
  const threadId = stringOf(body["threadId"]);
  const receivedMs = Number(stringOf(body["internalDate"]));
  const payload = body["payload"];
  if (id === "" || !(receivedMs > 0) || !isRecord(payload) || !Array.isArray(payload["headers"])) return null;
  const headers = headersOf(payload);
  const bodies: Bodies = { plain: "", html: "", calendar: false };
  collect(payload, bodies, 0);
  const labels = Array.isArray(body["labelIds"]) ? body["labelIds"].map(stringOf) : [];
  const from = sender(headers.get("from"));
  const subject = decodeWords(headers.get("subject")).trim();
  const autoSubmitted = headers.get("auto-submitted").trim().toLowerCase();
  const ignorable =
    from.email === "" ||
    labels.some((label) => IGNORED_LABELS.has(label)) ||
    headers.get("list-unsubscribe") !== "" ||
    headers.get("x-autoreply") !== "" ||
    headers.get("x-autorespond") !== "" ||
    /^(?:bulk|junk|list|auto_reply)/i.test(headers.get("precedence").trim()) ||
    (autoSubmitted !== "" && autoSubmitted !== "no") ||
    ROBOT_SENDER.test(from.email) ||
    AUTO_SUBJECT.test(subject) ||
    bodies.calendar;
  return {
    id,
    threadId,
    receivedMs,
    senderEmail: from.email,
    senderName: from.name,
    subject,
    body: newText(bodies.plain.trim() !== "" ? bodies.plain : htmlToText(bodies.html)),
    ignorable,
  };
}

/**
 * 往來上那一句＝本文開頭最多 60 字（空白與換行併成一格，招呼與簽名照留）；本文是空的用主旨。
 * 哪一句是重點不由程式猜。
 */
export function excerptOf(mail: MailMessage): string {
  const opening = mail.body.replace(/\s+/g, " ").trim() || mail.subject;
  return [...opening].slice(0, MAX_EXCERPT_CHARS).join("").trimEnd();
}
