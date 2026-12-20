import { base64UrlDecode } from "./auth";
import type { GmailHeader, GmailMessageResource, GmailPart } from "./email";
import { ApiError } from "./errors";
import { WorkspaceId } from "./ids";

/**
 * Google 登入（Tom 2026-12-11 定案）：手機拿 Google 的 ID token 來，雲端只認簽章驗過的身分。
 *
 * 為什麼 workspace 由 `sub` 決定性推導：T1 個人版「一個 Google 帳號＝一個 workspace」，
 * 推導比「先查帳號目錄再建」少一張表，而且同一帳號重登入必然拿到同一個 workspace；
 * `sub` 只有驗簽後才拿得到，客戶端無法指定或冒充別人的 workspace。
 */

export interface GoogleIdentity {
  readonly subject: string;
  readonly email: string;
}

export interface GoogleVerifier {
  /** `aud` 必須等於這個 client ID。 */
  readonly clientId: string;
  /** 回傳 Google 的 JWKS；測試注入自建金鑰，不連 Google。 */
  readonly jwks: () => Promise<unknown>;
}

/** 美國區帳號不影響 Google 憑證端點；金鑰輪替由 Google 自己公布。 */
export const GOOGLE_JWKS_URL = "https://www.googleapis.com/oauth2/v3/certs";
/** 允許 60 秒的時鐘偏差，避免手機剛簽發就被判過期。 */
const CLOCK_SKEW_SECONDS = 60;
const encoder = new TextEncoder();

/** 模組層快取：同一個 isolate 內不必每個登入都抓一次 JWKS。 */
export function googleJwksFromNetwork(fetchImpl: typeof fetch = fetch): () => Promise<unknown> {
  let cached: { readonly fetchedAt: number; readonly value: unknown } | null = null;
  return async () => {
    const now = Date.now();
    if (cached !== null && now - cached.fetchedAt < 60 * 60_000) return cached.value;
    const response = await fetchImpl(GOOGLE_JWKS_URL, { redirect: "manual" });
    if ((response.status >= 300 && response.status < 400)) {
      await response.body?.cancel();
      throw new ApiError("internal", "Google 簽章金鑰端點回轉址，已拒絕跟隨", { status: 500 });
    }
    if (!response.ok) throw new ApiError("internal", "讀不到 Google 簽章金鑰", { status: 500 });
    const value = (await response.json()) as unknown;
    cached = { fetchedAt: now, value };
    return value;
  };
}

function decodePart(part: string): Record<string, unknown> | null {
  const bytes = base64UrlDecode(part);
  if (bytes === null) return null;
  try {
    const value = JSON.parse(new TextDecoder().decode(bytes)) as unknown;
    return typeof value === "object" && value !== null && !Array.isArray(value) ? (value as Record<string, unknown>) : null;
  } catch {
    return null;
  }
}

/** 只挑 RS256 的 RSA 公鑰；`kid` 對不上就當作不認得這把金鑰。 */
function publicKeyOf(jwks: unknown, kid: string): JsonWebKey | null {
  if (typeof jwks !== "object" || jwks === null) return null;
  const keys = (jwks as Record<string, unknown>)["keys"];
  if (!Array.isArray(keys)) return null;
  for (const key of keys) {
    if (typeof key !== "object" || key === null) continue;
    const record = key as Record<string, unknown>;
    if (record["kid"] !== kid || record["kty"] !== "RSA") continue;
    if (record["alg"] !== undefined && record["alg"] !== "RS256") continue;
    const n = record["n"];
    const e = record["e"];
    if (typeof n !== "string" || typeof e !== "string") continue;
    return { kty: "RSA", n, e, alg: "RS256", ext: true };
  }
  return null;
}

function audienceMatches(aud: unknown, clientId: string): boolean {
  if (typeof aud === "string") return aud === clientId;
  return Array.isArray(aud) && aud.includes(clientId);
}

/**
 * 驗完才回傳身分；任何一項不符都是 401：
 * 簽章（Google JWKS）、`aud`、`iss`、`exp`、`email_verified`。
 */
