import { create, toJson } from "@bufbuild/protobuf";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";

import { GmailConnectionSchema, GmailConnectionState } from "../../contract/gen/ts/missy/v2/gmail_pb.js";

import { base64UrlDecode } from "./auth";
import { ApiError } from "./errors";
import type { GoogleOAuthClient } from "./google";
import type { WorkspaceId } from "./ids";

/**
 * Gmail 連接（T1.5）：一個 workspace 只有一個連接，憑證加密後只存在該帳號的 WorkspaceDO。
 * 這裡不放任何外呼（URL 與 fetch 都在 google.ts），只做「加密、狀態投影、取 access token」。
 *
 * refresh token／access token／授權碼永遠不會出現在回應、日誌或錯誤訊息：
 * 回應只由 `gmailStatusJson` 產生（四個欄位），錯誤訊息也只有固定的中文句子。
 */

export interface GmailConnectionRecord {
  readonly state: GmailConnectionState;
  readonly googleAccountEmail: string;
  readonly scopes: readonly string[];
  /** ISO 時間；重送同一個 client_mutation_id 時用來回同一個結果。 */
  readonly connectedAt: string;
  /** 密文；已過期時為 null（撤銷或失敗後沒有再用的理由）。 */
  readonly refreshTokenSealed: string | null;
  readonly accessTokenSealed: string | null;
  readonly accessTokenExpiresAt: string | null;
  readonly clientMutationId: string;
}

export type GmailSecretPurpose = "refresh" | "access";

/** 與 DEV_TOKEN_SECRET 同一條底線：太短的金鑰等於可被離線暴力破解，寧可整個流程 fail closed。 */
const MIN_ENCRYPTION_SECRET_LENGTH = 32;
const IV_BYTES = 12;
const encoder = new TextEncoder();

function base64UrlEncode(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");
}

/**
 * 設定齊不齊要在任何外呼之前就檢查：先換到權杖才發現存不下來，等於白拿一組憑證。
 * 連接路線先呼叫這個，缺金鑰就完全不打 Google。
 */
export function assertGmailEncryptionSecret(secret: string | undefined): string {
  if (typeof secret !== "string" || secret.length < MIN_ENCRYPTION_SECRET_LENGTH) {
    throw new ApiError(
      "internal",
      `伺服器設定錯誤：GMAIL_TOKEN_ENCRYPTION_KEY 未設定或短於 ${MIN_ENCRYPTION_SECRET_LENGTH} 字元`,
      { status: 500 },
    );
  }
  return secret;
}

function additionalData(workspaceId: WorkspaceId, purpose: GmailSecretPurpose): Uint8Array {
  // 密文綁定租戶與欄位：換到別的 workspace 或把 access 密文塞進 refresh 欄位都解不開。
  return encoder.encode(`missy:gmail:v1:${workspaceId}:${purpose}`);
}

async function tokenKey(input: {
  readonly secret: string;
  readonly workspaceId: WorkspaceId;
  readonly purpose: GmailSecretPurpose;
}): Promise<CryptoKey> {
  const material = await crypto.subtle.importKey("raw", encoder.encode(input.secret), "HKDF", false, ["deriveKey"]);
  return crypto.subtle.deriveKey(
    {
      name: "HKDF",
      hash: "SHA-256",
      // 加鹽與 info 都包含 workspace 與用途：不同租戶、不同欄位的金鑰互不相通。
      salt: encoder.encode(`missy:gmail:v1:${input.workspaceId}`),
      info: encoder.encode(input.purpose),
    },
    material,
    { name: "AES-GCM", length: 256 },
    false,
    ["encrypt", "decrypt"],
  );
}

/** 加密一個權杖：AES-GCM，回傳 base64url(iv ‖ ciphertext)。 */
export async function sealGmailSecret(input: {
  readonly secret: string | undefined;
  readonly workspaceId: WorkspaceId;
  readonly purpose: GmailSecretPurpose;
  readonly plaintext: string;
}): Promise<string> {
  const secret = assertGmailEncryptionSecret(input.secret);
  const key = await tokenKey({ secret, workspaceId: input.workspaceId, purpose: input.purpose });
  const iv = crypto.getRandomValues(new Uint8Array(IV_BYTES));
  const sealed = new Uint8Array(
    await crypto.subtle.encrypt(
      { name: "AES-GCM", iv, additionalData: additionalData(input.workspaceId, input.purpose) },
      key,
      encoder.encode(input.plaintext),
    ),
  );
  const packed = new Uint8Array(iv.length + sealed.length);
  packed.set(iv, 0);
  packed.set(sealed, iv.length);
  return base64UrlEncode(packed);
}

/** 解密；金鑰換過或密文壞掉回 null（呼叫端一律當作「沒有憑證」，不猜）。 */
export async function openGmailSecret(input: {
  readonly secret: string | undefined;
  readonly workspaceId: WorkspaceId;
  readonly purpose: GmailSecretPurpose;
  readonly sealed: string;
}): Promise<string | null> {
  const secret = assertGmailEncryptionSecret(input.secret);
  const packed = base64UrlDecode(input.sealed);
  if (packed === null || packed.length <= IV_BYTES) return null;
  const key = await tokenKey({ secret, workspaceId: input.workspaceId, purpose: input.purpose });
  try {
    const plaintext = await crypto.subtle.decrypt(
      {
        name: "AES-GCM",
        iv: packed.slice(0, IV_BYTES),
        additionalData: additionalData(input.workspaceId, input.purpose),
      },
      key,
      packed.slice(IV_BYTES),
    );
    return new TextDecoder().decode(plaintext);
  } catch {
    return null;
  }
}

