import { base64UrlDecode } from "./auth";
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
