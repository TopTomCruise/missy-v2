import { ApiError } from "./errors";
import { DeviceId, type DeviceId as DeviceIdType, WorkspaceId, type WorkspaceId as WorkspaceIdType } from "./ids";
import { mintTraceId, type TraceId } from "./ids";

/**
 * `VerifiedSession` 只能由 `verifySessionToken()` 產生（私有建構子），
 * `WorkspaceContext` 只能由 `VerifiedSession` 產生；因此「驗簽後才建 context」
 * 是型別層的順序，不是註解裡的承諾。
 */
export class VerifiedSession {
  readonly workspaceId: WorkspaceIdType;
  readonly deviceId: DeviceIdType | null;
  readonly expiresAtSeconds: number;
  /**
   * 發這支 token 當時的登入世代。舊版 token 沒有這個欄位，驗簽時補成 0
   * （升級前就存在的登入不會因為改版全部失效）。
   */
  readonly generation: number;

  private constructor(workspaceId: WorkspaceIdType, deviceId: DeviceIdType | null, expiresAtSeconds: number, generation: number) {
    this.workspaceId = workspaceId;
    this.deviceId = deviceId;
    this.expiresAtSeconds = expiresAtSeconds;
    this.generation = generation;
  }

  static fromClaims(
    workspaceId: WorkspaceIdType,
    deviceId: DeviceIdType | null,
    expiresAtSeconds: number,
    generation: number,
  ): VerifiedSession {
    return new VerifiedSession(workspaceId, deviceId, expiresAtSeconds, generation);
  }
}

export interface WorkspaceContext {
  readonly workspaceId: WorkspaceIdType;
  readonly deviceId: DeviceIdType | null;
  readonly traceId: TraceId;
  /** 這支 token 的登入世代；`WorkspaceDO` 拿它跟帳號目前的世代對帳。 */
  readonly generation: number;
}

export function contextFrom(verified: VerifiedSession): WorkspaceContext {
  return {
    workspaceId: verified.workspaceId,
    deviceId: verified.deviceId,
    traceId: mintTraceId(),
    generation: verified.generation,
  };
}

/**
 * 登入端點在發 token 之前唯一需要 workspace 的地方：讀這個帳號目前的登入世代。
 * workspace 由已驗簽的身分推導（Google 的 `sub`）或本機 dev 指定，不是客戶端可自稱的租戶；
 * 這個型別不帶裝置、也沒有任何資源讀寫權限，DO 只拿它讀一個整數。
 */
export interface PreSessionContext {
  readonly workspaceId: WorkspaceIdType;
}

export function preSessionContextFrom(workspaceId: WorkspaceIdType): PreSessionContext {
  return { workspaceId };
}

/** 每個 Workspace 一個 DO；名字就是 workspace id，DO 會再用自己的名字對帳一次。 */
export function workspaceObjectName(workspaceId: WorkspaceIdType): string {
  return workspaceId;
}

interface TokenClaims {
  readonly wid: string;
  readonly did?: string;
  readonly exp: number;
  /** 登入世代；只有舊版簽出的 token 會沒有這個欄位。 */
  readonly gen?: number;
}

const TOKEN_VERSION = "m1";
const encoder = new TextEncoder();

/**
 * 密鑰最短長度。少於這個長度（含未設定時的空字串）一律視為設定錯誤：
 * HMAC 金鑰太短等於可被離線暴力破解，寧可整條認證 fail closed，也不能用弱金鑰繼續簽。
 */
export const MIN_SECRET_LENGTH = 32;

function assertSigningSecret(secret: string): void {
  if (typeof secret !== "string" || secret.length < MIN_SECRET_LENGTH) {
    throw new ApiError("internal", `伺服器設定錯誤：DEV_TOKEN_SECRET 未設定或短於 ${MIN_SECRET_LENGTH} 字元`, { status: 500 });
  }
}

function base64UrlEncode(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");
}

export function base64UrlDecode(text: string): Uint8Array | null {
  if (!/^[A-Za-z0-9_-]*$/.test(text)) return null;
  const padded = text.replaceAll("-", "+").replaceAll("_", "/").padEnd(Math.ceil(text.length / 4) * 4, "=");
  try {
    const binary = atob(padded);
    const bytes = new Uint8Array(binary.length);
    for (let index = 0; index < binary.length; index++) bytes[index] = binary.charCodeAt(index);
    return bytes;
  } catch {
    return null;
  }
}

async function hmacKey(secret: string): Promise<CryptoKey> {
  return crypto.subtle.importKey("raw", encoder.encode(secret), { name: "HMAC", hash: "SHA-256" }, false, ["sign", "verify"]);
}

/** 定時比較：避免用簽章長度或首位差異當側通道。 */
function constantTimeEqual(left: Uint8Array, right: Uint8Array): boolean {
  if (left.length !== right.length) return false;
  let diff = 0;
  for (let index = 0; index < left.length; index++) diff |= (left[index] ?? 0) ^ (right[index] ?? 0);
  return diff === 0;
}

/**
 * 正式登入（`/v1/auth/google`）維持 30 天；驗簽通過的請求若剩不到 29 天，
 * 回應會多帶 `x-missy-session`（同一個 workspace、同一個裝置、重新算 30 天）。
 * `/v1/dev/session` 只在 local 用，仍是不帶參數時的 12 小時預設值，兩者簽同一種 token。
 */
export const SESSION_TTL_SECONDS = 30 * 24 * 60 * 60;
/** 剩不到這個秒數就換新登入，所以同一支手機一天最多換一次。 */
export const SESSION_RENEW_BELOW_SECONDS = 29 * 24 * 60 * 60;
/** 回應標頭：舊手機看不懂就忽略，照常使用自己手上的登入。 */
export const SESSION_HEADER = "x-missy-session";

