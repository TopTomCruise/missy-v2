import { env } from "cloudflare:test";
import { describe, expect, it } from "vitest";

import { createApp } from "../src/app";
import { createFakeProviders } from "../src/providers/index";
import { createSonioxSttClient, type SttClient } from "../src/providers/stt";
import { ZdrEndpoint, whitelistedSpecs } from "../src/providers/zdr";

import { DEVICE_A, DEVICE_B, call, createDraft, makeApp, quotaUsage, resetGlobalUsage, tokenFor, uniqueWorkspace, type DraftJson } from "./support";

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
/** 30 天：還不到換發門檻（剩不到 29 天），所以中介層不會先替請求驗世代。 */
const THIRTY_DAYS = 30 * 24 * 60 * 60;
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

  // ---------------------------------------------------------------- 授權前的副作用（退修回歸）
  //
  // 世代比對在 `WorkspaceDO.authorize()`；下面兩類路徑原本在那之前就產生副作用，
  // 已撤銷的登入可以把全域額度燒光（別的帳號被 429）或靠早退換到新登入續命。

  it("已撤銷的登入不能先扣全域音訊配額或叫上游轉寫", async () => {
    await resetGlobalUsage();
    const workspace = uniqueWorkspace("ws_seg_revoked");
    let sttCalls = 0;
    const base = createFakeProviders();
    const countingStt: SttClient = {
      async transcribe(input) {
        sttCalls += 1;
        return base.stt.transcribe(input);
      },
      async submit(input) {
        sttCalls += 1;
        return base.stt.submit(input);
      },
      async poll(input) {
        return base.stt.poll(input);
      },
      async discard(input) {
        return base.stt.discard(input);
      },
    };
    const app = createApp({ providers: { stt: countingStt, llm: base.llm, judgement: base.judgement } });
    // 剛登入不到一天：不需要換發，所以中介層不會替這條請求先驗世代——
    // 這條測試因此只驗「segment 路由自己有沒有在扣配額／外呼之前先驗」。
    const token = await tokenFor(workspace, DEVICE_A, THIRTY_DAYS);
    expect((await call(app, VECTOR.endpoint.method, VECTOR.endpoint.path, { token })).status).toBe(204);

    const upload = await call(app, "PUT", "/v1/recordings/rec_revoked_seg/segments/0", {
      token,
      raw: new Uint8Array([1, 2, 3, 4]),
      headers: { "x-recording-started-at": "1797000000000", "x-local-digest": "sha256_revoked_0", "x-segment-start-ms": "0", "x-segment-end-ms": "600000" },
    });
    expect(upload.status).toBe(401);
    expect(await quotaUsage(), "已撤銷的登入不應扣掉全域音訊配額").toEqual({ audioMs: 0, tokens: 0 });
    expect(sttCalls, "已撤銷的登入不應觸發上游轉寫").toBe(0);
  });

  it("已撤銷的登入連 Soniox 的檔案上傳都不該發生", async () => {
    await resetGlobalUsage();
    const workspace = uniqueWorkspace("ws_seg_revoked_soniox");
    const upstreamRequests: string[] = [];
    const fakeFetch: typeof fetch = async (input, init) => {
      const url = typeof input === "string" ? input : input instanceof URL ? input.href : input.url;
      upstreamRequests.push(`${init?.method ?? "GET"} ${url}`);
      return new Response(JSON.stringify({ id: "file_revoked_123" }), {
        status: 200,
        headers: { "content-type": "application/json" },
      });
    };
    const spec = whitelistedSpecs().find((entry) => entry.kind === "stt");
    if (spec === undefined) throw new Error("ZDR 白名單少了 STT");
    const app = createApp({
      providers: {
        stt: createSonioxSttClient(ZdrEndpoint.approve(spec), { apiKey: "fake-soniox-key-for-test", fetch: fakeFetch, retryDelayMs: 0 }),
        llm: createFakeProviders().llm,
        judgement: createFakeProviders().judgement,
      },
    });
    const token = await tokenFor(workspace, DEVICE_A, THIRTY_DAYS);
    expect((await call(app, VECTOR.endpoint.method, VECTOR.endpoint.path, { token })).status).toBe(204);

    const upload = await call(app, "PUT", "/v1/recordings/rec_revoked_soniox/segments/0", {
      token,
      raw: new Uint8Array(64_000),
      headers: { "x-recording-started-at": "1797000000000", "x-local-digest": "sha256_revoked_soniox", "x-segment-start-ms": "0", "x-segment-end-ms": "60000" },
    });
    expect(upload.status).toBe(401);
    expect(upstreamRequests, "已撤銷的登入不應先對 Soniox 發出外呼").toEqual([]);
    expect(await quotaUsage(), "已撤銷的登入不應留下未結算的預留配額").toEqual({ audioMs: 0, tokens: 0 });
  });

  it("A 帳號撤銷後不能耗掉 B 帳號的全天上限", async () => {
    await resetGlobalUsage();
    const wsA = uniqueWorkspace("ws_dos_a");
    const wsB = uniqueWorkspace("ws_dos_b");
    const app = makeApp();
    const tokenA = await tokenFor(wsA, DEVICE_A, THIRTY_DAYS);
    const tokenB = await tokenFor(wsB, DEVICE_B, THIRTY_DAYS);
    expect((await call(app, VECTOR.endpoint.method, VECTOR.endpoint.path, { token: tokenA })).status).toBe(204);

    // 全域上限 10 分鐘；A 拿已撤銷的登入送一段 10 分鐘音訊。
    await call(app, "PUT", "/v1/recordings/rec_dos_a/segments/0", {
      token: tokenA,
      raw: new Uint8Array([1, 2, 3, 4]),
      headers: { "x-recording-started-at": "1797000000000", "x-local-digest": "sha256_dos_a", "x-segment-start-ms": "0", "x-segment-end-ms": "600000" },
      bindings: { AUDIO_MINUTES_PER_DAY: "10" },
    });

    const bUpload = await call(app, "PUT", "/v1/recordings/rec_dos_b/segments/0", {
      token: tokenB,
      raw: new Uint8Array([1, 2, 3, 4]),
      headers: { "x-recording-started-at": "1797000000000", "x-local-digest": "sha256_dos_b", "x-segment-start-ms": "0", "x-segment-end-ms": "60000" },
      bindings: { AUDIO_MINUTES_PER_DAY: "10" },
    });
    expect(bUpload.status, "A 已撤銷的登入不應耗盡全域配額影響 B").toBe(202);
  });

  it("已撤銷的登入在還沒進 DO 的路徑上也是 401，不會換到新登入", async () => {
    const workspace = uniqueWorkspace("ws_renew_leak");
    const app = makeApp();
    const token = await tokenFor(workspace, DEVICE_A, 3600);
    expect((await call(app, VECTOR.endpoint.method, VECTOR.endpoint.path, { token })).status).toBe(204);

    // 這三條都在碰 WorkspaceDO 之前就會回：400（驗參數）、400（空本文）、404（沒有這條路由）。
    // 世代一看就知道是撤銷的，所以跟過期一樣直接 401，也拿不到新登入。
    const badDraft = await call<{ error: { code: string } }>(app, "POST", "/v1/recordings/rec_x/draft", { token, json: {} });
    expect(badDraft.status).toBe(VECTOR.session_error.status);
    expect(badDraft.body.error.code).toBe(VECTOR.session_error.code);
    expect(badDraft.headers.get("x-missy-session"), "驗參數的路徑不應對已撤銷的登入換發").toBeNull();

    const emptyEdit = await call<{ error: { code: string } }>(app, "POST", "/v1/letters/letter_x/edits", { token });
    expect(emptyEdit.status).toBe(VECTOR.session_error.status);
    expect(emptyEdit.body.error.code).toBe(VECTOR.session_error.code);
    expect(emptyEdit.headers.get("x-missy-session"), "空本文的路徑不應對已撤銷的登入換發").toBeNull();

    const unmatched = await call<{ error: { code: string } }>(app, "GET", "/v1/not-a-route", { token });
    expect(unmatched.status).toBe(VECTOR.session_error.status);
    expect(unmatched.body.error.code).toBe(VECTOR.session_error.code);
    expect(unmatched.headers.get("x-missy-session"), "沒匹配的路由不應對已撤銷的登入換發").toBeNull();
  });

  it("已撤銷的登入不能靠早退換到的登入活過原到期日", async () => {
    await resetGlobalUsage();
    const workspace = uniqueWorkspace("ws_renew_chain");
    let nowMs = Date.parse("2026-12-15T00:00:00Z");
    let sttCalls = 0;
    const base = createFakeProviders();
    const app = createApp({
      now: () => nowMs,
      providers: {
        stt: {
          async transcribe(input) {
            sttCalls += 1;
            return base.stt.transcribe(input);
          },
          async submit(input) {
            sttCalls += 1;
            return base.stt.submit(input);
          },
          async poll(input) {
            return base.stt.poll(input);
          },
          async discard(input) {
            return base.stt.discard(input);
          },
        },
        llm: base.llm,
        judgement: base.judgement,
      },
    });
    const exp = Math.floor(nowMs / 1000) + 3600;
    const oldToken = await handSignedToken({ wid: workspace, did: DEVICE_A, exp, gen: 0 });
    expect((await call(app, VECTOR.endpoint.method, VECTOR.endpoint.path, { token: oldToken })).status).toBe(204);

    // 拿一個早退的 400 去騙自動延長：不能換到任何新登入。
    const revived = await call(app, "POST", "/v1/recordings/rec_x/draft", { token: oldToken, json: {} });
    expect(revived.headers.get("x-missy-session")).toBeNull();

    // 原登入過期後：原登入 401、不叫 STT、不扣配額；也不存在「換來的登入」這條續命路。
    nowMs += 2 * 3600 * 1000;
    const expired = await call(app, "PUT", "/v1/recordings/rec_expired/segments/0", {
      token: oldToken,
      raw: new Uint8Array([1, 2, 3, 4]),
      headers: { "x-recording-started-at": "1797000000000", "x-local-digest": "sha256_expired", "x-segment-start-ms": "0", "x-segment-end-ms": "600000" },
    });
    expect(expired.status).toBe(401);
    expect(sttCalls, "已撤銷的登入不應在過期後還叫得到上游轉寫").toBe(0);
    expect(await quotaUsage(), "已撤銷的登入不應在過期後還扣得到配額").toEqual({ audioMs: 0, tokens: 0 });
  });
});