export async function verifyGoogleIdToken(
  verifier: GoogleVerifier,
  token: string,
  nowSeconds: number,
): Promise<GoogleIdentity> {
  if (verifier.clientId.length === 0) {
    throw new ApiError("internal", "伺服器設定錯誤：GOOGLE_OAUTH_CLIENT_ID 未設定", { status: 500 });
  }
  const parts = token.split(".");
  if (parts.length !== 3) throw ApiError.unauthorized("Google ID token 格式不正確");
  const headerPart = parts[0] ?? "";
  const payloadPart = parts[1] ?? "";
  const header = decodePart(headerPart);
  const payload = decodePart(payloadPart);
  const signature = base64UrlDecode(parts[2] ?? "");
  if (header === null || payload === null || signature === null) throw ApiError.unauthorized("Google ID token 格式不正確");
  if (header["alg"] !== "RS256") throw ApiError.unauthorized("Google ID token 的簽章演算法不被接受");
  const kid = header["kid"];
  if (typeof kid !== "string" || kid.length === 0) throw ApiError.unauthorized("Google ID token 少了金鑰 id");

  const jwk = publicKeyOf(await verifier.jwks(), kid);
  if (jwk === null) throw ApiError.unauthorized("Google 簽章金鑰不認得");
  const key = await crypto.subtle.importKey("jwk", jwk, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, [
    "verify",
  ]);
  const valid = await crypto.subtle.verify(
    "RSASSA-PKCS1-v1_5",
    key,
    signature,
    encoder.encode(`${headerPart}.${payloadPart}`),
  );
  if (!valid) throw ApiError.unauthorized("Google ID token 驗簽失敗");

  const issuer = payload["iss"];
  if (issuer !== "accounts.google.com" && issuer !== "https://accounts.google.com") {
    throw ApiError.unauthorized("Google ID token 的簽發者不符");
  }
  if (!audienceMatches(payload["aud"], verifier.clientId)) throw ApiError.unauthorized("Google ID token 的 aud 不符");
  const expiresAt = payload["exp"];
  if (typeof expiresAt !== "number" || expiresAt + CLOCK_SKEW_SECONDS <= nowSeconds) {
    throw ApiError.unauthorized("Google ID token 已過期");
  }
  if (payload["email_verified"] !== true) throw ApiError.unauthorized("Google 帳號的信箱未驗證");

  const subject = payload["sub"];
  const email = payload["email"];
  if (typeof subject !== "string" || subject.length === 0) throw ApiError.unauthorized("Google ID token 少了帳號 id");
  if (typeof email !== "string" || !email.includes("@")) throw ApiError.unauthorized("Google ID token 少了信箱");
  return { subject, email };
}

/**
 * 名單內的 Google 帳號才准登入：repo 公開後，Google 驗簽只證明「是真的 Google 帳號」，
 * 不證明「是 Tom 允許的人」。逗號分隔、去空白、不分大小寫；未設定或空白＝名單為空＝一律拒絕
 * （fail closed：忘了設就是沒人能登入，不是誰都能登入）。
 */
export function googleEmailAllowed(allowlist: string | undefined, email: string): boolean {
  const target = email.trim().toLowerCase();
  if (target.length === 0) return false;
  return (allowlist ?? "")
    .split(",")
    .map((entry) => entry.trim().toLowerCase())
    .filter((entry) => entry.length > 0)
    .includes(target);
}

/** `ws_g` + 12 bytes SHA-256；穩定、不含個資、不可能撞到使用者自訂的 dev workspace。 */
export async function workspaceForGoogleAccount(subject: string): Promise<WorkspaceId> {
  const digest = await crypto.subtle.digest("SHA-256", encoder.encode(`google:${subject}`));
  const hex = Array.from(new Uint8Array(digest).slice(0, 12), (byte) => byte.toString(16).padStart(2, "0")).join("");
  return WorkspaceId.trust(`ws_g${hex}`);
}

// ---------------------------------------------------------------- Gmail 連接（T1.5）

