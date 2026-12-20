import { describe, expect, it, vi } from "vitest";

import { workspaceForGoogleAccount } from "../src/google";
import { createFakeProviders } from "../src/providers/index";
import { buildGmailQuery, excerptOf, parseFromHeader, parseGmailMessage, senderKeyOf, type GmailPart } from "../src/email";
import {
  BRAND_QINGHE,
  call,
  callRaw,
  createDeal,
  makeApp,
  quotaUsage,
  seedFixtureBrand,
  storageContains,
  tokenFor,
  uniqueWorkspace,
  workspaceRows,
  type CallOptions,
  type ReceiptJson,
} from "./support";

const vectors = import.meta.glob("../../contract/vectors/*.json", { eager: true, import: "default" }) as Record<
  string,
  Record<string, unknown>
>;
const EMAIL_VECTOR = Object.entries(vectors).find(([path]) => path.endsWith("/email-assignment.json"))?.[1] ?? {};

function part(mimeType: string, text: string, extra: Partial<GmailPart> = {}): GmailPart {
  const data = Buffer.from(text, "utf8").toString("base64url");
  return { mimeType, headers: [{ name: "Content-Type", value: `${mimeType}; charset=utf-8` }], data, parts: [], ...extra };
}

function sampleMessage(from: string | null, bodyText: string | null, overrides: Record<string, unknown> = {}) {
  const headers = [
    ...(from === null ? [] : [{ name: "From", value: from }]),
    { name: "Subject", value: "五店擴點" },
  ];
  const payload: GmailPart = {
    mimeType: "multipart/alternative",
    headers,
    data: null,
    parts: bodyText === null ? [{ mimeType: "text/html", headers: [], data: Buffer.from("<p>只有 HTML</p>").toString("base64url"), parts: [] }] : [part("text/plain", bodyText)],
  };
  return { id: "18f0a1b2c3d4e5f6", threadId: "18f0a1b2c3d4e5f6", internalDate: "1796968800000", payload, ...overrides };
}

describe("寄件人與公用信箱純函式（票 #220）", () => {
  it("公用信箱只記完整信箱，同網域的別人不是同一個客戶", () => {
    const expected = EMAIL_VECTOR["sender_expectations"] as { input: string; kind: string; key: string }[];
    expect(expected.length).toBeGreaterThan(3);
    for (const entry of expected) {
      const sender = senderKeyOf(entry.input);
      expect(sender?.key, entry.input).toBe(entry.key);
      expect(sender?.kind === "domain" ? "EMAIL_SENDER_KIND_DOMAIN" : "EMAIL_SENDER_KIND_MAILBOX").toBe(entry.kind);
    }
    expect(senderKeyOf("alice@gmail.com")?.key).toBe("alice@gmail.com");
    expect(senderKeyOf("bob@gmail.com")?.key).not.toBe(senderKeyOf("alice@gmail.com")?.key);
    expect(senderKeyOf("dave@qinghe.example")?.key).toBe("qinghe.example");
    expect(senderKeyOf("  Dave@QingHe.Example ")).toMatchObject({ kind: "domain", key: "qinghe.example" });
    expect(senderKeyOf("not-an-email")).toBeNull();
  });

  it("From 標頭解析只接受單一合法信箱，夾帶搜尋語法、缺寄件人都算讀不出", () => {
    expect(parseFromHeader('"Lin Manager" <Lin@QingHe.Example>')).toEqual({ name: "Lin Manager", email: "lin@qinghe.example" });
    expect(parseFromHeader("dave@qinghe.example")).toEqual({ name: "", email: "dave@qinghe.example" });
    for (const bad of ["", "dave@qinghe.example OR is:anywhere", "<dave@qinghe.example> is:anywhere", "dave@qinghe.example, eve@qinghe.example", "dave@"]) {
      expect(parseFromHeader(bad), bad).toBeNull();
    }
  });

  it("Gmail 搜尋只由正規化寄件人與數字時間組出，不夾帶原字串語法", () => {
    const sender = senderKeyOf("dave@qinghe.example");
    const mailbox = senderKeyOf("alice@gmail.com");
    if (sender === null || mailbox === null) throw new Error("測試寄件人應合法");
    expect(buildGmailQuery({ mode: "recent", afterEpochSeconds: 1796000000 })).toBe("in:inbox after:1796000000");
    const query = buildGmailQuery({ mode: "known", senders: [sender, mailbox], afterEpochSeconds: 1796000000 });
    expect(query).toBe("in:inbox after:1796000000 from:(@qinghe.example OR alice@gmail.com)");
    expect(query).not.toContain("OR is:");
    // 就算有人把壞字串塞進規則，查詢也不接受（回 null，不拼出一段可被改寫的語法）。
    expect(buildGmailQuery({ mode: "known", senders: [{ kind: "domain", key: "evil.example OR in:anywhere" }], afterEpochSeconds: 1796000000 })).toBeNull();
  });

  it("解析 Gmail 信件：只取純文字、原句上限 60 字、HTML 或壞編碼或怪日期只丟那一封", () => {
    const long = `${"甲".repeat(70)} 尾端特徵字串`;
    const parsed = parseGmailMessage(sampleMessage("Dave <dave@qinghe.example>", long));
    expect(parsed?.fromEmail).toBe("dave@qinghe.example");
    expect(parsed?.fromName).toBe("Dave");
    expect(parsed?.subject).toBe("五店擴點");
    expect(parsed?.excerpt).toBe("甲".repeat(60));
    expect(parsed?.excerpt).not.toContain("尾端特徵字串");
    expect(parsed?.receivedAtMs).toBe(1796968800000);
    expect(excerptOf("  多行\n\n 空白  ")).toBe("多行 空白");
    expect(parseGmailMessage(sampleMessage(null, "有正文"))).toBeNull();
    expect(parseGmailMessage(sampleMessage("dave@qinghe.example", null))).toBeNull();
    const badData = sampleMessage("dave@qinghe.example", "x");
    const htmlPart = badData.payload.parts[0];
    expect(parseGmailMessage({ ...badData, payload: { ...badData.payload, parts: [{ mimeType: "text/plain", headers: [{ name: "Content-Type", value: "text/plain; charset=no-such-charset" }], data: htmlPart?.data ?? "", parts: [] }] } })).toBeNull();
  });
});

// ---------------------------------------------------------------- HTTP 端點（假 Gmail）

const NOW_MS = Date.parse("2026-12-20T06:00:00Z");
const DAY_MS = 24 * 60 * 60 * 1000;
const GMAIL_BINDINGS = {
  GOOGLE_OAUTH_CLIENT_ID: "missy-test.apps.googleusercontent.com",
  GOOGLE_OAUTH_CLIENT_SECRET: "test-web-client-secret",
  GMAIL_TOKEN_ENCRYPTION_KEY: "test-gmail-token-encryption-key-not-real",
};
const READ_SCOPE = "https://www.googleapis.com/auth/gmail.readonly";
const OUTCOMES = EMAIL_VECTOR["outcomes"] as Record<string, string>;
const MODES = EMAIL_VECTOR["modes"] as Record<string, string>;
const STATUSES = EMAIL_VECTOR["statuses"] as Record<string, string>;
const LIMITS = EMAIL_VECTOR["limits"] as { recent_days: number; max_recent: number; excerpt_chars: number };

