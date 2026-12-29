/**
 * 票 #433 的假 Gmail：照 Gmail API 的回應形狀（messages.list／messages.get format=full）與
 * Google 的 token 端點。信全部是虛構的，不打真的 Google。
 */
import { env, runDurableObjectAlarm, runInDurableObject } from "cloudflare:test";
import { vi } from "vitest";

import { workspaceForGoogleAccount } from "../src/google";
import type { RawMailFollowUp } from "../src/mailJudgement";
import type { SqlExecutor } from "../src/migrations";
import { at } from "./morning-brief-support";
import { call, createDeal, makeApp, tokenFor, type BrandJson } from "./support";

export const GMAIL_BINDINGS = {
  GOOGLE_OAUTH_CLIENT_ID: "missy-test.apps.googleusercontent.com",
  GOOGLE_OAUTH_CLIENT_SECRET: "test-web-client-secret",
  GMAIL_TOKEN_ENCRYPTION_KEY: "test-gmail-token-encryption-key-not-real",
} as const;

export interface FakeMail {
  readonly id: string;
  readonly threadId?: string;
  /** 收件時間（台北）。 */
  readonly at: string;
  readonly from: string;
  readonly subject?: string;
  readonly text?: string;
  readonly labels?: readonly string[];
  readonly headers?: Readonly<Record<string, string>>;
  /** 要自己拼 MIME 結構時用；給了就不看 `text`。 */
  readonly payload?: Record<string, unknown>;
}

export const base64Url = (value: string, padded = false): string => {
  const bytes = new TextEncoder().encode(value);
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  const encoded = btoa(binary).replaceAll("+", "-").replaceAll("/", "_");
  return padded ? encoded : encoded.replace(/=+$/, "");
};

export const textPart = (mimeType: string, value: string, extra: Record<string, unknown> = {}) => ({
  mimeType,
  filename: "",
  headers: [{ name: "Content-Type", value: `${mimeType}; charset="UTF-8"` }],
  body: { size: value.length, data: base64Url(value) },
  ...extra,
});

function wire(mail: FakeMail): Record<string, unknown> {
  const payload = mail.payload ?? textPart("text/plain", mail.text ?? "");
  const headers = [
    { name: "From", value: mail.from },
    { name: "Subject", value: mail.subject ?? "" },
    ...Object.entries(mail.headers ?? {}).map(([name, value]) => ({ name, value })),
    ...((payload["headers"] as { name: string; value: string }[] | undefined) ?? []),
  ];
  return {
    id: mail.id,
    threadId: mail.threadId ?? `t_${mail.id}`,
    labelIds: mail.labels ?? ["INBOX", "UNREAD"],
    internalDate: String(at(mail.at)),
    snippet: (mail.text ?? "").slice(0, 100),
    payload: { ...payload, headers },
  };
}

export interface FakeJudgeReply {
  readonly isCustomer: boolean;
  readonly brandId: string | null;
  readonly waitingForReply: boolean;
  readonly summary: string;
  readonly followUp?: {
    readonly decision: string;
    readonly dueDate?: string;
    readonly nextStep?: string;
    readonly basis?: string;
    readonly sources?: readonly { readonly kind: string; readonly id: string; readonly revision: number }[];
  } | null;
}

export interface FakeGmail {
  mails: FakeMail[];
  /** 每一次打 Gmail 的 `路徑?查詢`。 */
  readonly requests: string[];
  /** 每一次打 OpenKodo 判斷信件的使用者訊息。 */
  readonly judgeCalls: string[];
  /** 每一次打 OpenKodo 重新判斷跟進的使用者訊息。 */
  readonly followUpCalls: string[];
  refreshes: number;
  /** 回 `invalid_grant`＝使用者在 Google 那邊撤銷了授權。 */
  revokedByUser: boolean;
  /** 一次性插隊：回 Response 就用它取代正常回應；回 null 走預設。 */
  intercept: ((url: URL) => Response | Promise<Response | null> | null) | null;
  /** 自訂模型判斷結果；回 null＝模擬模型 500。 */
  judge: (userMessage: string) => FakeJudgeReply | null | Promise<FakeJudgeReply | null>;
  /** 自訂跟進重判結果；回 null＝模擬模型 500。 */
  followUpJudge: (userMessage: string) => RawMailFollowUp | null | Promise<RawMailFollowUp | null>;
  /** 一頁最多幾封（模擬翻頁）。 */
  pageSize: number;
  /** 抓過全文（`format=full`）的信件編號。 */
  readonly gets: () => string[];
  /** 只抓標頭（`format=metadata`）的信件編號。 */
  readonly metadataGets: () => string[];
  readonly fetch: typeof fetch;
}

function sseJson(value: Record<string, unknown>): Response {
  const events = [
    { choices: [{ delta: { content: JSON.stringify(value) } }] },
    { choices: [], usage: { prompt_tokens: 100, completion_tokens: 20, total_tokens: 120 } },
  ];
  const body = `${events.map((event) => `data: ${JSON.stringify(event)}\n\n`).join("")}data: [DONE]\n\n`;
  return new Response(body, { status: 200, headers: { "content-type": "text/event-stream" } });
}

