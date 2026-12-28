/**
 * 票 #487：FCM 無內容門鈴推播（HTTP v1）。
 *
 * 只送 data（event／id 兩個欄位）＋高優先權喚醒，沒有 notification 標題／本文；
 * 客戶名稱、電話、摘要與逐字稿在型別上就沒有欄位可放。權杖與金鑰不進日誌。
 * 憑據只從環境秘密 `FCM_SERVICE_ACCOUNT_JSON` 讀；未設定時停用（fail closed，不發真推播）。
 */
import type { Env } from "../env";
import { ApiError } from "../errors";
import type { TraceId, WorkspaceId } from "../ids";
import { record, stringField, upstreamFetch } from "./http";

export interface PushSignal {
  readonly event: "draft_ready";
  readonly id: string;
}

export interface PushSendInput {
  readonly workspaceId: WorkspaceId;
  readonly traceId: TraceId;
  readonly token: string;
  readonly signal: PushSignal;
}

export type PushSendOutcome =
  | { readonly ok: true }
  | { readonly ok: false; readonly invalidToken: boolean; readonly retryable: boolean };

export interface PushClient {
  readonly configured: boolean;
  send(input: PushSendInput): Promise<PushSendOutcome>;
}

export interface PushCall {
  readonly workspaceId: WorkspaceId;
  readonly traceId: TraceId;
  readonly token: string;
  readonly signal: PushSignal;
}

export class FakePushClient implements PushClient {
  readonly configured = true;
  readonly calls: PushCall[] = [];
  readonly invalidTokens = new Set<string>();
  failAll = false;

  async send(input: PushSendInput): Promise<PushSendOutcome> {
    this.calls.push({ workspaceId: input.workspaceId, traceId: input.traceId, token: input.token, signal: input.signal });
    if (this.invalidTokens.has(input.token)) return { ok: false, invalidToken: true, retryable: false };
    if (this.failAll) return { ok: false, invalidToken: false, retryable: true };
    return { ok: true };
  }
}

export function createFakePushClient(): FakePushClient {
  return new FakePushClient();
}

interface ServiceAccount {
  readonly projectId: string;
  readonly clientEmail: string;
  readonly privateKey: string;
}

const FCM_TOKEN_URL = "https://oauth2.googleapis.com/token";
const FCM_SEND_BASE = "https://fcm.googleapis.com/v1/projects/";
const FCM_SCOPE = "https://www.googleapis.com/auth/firebase.messaging";
const encoder = new TextEncoder();

function base64Url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");
}

function parseServiceAccount(raw: string | undefined): ServiceAccount | null {
  if (raw === undefined || raw.trim().length === 0) return null;
  let parsed: unknown;
  try {
    parsed = JSON.parse(raw) as unknown;
  } catch {
    return null;
  }
  const value = record(parsed);
  if (value === null) return null;
  const projectId = stringField(value, "project_id");
  const clientEmail = stringField(value, "client_email");
  const privateKey = stringField(value, "private_key");
  if (projectId === null || clientEmail === null || privateKey === null) return null;
  return { projectId, clientEmail, privateKey };
}

function privateKeyDer(pem: string): Uint8Array {
  const base64 = pem.replace(/-----[^-]+-----/g, "").replace(/\s+/g, "");
  const binary = atob(base64);
  const bytes = new Uint8Array(binary.length);
  for (let index = 0; index < binary.length; index += 1) bytes[index] = binary.charCodeAt(index);
  return bytes;
}

async function signAssertion(account: ServiceAccount, nowSeconds: number): Promise<string> {
  const header = base64Url(encoder.encode(JSON.stringify({ alg: "RS256", typ: "JWT" })));
  const claims = base64Url(
    encoder.encode(
      JSON.stringify({
        iss: account.clientEmail,
        scope: FCM_SCOPE,
        aud: FCM_TOKEN_URL,
        iat: nowSeconds,
        exp: nowSeconds + 3600,
      }),
    ),
  );
  const key = await crypto.subtle.importKey(
    "pkcs8",
    privateKeyDer(account.privateKey),
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["sign"],
  );
  const signature = new Uint8Array(await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, encoder.encode(`${header}.${claims}`)));
  return `${header}.${claims}.${base64Url(signature)}`;
}

