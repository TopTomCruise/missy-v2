import { base64UrlDecode } from "./auth";
import { MAX_SOURCE_EXCERPT_CHARS } from "./draftProtocol";

/**
 * 客戶來信的純規則（票 #220）：正規化寄件人、公用信箱清單、Gmail 查詢字串、MIME 取原句、
 * 候選案子與去重計畫。這裡不碰資料庫、外呼或模型，DO 與 HTTP 測試共用同一份判斷。
 */

/** 公用信箱只記完整信箱；要加新的共用信箱網域只改這一份清單。 */
export const PUBLIC_MAILBOX_DOMAINS: ReadonlySet<string> = new Set([
  "gmail.com",
  "googlemail.com",
  "outlook.com",
  "outlook.com.tw",
  "hotmail.com",
  "live.com",
  "msn.com",
  "yahoo.com",
  "yahoo.com.tw",
  "ymail.com",
  "rocketmail.com",
  "icloud.com",
  "me.com",
  "mac.com",
  "aol.com",
  "proton.me",
  "protonmail.com",
  "hinet.net",
  "seed.net.tw",
  "so-net.net.tw",
  "pchome.com.tw",
  "kimo.com",
]);

export const RECENT_EMAIL_DAYS = 30;
export const MAX_RECENT_EMAILS = 20;
export const MAX_SUBJECT_CHARS = 300;

export type SenderKind = "domain" | "mailbox";

/** 與 contract/proto/missy/v2/email.proto 的 enum 值一致（DB 只存整數）。 */
export const SENDER_KIND_DOMAIN = 1;
export const SENDER_KIND_MAILBOX = 2;
export const INBOUND_STATUS_PENDING = 1;
export const INBOUND_STATUS_ASSIGNED = 2;

export function senderKindCode(kind: SenderKind): number {
  return kind === "domain" ? SENDER_KIND_DOMAIN : SENDER_KIND_MAILBOX;
}

export function senderKindFromCode(code: number): SenderKind {
  return code === SENDER_KIND_MAILBOX ? "mailbox" : "domain";
}

export interface SenderRef {
  readonly kind: SenderKind;
  readonly key: string;
}

export interface SenderKey extends SenderRef {
  readonly email: string;
  readonly domain: string;
}

export interface GmailHeader {
  readonly name: string;
  readonly value: string;
}

export interface GmailPart {
  readonly mimeType: string;
  readonly headers: readonly GmailHeader[];
  readonly data: string | null;
  readonly parts: readonly GmailPart[];
}

export interface GmailMessageResource {
  readonly id: string;
  readonly threadId: string;
  readonly internalDate: string | null;
  readonly payload: GmailPart | null;
}

export interface ParsedEmail {
  readonly gmailMessageId: string;
  readonly threadId: string;
  readonly fromEmail: string;
  readonly fromName: string;
  readonly subject: string;
  readonly receivedAtMs: number;
  readonly excerpt: string;
  readonly sender: SenderKey;
}

export interface InboundEmailRecord {
  readonly inboundEmailId: string;
  readonly gmailMessageId: string;
  readonly threadId: string;
  readonly fromEmail: string;
  readonly fromName: string;
  readonly subject: string;
  readonly receivedAt: string;
  readonly excerpt: string;
  readonly senderKind: SenderKind;
  readonly senderKey: string;
  readonly status: "pending" | "assigned";
  readonly dealId: string | null;
  readonly brandId: string | null;
  readonly candidates: readonly EmailDealInfo[];
  readonly revision: number;
  readonly expiresAt: string | null;
}

export interface EmailDealInfo {
  readonly dealId: string;
  readonly brandId: string;
  readonly shortName: string;
  readonly brandDisplayName: string;
}

export interface SenderRule extends SenderRef {
  readonly brandId: string;
}

export type InboundTarget =
  | { readonly status: "assigned"; readonly dealId: string }
  | { readonly status: "pending"; readonly candidates: readonly EmailDealInfo[] }
  | { readonly status: "none" };

export interface InboundPlan {
  readonly email: ParsedEmail;
  readonly target: Exclude<InboundTarget, { readonly status: "none" }>;
}

const LOCAL_PART = /^[a-z0-9._%+-]+$/;
const DOMAIN_LABEL = /^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?$/;

