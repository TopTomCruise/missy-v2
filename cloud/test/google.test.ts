import { env } from "cloudflare:test";
import { describe, expect, it } from "vitest";

import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { signSessionToken } from "../src/auth";
import { googleJwksFromNetwork } from "../src/google";
import { DeviceId, WorkspaceId } from "../src/ids";
import { createFakeProviders } from "../src/providers/index";
import { call, createDraft, draftRequestJson, makeApp, uniqueWorkspace } from "./support";

const CLIENT_ID = "missy-test.apps.googleusercontent.com";
const NOW_SECONDS = Math.floor(Date.parse("2026-12-11T06:00:00Z") / 1000);
const NOW_MS = NOW_SECONDS * 1000;
const SECRET = env.DEV_TOKEN_SECRET;
/** 規格上的秒數直接寫在這裡：不從被測程式讀常數，否則測試跟自己比對。 */
const THIRTY_DAYS = 2_592_000;
const TWENTY_NINE_DAYS = 2_505_600;
const RENEW_PROBE = "/v1/drafts/draft_renew_probe";

/** 可調時鐘：`deps.now` 固定在同一個起點，測試要跨日時自己撥。 */
function clock(startMs: number): { now: () => number; set: (ms: number) => void } {
  let current = startMs;
  return {
    now: () => current,
    set: (ms: number) => {
      current = ms;
    },
  };
}