function clock(startMs: number): { now: () => number; set: (ms: number) => void } {
  let current = startMs;
  return { now: () => current, set: (ms) => { current = ms; } };
}

function b64url(text: string): string {
  const bytes = new TextEncoder().encode(text);
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");
}

interface FakeMessage {
  readonly id: string;
  readonly threadId: string;
  readonly receivedAtMs: number;
  readonly from: string;
  readonly subject: string;
  readonly text: string;
  readonly htmlOnly?: boolean;
  readonly badCharset?: boolean;
  readonly missingFrom?: boolean;
}

interface Mailbox {
  readonly subject: string;
  readonly email: string;
  readonly accessToken: string;
  readonly refreshToken: string;
  readonly code: string;
  readonly messages: FakeMessage[];
  failListStatus: number;
  failGetIds: Set<string>;
  refreshInvalid: boolean;
}

interface FakeRequest {
  readonly path: string;
  readonly query: string;
  readonly authorization: string | null;
}

interface FakeGmail {
  readonly fetch: typeof fetch;
  readonly requests: FakeRequest[];
  readonly addMailbox: (subject: string) => Mailbox;
  onGmailList: (() => Promise<void> | void) | null;
}

function fakeGmail(): FakeGmail {
  const requests: FakeRequest[] = [];
  const mailboxes: Mailbox[] = [];
  let counter = 0;
  const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });
  const byToken = (token: string | null) => mailboxes.find((mailbox) => token === `Bearer ${mailbox.accessToken}`) ?? null;
  const fromEmail = (raw: string): string => (/<([^>]+)>/.exec(raw)?.[1] ?? raw).trim().toLowerCase();
  const payloadOf = (message: FakeMessage) => {
    const headers = [
      ...(message.missingFrom ? [] : [{ name: "From", value: message.from }]),
      { name: "Subject", value: message.subject },
    ];
    if (message.htmlOnly === true) {
      return { mimeType: "multipart/alternative", headers, parts: [{ mimeType: "text/html", headers: [], body: { data: b64url("<p>只有 HTML</p>") } }] };
    }
    const contentType = message.badCharset === true ? "text/plain; charset=no-such-charset" : "text/plain; charset=utf-8";
    return {
      mimeType: "multipart/alternative",
      headers,
      parts: [{ mimeType: "text/plain", headers: [{ name: "Content-Type", value: contentType }], body: { data: b64url(message.text) } }],
    };
  };
  const fetchImpl = async (input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
    const url = new URL(typeof input === "string" ? input : input instanceof URL ? input.toString() : input.url);
    const headers = new Headers(init?.headers);
    requests.push({ path: url.pathname, query: url.search, authorization: headers.get("authorization") });
    if (url.pathname.endsWith("/token")) {
      const form = new URLSearchParams(typeof init?.body === "string" ? init.body : "");
      if (form.get("grant_type") === "authorization_code") {
        const code = form.get("code") ?? "";
        const mailbox = mailboxes.find((item) => item.code === code);
        if (mailbox === undefined) return json({ error: "invalid_grant" }, 400);
        return json({ access_token: mailbox.accessToken, refresh_token: mailbox.refreshToken, expires_in: 3600, scope: READ_SCOPE });
      }
      const mailbox = mailboxes.find((item) => item.refreshToken === form.get("refresh_token"));
      if (mailbox === undefined || mailbox.refreshInvalid) return json({ error: "invalid_grant" }, 400);
      return json({ access_token: mailbox.accessToken, expires_in: 3600 });
    }
    if (url.pathname.endsWith("/userinfo")) {
      const mailbox = byToken(headers.get("authorization"));
      if (mailbox === null) return json({ error: "unavailable" }, 401);
      return json({ sub: mailbox.subject, email: mailbox.email, email_verified: true });
    }
    if (url.pathname.endsWith("/revoke")) return json({}, 200);
    const messageMatch = /\/gmail\/v1\/users\/me\/messages\/([^/]+)$/.exec(url.pathname);
    const mailbox = byToken(headers.get("authorization"));
    if (mailbox === null) return json({ error: "unauthorized" }, 401);
    if (messageMatch !== null) {
      const id = decodeURIComponent(messageMatch[1] ?? "");
      if (mailbox.failGetIds.has(id)) return json({ error: "temporary" }, 503);
      const message = mailbox.messages.find((item) => item.id === id);
      if (message === undefined) return json({ error: "not_found" }, 404);
      return json({ id: message.id, threadId: message.threadId, internalDate: String(message.receivedAtMs), payload: payloadOf(message) });
    }
    if (url.pathname.endsWith("/messages")) {
      if (mailbox.failListStatus !== 0) return json({ error: "temporary" }, mailbox.failListStatus);
      const q = url.searchParams.get("q") ?? "";
      const after = /after:(\d+)/.exec(q)?.[1];
      const fromGroup = /from:\(([^)]+)\)/.exec(q)?.[1];
      const terms = fromGroup === undefined ? null : fromGroup.split(" OR ");
      const filtered = mailbox.messages
        .filter((message) => {
          if (after !== undefined && Math.floor(message.receivedAtMs / 1000) <= Number(after)) return false;
          if (terms === null) return true;
          const email = fromEmail(message.from);
          return terms.some((term) => (term.startsWith("@") ? email.endsWith(term) : email === term));
        })
        .sort((left, right) => right.receivedAtMs - left.receivedAtMs);
      const offset = Number(url.searchParams.get("pageToken")?.split(":")[1] ?? "0");
      const max = Number(url.searchParams.get("maxResults") ?? LIMITS.max_recent);
      const page = filtered.slice(offset, offset + max);
      const next = offset + page.length < filtered.length ? `offset:${offset + page.length}` : undefined;
      const hook = model.onGmailList;
      if (hook !== null) {
        model.onGmailList = null;
        await hook();
      }
      return json({ messages: page.map((message) => ({ id: message.id, threadId: message.threadId })), ...(next === undefined ? {} : { nextPageToken: next }) });
    }
    return json({ error: "unexpected" }, 404);
  };
  const model: FakeGmail = {
    fetch: fetchImpl as typeof fetch,
    requests,
    onGmailList: null,
    addMailbox(subject: string): Mailbox {
      counter += 1;
      const mailbox: Mailbox = {
        subject,
        email: "tom@qinghe.example",
        accessToken: `ya29.access_${counter}`,
        refreshToken: `1//refresh_${counter}`,
        code: `code_${counter}`,
        messages: [],
        failListStatus: 0,
        failGetIds: new Set(),
        refreshInvalid: false,
      };
      mailboxes.push(mailbox);
      return mailbox;
    },
  };
  return model;
}

function message(id: string, from: string, receivedAtMs: number, text = "本季先暫緩，下季再談", extra: Partial<FakeMessage> = {}): FakeMessage {
  return { id, threadId: id, receivedAtMs, from, subject: "五店擴點", text, ...extra };
}