export function fakeGmail(subject: string, email: string): FakeGmail {
  const requests: string[] = [];
  const judgeCalls: string[] = [];
  const followUpCalls: string[] = [];
  const json = (value: unknown, status = 200): Response => Response.json(value, { status });
  const fake: FakeGmail = {
    mails: [],
    requests,
    judgeCalls,
    followUpCalls,
    refreshes: 0,
    revokedByUser: false,
    intercept: null,
    judge: () => ({ isCustomer: true, brandId: null, waitingForReply: false, summary: "" }),
    followUpJudge: () => ({ decision: "keep", dueDate: "", nextStep: "", basis: "", sources: [] }),
    pageSize: 25,
    gets: () =>
      requests.flatMap((request) =>
        request.includes("format=full") ? /\/messages\/([^?]+)/.exec(request)?.[1] ?? [] : [],
      ),
    metadataGets: () =>
      requests.flatMap((request) =>
        request.includes("format=metadata") ? /\/messages\/([^?]+)/.exec(request)?.[1] ?? [] : [],
      ),
    fetch: async (input, init) => {
      const url = new URL(typeof input === "string" ? input : input instanceof URL ? input.toString() : input.url);
      if (url.hostname === "api.openkodo.ai" || url.hostname === "api.commandcode.ai") {
        const { messages } = JSON.parse(String(init?.body ?? "{}")) as { messages: { content: string }[] };
        const system = messages[0]?.content ?? "";
        const user = messages[1]?.content ?? "";
        const ack = (user.split("\n").at(-1) ?? "").replace("核對碼：", "");
        if (system.includes("跟進狀態判斷器")) {
          followUpCalls.push(user);
          const judged = await fake.followUpJudge(user);
          if (judged === null) return new Response("boom", { status: 500 });
          return sseJson({ ...judged, ack });
        }
        judgeCalls.push(user);
        const judged = await fake.judge(user);
        if (judged === null) return new Response("boom", { status: 500 });
        if (judged.followUp && judged.followUp.sources === undefined) {
          const mailId = /本次來信編號（mail id）：([^\n]*)/.exec(user)?.[1]?.trim() ?? "";
          const followUp = { ...judged.followUp, sources: mailId === "" ? [] : [{ kind: "mail", id: mailId, revision: 0 }] };
          return sseJson({ ...judged, followUp, ack });
        }
        return sseJson({ ...judged, ack });
      }
      if (url.hostname === "oauth2.googleapis.com") {
        const form = new URLSearchParams(String(init?.body ?? ""));
        if (url.pathname === "/revoke") return json({});
        if (form.get("grant_type") === "refresh_token") {
          if (fake.revokedByUser) return json({ error: "invalid_grant" }, 400);
          fake.refreshes += 1;
          return json({ access_token: `ya29.refreshed-${fake.refreshes}`, expires_in: 3600 });
        }
        return json({
          access_token: "ya29.first",
          refresh_token: "1//refresh",
          scope: "https://www.googleapis.com/auth/gmail.readonly",
          expires_in: 3600,
        });
      }
      if (url.hostname === "openidconnect.googleapis.com") return json({ sub: subject, email });
      if (url.hostname !== "gmail.googleapis.com") throw new Error(`假 Gmail 不認得 ${url.hostname}`);
      requests.push(`${url.pathname}${url.search}`);
      const forced = fake.intercept?.(url);
      if (forced) {
        const signal = init?.signal;
        const resolved = !signal
          ? await forced
          : signal.aborted
            ? (() => {
                throw new DOMException("aborted", "AbortError");
              })()
            : await new Promise<Response | null>((resolve, reject) => {
                const onAbort = () => reject(new DOMException("aborted", "AbortError"));
                signal.addEventListener("abort", onAbort, { once: true });
                Promise.resolve(forced).then(
                  (response) => {
                    signal.removeEventListener("abort", onAbort);
                    resolve(response);
                  },
                  (error: unknown) => {
                    signal.removeEventListener("abort", onAbort);
                    reject(error);
                  },
                );
              });
        if (resolved !== null) return resolved;
      }
      const id = /\/messages\/([^/]+)$/.exec(url.pathname)?.[1];
      if (id !== undefined) {
        const mail = fake.mails.find((entry) => entry.id === id);
        return mail === undefined ? json({ error: { code: 404 } }, 404) : json(wire(mail));
      }
      const q = url.searchParams.get("q") ?? "";
      const after = Number(/after:(\d+)/.exec(q)?.[1] ?? 0) * 1000;
      const before = Number(/before:(\d+)/.exec(q)?.[1] ?? Number.MAX_SAFE_INTEGER) * 1000;
      const wantSent = /(?:^|\s)in:sent(?:\s|$)/.test(q);
      const excludeSent = /-in:sent(?:\s|$)/.test(q);
      const fromFilter = /(?:^|\s)from:(\S+)/.exec(q)?.[1]?.toLowerCase() ?? "";
      const matched = fake.mails
        .filter((mail) => {
          const sent = (mail.labels ?? []).includes("SENT");
          if (wantSent && !sent) return false;
          if (excludeSent && sent) return false;
          if (fromFilter !== "" && !mail.from.toLowerCase().includes(fromFilter)) return false;
          return at(mail.at) >= after && at(mail.at) < before;
        })
        .sort((a, b) => at(b.at) - at(a.at));
      const size = Math.min(fake.pageSize, Number(url.searchParams.get("maxResults") ?? 100));
      // 記號帶流水號：每次列出的下一頁記號都不一樣，像 Gmail 一樣不能猜。
      const start = Number((url.searchParams.get("pageToken") ?? "0").split(":")[0]);
      const page = matched.slice(start, start + size);
      return json({
        ...(page.length === 0 ? {} : { messages: page.map((mail) => ({ id: mail.id, threadId: mail.threadId ?? `t_${mail.id}` })) }),
        ...(start + size < matched.length ? { nextPageToken: `${start + size}:${requests.length}` } : {}),
        resultSizeEstimate: matched.length,
      });
    },
  };
  return fake;
}

