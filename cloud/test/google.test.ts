import { describe, expect, it } from "vitest";

import { googleJwksFromNetwork } from "../src/google";
import { call, makeApp } from "./support";

const CLIENT_ID = "missy-test.apps.googleusercontent.com";
const NOW_SECONDS = Math.floor(Date.parse("2026-12-11T06:00:00Z") / 1000);
const NOW_MS = NOW_SECONDS * 1000;

function base64UrlEncode(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");
}

interface Signer {
  readonly jwks: unknown;
  sign(payload: Record<string, unknown>, options?: { kid?: string; key?: CryptoKey; alg?: string }): Promise<string>;
}

/** 自建 JWKS 與自簽 ID token：不連 Google，測的是驗簽邏輯本身。 */
async function makeSigner(): Promise<Signer> {
  const pair = (await crypto.subtle.generateKey(
    { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
    true,
    ["sign", "verify"],
  )) as CryptoKeyPair;
  const publicJwk = (await crypto.subtle.exportKey("jwk", pair.publicKey)) as unknown as Record<string, unknown>;
  const kid = "test-kid-1";
  return {
    jwks: { keys: [{ ...publicJwk, kid, alg: "RS256", use: "sig" }] },
    async sign(payload, options = {}) {
      const encoder = new TextEncoder();
      const header = { alg: options.alg ?? "RS256", typ: "JWT", kid: options.kid ?? kid };
      const body = `${base64UrlEncode(encoder.encode(JSON.stringify(header)))}.${base64UrlEncode(
        encoder.encode(JSON.stringify(payload)),
      )}`;
      const signature = new Uint8Array(
        await crypto.subtle.sign("RSASSA-PKCS1-v1_5", options.key ?? pair.privateKey, encoder.encode(body)),
      );
      return `${body}.${base64UrlEncode(signature)}`;
    },
  };
}

function claims(overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    iss: "https://accounts.google.com",
    aud: CLIENT_ID,
    sub: "google-sub-tom",
    email: "tom@qinghe.example",
    email_verified: true,
    iat: NOW_SECONDS - 5,
    exp: NOW_SECONDS + 600,
    ...overrides,
  };
}

function appWith(signer: Signer) {
  return makeApp({
    now: () => NOW_MS,
    google: { clientId: CLIENT_ID, jwks: async () => signer.jwks },
  });
}

describe("Google 登入", () => {
  it("JWKS 端點收到 3xx 也不跟隨轉址", async () => {
    let redirect: RequestInit["redirect"];
    const fake = async (_input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
      redirect = init?.redirect;
      return new Response(null, { status: 307, headers: { location: "https://evil.example/certs" } });
    };

    await expect(googleJwksFromNetwork(fake as typeof fetch)()).rejects.toThrow(/轉址/);
    expect(redirect).toBe("manual");
  });

  it("驗簽通過就發 Missy session token，且能拿它打受保護的路由", async () => {
    const signer = await makeSigner();
    const app = appWith(signer);
    const idToken = await signer.sign(claims());

    const login = await call<{ token: string; workspaceId: string }>(app, "POST", "/v1/auth/google", {
      json: { idToken, deviceId: "device_record_phone" },
    });

    expect(login.status).toBe(200);
    expect(login.body.workspaceId).toMatch(/^ws_g[0-9a-f]{24}$/);
    expect(login.headers.get("x-trace-id")).toMatch(/^trace_/);
    // 用同一個 token 打受保護路由：沒有這段錄音所以 404，代表不是 401。
    const probe = await call<{ error: { code: string } }>(app, "GET", "/v1/recordings/rec_google_login_probe/transcription", {
      token: login.body.token,
    });
    expect(probe.status).toBe(404);
    expect(probe.body.error.code).toBe("not_found");
  });

  it("同一個 Google 帳號重登入拿同一個 workspace；不同帳號不同 workspace", async () => {
    const signer = await makeSigner();
    const app = appWith(signer);

    const first = await call<{ workspaceId: string }>(app, "POST", "/v1/auth/google", {
      json: { idToken: await signer.sign(claims()) },
    });
    const second = await call<{ workspaceId: string }>(app, "POST", "/v1/auth/google", {
      json: { idToken: await signer.sign(claims({ exp: NOW_SECONDS + 900 })) },
    });
    const other = await call<{ workspaceId: string }>(app, "POST", "/v1/auth/google", {
      json: { idToken: await signer.sign(claims({ sub: "google-sub-other" })) },
    });

    expect(first.status).toBe(200);
    expect(second.status).toBe(200);
    expect(second.body.workspaceId).toBe(first.body.workspaceId);
    expect(other.body.workspaceId).not.toBe(first.body.workspaceId);
  });

  it("錯 aud、過期、信箱未驗證、偽簽、alg=none、未知金鑰都回 401", async () => {
    const signer = await makeSigner();
    const app = appWith(signer);
    const attacker = await makeSigner();

    const cases: { name: string; idToken: string }[] = [
      { name: "錯 aud", idToken: await signer.sign(claims({ aud: "another-client.apps.googleusercontent.com" })) },
      { name: "過期", idToken: await signer.sign(claims({ exp: NOW_SECONDS - 3600 })) },
      { name: "未驗證信箱", idToken: await signer.sign(claims({ email_verified: false })) },
      { name: "偽簽", idToken: await attacker.sign(claims()) },
      { name: "alg=none", idToken: await signer.sign(claims(), { alg: "none" }) },
      { name: "未知金鑰", idToken: await signer.sign(claims(), { kid: "kid-from-the-future" }) },
    ];

    for (const testCase of cases) {
      const response = await call<{ error: { code: string } }>(app, "POST", "/v1/auth/google", {
        json: { idToken: testCase.idToken },
      });
      expect(response.status, testCase.name).toBe(401);
      expect(response.body.error.code, testCase.name).toBe("unauthorized");
    }
  });

  it("沒設定 client ID 時 fail closed（500，不發 token）", async () => {
    const signer = await makeSigner();
    const app = makeApp({ now: () => NOW_MS });
    const response = await call<{ error: { code: string }; token?: string }>(app, "POST", "/v1/auth/google", {
      json: { idToken: await signer.sign(claims()) },
    });
    expect(response.status).toBe(500);
    expect(response.body.error.code).toBe("internal");
    expect(response.body.token).toBeUndefined();
  });

  it("不是 Bearer session 的內容不能當 Google ID token（缺 token／亂塞字串都 401 或 400）", async () => {
    const signer = await makeSigner();
    const app = appWith(signer);
    const missing = await call<{ error: { code: string } }>(app, "POST", "/v1/auth/google", { json: {} });
    const garbage = await call<{ error: { code: string } }>(app, "POST", "/v1/auth/google", {
      json: { idToken: "not-a-jwt" },
    });
    expect(missing.status).toBe(400);
    expect(garbage.status).toBe(401);
  });
});