let mailAccountCounter = 0;
async function connectAccount(
  app: ReturnType<typeof makeApp>,
  fake: FakeGmail,
  options: { readonly clientMutationId?: string; readonly ttlSeconds?: number } = {},
): Promise<{ mailbox: Mailbox; workspace: string; token: string }> {
  mailAccountCounter += 1;
  const workspace = await workspaceForGoogleAccount(`mail-reader-${mailAccountCounter}`);
  const mailbox = fake.addMailbox(`mail-reader-${mailAccountCounter}`);
  const token = await tokenFor(workspace, "device_record_phone", options.ttlSeconds ?? 3600);
  const connected = await emailCall(app, "POST", "/v1/gmail/connection", {
    token,
    json: { clientMutationId: options.clientMutationId ?? `cm_connect_${mailAccountCounter}`, serverAuthCode: mailbox.code },
  });
  expect(connected.status).toBe(200);
  return { mailbox, workspace, token };
}

function emailCall<T = Record<string, unknown>>(
  app: ReturnType<typeof makeApp>,
  method: string,
  path: string,
  options: CallOptions = {},
) {
  return call<T>(app, method, path, { ...options, bindings: { ...GMAIL_BINDINGS, ...(options.bindings ?? {}) } });
}

function emailRaw(app: ReturnType<typeof makeApp>, method: string, path: string, options: CallOptions = {}) {
  return callRaw(app, method, path, { ...options, bindings: { ...GMAIL_BINDINGS, ...(options.bindings ?? {}) } });
}

function readPath(dealId: string): string {
  return `/v1/deals/${dealId}/inbound-emails/reads`;
}

function confirmPath(dealId: string): string {
  return `/v1/deals/${dealId}/email-assignments`;
}

function assignBody(workspace: string, dealId: string, clientMutationId: string, baseRevision: string, messageId: string) {
  return {
    mutation: { workspace_id: workspace, client_mutation_id: clientMutationId, entity_id: dealId, base_revision: baseRevision },
    gmail_message_id: messageId,
  };
}

interface InboundEmailJson {
  inboundEmailId: string;
  gmailMessageId: string;
  fromEmail: string;
  fromName: string;
  subject: string;
  receivedAt: string;
  excerpt: string;
  senderKind: string;
  senderKey: string;
  status: string;
  dealId?: string;
  brandId?: string;
  candidates?: { dealId: string; brandId: string; dealShortName: string }[];
  revision: string;
  expiresAt?: string;
}

interface ReadJson {
  outcome: string;
  mode: string;
  emails?: InboundEmailJson[];
  recentEmails?: { gmailMessageId: string; fromEmail: string; subject: string; excerpt: string; senderKind: string; senderKey: string }[];
  hasMore?: boolean;
  skippedCount?: number;
  nextPageToken?: string;
}

interface AssignmentJson {
  outcome: string;
  receipt?: ReceiptJson;
  email?: InboundEmailJson;
}

async function firstTimeConfirm(
  app: ReturnType<typeof makeApp>,
  workspace: string,
  token: string,
  dealId: string,
  messageId: string,
  mutationId = `cm_first_${messageId}`,
  baseRevision = "1",
): Promise<AssignmentJson> {
  const confirmed = await emailCall<AssignmentJson>(app, "POST", confirmPath(dealId), {
    token,
    json: assignBody(workspace, dealId, mutationId, baseRevision, messageId),
  });
  expect(confirmed.status).toBe(200);
  return confirmed.body;
}