export interface MailJson {
  mailId: string;
  senderName: string;
  senderEmail: string;
  receivedOn: string;
  excerpt?: string;
}

let sequence = 0;

/** 一個登入帳號＋一個假信箱。`connect()` 走正式的連接端點。 */
export async function mailSetup() {
  sequence += 1;
  const subject = `google-sub-mail-${sequence}`;
  const email = "tom@qinghe.example";
  const workspace = await workspaceForGoogleAccount(subject);
  const token = await tokenFor(workspace, undefined, 90 * 24 * 60 * 60);
  const gmail = fakeGmail(subject, email);
  vi.stubGlobal("fetch", gmail.fetch);
  const app = makeApp({ googleFetch: gmail.fetch, now: () => Date.now() });
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
  const next = () => `cm_mail_${sequence}_${(sequence += 1)}`;
  const mutation = (entityId: string, baseRevision = "0") => ({
    workspace_id: workspace,
    client_mutation_id: next(),
    entity_id: entityId,
    base_revision: baseRevision,
  });
  const context = {
    app,
    workspace,
    token,
    stub,
    gmail,
    mutation,
    /** 測試前置：這個寄件人以前已經被核實回過信（資格細節由 #473 專門測試走真同步）。 */
    async qualify(email: string) {
      await runInDurableObject(stub, (_instance, state) => {
        const sql = state.storage.sql as unknown as SqlExecutor;
        sql.exec(
          `INSERT OR IGNORE INTO mail_replied_sender (email, first_reply_ms, first_reply_message_id, sent_message_id, thread_id)
           VALUES (?, ?, 'seed_reply', 'seed_sent', 'seed_thread')`,
          email.trim().toLowerCase(),
          Date.now() - 15 * 86_400_000,
        );
      });
    },
    async connect(clientMutationId = next()) {
      const result = await call<{ state: string }>(app, "POST", "/v1/gmail/connection", {
        token,
        bindings: GMAIL_BINDINGS,
        json: { client_mutation_id: clientMutationId, server_auth_code: "4/code" },
      });
      if (result.status !== 200) throw new Error(`連接失敗 ${result.status} ${JSON.stringify(result.body)}`);
    },
    disconnect: () => call(app, "DELETE", "/v1/gmail/connection", { token, bindings: GMAIL_BINDINGS }),
    async connectionState() {
      const result = await call<{ state: string }>(app, "GET", "/v1/gmail/connection", { token, bindings: GMAIL_BINDINGS });
      return result.body.state;
    },
    async brand(name: string) {
      const brand = await call<BrandJson>(app, "POST", "/v1/brands", { token, json: { request_id: `req_${next()}`, display_name: name } });
      return brand.body.brandId;
    },
    async deal(brandName: string, dealName: string) {
      const brandId = await context.brand(brandName);
      const deal = await createDeal(app, token, workspace, next(), dealName, brandId);
      return { brandId, dealId: deal.dealId };
    },
    async contact(brandIds: readonly string[], name: string, address: string) {
      const result = await call(app, "POST", "/v1/contacts", {
        token,
        json: { mutation: mutation(workspace), brand_ids: brandIds, name, email: address, title: "" },
      });
      if (result.status !== 201) throw new Error(`建聯絡人失敗 ${result.status} ${JSON.stringify(result.body)}`);
    },
    /** 鬧鐘響一次：背景讀一輪信。 */
    read: () => runDurableObjectAlarm(stub),
    alarmAt: () => runInDurableObject(stub, (_instance, state) => state.storage.getAlarm()),
    async snapshot(dealId: string) {
      const result = await call<{ mails?: MailJson[]; deal: { lastNoteOn?: string } }>(app, "GET", `/v1/deals/${dealId}`, { token });
      if (result.status !== 200) throw new Error(`讀商機失敗 ${result.status} ${JSON.stringify(result.body)}`);
      return result.body;
    },
    async mails(dealId: string) {
      return (await context.snapshot(dealId)).mails ?? [];
    },
  };
  return context;
}