/**
 * Gmail 連接走 Missy 自己的 Google 登入：手機用增量授權取得一次性授權碼，
 * 雲端用 Web client 的 id + secret 換成 refresh token。端點集中在這裡，因為外呼白名單
 * 只允許 `google.ts` 寫死 Google 憑證網址（cloud/scripts/checkRules.mjs）。
 */
export const GOOGLE_OAUTH_TOKEN_URL = "https://oauth2.googleapis.com/token";
export const GOOGLE_OAUTH_REVOKE_URL = "https://oauth2.googleapis.com/revoke";
export const GOOGLE_USERINFO_URL = "https://openidconnect.googleapis.com/v1/userinfo";
/** 讀信只走 Gmail readonly API；外呼網址只寫在 google.ts（cloud/scripts/checkRules.mjs 白名單）。 */
export const GMAIL_API_BASE_URL = "https://gmail.googleapis.com/gmail/v1/users/me";
/** 讀信權限（restricted scope）：Missy 只讀，不寫、不寄。少了它就算沒連接。 */
export const GMAIL_READONLY_SCOPE = "https://www.googleapis.com/auth/gmail.readonly";

/** `invalid_grant` 是 Google 明說「這個授權沒了」；其他一律當暫時連不上，不能標成過期。 */
export type GoogleOAuthFailure = "invalid_grant" | "unavailable";

export type GoogleOAuthResult<T> =
  | { readonly ok: true; readonly value: T }
  | { readonly ok: false; readonly failure: GoogleOAuthFailure };

export interface GoogleAuthCodeExchange {
  readonly accessToken: string;
  /** 只有在第一次授權（或帶 prompt=consent）時才有；沒有就代表接不起長期連接。 */
  readonly refreshToken: string | null;
  /** Google 回報這次實際授予的 scope；少了讀信權限就不能算連接。 */
  readonly scopes: readonly string[];
  /** 這個 access token 還能用幾秒；存下來讓狀態端點不必每次問 Google。 */
  readonly expiresInSeconds: number;
}

export interface GmailMessageList {
  readonly messages: readonly { readonly id: string; readonly threadId: string }[];
  readonly nextPageToken: string | null;
}

export interface GoogleOAuthClient {
  exchangeServerAuthCode(code: string): Promise<GoogleOAuthResult<GoogleAuthCodeExchange>>;
  /** 用 access token 讀帳號身分（sub／email）；sub 是「同一個帳號」的唯一依據。 */
  userInfo(accessToken: string): Promise<GoogleOAuthResult<GoogleIdentity>>;
  refreshAccessToken(refreshToken: string): Promise<GoogleOAuthResult<{ readonly accessToken: string; readonly expiresInSeconds: number }>>;
  /** 撤銷整個授權（含 refresh token）。已經失效的權杖視為撤銷成功。 */
  revoke(token: string): Promise<GoogleOAuthResult<void>>;
  /** Gmail readonly：列出符合查詢的識別碼（單次上限由呼叫端決定）。 */
  listGmailMessages(
    accessToken: string,
    request: { readonly q: string; readonly pageToken: string | null; readonly maxResults: number },
  ): Promise<GoogleOAuthResult<GmailMessageList>>;
  /** Gmail readonly：抓單封完整 MIME；內容解析與全文不落地由 email.ts／app.ts 負責。 */
  getGmailMessage(accessToken: string, messageId: string): Promise<GoogleOAuthResult<GmailMessageResource>>;
}