/**
 * 狀態端點唯一出口：三態共用這一個函式，避免「未連接」在兩個地方各拼一份。
 * 已連接帶信箱、已授權 scope 與連接時間；已過期保留同一組顯示資訊（才知道是哪個帳號要重連）。
 */
export function gmailStatusJson(record: GmailConnectionRecord | null): unknown {
  if (record === null) {
    return toJson(GmailConnectionSchema, create(GmailConnectionSchema, { state: GmailConnectionState.NOT_CONNECTED }));
  }
  return toJson(
    GmailConnectionSchema,
    create(GmailConnectionSchema, {
      state: record.state,
      googleAccountEmail: record.googleAccountEmail,
      scopes: [...record.scopes],
      connectedAt: timestampFromDate(new Date(record.connectedAt)),
    }),
  );
}

/** 給 #61 讀信用：拿不到有效權杖時回明確原因，不靜默回空字串。
 * `stale`＝刷新途中使用者重新連接了，呼叫端直接用新的連接再取一次即可。 */
export type GmailAccessFailure = "not_connected" | "expired" | "upstream" | "stale";

export type GmailAccessResult =
  | { readonly ok: true; readonly accessToken: string }
  | { readonly ok: false; readonly failure: GmailAccessFailure };

/** 連接紀錄怎麼讀寫：HTTP 路由走 DO 的 RPC，背景讀信直接讀自己的 SQLite。 */
export interface GmailConnectionStore {
  connection(): Promise<GmailConnectionRecord | null>;
  saveAccessToken(input: {
    readonly accessTokenSealed: string;
    readonly accessTokenExpiresAt: string;
    readonly expectedClientMutationId: string;
  }): Promise<unknown>;
  markExpired(expectedClientMutationId: string): Promise<boolean>;
}

export interface GmailAccessDeps {
  readonly store: GmailConnectionStore;
  readonly workspaceId: WorkspaceId;
  readonly client: GoogleOAuthClient;
  readonly encryptionSecret: string | undefined;
  readonly nowMs: number;
  /** Gmail 剛回 401：快取的 access token 不用了，直接換新的。 */
  readonly forceRefresh?: boolean;
}

/** 快取剩不到 60 秒就先換，避免「剛拿到就過期」的邊界。 */
const ACCESS_TOKEN_SKEW_MS = 60_000;

async function expireConnection(deps: GmailAccessDeps, record: GmailConnectionRecord): Promise<GmailAccessResult> {
  // 先標記再回錯：狀態端點與下一個呼叫端看到的是同一件事，不會各自重試一次死權杖。
  // 標記帶上這一版連接：外呼回來時使用者已經重新連接，就碰不到新的憑證。
  const applied = await deps.store.markExpired(record.clientMutationId);
  return applied ? { ok: false, failure: "expired" } : { ok: false, failure: "stale" };
}

/**
 * 取得有效的 access token（#61 讀信的唯一起點）：
 * 快取還有效就直接用；否則用 refresh token 換新的並存回密文。
 * Google 回 invalid_grant＝授權真的沒了：把連接標成已過期並回 `expired`；
 * 只是連不上就回 `upstream`，不改狀態（暫時失敗不能讓使用者被強迫重新授權）。
 */
export async function gmailAccessToken(deps: GmailAccessDeps): Promise<GmailAccessResult> {
  const record = await deps.store.connection();
  if (record === null) return { ok: false, failure: "not_connected" };
  if (record.state !== GmailConnectionState.CONNECTED) return { ok: false, failure: "expired" };

  if (deps.forceRefresh !== true && record.accessTokenSealed !== null && record.accessTokenExpiresAt !== null) {
    const expiresAt = Date.parse(record.accessTokenExpiresAt);
    if (Number.isFinite(expiresAt) && expiresAt - deps.nowMs > ACCESS_TOKEN_SKEW_MS) {
      const cached = await openGmailSecret({
        secret: deps.encryptionSecret,
        workspaceId: deps.workspaceId,
        purpose: "access",
        sealed: record.accessTokenSealed,
      });
      if (cached !== null) return { ok: true, accessToken: cached };
    }
  }

  if (record.refreshTokenSealed === null) return expireConnection(deps, record);
  const refreshToken = await openGmailSecret({
    secret: deps.encryptionSecret,
    workspaceId: deps.workspaceId,
    purpose: "refresh",
    sealed: record.refreshTokenSealed,
  });
  if (refreshToken === null) return expireConnection(deps, record);

  const refreshed = await deps.client.refreshAccessToken(refreshToken);
  if (!refreshed.ok) {
    return refreshed.failure === "invalid_grant" ? expireConnection(deps, record) : { ok: false, failure: "upstream" };
  }
  const sealed = await sealGmailSecret({
    secret: deps.encryptionSecret,
    workspaceId: deps.workspaceId,
    purpose: "access",
    plaintext: refreshed.value.accessToken,
  });
  // 只是快取：比對版本後才寫，寫不進去（使用者剛重連）就丟掉，下次用新的連接再取。
  await deps.store.saveAccessToken({
    accessTokenSealed: sealed,
    accessTokenExpiresAt: new Date(deps.nowMs + refreshed.value.expiresInSeconds * 1000).toISOString(),
    expectedClientMutationId: record.clientMutationId,
  });
  return { ok: true, accessToken: refreshed.value.accessToken };
}