describe("讀取客戶來信並歸到案子（票 #220，HTTP＋假 Gmail）", () => {
  it("#220-1 已確認寄件人只讀新信並保存欄位；同封重讀與兩台手機同時讀只有一筆", async () => {
    const time = clock(NOW_MS);
    const fake = fakeGmail();
    const app = makeApp({ now: time.now, googleFetch: fake.fetch });
    const { mailbox, workspace, token } = await connectAccount(app, fake);
    const deal = await createDeal(app, token, workspace, "cm_mail_deal_1", "五店擴點");
    mailbox.messages.push(
      message("m001", "Alice <alice@qinghe.example>", NOW_MS - DAY_MS, "本季先暫緩，下季再談。第二行不進資料庫"),
      message("m002", "陌生人 <stranger@evil.example>", NOW_MS - DAY_MS),
    );
    const first = await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token });
    expect(first.status).toBe(200);
    expect(first.body.mode).toBe(MODES["first_time_list"]);
    expect((first.body.recentEmails ?? []).map((item) => item.gmailMessageId)).toEqual(["m001", "m002"]);
    const assigned = await firstTimeConfirm(app, workspace, token, deal.dealId, "m001");
    expect(assigned.receipt?.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(assigned.email).toMatchObject({
      gmailMessageId: "m001",
      fromEmail: "alice@qinghe.example",
      fromName: "Alice",
      subject: "五店擴點",
      senderKind: "EMAIL_SENDER_KIND_DOMAIN",
      senderKey: "qinghe.example",
      status: STATUSES["assigned"],
      dealId: deal.dealId,
      excerpt: "本季先暫緩，下季再談。第二行不進資料庫",
    });
    // 新增同網域新信與陌生人信：再讀只查已確認寄件人的網域，陌生人不保存。
    mailbox.messages.push(
      message("m003", "Bob <bob@qinghe.example>", NOW_MS, "新信內容"),
      message("m004", "陌生人 <stranger@evil.example>", NOW_MS, "不該被讀到"),
    );
    const requestsBefore = fake.requests.length;
    const second = await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token });
    expect(second.body.mode).toBe(MODES["new_mail"]);
    expect((second.body.emails ?? []).map((item) => item.gmailMessageId)).toEqual(["m003"]);
    const listRequests = fake.requests.slice(requestsBefore).filter((request) => request.path.endsWith("/messages"));
    expect(listRequests.length).toBe(1);
    expect(decodeURIComponent(listRequests[0]?.query ?? "")).toContain("from:(@qinghe.example)");
    expect(decodeURIComponent(listRequests[0]?.query ?? "")).not.toContain("evil.example");
    // 重讀同一封不再增加一筆。
    const reread = await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token });
    expect(reread.body.emails ?? []).toEqual([]);
    // 兩台手機同時讀到一封新信：只有一筆。
    mailbox.messages.push(message("m005", "Carol <carol@qinghe.example>", NOW_MS + 1000, "同時讀"));
    const [phoneA, phoneB] = await Promise.all([
      emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token }),
      emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token }),
    ]);
    expect([phoneA.status, phoneB.status]).toEqual([200, 200]);
    const tables = JSON.parse(await workspaceRows(workspace)) as Record<string, Record<string, unknown>[]>;
    expect((tables["inbound_email"] ?? []).filter((row) => row["gmail_message_id"] === "m005").length).toBe(1);
  });

  it("#220-2 品牌還沒有寄件人：清單不寫資料庫，確認才用信件識別碼重讀 Gmail 並記住寄件人", async () => {
    const fake = fakeGmail();
    const app = makeApp({ now: () => NOW_MS, googleFetch: fake.fetch });
    const { mailbox, workspace, token } = await connectAccount(app, fake);
    const deal = await createDeal(app, token, workspace, "cm_mail_deal_2", "五店擴點");
    mailbox.messages.push(
      message("m011", "Alice <alice@qinghe.example>", NOW_MS - DAY_MS, "先暫緩，週五再談"),
      message("m012", "Old <old@qinghe.example>", NOW_MS - 31 * DAY_MS, "超過 30 天不列"),
    );
    const before = await workspaceRows(workspace);
    const read = await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token });
    expect(read.status).toBe(200);
    expect(read.body.mode).toBe(MODES["first_time_list"]);
    expect((read.body.recentEmails ?? []).map((item) => item.gmailMessageId)).toEqual(["m011"]);
    expect((read.body.recentEmails ?? [])[0]?.excerpt).toBe("先暫緩，週五再談");
    expect(read.body.skippedCount ?? 0).toBe(0);
    expect(await workspaceRows(workspace), "首次清單只回畫面，雲端不留下任何一筆").toBe(before);
    const getsAfterList = fake.requests.filter((request) => /\/messages\/m011$/.test(request.path)).length;
    const confirmed = await emailCall<AssignmentJson>(app, "POST", confirmPath(deal.dealId), {
      token,
      // 手機多送的寄件人、主旨都不可信，雲端只認 gmail_message_id 並重讀。
      json: { ...assignBody(workspace, deal.dealId, "cm_confirm_m011", "1", "m011"), from_email: "spoof@evil.example", subject: "假主旨" },
    });
    expect(confirmed.status).toBe(200);
    expect(confirmed.body.outcome).toBe(OUTCOMES["ok"]);
    expect(confirmed.body.receipt?.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(confirmed.body.email).toMatchObject({
      gmailMessageId: "m011",
      fromEmail: "alice@qinghe.example",
      subject: "五店擴點",
      status: STATUSES["assigned"],
      dealId: deal.dealId,
    });
    const getsAfterConfirm = fake.requests.filter((request) => /\/messages\/m011$/.test(request.path)).length;
    expect(getsAfterConfirm, "確認時重新向 Gmail 讀那一封").toBe(getsAfterList + 1);
    const resend = await emailCall<AssignmentJson>(app, "POST", confirmPath(deal.dealId), {
      token,
      json: assignBody(workspace, deal.dealId, "cm_confirm_m011", "1", "m011"),
    });
    expect(resend.body).toEqual(confirmed.body);
    expect(fake.requests.filter((request) => /\/messages\/m011$/.test(request.path)).length).toBe(getsAfterConfirm);
    const emailRows = JSON.parse(await workspaceRows(workspace)) as Record<string, Record<string, unknown>[]>;
    expect((emailRows["inbound_email"] ?? []).filter((row) => row["gmail_message_id"] === "m011").length).toBe(1);
    await storageContains(workspace, "alice@qinghe.example");
    const list = await emailCall<{ pendingCount: number }>(app, "GET", "/v1/email-assignments", { token });
    expect(list.body.pendingCount ?? 0).toBe(0);
    // 已經記住寄件人：同網域新信走已知寄件人而不必再從清單選。
    mailbox.messages.push(message("m013", "Bob <bob@qinghe.example>", NOW_MS, "新信"));
    const readAgain = await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token });
    expect(readAgain.body.mode).toBe(MODES["new_mail"]);
    expect((readAgain.body.emails ?? []).map((item) => item.gmailMessageId)).toEqual(["m013"]);
  });

  it("首次近期清單可往前翻頁：每頁最多 20、前後頁不重複不漏信、最後頁沒有更多，亂改或跨帳號接續值 400", async () => {
    const fake = fakeGmail();
    const app = makeApp({ now: () => NOW_MS, googleFetch: fake.fetch });
    const { mailbox, workspace, token } = await connectAccount(app, fake);
    const deal = await createDeal(app, token, workspace, "cm_mail_pages", "五店擴點");
    for (let index = 1; index <= 45; index += 1) {
      const id = `pg${String(index).padStart(3, "0")}`;
      mailbox.messages.push(message(id, `Sender${index} <s${index}@qinghe.example>`, NOW_MS - index * 60_000, `第 ${index} 封`));
    }
    for (let index = 1; index <= 5; index += 1) {
      const id = `old${String(index).padStart(3, "0")}`;
      mailbox.messages.push(message(id, `Old${index} <old${index}@qinghe.example>`, NOW_MS - 31 * DAY_MS - index * 60_000, `超過 30 天 ${index}`));
    }
    const before = await workspaceRows(workspace);
    const page1 = await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token, json: {} });
    expect(page1.status).toBe(200);
    expect((page1.body.recentEmails ?? []).map((item) => item.gmailMessageId)).toEqual(
      Array.from({ length: 20 }, (_, index) => `pg${String(index + 1).padStart(3, "0")}`),
    );
    expect(page1.body.hasMore).toBe(true);
    expect(typeof page1.body.nextPageToken).toBe("string");
    expect(page1.body.nextPageToken?.length ?? 0).toBeGreaterThan(10);
    const token1 = page1.body.nextPageToken ?? "";
    expect(await workspaceRows(workspace), "第一頁不寫資料庫").toBe(before);

    const page2 = await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token, json: { nextPageToken: token1 } });
    expect(page2.status).toBe(200);
    expect((page2.body.recentEmails ?? []).map((item) => item.gmailMessageId)).toEqual(
      Array.from({ length: 20 }, (_, index) => `pg${String(index + 21).padStart(3, "0")}`),
    );
    expect(page2.body.hasMore).toBe(true);
    const token2 = page2.body.nextPageToken ?? "";
    expect(token2.length).toBeGreaterThan(10);
    expect(token2).not.toBe(token1);
    expect(await workspaceRows(workspace), "第二頁不寫資料庫").toBe(before);

    const page3 = await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token, json: { nextPageToken: token2 } });
    expect(page3.status).toBe(200);
    expect((page3.body.recentEmails ?? []).map((item) => item.gmailMessageId)).toEqual(
      Array.from({ length: 5 }, (_, index) => `pg${String(index + 41).padStart(3, "0")}`),
    );
    expect(page3.body.hasMore, "最後一頁明確回沒有更多").toBe(false);
    expect(page3.body.nextPageToken ?? "").toBe("");
    expect(await workspaceRows(workspace), "最後一頁也不寫資料庫").toBe(before);
    const allIds = [...(page1.body.recentEmails ?? []), ...(page2.body.recentEmails ?? []), ...(page3.body.recentEmails ?? [])].map(
      (item) => item.gmailMessageId,
    );
    expect(new Set(allIds).size).toBe(45);
    expect(allIds.some((id) => id.startsWith("old"))).toBe(false);
    const cutoff = String(Math.floor((NOW_MS - LIMITS.recent_days * DAY_MS) / 1000));
    const listQueries = fake.requests
      .filter((request) => request.path.endsWith("/messages"))
      .map((request) => decodeURIComponent(request.query));
    expect(listQueries.length).toBe(3);
    expect(listQueries.every((query) => query.includes(`after:${cutoff}`))).toBe(true);
    expect(listQueries[0]).not.toContain("pageToken=");
    expect(listQueries[1]).toContain("pageToken=");
    expect(listQueries[2]).toContain("pageToken=");

    const tampered = await emailCall<{ error: { code: string; message: string } }>(app, "POST", readPath(deal.dealId), {
      token,
      json: { nextPageToken: `${token1}x` },
    });
    expect(tampered.status).toBe(400);
    expect(tampered.body.error.code).toBe("bad_request");
    expect(tampered.body.error.message).toContain("接續值");
    const malformed = await emailCall<{ error: { code: string } }>(app, "POST", readPath(deal.dealId), {
      token,
      json: { nextPageToken: "not-a-token" },
    });
    expect(malformed.status).toBe(400);
    expect(malformed.body.error.code).toBe("bad_request");

    // 別的帳號的接續值（簽章有效但 workspace 不同）不能拿來讀這個帳號的信。
    const other = await connectAccount(app, fake);
    const otherDeal = await createDeal(app, other.token, other.workspace, "cm_mail_pages_other", "五店擴點");
    for (let index = 1; index <= 21; index += 1) {
      other.mailbox.messages.push(message(`ot${index}`, `Other${index} <o${index}@acme.example>`, NOW_MS - index * 1000, `別人的信 ${index}`));
    }
    const otherPage = await emailCall<ReadJson>(app, "POST", readPath(otherDeal.dealId), { token: other.token, json: {} });
    expect(otherPage.body.hasMore).toBe(true);
    const crossAccount = await emailCall<{ error: { code: string; message: string } }>(app, "POST", readPath(deal.dealId), {
      token,
      json: { nextPageToken: otherPage.body.nextPageToken },
    });
    expect(crossAccount.status).toBe(400);
    expect(crossAccount.body.error.code).toBe("bad_request");
    expect(crossAccount.body.error.message).toContain("接續值");
  });

  it("#220-3 公用信箱只記完整信箱：同網域的別人不算同一個客戶", async () => {
    const fake = fakeGmail();
    const app = makeApp({ now: () => NOW_MS, googleFetch: fake.fetch });
    const { mailbox, workspace, token } = await connectAccount(app, fake);
    const deal = await createDeal(app, token, workspace, "cm_mail_deal_3", "五店擴點");
    mailbox.messages.push(message("m021", "Alice <alice@gmail.com>", NOW_MS - DAY_MS, "個人信"));
    const confirmed = await firstTimeConfirm(app, workspace, token, deal.dealId, "m021");
    expect(confirmed.email).toMatchObject({
      senderKind: "EMAIL_SENDER_KIND_MAILBOX",
      senderKey: "alice@gmail.com",
    });
    mailbox.messages.push(
      message("m022", "Bob <bob@gmail.com>", NOW_MS, "別人的 Gmail"),
      message("m023", "Alice <alice@gmail.com>", NOW_MS + 1000, "同一個信箱的新信"),
    );
    const before = fake.requests.length;
    const read = await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token });
    expect((read.body.emails ?? []).map((item) => item.gmailMessageId)).toEqual(["m023"]);
    const list = fake.requests.slice(before).find((request) => request.path.endsWith("/messages"));
    expect(decodeURIComponent(list?.query ?? "")).toContain("from:(alice@gmail.com)");
    expect(decodeURIComponent(list?.query ?? "")).not.toContain("bob@gmail.com");
    expect(await storageContains(workspace, "別人的 Gmail")).toBe(false);
  });

  it("#220-4 同網域對到多個品牌或案子：保存待歸案並回候選，確認前案子的事實與待辦逐位元不變", async () => {
    const fake = fakeGmail();
    const app = makeApp({ now: () => NOW_MS, googleFetch: fake.fetch });
    const { mailbox, workspace, token } = await connectAccount(app, fake);
    const dealA1 = await createDeal(app, token, workspace, "cm_mail_deal_4a", "五店擴點", BRAND_QINGHE);
    const dealA2 = await createDeal(app, token, workspace, "cm_mail_deal_4b", "官網改版", BRAND_QINGHE);
    const dealB = await createDeal(app, token, workspace, "cm_mail_deal_4c", "品牌合作", "brand_shanwu");
    mailbox.messages.push(
      message("m031", "Alice <alice@qinghe.example>", NOW_MS - 2 * DAY_MS, "先給晴禾"),
      message("m032", "Bob <bob@qinghe.example>", NOW_MS - DAY_MS, "也給山霧"),
    );
    await firstTimeConfirm(app, workspace, token, dealA1.dealId, "m031");
    await firstTimeConfirm(app, workspace, token, dealB.dealId, "m032");
    mailbox.messages.push(message("m033", "Carol <carol@qinghe.example>", NOW_MS, "同網域新信"));
    const snapshotsBefore = await Promise.all(
      [dealA1, dealA2, dealB].map((deal) => emailCall(app, "GET", `/v1/deals/${deal.dealId}`, { token })),
    );
    const read = await emailCall<ReadJson>(app, "POST", readPath(dealA1.dealId), { token });
    expect(read.status).toBe(200);
    const pending = (read.body.emails ?? []).find((item) => item.gmailMessageId === "m033");
    expect(pending?.status).toBe(STATUSES["pending_assignment"]);
    expect(pending?.dealId ?? "").toBe("");
    expect(pending?.candidates?.map((candidate) => candidate.dealId).sort()).toEqual(
      [dealA1.dealId, dealA2.dealId, dealB.dealId].sort(),
    );
    const snapshotsAfter = await Promise.all(
      [dealA1, dealA2, dealB].map((deal) => emailCall(app, "GET", `/v1/deals/${deal.dealId}`, { token })),
    );
    expect(snapshotsAfter.map((item) => item.body)).toEqual(snapshotsBefore.map((item) => item.body));
    const pendingList = await emailCall<{ pendingCount: number; emails: InboundEmailJson[] }>(app, "GET", "/v1/email-assignments", {
      token,
    });
    expect(pendingList.body.pendingCount).toBe(1);
    expect(pendingList.body.emails[0]?.gmailMessageId).toBe("m033");
    expect(pendingList.body.emails[0]?.candidates?.length).toBe(3);
  });

  it("#220-5 確認歸案重送回同一張回執；案子已變動或已歸過回衝突不覆蓋", async () => {
    const fake = fakeGmail();
    const app = makeApp({ now: () => NOW_MS, googleFetch: fake.fetch });
    const { mailbox, workspace, token } = await connectAccount(app, fake);
    const deal1 = await createDeal(app, token, workspace, "cm_mail_deal_5a", "五店擴點");
    const deal2 = await createDeal(app, token, workspace, "cm_mail_deal_5b", "官網改版");
    mailbox.messages.push(message("m041", "Alice <alice@qinghe.example>", NOW_MS - DAY_MS, "第一封"));
    await firstTimeConfirm(app, workspace, token, deal1.dealId, "m041");
    mailbox.messages.push(message("m042", "Bob <bob@qinghe.example>", NOW_MS, "第二封"));
    const read = await emailCall<ReadJson>(app, "POST", readPath(deal1.dealId), { token });
    expect((read.body.emails ?? [])[0]?.status).toBe(STATUSES["pending_assignment"]);
    // 案子改名（revision 1 → 2）後才確認：用舊版回 CONFLICT，不覆蓋。
    const renamed = await emailCall(app, "POST", `/v1/deals/${deal1.dealId}/renames`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_mail_rename_5", entity_id: deal1.dealId, base_revision: "1" },
        short_name: "五店擴點（更新）",
      },
    });
    expect(renamed.status).toBe(200);
    const staleBody = assignBody(workspace, deal1.dealId, "cm_confirm_5_stale", "1", "m042");
    const stale = await emailCall<AssignmentJson>(app, "POST", confirmPath(deal1.dealId), { token, json: staleBody });
    expect(stale.status).toBe(200);
    expect(stale.body.receipt?.status).toBe("RECEIPT_STATUS_CONFLICT");
    const pendingAfterStale = await emailCall<{ pendingCount: number }>(app, "GET", "/v1/email-assignments", { token });
    expect(pendingAfterStale.body.pendingCount ?? 0).toBe(1);
    // 用新版確認成功；同一張回執重送不重複生效。
    const goodBody = assignBody(workspace, deal1.dealId, "cm_confirm_5_ok", "2", "m042");
    const applied = await emailCall<AssignmentJson>(app, "POST", confirmPath(deal1.dealId), { token, json: goodBody });
    expect(applied.body.receipt?.status).toBe("RECEIPT_STATUS_APPLIED");
    expect(applied.body.email).toMatchObject({ status: STATUSES["assigned"], dealId: deal1.dealId });
    const replay = await emailCall<AssignmentJson>(app, "POST", confirmPath(deal1.dealId), { token, json: goodBody });
    expect(replay.body).toEqual(applied.body);
    // 同一個回執 id 換去另一個案子重用要 409。
    const wrongEntity = await emailCall<{ error: { code: string } }>(app, "POST", confirmPath(deal2.dealId), {
      token,
      json: { ...goodBody, mutation: { ...goodBody.mutation, entity_id: deal2.dealId } },
    });
    expect(wrongEntity.status).toBe(409);
    // 已歸過的信再用新 id 確認：回衝突，不改到另一個案子。
    const alreadyAssigned = await emailCall<AssignmentJson>(app, "POST", confirmPath(deal2.dealId), {
      token,
      json: assignBody(workspace, deal2.dealId, "cm_confirm_5_other", "1", "m042"),
    });
    expect(alreadyAssigned.body.receipt?.status).toBe("RECEIPT_STATUS_CONFLICT");
    const list = await emailCall<{ emails?: InboundEmailJson[]; pendingCount?: number }>(app, "GET", "/v1/email-assignments", {
      token,
    });
    expect(list.body.pendingCount ?? 0).toBe(0);
    expect(list.body.emails ?? []).toEqual([]);
  });

  it("#220-6a Gmail 未連接與過期各回得分得開，且不寫任何一筆", async () => {
    const fake = fakeGmail();
    const time = clock(NOW_MS);
    const app = makeApp({ now: time.now, googleFetch: fake.fetch });
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace, "device_record_phone", 10 * 365 * 24 * 3600);
    const deal = await createDeal(app, token, workspace, "cm_mail_deal_6a", "五店擴點");
    const notConnected = await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token });
    expect(notConnected.status).toBe(200);
    expect(notConnected.body.outcome).toBe(OUTCOMES["not_connected"]);
    expect(notConnected.body.mode).toBe(MODES["first_time_list"]);
    const connected = await connectAccount(app, fake, { ttlSeconds: 10 * 365 * 24 * 3600 });
    const deal2 = await createDeal(app, connected.token, connected.workspace, "cm_mail_deal_6a2", "五店擴點");
    connected.mailbox.refreshInvalid = true;
    time.set(NOW_MS + 2 * 3600_000);
    const expired = await emailCall<ReadJson>(app, "POST", readPath(deal2.dealId), { token: connected.token });
    expect(expired.status).toBe(200);
    expect(expired.body.outcome).toBe(OUTCOMES["expired"]);
    const connection = await emailCall<{ state: string }>(app, "GET", "/v1/gmail/connection", { token: connected.token });
    expect(connection.body.state).toBe("GMAIL_CONNECTION_STATE_EXPIRED");
  });

  it("#220-6b 逾時或讀到一半失敗：已處理的先存、回還有更多，沒讀到的下次讀得到又不重複", async () => {
    const fake = fakeGmail();
    const app = makeApp({ now: () => NOW_MS, googleFetch: fake.fetch });
    const { mailbox, workspace, token } = await connectAccount(app, fake);
    const deal = await createDeal(app, token, workspace, "cm_mail_deal_6b", "五店擴點");
    mailbox.messages.push(message("m051", "Alice <alice@qinghe.example>", NOW_MS - DAY_MS, "先確認"));
    await firstTimeConfirm(app, workspace, token, deal.dealId, "m051");
    mailbox.messages.push(
      message("m052", "Bob <bob@qinghe.example>", NOW_MS - 2000, "較早的信"),
      message("m053", "Carol <carol@qinghe.example>", NOW_MS - 1000, "較新的信"),
    );
    mailbox.failGetIds.add("m052");
    const partial = await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token });
    expect(partial.status).toBe(200);
    expect(partial.body.outcome).toBe(OUTCOMES["upstream_unavailable"]);
    expect(partial.body.hasMore ?? false).toBe(true);
    expect((partial.body.emails ?? []).map((item) => item.gmailMessageId)).toEqual(["m053"]);
    expect(await storageContains(workspace, "m052")).toBe(false);
    expect(await storageContains(workspace, "m053")).toBe(true);
    mailbox.failGetIds.clear();
    const resumed = await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token });
    expect(resumed.body.outcome).toBe(OUTCOMES["ok"]);
    expect((resumed.body.emails ?? []).map((item) => item.gmailMessageId)).toEqual(["m052"]);
    expect(resumed.body.hasMore ?? false).toBe(false);
    const rows = JSON.parse(await workspaceRows(workspace)) as Record<string, Record<string, unknown>[]>;
    expect((rows["inbound_email"] ?? []).filter((row) => row["gmail_message_id"] === "m053").length).toBe(1);
    // Gmail list 整段失敗：分得開的上游結果，不寫進度。
    mailbox.failListStatus = 503;
    mailbox.messages.push(message("m054", "Dave <dave@qinghe.example>", NOW_MS + 1000, "list 失敗後才讀"));
    const listFailed = await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token });
    expect(listFailed.body.outcome).toBe(OUTCOMES["upstream_unavailable"]);
    expect(listFailed.body.hasMore ?? false).toBe(true);
    mailbox.failListStatus = 0;
    const recovered = await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token });
    expect((recovered.body.emails ?? []).map((item) => item.gmailMessageId)).toEqual(["m054"]);
    expect(recovered.body.hasMore ?? false).toBe(false);
  });

  it("#220-6c 超過單次上限：回還有更多，分批讀完不重複也不跳過", async () => {
    const fake = fakeGmail();
    const app = makeApp({ now: () => NOW_MS, googleFetch: fake.fetch });
    const { mailbox, workspace, token } = await connectAccount(app, fake);
    const deal = await createDeal(app, token, workspace, "cm_mail_deal_6c", "五店擴點");
    mailbox.messages.push(message("m060", "Alice <alice@qinghe.example>", NOW_MS - 40 * DAY_MS, "很久以前"));
    // 先建立已確認寄件人（用清單選一封近期的之外的做法：先放一封近期並確認）。
    mailbox.messages[0] = message("m060", "Alice <alice@qinghe.example>", NOW_MS - DAY_MS, "建立寄件人");
    await firstTimeConfirm(app, workspace, token, deal.dealId, "m060");
    mailbox.messages.length = 0;
    for (let index = 1; index <= 25; index += 1) {
      mailbox.messages.push(message(`m1${String(index).padStart(2, "0")}`, `Sender${index} <s${index}@qinghe.example>`, NOW_MS + index * 1000, `第 ${index} 封`));
    }
    const first = await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token });
    expect((first.body.emails ?? []).length).toBe(LIMITS.max_recent);
    expect(first.body.hasMore ?? false).toBe(true);
    const second = await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token });
    expect((second.body.emails ?? []).length).toBe(25 - LIMITS.max_recent);
    expect(second.body.hasMore ?? false).toBe(false);
    expect((second.body.emails ?? []).every((item) => item.gmailMessageId !== "m060")).toBe(true);
  });

  it("#220-7 全文不進資料庫、日誌或錯誤回應；30 天到期與中斷 Gmail 清掉未處理、寄件人保留", async () => {
    const time = clock(NOW_MS);
    const fake = fakeGmail();
    const logs: string[] = [];
    const spy = vi.spyOn(console, "log").mockImplementation((line: unknown) => {
      logs.push(String(line));
    });
    try {
      const app = makeApp({ now: time.now, googleFetch: fake.fetch });
      const { mailbox, workspace, token } = await connectAccount(app, fake, { ttlSeconds: 10 * 365 * 24 * 3600 });
      const deal1 = await createDeal(app, token, workspace, "cm_mail_deal_7a", "五店擴點");
      const deal2 = await createDeal(app, token, workspace, "cm_mail_deal_7b", "官網改版");
      const sentinel = "SENTINEL_NEVER_STORED_OR_LOGGED_9f3a";
      const longBody = `${"字".repeat(80)} ${sentinel}`;
      mailbox.messages.push(message("m071", "Alice <alice@qinghe.example>", NOW_MS - DAY_MS, longBody));
      const list = await emailRaw(app, "POST", readPath(deal1.dealId), { token });
      expect(list.text).toContain("m071");
      expect(list.text).not.toContain(sentinel);
      const read = await emailCall<ReadJson>(app, "POST", readPath(deal1.dealId), { token });
      expect((read.body.recentEmails ?? [])[0]?.excerpt.length).toBeLessThanOrEqual(LIMITS.excerpt_chars);
      await firstTimeConfirm(app, workspace, token, deal1.dealId, "m071");
      expect(await storageContains(workspace, sentinel)).toBe(false);
      // 讀到同網域多候選 → 待歸案，之後過 30 天自動清掉。
      mailbox.messages.push(message("m072", "Bob <bob@qinghe.example>", NOW_MS, longBody));
      const pending = await emailCall<ReadJson>(app, "POST", readPath(deal1.dealId), { token });
      expect((pending.body.emails ?? [])[0]?.status).toBe(STATUSES["pending_assignment"]);
      expect((await emailCall<{ pendingCount?: number }>(app, "GET", "/v1/email-assignments", { token })).body.pendingCount ?? 0).toBe(1);
      time.set(NOW_MS + LIMITS.recent_days * DAY_MS + DAY_MS);
      expect((await emailCall<{ pendingCount?: number }>(app, "GET", "/v1/email-assignments", { token })).body.pendingCount ?? 0).toBe(0);
      expect(await storageContains(workspace, "m072")).toBe(false);
      // 中斷 Gmail：另一封待歸案信立即清掉，已確認寄件人保留。
      time.set(NOW_MS);
      mailbox.messages.push(message("m073", "Carol <carol@qinghe.example>", NOW_MS + 1000, "待歸案後中斷"));
      await emailCall<ReadJson>(app, "POST", readPath(deal1.dealId), { token });
      const beforeDisconnect = await emailCall<{ pendingCount?: number }>(app, "GET", "/v1/email-assignments", { token });
      expect(beforeDisconnect.body.pendingCount ?? 0).toBe(2);
      const disconnected = await emailCall(app, "DELETE", "/v1/gmail/connection", { token });
      expect(disconnected.status).toBe(200);
      expect(await storageContains(workspace, "m073")).toBe(false);
      const afterDisconnect = await emailCall<{ pendingCount?: number }>(app, "GET", "/v1/email-assignments", { token });
      expect(afterDisconnect.body.pendingCount ?? 0).toBe(0);
      // 已確認寄件人保留：未連接時仍知道這個品牌走「已知寄件人」而不是首次清單。
      const readAfterDisconnect = await emailCall<ReadJson>(app, "POST", readPath(deal1.dealId), { token });
      expect(readAfterDisconnect.body.outcome).toBe(OUTCOMES["not_connected"]);
      expect(readAfterDisconnect.body.mode).toBe(MODES["new_mail"]);
      // 錯誤回應也不含全文或 sentinel。
      const badConfirm = await emailRaw(app, "POST", confirmPath(deal1.dealId), {
        token,
        json: { mutation: { workspace_id: workspace, client_mutation_id: "cm_bad", entity_id: deal1.dealId, base_revision: "1" }, gmail_message_id: "bad id" },
      });
      expect(badConfirm.status).toBe(400);
      expect(badConfirm.text).not.toContain(sentinel);
      expect(logs.join("\n")).not.toContain(sentinel);
      expect(logs.join("\n")).not.toContain("m071");
      expect(logs.join("\n")).not.toContain("alice@qinghe.example");
      expect(deal2.dealId.length).toBeGreaterThan(0);
    } finally {
      spy.mockRestore();
    }
  });

  it("#220-8 這張完全不呼叫模型：注入會爆炸的 LLM，整段流程照跑且零 token", async () => {
    const fake = fakeGmail();
    let modelCalls = 0;
    const failLlm = () => {
      modelCalls += 1;
      throw new Error("這張不該呼叫模型");
    };
    const app = makeApp({
      now: () => NOW_MS,
      googleFetch: fake.fetch,
      providers: createFakeProviders({ llm: { draft: failLlm, rewrite: failLlm, todoReply: failLlm } }),
    });
    const beforeQuota = await quotaUsage();
    const { mailbox, workspace, token } = await connectAccount(app, fake);
    const deal = await createDeal(app, token, workspace, "cm_mail_deal_8", "五店擴點");
    mailbox.messages.push(message("m081", "Alice <alice@qinghe.example>", NOW_MS - DAY_MS, "不叫模型"));
    const read = await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token });
    expect(read.body.mode).toBe(MODES["first_time_list"]);
    const confirmed = await firstTimeConfirm(app, workspace, token, deal.dealId, "m081");
    expect(confirmed.receipt?.status).toBe("RECEIPT_STATUS_APPLIED");
    mailbox.messages.push(message("m082", "Bob <bob@qinghe.example>", NOW_MS, "第二封"));
    expect((await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token })).status).toBe(200);
    expect((await emailCall(app, "GET", "/v1/email-assignments", { token })).status).toBe(200);
    expect(modelCalls).toBe(0);
    expect(await quotaUsage()).toEqual(beforeQuota);
  });

  it("缺寄件人、只有 HTML、怪編碼只影響那一封，其他信照常讀到", async () => {
    const fake = fakeGmail();
    const app = makeApp({ now: () => NOW_MS, googleFetch: fake.fetch });
    const { mailbox, workspace, token } = await connectAccount(app, fake);
    const deal = await createDeal(app, token, workspace, "cm_mail_deal_bad", "五店擴點");
    mailbox.messages.push(
      message("m091", "好信 <good@qinghe.example>", NOW_MS - 3000, "正常內容"),
      message("m092", "no-from@qinghe.example", NOW_MS - 2000, "缺寄件人", { missingFrom: true }),
      message("m093", "html@qinghe.example", NOW_MS - 1000, "", { htmlOnly: true }),
      message("m094", "bad@qinghe.example", NOW_MS, "壞編碼", { badCharset: true }),
    );
    const read = await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token });
    expect(read.status).toBe(200);
    expect(read.body.outcome).toBe(OUTCOMES["ok"]);
    expect((read.body.recentEmails ?? []).map((item) => item.gmailMessageId)).toEqual(["m091"]);
    expect(read.body.skippedCount ?? 0).toBe(3);
    const confirmed = await firstTimeConfirm(app, workspace, token, deal.dealId, "m091");
    expect(confirmed.email?.gmailMessageId).toBe("m091");
    mailbox.messages.push(
      message("m095", "好信二 <good2@qinghe.example>", NOW_MS + 1000, "第二封正常信"),
      message("m096", "html2@qinghe.example", NOW_MS + 2000, "", { htmlOnly: true }),
      message("m097", "bad2@qinghe.example", NOW_MS + 3000, "壞編碼", { badCharset: true }),
    );
    const known = await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token });
    expect((known.body.emails ?? []).map((item) => item.gmailMessageId)).toEqual(["m095"]);
    expect(known.body.skippedCount ?? 0).toBe(5);
  });

  it("讀信途中 Gmail 被中斷或重新連接（版本換掉）不再寫入任何一筆", async () => {
    const fake = fakeGmail();
    const app = makeApp({ now: () => NOW_MS, googleFetch: fake.fetch });
    const { mailbox, workspace, token } = await connectAccount(app, fake);
    const deal = await createDeal(app, token, workspace, "cm_mail_deal_stale", "五店擴點");
    mailbox.messages.push(message("m121", "Alice <alice@qinghe.example>", NOW_MS - DAY_MS, "先建立寄件人"));
    await firstTimeConfirm(app, workspace, token, deal.dealId, "m121");
    mailbox.messages.push(message("m122", "Bob <bob@qinghe.example>", NOW_MS, "中斷中讀到"));
    fake.onGmailList = async () => {
      const disconnected = await emailCall(app, "DELETE", "/v1/gmail/connection", { token });
      expect(disconnected.status).toBe(200);
    };
    const interrupted = await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token });
    expect(interrupted.body.outcome).toBe(OUTCOMES["stale_connection"]);
    expect(interrupted.body.emails ?? []).toEqual([]);
    expect(await storageContains(workspace, "m122")).toBe(false);
    // 重新連接（新版本）：舊請求回來也不得寫入。
    const reconnected = await emailCall(app, "POST", "/v1/gmail/connection", {
      token,
      json: { clientMutationId: "cm_reconnect_stale", serverAuthCode: mailbox.code },
    });
    expect(reconnected.status).toBe(200);
    fake.onGmailList = async () => {
      const again = await emailCall(app, "POST", "/v1/gmail/connection", {
        token,
        json: { clientMutationId: "cm_reconnect_mid_read", serverAuthCode: mailbox.code },
      });
      expect(again.status).toBe(200);
    };
    const switched = await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token });
    expect(switched.body.outcome).toBe(OUTCOMES["stale_connection"]);
    expect(await storageContains(workspace, "m122")).toBe(false);
  });

  it("搜尋條件不被寄件人字串夾帶語法改寫；確認帶假寄件人也不被採用", async () => {
    const fake = fakeGmail();
    const app = makeApp({ now: () => NOW_MS, googleFetch: fake.fetch });
    const { mailbox, workspace, token } = await connectAccount(app, fake);
    const deal = await createDeal(app, token, workspace, "cm_mail_deal_inj", "五店擴點");
    mailbox.messages.push(
      message("m101", '"Lin OR in:anywhere" <lin@qinghe.example>', NOW_MS - 2000, "合法寄件人顯示名稱夾字"),
      message("m102", "evil@evil.example OR is:anywhere", NOW_MS - 1000, "寄件人帶語法"),
    );
    const read = await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token });
    expect((read.body.recentEmails ?? []).map((item) => item.gmailMessageId)).toEqual(["m101"]);
    expect(read.body.skippedCount ?? 0).toBe(1);
    await firstTimeConfirm(app, workspace, token, deal.dealId, "m101");
    mailbox.messages.push(message("m103", "New <new@qinghe.example>", NOW_MS, "新信"));
    const before = fake.requests.length;
    await emailCall<ReadJson>(app, "POST", readPath(deal.dealId), { token });
    const list = fake.requests.slice(before).find((request) => request.path.endsWith("/messages"));
    const query = decodeURIComponent(list?.query ?? "");
    expect(query).toContain("from:(@qinghe.example)");
    expect(query).not.toContain("in:anywhere");
    expect(query).not.toContain("is:anywhere");
  });

  it("不同帳號讀不到彼此的信與寄件人，也不能替對方歸案", async () => {
    const fake = fakeGmail();
    const app = makeApp({ now: () => NOW_MS, googleFetch: fake.fetch });
    const owner = await connectAccount(app, fake);
    const other = await connectAccount(app, fake);
    const ownerDeal = await createDeal(app, owner.token, owner.workspace, "cm_mail_owner_deal", "五店擴點");
    const otherDeal = await createDeal(app, other.token, other.workspace, "cm_mail_other_deal", "五店擴點");
    owner.mailbox.messages.push(message("m111", "Alice <alice@qinghe.example>", NOW_MS - 1000, "甲的信"));
    other.mailbox.messages.push(message("m112", "Bob <bob@qinghe.example>", NOW_MS - 1000, "乙的信"));
    await firstTimeConfirm(app, owner.workspace, owner.token, ownerDeal.dealId, "m111");
    await firstTimeConfirm(app, other.workspace, other.token, otherDeal.dealId, "m112");
    owner.mailbox.messages.push(message("m113", "Carol <carol@qinghe.example>", NOW_MS, "只有甲有"));
    await emailCall<ReadJson>(app, "POST", readPath(ownerDeal.dealId), { token: owner.token });
    const otherPending = await emailCall<{ emails?: InboundEmailJson[]; pendingCount?: number }>(app, "GET", "/v1/email-assignments", {
      token: other.token,
    });
    expect(otherPending.body.pendingCount ?? 0).toBe(0);
    expect(otherPending.body.emails ?? []).toEqual([]);
    const otherRead = await emailCall<ReadJson>(app, "POST", readPath(otherDeal.dealId), { token: other.token });
    expect((otherRead.body.emails ?? []).map((item) => item.gmailMessageId)).toEqual([]);
    const crossConfirm = await emailCall(app, "POST", confirmPath(ownerDeal.dealId), {
      token: other.token,
      json: assignBody(other.workspace, ownerDeal.dealId, "cm_cross_mail", "1", "m113"),
    });
    expect(crossConfirm.status).toBe(404);
    expect(await storageContains(other.workspace, "m113")).toBe(false);
  });
});