function fcmErrorCode(body: unknown): string | null {
  const root = record(body);
  const error = root === null ? null : record(root["error"]);
  if (error === null) return null;
  const details = error["details"];
  if (Array.isArray(details)) {
    for (const item of details) {
      const entry = record(item);
      const code = entry === null ? null : stringField(entry, "errorCode");
      if (code !== null) return code;
    }
  }
  const status = stringField(error, "status");
  return status;
}

/**
 * 正式 FCM client：Service Account JWT 換 access token（快取到到期前一分鐘），再逐則送 HTTP v1。
 * 外呼一律不跟隨轉址、逾時與重試走 providers/http.ts 的共同規則；錯誤本文不進日誌。
 */
export function createFcmPushClient(env: Env, fetchImpl: typeof fetch = fetch): PushClient {
  const account = parseServiceAccount(env.FCM_SERVICE_ACCOUNT_JSON);
  if (account === null) {
    return {
      configured: false,
      async send() {
        return { ok: false, invalidToken: false, retryable: false };
      },
    };
  }
  const serviceAccount: ServiceAccount = account;
  let cached: { readonly token: string; readonly expiresAtMs: number } | null = null;

  async function accessToken(nowMs: number): Promise<string> {
    if (cached !== null && cached.expiresAtMs - 60_000 > nowMs) return cached.token;
    const assertion = await signAssertion(serviceAccount, Math.floor(nowMs / 1000));
    const outcome = await upstreamFetch(
      fetchImpl,
      FCM_TOKEN_URL,
      {
        method: "POST",
        headers: { "content-type": "application/x-www-form-urlencoded" },
        body: `grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer&assertion=${encodeURIComponent(assertion)}`,
      },
      { timeoutMs: 10_000, attempts: 2, retryDelayMs: 200, timeoutCoversBody: true },
    );
    if (!outcome.ok) throw new ApiError("upstream_unavailable", "FCM 憑證端點暫時不可用");
    const textBody = outcome.bodyText ?? "";
    if (outcome.response.status < 200 || outcome.response.status >= 300) {
      throw new ApiError("upstream_unavailable", "FCM 憑證交換失敗");
    }
    let body: unknown = null;
    try {
      body = JSON.parse(textBody) as unknown;
    } catch {
      body = null;
    }
    const recordBody = record(body);
    const token = recordBody === null ? null : stringField(recordBody, "access_token");
    const expiresIn = recordBody === null ? null : recordBody["expires_in"];
    if (token === null || typeof expiresIn !== "number" || !Number.isFinite(expiresIn)) {
      throw new ApiError("upstream_unavailable", "FCM 憑證回應格式不正確");
    }
    cached = { token, expiresAtMs: nowMs + expiresIn * 1000 };
    return token;
  }

  return {
    configured: true,
    async send(input: PushSendInput): Promise<PushSendOutcome> {
      try {
        const nowMs = Date.now();
        const token = await accessToken(nowMs);
        const url = `${FCM_SEND_BASE}${encodeURIComponent(serviceAccount.projectId)}/messages:send`;
        const outcome = await upstreamFetch(
          fetchImpl,
          url,
          {
            method: "POST",
            headers: { authorization: `Bearer ${token}`, "content-type": "application/json" },
            body: JSON.stringify({
              message: {
                token: input.token,
                data: { event: input.signal.event, id: input.signal.id },
                android: { priority: "high" },
              },
            }),
          },
          { timeoutMs: 8_000, attempts: 1, retryDelayMs: 0, timeoutCoversBody: true },
        );
        if (!outcome.ok) return { ok: false, invalidToken: false, retryable: outcome.failure !== "upstream_redirect" };
        const status = outcome.response.status;
        if (status >= 200 && status < 300) return { ok: true };
        let body: unknown = null;
        try {
          body = outcome.bodyText === undefined || outcome.bodyText.length === 0 ? null : (JSON.parse(outcome.bodyText) as unknown);
        } catch {
          body = null;
        }
        const code = fcmErrorCode(body);
        const invalidToken = status === 404 || code === "UNREGISTERED" || code === "INVALID_ARGUMENT";
        return { ok: false, invalidToken, retryable: status === 429 || status >= 500 };
      } catch {
        return { ok: false, invalidToken: false, retryable: true };
      }
    },
  };
}