export function sessionNeedsRenewal(session: VerifiedSession, nowSeconds: number): boolean {
  return session.expiresAtSeconds - nowSeconds < SESSION_RENEW_BELOW_SECONDS;
}

/** 換發：同一個 workspace、同一個裝置、同一個世代（原本沒有裝置 id 就不自己補），重新算 30 天。 */
export async function renewSessionToken(
  secret: string,
  session: VerifiedSession,
  nowSeconds: number,
): Promise<string> {
  return signSessionToken(
    secret,
    {
      workspaceId: session.workspaceId,
      deviceId: session.deviceId,
      generation: session.generation,
      ttlSeconds: SESSION_TTL_SECONDS,
    },
    nowSeconds,
  );
}

/**
 * 簽發一支 session token（HMAC-SHA256，密鑰放 `.dev.vars`）；預設 12 小時是本機 dev 登入用的值。
 * `generation` 由呼叫端讀自 `WorkspaceDO`：登出所有裝置之後，舊世代簽出的 token 一律失效。
 */
export async function signSessionToken(
  secret: string,
  claims: {
    workspaceId: WorkspaceIdType;
    deviceId?: DeviceIdType | null;
    generation?: number;
    ttlSeconds?: number;
  },
  nowSeconds: number = Math.floor(Date.now() / 1000),
): Promise<string> {
  assertSigningSecret(secret);
  const payload: TokenClaims = {
    wid: claims.workspaceId,
    ...(claims.deviceId ? { did: claims.deviceId } : {}),
    exp: nowSeconds + (claims.ttlSeconds ?? 12 * 60 * 60),
    gen: claims.generation ?? 0,
  };
  const body = base64UrlEncode(encoder.encode(JSON.stringify(payload)));
  const key = await hmacKey(secret);
  const signature = await crypto.subtle.sign("HMAC", key, encoder.encode(`${TOKEN_VERSION}.${body}`));
  return `${TOKEN_VERSION}.${body}.${base64UrlEncode(new Uint8Array(signature))}`;
}

async function verifiedClaims(secret: string, token: string): Promise<{ readonly session: VerifiedSession; readonly expiresAtSeconds: number }> {
  assertSigningSecret(secret);
  const parts = token.split(".");
  if (parts.length !== 3 || parts[0] !== TOKEN_VERSION) throw ApiError.unauthorized("session token 格式不正確");
  const body = parts[1] ?? "";
  const signature = base64UrlDecode(parts[2] ?? "");
  if (!signature) throw ApiError.unauthorized("session token 簽章格式不正確");
  const key = await hmacKey(secret);
  const expected = new Uint8Array(await crypto.subtle.sign("HMAC", key, encoder.encode(`${TOKEN_VERSION}.${body}`)));
  if (!constantTimeEqual(signature, expected)) throw ApiError.unauthorized("session token 簽章不符");
  const payloadBytes = base64UrlDecode(body);
  if (!payloadBytes) throw ApiError.unauthorized("session token 內容格式不正確");
  let claims: unknown;
  try {
    claims = JSON.parse(new TextDecoder().decode(payloadBytes));
  } catch {
    throw ApiError.unauthorized("session token 內容不是 JSON");
  }
  if (typeof claims !== "object" || claims === null) throw ApiError.unauthorized("session token 內容格式不正確");
  const record = claims as Record<string, unknown>;
  const workspaceId = WorkspaceId.parse(record["wid"]);
  if (!workspaceId) throw ApiError.unauthorized("session token 少了有效的 workspace");
  if (typeof record["exp"] !== "number") throw ApiError.unauthorized("session token 已過期");
  const deviceId = record["did"] === undefined ? null : DeviceId.parse(record["did"]);
  if (record["did"] !== undefined && !deviceId) throw ApiError.unauthorized("session token 的裝置 id 格式不正確");
  // 舊版簽出的 token 沒有世代欄位：一律視為 0（升級不會把所有登入一起登出）。
  const generation = record["gen"] === undefined ? 0 : record["gen"];
  if (typeof generation !== "number" || !Number.isSafeInteger(generation) || generation < 0) {
    throw ApiError.unauthorized("session token 的登入世代格式不正確");
  }
  return { session: VerifiedSession.fromClaims(workspaceId, deviceId, record["exp"], generation), expiresAtSeconds: record["exp"] };
}

export async function verifySessionToken(secret: string, token: string, nowSeconds: number): Promise<VerifiedSession> {
  const { session, expiresAtSeconds } = await verifiedClaims(secret, token);
  if (expiresAtSeconds <= nowSeconds) throw ApiError.unauthorized("session token 已過期");
  return session;
}

/** 簽章與 claim 都有效但時間已過期：只用來讓舊裝置的推播註銷仍可完成，仍回 401。 */
export async function verifyExpiredSessionToken(secret: string, token: string, nowSeconds: number): Promise<VerifiedSession | null> {
  const { session, expiresAtSeconds } = await verifiedClaims(secret, token);
  return expiresAtSeconds <= nowSeconds ? session : null;
}

/** 先把 `Bearer` 標頭拆出來，空值一律視為未登入。 */
export function bearerToken(header: string | null): string | null {
  if (!header) return null;
  const match = /^Bearer (.+)$/.exec(header.trim());
  return match?.[1] ?? null;
}

export function requireBearerToken(header: string | null): string {
  const token = bearerToken(header);
  if (!token) throw ApiError.unauthorized("缺少 Bearer session token");
  return token;
}
