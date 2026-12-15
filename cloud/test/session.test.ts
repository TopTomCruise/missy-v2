import { env } from "cloudflare:test";
import { describe, expect, it } from "vitest";

import { DEVICE_A, DEVICE_B, call, createDraft, makeApp, tokenFor, uniqueWorkspace, type DraftJson } from "./support";

/**
 * 「登出所有裝置」只從 HTTP 驗：登出端點、任何一個已認證端點、登入端點與自動延長標頭。
 * 世代的欄位、DO 的表格、比對放在哪一行都是實作細節，這裡不碰。
 *
 * 端點路徑與錯誤碼來自 `contract/vectors/session-logout-all.json`（Android 之後讀同一份），
 * 雲端若悄悄改路徑或把失效回成別的碼，這裡就紅。
 */
interface SessionVector {
  readonly endpoint: {
    readonly method: string;
    readonly path: string;
    readonly success_status: number;
    readonly success_body: null;
  };
  readonly session_error: {
    readonly status: number;
    readonly code: string;
    readonly renew_header: null;
  };
}

const vectors = import.meta.glob("../../contract/vectors/session-logout-all.json", {
  eager: true,
  import: "default",
}) as Record<string, SessionVector>;

function sessionVector(): SessionVector {
  const key = Object.keys(vectors)[0];
  const loaded = key === undefined ? undefined : vectors[key];
  if (loaded === undefined) throw new Error("讀不到 contract/vectors/session-logout-all.json");
  return loaded;
}

const VECTOR = sessionVector();
/** 任何一個已認證端點都夠：沒有這場錄音時是 404，代表登入有效（401 才是失效）。 */
const PROBE = "/v1/recordings/rec_session_probe/transcription";

function base64url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");
}

/**
 * 自己簽一支 token（同一組 HMAC 密鑰）。用來說「別的版本簽出的登入」：
 * 舊版沒有世代欄位、壞掉的世代值也是這個形狀，兩者都只能從 HTTP 看到結果。
 */
async function handSignedToken(claims: Record<string, unknown>): Promise<string> {
  const encoder = new TextEncoder();
  const body = base64url(encoder.encode(JSON.stringify(claims)));
  const key = await crypto.subtle.importKey("raw", encoder.encode(env.DEV_TOKEN_SECRET), { name: "HMAC", hash: "SHA-256" }, false, [
    "sign",
  ]);
  const signature = new Uint8Array(await crypto.subtle.sign("HMAC", key, encoder.encode(`m1.${body}`)));
  return `m1.${body}.${base64url(signature)}`;
}

async function errorCode(app: ReturnType<typeof makeApp>, token: string): Promise<{ status: number; code: string | null }> {
  const response = await call<{ error?: { code?: string } }>(app, "GET", PROBE, { token });
  return { status: response.status, code: response.body.error?.code ?? null };
}

function nowSeconds(): number {
  return Math.floor(Date.now() / 1000);
}

const CLIENT_ID = "missy-test.apps.googleusercontent.com";

/** Google ID token 的自建簽章器：不連 Google，驗的是雲端對「已驗簽身分」的後續處理。 */
interface Signer {
  readonly jwks: unknown;
  sign(payload: Record<string, unknown>): Promise<string>;
}