function validDomain(domain: string): boolean {
  if (domain.length === 0 || domain.length > 253) return false;
  const labels = domain.split(".");
  if (labels.length < 2) return false;
  return labels.every((label) => DOMAIN_LABEL.test(label));
}

/** 正規化完整信箱（去空白、轉小寫）；不合法就 null，不猜、不修。 */
export function normalizeEmailAddress(raw: string): string | null {
  const value = raw.trim().toLowerCase();
  if (value.length === 0 || value.length > 254 || /[\s\u0000-\u001f\u007f]/.test(value)) return null;
  const at = value.indexOf("@");
  if (at <= 0 || at !== value.lastIndexOf("@")) return null;
  const local = value.slice(0, at);
  const domain = value.slice(at + 1);
  if (local.length === 0 || local.length > 64 || !LOCAL_PART.test(local)) return null;
  if (!validDomain(domain)) return null;
  return `${local}@${domain}`;
}

/** 公司網域記網域；公用信箱只記完整信箱。 */
export function senderKeyOf(raw: string): SenderKey | null {
  const email = normalizeEmailAddress(raw);
  if (email === null) return null;
  const domain = email.slice(email.indexOf("@") + 1);
  if (PUBLIC_MAILBOX_DOMAINS.has(domain)) return { kind: "mailbox", key: email, email, domain };
  return { kind: "domain", key: domain, email, domain };
}

/** From 標頭只接受「單一合法信箱」或「顯示名稱 <信箱>」；夾帶其他語法一律當那封讀不出。 */
export function parseFromHeader(raw: string): { readonly name: string; readonly email: string } | null {
  const trimmed = raw.trim();
  if (trimmed.length === 0 || /[\r\n\u0000-\u001f\u007f]/.test(trimmed)) return null;
  let name = "";
  let emailRaw = trimmed;
  if (trimmed.includes("<") || trimmed.includes(">")) {
    const match = /^(.*)<([^<>]+)>\s*$/.exec(trimmed);
    if (match === null) return null;
    name = (match[1] ?? "").trim().replace(/^"(.*)"$/, "$1").trim();
    emailRaw = (match[2] ?? "").trim();
  }
  const email = normalizeEmailAddress(emailRaw);
  if (email === null) return null;
  const cleanName = name.replace(/[\u0000-\u001f\u007f]/g, " ").replace(/\s+/g, " ").trim();
  return { name: [...cleanName].slice(0, 100).join(""), email };
}

export function excerptOf(text: string): string {
  const normalized = text.replace(/\s+/g, " ").trim();
  return [...normalized].slice(0, MAX_SOURCE_EXCERPT_CHARS).join("");
}

function headerValue(headers: readonly GmailHeader[], name: string): string | null {
  const target = name.toLowerCase();
  for (const header of headers) {
    if (header.name.toLowerCase() === target) return header.value;
  }
  return null;
}

function findPlainText(part: GmailPart | null): GmailPart | null {
  if (part === null) return null;
  if (part.mimeType.toLowerCase() === "text/plain" && part.data !== null && part.data.length > 0) return part;
  for (const child of part.parts) {
    const found = findPlainText(child);
    if (found !== null) return found;
  }
  return null;
}

function decodePartText(part: GmailPart): string | null {
  const bytes = base64UrlDecode(part.data ?? "");
  if (bytes === null) return null;
  const contentType = headerValue(part.headers, "content-type") ?? "";
  const charset = /charset\s*=\s*"?([^";\s]+)"?/i.exec(contentType)?.[1] ?? "utf-8";
  try {
    return new TextDecoder(charset, { fatal: true, ignoreBOM: false }).decode(bytes);
  } catch {
    return null;
  }
}