/** 簽一支登入（等同 `/v1/dev/session` 會簽出的東西），時間固定在 NOW_SECONDS。 */
async function sessionToken(
  workspace: string,
  options: { device?: string | null; ttlSeconds?: number } = {},
): Promise<string> {
  const workspaceId = WorkspaceId.parse(workspace);
  if (!workspaceId) throw new Error(`測試用了不合法的 workspace id：${workspace}`);
  const device = options.device === undefined ? "device_record_phone" : options.device;
  const deviceId = device === null ? null : DeviceId.parse(device);
  if (device !== null && !deviceId) throw new Error(`測試用了不合法的 device id：${device}`);
  return signSessionToken(
    SECRET,
    { workspaceId, deviceId, ...(options.ttlSeconds === undefined ? {} : { ttlSeconds: options.ttlSeconds }) },
    NOW_SECONDS,
  );
}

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

  it("Google 登入發出的登入維持 30 天", async () => {
    const signer = await makeSigner();
    const time = clock(NOW_MS);
    const app = makeApp({ now: time.now, google: { clientId: CLIENT_ID, jwks: async () => signer.jwks } });
    const login = await call<{ token: string }>(app, "POST", "/v1/auth/google", {
      json: { idToken: await signer.sign(claims()), deviceId: "device_record_phone" },
    });
    expect(login.status).toBe(200);

    // 第 30 天差一秒還在，超過 30 天就過期（12 小時的預設值在這一步就會紅）。
    time.set(NOW_MS + (THIRTY_DAYS - 1) * 1000);
    const stillValid = await call(app, "GET", RENEW_PROBE, { token: login.body.token });
    expect(stillValid.status).toBe(404);

    time.set(NOW_MS + (THIRTY_DAYS + 1) * 1000);
    const expired = await call(app, "GET", RENEW_PROBE, { token: login.body.token });
    expect(expired.status).toBe(401);
  });

  it("剩不到 29 天的登入，下一個請求就換成新的 30 天", async () => {
    const workspace = uniqueWorkspace();
    const time = clock(NOW_MS);
    const app = makeApp({ now: time.now });
    const old = await sessionToken(workspace, { ttlSeconds: 12 * 60 * 60 });

    const first = await call(app, "GET", RENEW_PROBE, { token: old });
    expect(first.status).toBe(404);
    const renewed = first.headers.get("x-missy-session");
    expect(renewed).not.toBeNull();
    if (renewed === null) throw new Error("回應沒有帶新登入");

    // 舊登入 12 小時就過期；換來的新登入不用重新登入也能繼續用。
    time.set(NOW_MS + 13 * 60 * 60 * 1000);
    expect((await call(app, "GET", RENEW_PROBE, { token: old })).status).toBe(401);
    const afterOldExpiry = await call(app, "GET", RENEW_PROBE, { token: renewed });
    expect(afterOldExpiry.status).toBe(404);

    // 剛換完還剩 29 天以上：同一支手機一天最多換一次。
    expect(afterOldExpiry.headers.get("x-missy-session")).toBeNull();

    // 新登入自己也是 30 天。
    time.set(NOW_MS + (THIRTY_DAYS + 1) * 1000);
    expect((await call(app, "GET", RENEW_PROBE, { token: renewed })).status).toBe(401);
  });

  it("剩剛好 29 天：不換", async () => {
    const time = clock(NOW_MS);
    const app = makeApp({ now: time.now });
    const token = await sessionToken(uniqueWorkspace(), { ttlSeconds: TWENTY_NINE_DAYS });

    const response = await call(app, "GET", RENEW_PROBE, { token });
    expect(response.status).toBe(404);
    expect(response.headers.get("x-missy-session")).toBeNull();
  });

  it("剩 29 天差一秒：換", async () => {
    const time = clock(NOW_MS);
    const app = makeApp({ now: time.now });
    const token = await sessionToken(uniqueWorkspace(), { ttlSeconds: TWENTY_NINE_DAYS - 1 });

    const response = await call(app, "GET", RENEW_PROBE, { token });
    expect(response.status).toBe(404);
    const renewed = response.headers.get("x-missy-session");
    expect(renewed).not.toBeNull();
    if (renewed === null) throw new Error("回應沒有帶新登入");
    expect((await call(app, "GET", RENEW_PROBE, { token: renewed })).status).toBe(404);
  });

  it("剩 29 天多一秒：不換", async () => {
    const time = clock(NOW_MS);
    const app = makeApp({ now: time.now });
    const token = await sessionToken(uniqueWorkspace(), { ttlSeconds: TWENTY_NINE_DAYS + 1 });

    const response = await call(app, "GET", RENEW_PROBE, { token });
    expect(response.status).toBe(404);
    expect(response.headers.get("x-missy-session")).toBeNull();
  });

  it("換到的登入是同一個 workspace、同一個裝置", async () => {
    const workspaceA = uniqueWorkspace();
    const workspaceB = uniqueWorkspace();
    const time = clock(NOW_MS);
    const app = makeApp({ now: time.now });
    const tokenA = await sessionToken(workspaceA, { ttlSeconds: 3600 });
    const tokenB = await sessionToken(workspaceB, { ttlSeconds: 3600 });
    const draft = await createDraft(app, tokenA, "rec_renew_workspace");

    const readOwn = await call(app, "GET", `/v1/drafts/${draft.draftId}`, { token: tokenA });
    const renewedA = readOwn.headers.get("x-missy-session");
    expect(renewedA).not.toBeNull();
    if (renewedA === null) throw new Error("A 沒有拿到新登入");
    // 同一個 workspace：換到的登入讀得到原本的草稿。
    expect((await call(app, "GET", `/v1/drafts/${draft.draftId}`, { token: renewedA })).status).toBe(200);

    // 同一個裝置：草稿建立要求 session 帶裝置 id，換發不會把它弄丟。
    const created = await call(app, "POST", "/v1/recordings/rec_renew_device/draft", {
      token: renewedA,
      json: draftRequestJson(),
    });
    expect(created.status).toBe(201);

    // 換發沒有把 workspace 挪到別的地方：B 換到的登入讀不到 A 的草稿。
    const bRenewed = await call(app, "GET", RENEW_PROBE, { token: tokenB });
    const renewedB = bRenewed.headers.get("x-missy-session");
    expect(renewedB).not.toBeNull();
    if (renewedB === null) throw new Error("B 沒有拿到新登入");
    expect((await call(app, "GET", `/v1/drafts/${draft.draftId}`, { token: renewedB })).status).toBe(404);
  });

  it("登入裡沒有裝置 id，新的也沒有，不自己補", async () => {
    const time = clock(NOW_MS);
    const app = makeApp({ now: time.now });
    const token = await sessionToken(uniqueWorkspace(), { device: null, ttlSeconds: 3600 });

    // 沒有裝置 id 的登入不能建草稿（400）；這也證明換發不會自己補一個進去。
    const rejected = await call<{ error: { code: string } }>(app, "POST", "/v1/recordings/rec_renew_anonymous/draft", {
      token,
      json: draftRequestJson(),
    });
    expect(rejected.status).toBe(400);
    const renewed = rejected.headers.get("x-missy-session");
    expect(renewed).not.toBeNull();
    if (renewed === null) throw new Error("回應沒有帶新登入");

    const again = await call<{ error: { code: string } }>(app, "POST", "/v1/recordings/rec_renew_anonymous/draft", {
      token: renewed,
      json: draftRequestJson(),
    });
    expect(again.status).toBe(400);
  });

  it("登入有效但這次請求失敗（404、502）也照樣換新", async () => {
    const time = clock(NOW_MS);
    const app = makeApp({
      now: time.now,
      providers: createFakeProviders({ llm: { failure: SummarizeFailure.UPSTREAM_UNAVAILABLE } }),
    });

    const missing = await call(app, "GET", RENEW_PROBE, {
      token: await sessionToken(uniqueWorkspace(), { ttlSeconds: 3600 }),
    });
    expect(missing.status).toBe(404);
    expect(missing.headers.get("x-missy-session")).not.toBeNull();

    const upstream = await call(app, "POST", "/v1/recordings/rec_renew_upstream/draft", {
      token: await sessionToken(uniqueWorkspace(), { ttlSeconds: 3600 }),
      json: draftRequestJson(),
    });
    expect(upstream.status).toBe(502);
    expect(upstream.headers.get("x-missy-session")).not.toBeNull();
  });

  it("同時好幾個請求都拿到新登入，每一個都有效", async () => {
    const time = clock(NOW_MS);
    const app = makeApp({ now: time.now });
    const old = await sessionToken(uniqueWorkspace(), { ttlSeconds: 3600 });

    const responses = await Promise.all([0, 1, 2].map(() => call(app, "GET", RENEW_PROBE, { token: old })));
    const renewed = responses.map((response) => response.headers.get("x-missy-session"));
    expect(renewed).toHaveLength(3);
    for (const token of renewed) {
      expect(token).not.toBeNull();
      if (token === null) throw new Error("有一個請求沒有拿到新登入");
      expect((await call(app, "GET", RENEW_PROBE, { token })).status).toBe(404);
    }
  });

  it("登入端點的回應不帶 x-missy-session", async () => {
    const signer = await makeSigner();
    const time = clock(NOW_MS);
    const app = makeApp({ now: time.now, google: { clientId: CLIENT_ID, jwks: async () => signer.jwks } });

    const google = await call(app, "POST", "/v1/auth/google", { json: { idToken: await signer.sign(claims()) } });
    expect(google.status).toBe(200);
    expect(google.headers.get("x-missy-session")).toBeNull();

    const dev = await call<{ token: string }>(app, "POST", "/v1/dev/session", {
      json: { workspaceId: "ws_dev_renew_check" },
    });
    expect(dev.status).toBe(200);
    expect(dev.headers.get("x-missy-session")).toBeNull();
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