async function makeSigner(): Promise<Signer> {
  const pair = (await crypto.subtle.generateKey(
    { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
    true,
    ["sign"],
  )) as CryptoKeyPair;
  const publicJwk = (await crypto.subtle.exportKey("jwk", pair.publicKey)) as unknown as Record<string, unknown>;
  const kid = "test-kid-1";
  return {
    jwks: { keys: [{ ...publicJwk, kid, alg: "RS256", use: "sig" }] },
    async sign(payload) {
      const encoder = new TextEncoder();
      const header = { alg: "RS256", typ: "JWT", kid };
      const body = `${base64url(encoder.encode(JSON.stringify(header)))}.${base64url(encoder.encode(JSON.stringify(payload)))}`;
      const signature = new Uint8Array(await crypto.subtle.sign("RSASSA-PKCS1-v1_5", pair.privateKey, encoder.encode(body)));
      return `${body}.${base64url(signature)}`;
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
    iat: nowSeconds() - 5,
    exp: nowSeconds() + 600,
    ...overrides,
  };
}

function appWith(signer: Signer) {
  return makeApp({ google: { clientId: CLIENT_ID, jwks: async () => signer.jwks } });
}

async function googleLogin(
  app: ReturnType<typeof makeApp>,
  signer: Signer,
  options: { deviceId?: string; claims?: Record<string, unknown>; bindings?: Record<string, string> } = {},
): Promise<{ status: number; token: string | null; workspaceId: string | null; code: string | null }> {
  const response = await call<{ token?: string; workspaceId?: string; error?: { code: string } }>(
    app,
    "POST",
    "/v1/auth/google",
    {
      json: {
        idToken: await signer.sign(options.claims ?? claims()),
        ...(options.deviceId === undefined ? {} : { deviceId: options.deviceId }),
      },
      ...(options.bindings === undefined ? {} : { bindings: options.bindings }),
    },
  );
  return {
    status: response.status,
    token: response.body.token ?? null,
    workspaceId: response.body.workspaceId ?? null,
    code: response.body.error?.code ?? null,
  };
}

describe("登出所有裝置", () => {
  it("回 204，這個帳號先前發出的登入全部 401（含呼叫的這台）", async () => {
    const workspace = uniqueWorkspace("ws_logout");
    const app = makeApp();
    const caller = await tokenFor(workspace, DEVICE_A);
    const otherPhone = await tokenFor(workspace, DEVICE_B);

    // 兩支登入本來都有效：沒有這場錄音所以 404，不是 401。
    expect(await errorCode(app, caller)).toEqual({ status: 404, code: "not_found" });
    expect(await errorCode(app, otherPhone)).toEqual({ status: 404, code: "not_found" });

    const logout = await call(app, VECTOR.endpoint.method, VECTOR.endpoint.path, { token: caller });
    expect(logout.status).toBe(VECTOR.endpoint.success_status);
    expect(logout.body).toBeUndefined();
    expect(logout.headers.get("x-missy-session")).toBeNull();

    for (const token of [caller, otherPhone]) {
      const after = await call<{ error: { code: string } }>(app, "GET", PROBE, { token });
      expect(after.status).toBe(VECTOR.session_error.status);
      expect(after.body.error.code).toBe(VECTOR.session_error.code);
      expect(after.headers.get("x-missy-session")).toBeNull();
    }
  });

  it("舊版沒有世代欄位的登入，升級後照常可用（視為世代 0）", async () => {
    const workspace = uniqueWorkspace("ws_legacy");
    const app = makeApp();
    const legacy = await handSignedToken({ wid: workspace, did: DEVICE_A, exp: nowSeconds() + 3600 });

    // 升級前發出的登入不會因為改版全部失效。
    expect(await errorCode(app, legacy)).toEqual({ status: 404, code: "not_found" });

    // 而且它就是世代 0：登出所有裝置之後，這支舊登入也一起失效。
    const caller = await tokenFor(workspace, DEVICE_B);
    expect((await call(app, VECTOR.endpoint.method, VECTOR.endpoint.path, { token: caller })).status).toBe(204);
    expect(await errorCode(app, legacy)).toEqual({ status: 401, code: "unauthorized" });
  });

  it("登出後拿舊登入去觸發自動延長：401，拿不到新登入", async () => {
    const workspace = uniqueWorkspace("ws_renew");
    const app = makeApp();
    // 剩不到 29 天 → 本來每個請求都會換一支新的。
    const shortLived = await tokenFor(workspace, DEVICE_A, 3600);

    const before = await call(app, "GET", PROBE, { token: shortLived });
    expect(before.status).toBe(404);
    const renewedBeforeLogout = before.headers.get("x-missy-session");
    expect(renewedBeforeLogout).not.toBeNull();
    if (renewedBeforeLogout === null) throw new Error("回應沒有帶新登入");

    const caller = await tokenFor(workspace, DEVICE_B);
    expect((await call(app, VECTOR.endpoint.method, VECTOR.endpoint.path, { token: caller })).status).toBe(204);

    // 登出前換到的登入也是舊世代：一起失效（撤銷不是只針對某一支 token）。
    for (const token of [shortLived, renewedBeforeLogout]) {
      const after = await call<{ error: { code: string } }>(app, "GET", PROBE, { token });
      expect(after.status).toBe(401);
      expect(after.body.error.code).toBe(VECTOR.session_error.code);
      expect(after.headers.get("x-missy-session")).toBeNull();
    }
  });

  it("重送登出所有裝置不會多撤一次：重送之前才登入的裝置不受影響", async () => {
    const signer = await makeSigner();
    const app = appWith(signer);
    const first = await googleLogin(app, signer, { deviceId: DEVICE_A });
    expect(first.status).toBe(200);
    if (first.token === null) throw new Error("第一次登入沒有拿到 token");

    expect((await call(app, VECTOR.endpoint.method, VECTOR.endpoint.path, { token: first.token })).status).toBe(204);

    // 登出之後才登入的裝置：不能因為一則延遲的重送而被一起撤銷。
    const second = await googleLogin(app, signer, { deviceId: DEVICE_B });
    expect(second.status).toBe(200);
    if (second.token === null) throw new Error("重新登入沒有拿到 token");

    const replay = await call<{ error: { code: string } }>(app, VECTOR.endpoint.method, VECTOR.endpoint.path, {
      token: first.token,
    });
    expect(replay.status).toBe(VECTOR.session_error.status);
    expect(replay.body.error.code).toBe(VECTOR.session_error.code);
    expect(replay.headers.get("x-missy-session")).toBeNull();

    expect((await call(app, "GET", PROBE, { token: second.token })).status).toBe(404);
  });

  it("登出後重新 Google 登入：新世代的登入可用，資料都在", async () => {
    const signer = await makeSigner();
    const app = appWith(signer);
    const login = await googleLogin(app, signer, { deviceId: DEVICE_A });
    expect(login.status).toBe(200);
    if (login.token === null) throw new Error("登入沒有拿到 token");
    const draft = await createDraft(app, login.token, "rec_logout_relogin");

    expect((await call(app, VECTOR.endpoint.method, VECTOR.endpoint.path, { token: login.token })).status).toBe(204);
    expect((await call(app, "GET", `/v1/drafts/${draft.draftId}`, { token: login.token })).status).toBe(401);

    const again = await googleLogin(app, signer, { deviceId: DEVICE_A });
    expect(again.status).toBe(200);
    expect(again.workspaceId).toBe(login.workspaceId);
    if (again.token === null) throw new Error("重新登入沒有拿到 token");

    const readBack = await call<DraftJson>(app, "GET", `/v1/drafts/${draft.draftId}`, { token: again.token });
    expect(readBack.status).toBe(200);
    expect(readBack.body.draftId).toBe(draft.draftId);
    expect(readBack.body.revision).toBe(draft.revision);
  });

  it("A 帳號登出所有裝置不影響 B 帳號", async () => {
    const signer = await makeSigner();
    const app = appWith(signer);
    const bindings = { ALLOWED_GOOGLE_EMAILS: "tom@qinghe.example,lin@qinghe.example" };
    const a = await googleLogin(app, signer, { deviceId: DEVICE_A, bindings });
    const b = await googleLogin(app, signer, {
      deviceId: DEVICE_B,
      bindings,
      claims: claims({ sub: "google-sub-lin", email: "lin@qinghe.example" }),
    });
    expect(a.workspaceId).not.toBe(b.workspaceId);
    if (a.token === null || b.token === null) throw new Error("登入沒有拿到 token");

    expect((await call(app, VECTOR.endpoint.method, VECTOR.endpoint.path, { token: a.token })).status).toBe(204);
    expect((await call(app, "GET", PROBE, { token: a.token })).status).toBe(401);
    // B 的登入與它的資料都沒有被碰到。
    expect((await call(app, "GET", PROBE, { token: b.token })).status).toBe(404);
  });

  it("世代欄位壞掉的登入一律 401，不會被當成 0", async () => {
    const app = makeApp();
    const workspace = uniqueWorkspace("ws_bad_gen");
    const exp = nowSeconds() + 3600;
    for (const generation of [-1, 1.5, "0", null]) {
      const token = await handSignedToken({ wid: workspace, did: DEVICE_A, exp, gen: generation });
      expect(await errorCode(app, token), `gen=${String(generation)}`).toEqual({
        status: VECTOR.session_error.status,
        code: VECTOR.session_error.code,
      });
    }
  });

  it("登出所有裝置之後，Google 名單照舊：名單內的帳號重新登入，名單外仍 403", async () => {
    const signer = await makeSigner();
    const app = appWith(signer);
    const listed = await googleLogin(app, signer, { deviceId: DEVICE_A });
    if (listed.token === null) throw new Error("名單內的帳號登入失敗");
    expect((await call(app, VECTOR.endpoint.method, VECTOR.endpoint.path, { token: listed.token })).status).toBe(204);

    // 名單外：仍然是 403，而且拿不到登入（不會因為剛登出所有裝置就變成 401/200）。
    const outsider = await googleLogin(app, signer, {
      claims: claims({ sub: "google-sub-outside", email: "outside@qinghe.example" }),
    });
    expect(outsider.status).toBe(403);
    expect(outsider.code).toBe("forbidden");
    expect(outsider.token).toBeNull();

    const relisted = await googleLogin(app, signer, { deviceId: DEVICE_A });
    expect(relisted.status).toBe(200);
  });
});