/** 解析一封 Gmail 信件；缺寄件人／只有 HTML／怪編碼回 null（只影響那一封）。 */
export function parseGmailMessage(resource: GmailMessageResource): ParsedEmail | null {
  if (resource.id.length === 0 || resource.payload === null) return null;
  const headers = resource.payload.headers;
  const fromHeader = headerValue(headers, "from");
  if (fromHeader === null) return null;
  const from = parseFromHeader(fromHeader);
  if (from === null) return null;
  const sender = senderKeyOf(from.email);
  if (sender === null) return null;
  const plain = findPlainText(resource.payload);
  if (plain === null) return null;
  const body = decodePartText(plain);
  if (body === null) return null;
  let receivedAtMs = Number.NaN;
  if (/^\d+$/.test(resource.internalDate ?? "")) receivedAtMs = Number(resource.internalDate);
  if (!Number.isFinite(receivedAtMs)) {
    const dateHeader = headerValue(headers, "date");
    receivedAtMs = dateHeader === null ? Number.NaN : Date.parse(dateHeader);
  }
  if (!Number.isFinite(receivedAtMs) || receivedAtMs <= 0) return null;
  const subjectRaw = headerValue(headers, "subject") ?? "";
  const subject = [...subjectRaw.replace(/[\r\n]+/g, " ").trim()].slice(0, MAX_SUBJECT_CHARS).join("");
  const threadId = resource.threadId.length > 0 ? resource.threadId : resource.id;
  return {
    gmailMessageId: resource.id,
    threadId,
    fromEmail: from.email,
    fromName: from.name,
    subject,
    receivedAtMs,
    excerpt: excerptOf(body),
    sender,
  };
}

function safeSenderTerm(sender: SenderRef): string | null {
  if (sender.kind === "mailbox") return normalizeEmailAddress(sender.key) === sender.key ? sender.key : null;
  const key = sender.key.trim().toLowerCase();
  if (key !== sender.key || !validDomain(key)) return null;
  return `@${key}`;
}

/** 查詢只由白名單驗過的寄件人鍵與數字時間組出；有任何不合法鍵就整條拒絕。 */
export function buildGmailQuery(input: {
  readonly mode: "recent" | "known";
  readonly senders?: readonly SenderRef[];
  readonly afterEpochSeconds: number;
}): string | null {
  if (!Number.isSafeInteger(input.afterEpochSeconds) || input.afterEpochSeconds < 0) return null;
  const base = `in:inbox after:${input.afterEpochSeconds}`;
  if (input.mode === "recent") return base;
  const terms: string[] = [];
  for (const sender of input.senders ?? []) {
    const term = safeSenderTerm(sender);
    if (term === null) return null;
    if (!terms.includes(term)) terms.push(term);
  }
  if (terms.length === 0) return null;
  return `${base} from:(${terms.join(" OR ")})`;
}

/** 寄件人對到哪些案子：同寄件人鍵的所有品牌底下全部案子都是候選。 */
export function candidateDealsFor(
  sender: SenderRef,
  rules: readonly SenderRule[],
  deals: readonly EmailDealInfo[],
): EmailDealInfo[] {
  const brandIds = new Set(
    rules.filter((rule) => rule.kind === sender.kind && rule.key === sender.key).map((rule) => rule.brandId),
  );
  return deals.filter((deal) => brandIds.has(deal.brandId));
}

export function resolveInboundTarget(
  sender: SenderRef,
  rules: readonly SenderRule[],
  deals: readonly EmailDealInfo[],
): InboundTarget {
  const candidates = candidateDealsFor(sender, rules, deals);
  const first = candidates[0];
  if (first === undefined) return { status: "none" };
  if (candidates.length === 1) return { status: "assigned", dealId: first.dealId };
  return { status: "pending", candidates };
}

/**
 * 一次讀信的新增計畫：同一封 Gmail 識別碼只算一次；對不到任何案子（陌生寄件人）不保存。
 * DO 在同一個交易裡用這份計畫插入，重讀與兩台手機同時讀都會收斂到同一筆。
 */
export function planInboundEmails(input: {
  readonly rules: readonly SenderRule[];
  readonly deals: readonly EmailDealInfo[];
  readonly existingMessageIds: readonly string[];
  readonly parsed: readonly ParsedEmail[];
}): InboundPlan[] {
  const seen = new Set(input.existingMessageIds);
  const plans: InboundPlan[] = [];
  for (const email of input.parsed) {
    if (seen.has(email.gmailMessageId)) continue;
    seen.add(email.gmailMessageId);
    const target = resolveInboundTarget(email.sender, input.rules, input.deals);
    if (target.status === "none") continue;
    plans.push({ email, target });
  }
  return plans;
}