interface GoogleHttpResponse {
  readonly status: number;
  readonly body: Record<string, unknown> | null;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function stringField(body: Record<string, unknown> | null, key: string): string | null {
  const value = body?.[key];
  return typeof value === "string" && value.length > 0 ? value : null;
}

function parseGmailPart(value: unknown): GmailPart | null {
  if (!isRecord(value)) return null;
  const mimeType = stringField(value, "mimeType");
  if (mimeType === null) return null;
  const headers: GmailHeader[] = [];
  const rawHeaders = value["headers"];
  if (Array.isArray(rawHeaders)) {
    for (const entry of rawHeaders) {
      if (!isRecord(entry)) continue;
      const name = stringField(entry, "name");
      const headerValue = entry["value"];
      if (name !== null && typeof headerValue === "string") headers.push({ name, value: headerValue });
    }
  }
  const body = value["body"];
  const data = isRecord(body) && typeof body["data"] === "string" ? body["data"] : null;
  const parts: GmailPart[] = [];
  const rawParts = value["parts"];
  if (Array.isArray(rawParts)) {
    for (const entry of rawParts) {
      const parsed = parseGmailPart(entry);
      if (parsed !== null) parts.push(parsed);
    }
  }
  return { mimeType, headers, data, parts };
}

function numberField(body: Record<string, unknown> | null, key: string): number | null {
  const value = body?.[key];
  return typeof value === "number" && Number.isFinite(value) ? value : null;
}

/** 失敗的分類：只有 Google 明說 invalid_grant 才當授權沒了，其餘都是暫時連不上。 */
function failureOf(response: GoogleHttpResponse | null): GoogleOAuthFailure {
  return stringField(response?.body ?? null, "error") === "invalid_grant" ? "invalid_grant" : "unavailable";
}

/**
 * 打 Google 的憑證端點：一律 `redirect: "manual"`（不跟隨轉址），
 * 連線失敗回 null 而不是丟例外，呼叫端只需分辨三種結果。
 */
async function callGoogle(
  fetchImpl: typeof fetch,
  request: { readonly url: string; readonly form?: Record<string, string>; readonly bearer?: string },
): Promise<GoogleHttpResponse | null> {
  const headers: Record<string, string> = {};
  let body: string | undefined;
  if (request.form !== undefined) {
    headers["content-type"] = "application/x-www-form-urlencoded";
    body = new URLSearchParams(request.form).toString();
  }
  if (request.bearer !== undefined) headers["authorization"] = `Bearer ${request.bearer}`;
  let response: Response;
  try {
    response = await fetchImpl(request.url, {
      method: request.form === undefined ? "GET" : "POST",
      headers,
      redirect: "manual",
      ...(body === undefined ? {} : { body }),
    });
  } catch {
    return null;
  }
  if (response.status >= 300 && response.status < 400) {
    await response.body?.cancel();
    return null;
  }
  try {
    const parsed: unknown = await response.json();
    return { status: response.status, body: isRecord(parsed) ? parsed : null };
  } catch {
    return { status: response.status, body: null };
  }
}

/**
 * Google 憑證 client：金鑰由呼叫端給（從 `Env` 讀），測試注入假 fetch，不打真的 Google。
 * 任何回應內容都不進日誌或錯誤訊息，只回分類好的結果。
 */
export function googleOAuthClient(options: {
  readonly clientId: string;
  readonly clientSecret: string;
  readonly fetchImpl?: typeof fetch;
}): GoogleOAuthClient {
  const fetchImpl = options.fetchImpl ?? fetch;
  const credentials = { client_id: options.clientId, client_secret: options.clientSecret } as const;
  return {
    async exchangeServerAuthCode(code) {
      const response = await callGoogle(fetchImpl, {
        url: GOOGLE_OAUTH_TOKEN_URL,
        form: { ...credentials, code, grant_type: "authorization_code" },
      });
      if (response === null || response.status !== 200) return { ok: false, failure: failureOf(response) };
      const accessToken = stringField(response.body, "access_token");
      if (accessToken === null) return { ok: false, failure: "unavailable" };
      const scope = stringField(response.body, "scope");
      const expiresInSeconds = numberField(response.body, "expires_in");
      if (expiresInSeconds === null || expiresInSeconds <= 0) return { ok: false, failure: "unavailable" };
      return {
        ok: true,
        value: {
          accessToken,
          refreshToken: stringField(response.body, "refresh_token"),
          scopes: scope === null ? [] : scope.split(" ").filter((entry) => entry.length > 0),
          expiresInSeconds,
        },
      };
    },
    async userInfo(accessToken) {
      const response = await callGoogle(fetchImpl, { url: GOOGLE_USERINFO_URL, bearer: accessToken });
      if (response === null || response.status !== 200) return { ok: false, failure: failureOf(response) };
      const subject = stringField(response.body, "sub");
      const email = stringField(response.body, "email");
      if (subject === null || email === null || !email.includes("@")) return { ok: false, failure: "unavailable" };
      return { ok: true, value: { subject, email } };
    },
    async refreshAccessToken(refreshToken) {
      const response = await callGoogle(fetchImpl, {
        url: GOOGLE_OAUTH_TOKEN_URL,
        form: { ...credentials, refresh_token: refreshToken, grant_type: "refresh_token" },
      });
      if (response === null || response.status !== 200) return { ok: false, failure: failureOf(response) };
      const accessToken = stringField(response.body, "access_token");
      const expiresInSeconds = numberField(response.body, "expires_in");
      if (accessToken === null || expiresInSeconds === null || expiresInSeconds <= 0) {
        return { ok: false, failure: "unavailable" };
      }
      return { ok: true, value: { accessToken, expiresInSeconds } };
    },
    async revoke(token) {
      const response = await callGoogle(fetchImpl, { url: GOOGLE_OAUTH_REVOKE_URL, form: { token } });
      if (response === null) return { ok: false, failure: "unavailable" };
      if (response.status === 200) return { ok: true, value: undefined };
      // 400 invalid_token：這個權杖已經失效（撤銷過了），對「中斷連接」來說就是完成。
      const error = stringField(response.body, "error");
      if (response.status === 400 && (error === "invalid_token" || error === "invalid_grant")) {
        return { ok: true, value: undefined };
      }
      return { ok: false, failure: failureOf(response) };
    },
    async listGmailMessages(accessToken, request) {
      const url = new URL(`${GMAIL_API_BASE_URL}/messages`);
      url.searchParams.set("q", request.q);
      url.searchParams.set("maxResults", String(request.maxResults));
      if (request.pageToken !== null) url.searchParams.set("pageToken", request.pageToken);
      const response = await callGoogle(fetchImpl, { url: url.toString(), bearer: accessToken });
      if (response === null || response.status !== 200) return { ok: false, failure: "unavailable" };
      const rawMessages = response.body?.["messages"];
      if (rawMessages !== undefined && !Array.isArray(rawMessages)) return { ok: false, failure: "unavailable" };
      const messages: { id: string; threadId: string }[] = [];
      for (const item of rawMessages ?? []) {
        if (!isRecord(item)) continue;
        const id = stringField(item, "id");
        if (id === null || !/^[A-Za-z0-9_-]{1,160}$/.test(id)) continue;
        messages.push({ id, threadId: stringField(item, "threadId") ?? id });
      }
      const nextRaw = response.body?.["nextPageToken"];
      if (nextRaw !== undefined && typeof nextRaw !== "string") return { ok: false, failure: "unavailable" };
      const nextPageToken = typeof nextRaw === "string" && nextRaw.length > 0 ? nextRaw : null;
      return { ok: true, value: { messages, nextPageToken } };
    },
    async getGmailMessage(accessToken, messageId) {
      if (!/^[A-Za-z0-9_-]{1,160}$/.test(messageId)) return { ok: false, failure: "unavailable" };
      const url = `${GMAIL_API_BASE_URL}/messages/${encodeURIComponent(messageId)}?format=full`;
      const response = await callGoogle(fetchImpl, { url, bearer: accessToken });
      if (response === null || response.status !== 200 || response.body === null) {
        return { ok: false, failure: "unavailable" };
      }
      const id = stringField(response.body, "id");
      if (id === null) return { ok: false, failure: "unavailable" };
      const threadId = stringField(response.body, "threadId") ?? id;
      const internalDate = typeof response.body["internalDate"] === "string" ? response.body["internalDate"] : null;
      const payload = parseGmailPart(response.body["payload"]);
      return { ok: true, value: { id, threadId, internalDate, payload } };
    },
  };
}
