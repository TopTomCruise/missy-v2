import { env } from "cloudflare:test";
import { describe, expect, it, vi } from "vitest";

import { signSessionToken } from "../src/auth";
import type { Env } from "../src/env";
import { DeviceId, WorkspaceId } from "../src/ids";
import { workspaceForGoogleAccount } from "../src/google";
import {
  DEVICE_A,
  call,
  callRaw,
  makeApp,
  storageContains,
  tokenFor,
  type CallOptions,
  type CallResult,
  type TestApp,
} from "./support";

/**
 * 連接 Gmail 的驗收全部從 HTTP 端點打：Google 的 token／userinfo／revoke 端點用假的 fetch，
 * 不打真的 Google、不需要真的 client secret。期望值一律來自 `contract/vectors/gmail-connection.json`
 * 與 Google 的公開格式，不從被測程式回推。
 */
const vectors = import.meta.glob("../../contract/vectors/*.json", { eager: true, import: "default" }) as Record<
  string,
  Record<string, unknown>
>;
function contractVector(fileName: string): Record<string, unknown> {
  const key = Object.keys(vectors).find((path) => path.endsWith(`/${fileName}`));
  if (key === undefined) throw new Error(`找不到契約向量 ${fileName}`);
  const vector = vectors[key];
  if (vector === undefined) throw new Error(`讀不到契約向量 ${fileName}`);
  return vector;
}

const GMAIL_VECTOR = contractVector("gmail-connection.json");
const STATES = GMAIL_VECTOR["states"] as Record<string, string>;
const READ_SCOPE = GMAIL_VECTOR["scope"] as string;
const PATH = "/v1/gmail/connection";

const NOW_MS = Date.parse("2026-12-11T06:00:00Z");
const CLIENT_ID = "missy-test.apps.googleusercontent.com";
const CLIENT_SECRET = "test-web-client-secret";
const ENCRYPTION_KEY = "test-gmail-token-encryption-key-not-real";
const SUBJECT = "google-sub-tom";
const EMAIL = "tom@qinghe.example";

/** HTTP 200 的授權碼換來的憑證；字面值刻意長得像真的，測試用它掃回應、日誌與儲存。 */
const AUTH_CODE = "4/server-auth-code-never-logged";
const REFRESH_TOKEN = "1//refresh-token-never-logged";
const ACCESS_TOKEN = "ya29.access-token-never-logged";
const REFRESHED_ACCESS_TOKEN = "ya29.refreshed-access-token-never-logged";

const GMAIL_BINDINGS: Partial<Env> = {
  GOOGLE_OAUTH_CLIENT_ID: CLIENT_ID,
  GOOGLE_OAUTH_CLIENT_SECRET: CLIENT_SECRET,
  GMAIL_TOKEN_ENCRYPTION_KEY: ENCRYPTION_KEY,
};

function gmailCall<T = Record<string, unknown>>(
  app: TestApp,
  method: string,
  options: CallOptions = {},
): Promise<CallResult<T>> {
  return call<T>(app, method, PATH, { ...options, bindings: { ...GMAIL_BINDINGS, ...(options.bindings ?? {}) } });
}

function gmailRaw(app: TestApp, method: string, options: CallOptions = {}) {
  return callRaw(app, method, PATH, { ...options, bindings: { ...GMAIL_BINDINGS, ...(options.bindings ?? {}) } });
}

/** protobuf JSON 的時間格式：毫秒為 0 時不帶小數（`…:00Z`）。 */
function wireTime(ms: number): string {
  return new Date(ms).toISOString().replace(/\.\d{3}Z$/, "Z");
}

function clock(startMs: number): { now: () => number; set: (ms: number) => void } {
  let current = startMs;
  return {
    now: () => current,
    set: (ms: number) => {
      current = ms;
    },
  };
}

interface GoogleRequest {
  readonly path: string;
  readonly form: URLSearchParams;
  readonly authorization: string | null;
  readonly redirect: RequestInit["redirect"];
}

type ExchangeOutcome =
  | { readonly ok: true; readonly refreshToken: string | null; readonly accessToken: string; readonly scopes: readonly string[] }
  | { readonly ok: false; readonly error: "invalid_grant" | "unavailable" };

type RefreshOutcome =
  | { readonly ok: true; readonly accessToken: string; readonly expiresInSeconds: number }
  | { readonly ok: false; readonly error: "invalid_grant" | "unavailable" };

interface FakeGoogle {
  readonly requests: GoogleRequest[];
  readonly revoked: string[];
  /** Google 的 /revoke 是 grant 級撤銷：任一個 token 被撤銷，該 Google 帳號之後的 refresh 一律 invalid_grant。 */
  readonly revokedSubjects: Set<string>;
  /** 換到的權杖屬於哪個 Google 帳號（sub）：跨帳號誤送授權碼時才看得到撤銷了誰。 */
  readonly tokenSubject: Map<string, string>;
  exchange: ExchangeOutcome;
  refresh: RefreshOutcome;
  /** 單次刷新客製回應（測試併發競態用）；回 null 就走預設行為。 */
  onRefresh: ((refreshToken: string) => Response | Promise<Response | null> | null) | null;
  identity: { sub: string; email: string };
  userInfoStatus: number;
  revokeStatus: number;
  fetch: typeof fetch;
}

/**
 * Google 的最小替身：換權杖、讀帳號、撤銷三個端點。回應形狀照 Google 的公開格式，
 * 錯誤碼 `invalid_grant` 也照 Google 的回法，才不會出現「假端點回真的 Google 不會回的東西」。
 * 撤銷照 Google 的 grant 語意：撤任一個 token 等於撤掉該帳號的整個授權（見 revokedSubjects）。
 */
function fakeGoogle(overrides: Partial<Omit<FakeGoogle, "fetch" | "requests" | "revoked">> = {}): FakeGoogle {
  const model: FakeGoogle = {
    requests: [],
    revoked: [],
    revokedSubjects: new Set<string>(),
    tokenSubject: new Map<string, string>(),
    exchange: { ok: true, refreshToken: REFRESH_TOKEN, accessToken: ACCESS_TOKEN, scopes: [READ_SCOPE] },
    refresh: { ok: true, accessToken: REFRESHED_ACCESS_TOKEN, expiresInSeconds: 3600 },
    onRefresh: null,
    identity: { sub: SUBJECT, email: EMAIL },
    userInfoStatus: 200,
    revokeStatus: 200,
    fetch: async () => new Response("{}", { status: 500 }),
    ...overrides,
  };
  model.fetch = async (input, init) => {
    const url = new URL(typeof input === "string" ? input : input instanceof URL ? input.toString() : input.url);
    const form = new URLSearchParams(typeof init?.body === "string" ? init.body : "");
    const headers = new Headers(init?.headers ?? undefined);
    model.requests.push({
      path: url.pathname,
      form,
      authorization: headers.get("authorization"),
      redirect: init?.redirect,
    });
    if (url.pathname.endsWith("/token")) {
      if (form.get("grant_type") === "authorization_code") {
        if (!model.exchange.ok) return json({ error: model.exchange.error }, 400);
        model.tokenSubject.set(model.exchange.accessToken, model.identity.sub);
        if (model.exchange.refreshToken !== null) model.tokenSubject.set(model.exchange.refreshToken, model.identity.sub);
        return json(
          {
            access_token: model.exchange.accessToken,
            ...(model.exchange.refreshToken === null ? {} : { refresh_token: model.exchange.refreshToken }),
            expires_in: 3600,
            scope: model.exchange.scopes.join(" "),
            token_type: "Bearer",
          },
          200,
        );
      }
      const refreshToken = form.get("refresh_token") ?? "";
      const custom = model.onRefresh === null ? null : await model.onRefresh(refreshToken);
      if (custom !== null) return custom;
      if (model.revokedSubjects.has(model.tokenSubject.get(refreshToken) ?? "")) {
        return json({ error: "invalid_grant" }, 400);
      }
      if (!model.refresh.ok) return json({ error: model.refresh.error }, 400);
      return json({ access_token: model.refresh.accessToken, expires_in: model.refresh.expiresInSeconds, token_type: "Bearer" }, 200);
    }
    if (url.pathname.endsWith("/userinfo")) {
      if (model.userInfoStatus !== 200) return json({ error: "unavailable" }, model.userInfoStatus);
      return json({ sub: model.identity.sub, email: model.identity.email, email_verified: true }, 200);
    }
    if (url.pathname.endsWith("/revoke")) {
      if (model.revokeStatus !== 200) return json({ error: "invalid_token" }, model.revokeStatus);
      const token = form.get("token") ?? "";
      model.revoked.push(token);
      const subject = model.tokenSubject.get(token);
      if (subject !== undefined) model.revokedSubjects.add(subject);
      return json({}, 200);
    }
    return json({ error: "unexpected_endpoint" }, 404);
  };
  return model;
}

function json(body: unknown, status: number): Response {
  return new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });
}

let accountCounter = 0;

/**
 * 每個測試一個自己的 Google 帳號（因此也是自己的 workspace）：DO 的 SQLite 是正式儲存，
 * 靠不同租戶隔離，不靠清資料庫。
 */
async function newAccount(): Promise<{ subject: string; workspace: string; token: string }> {
  accountCounter += 1;
  const subject = `${SUBJECT}-${accountCounter}`;
  const workspace = await workspaceForGoogleAccount(subject);
  return { subject, workspace, token: await tokenFor(workspace) };
}

/** 讓假 Google 認得這個帳號（sub 要與 workspace 推導用的一致才算「同一個帳號」）。 */
function googleFor(
  subject: string,
  overrides: Partial<Omit<FakeGoogle, "fetch" | "requests" | "revoked" | "identity">> & { email?: string } = {},
): FakeGoogle {
  const { email, ...rest } = overrides;
  return fakeGoogle({ identity: { sub: subject, email: email ?? EMAIL }, ...rest });
}

function connectBody(overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return { clientMutationId: "cm_gmail_connect_1", serverAuthCode: AUTH_CODE, ...overrides };
}

describe("連接 Gmail", () => {
  it("還沒連接時，狀態端點回未連接，也不打 Google", async () => {
    const account = await newAccount();
    const google = googleFor(account.subject);
    const app = makeApp({ now: () => NOW_MS, googleFetch: google.fetch });

    const status = await gmailCall(app, "GET", { token: account.token });

    expect(status.status).toBe(200);
    expect(status.body).toEqual({ state: STATES["not_connected"] });
    expect(google.requests).toEqual([]);
  });

  it("連上 Gmail：回已連接的信箱、已授權權限與連接時間；權杖只以密文落地", async () => {
    const account = await newAccount();
    const google = googleFor(account.subject);
    const app = makeApp({ now: () => NOW_MS, googleFetch: google.fetch });
    const { token } = account;

    const connected = await gmailCall(app, "POST", { token, json: connectBody() });

    expect(connected.status).toBe(200);
    const expected = {
      state: STATES["connected"],
      googleAccountEmail: EMAIL,
      scopes: [READ_SCOPE],
      connectedAt: wireTime(NOW_MS),
    };
    expect(connected.body).toEqual(expected);

    // 對 Google 送的是「授權碼換權杖」，用 Web client 的 id + secret，而且不跟隨轉址。
    const tokenRequest = google.requests.find((request) => request.path.endsWith("/token"));
    expect(tokenRequest?.form.get("grant_type")).toBe("authorization_code");
    expect(tokenRequest?.form.get("code")).toBe(AUTH_CODE);
    expect(tokenRequest?.form.get("client_id")).toBe(CLIENT_ID);
    expect(tokenRequest?.form.get("client_secret")).toBe(CLIENT_SECRET);
    expect(tokenRequest?.redirect).toBe("manual");

    // 狀態端點看到同一個連接；剛換到的 access token 還在有效期內，不必再問 Google。
    const callsAfterConnect = google.requests.length;
    const status = await gmailCall(app, "GET", { token });
    expect(status.body).toEqual(expected);
    expect(google.requests.length).toBe(callsAfterConnect);

    // 明文權杖不在任何一張表裡（只存密文）。
    expect(await storageContains(account.workspace, REFRESH_TOKEN)).toBe(false);
    expect(await storageContains(account.workspace, ACCESS_TOKEN)).toBe(false);
  });

  it("連接另一個 Google 帳號會被拒：403、什麼都不存，也不撤銷任何既有授權", async () => {
    const account = await newAccount();
    // 手機這次授權的是另一個 Google 帳號（另一個 sub），不是登入 Missy 的那一個。
    const google = googleFor(`${account.subject}-other`, { email: "someone-else@example.com" });
    const app = makeApp({ now: () => NOW_MS, googleFetch: google.fetch });
    const { token } = account;

    const denied = await gmailCall(app, "POST", { token, json: connectBody() });

    expect(denied.status).toBe(403);
    expect(denied.body).toEqual({ error: { code: "forbidden", message: "連接的 Google 帳號必須和登入 Missy 的是同一個" } });
    // 沒有殘留：狀態仍是未連接，權杖不在儲存裡。
    expect((await gmailCall(app, "GET", { token })).body).toEqual({ state: STATES["not_connected"] });
    expect(await storageContains(account.workspace, REFRESH_TOKEN)).toBe(false);
    // 不撤銷：Google /revoke 是 grant 級的，撤了會連别人在 Google 的既有授權一起弄掉。
    expect(google.revoked).toEqual([]);
  });

  it("別台誤送別人的授權碼：只拒絕，不撤銷對方在 Google 的既有授權", async () => {
    const time = clock(NOW_MS);
    const owner = await newAccount();
    const intruder = await newAccount();
    const google = googleFor(owner.subject);
    const app = makeApp({ now: time.now, googleFetch: google.fetch });

    // 擁有者正常連接。
    expect((await gmailCall(app, "POST", { token: owner.token, json: connectBody({ clientMutationId: "cm_owner" }) })).status).toBe(
      200,
    );

    // 另一個帳號的登入拿到擁有者的授權碼（多帳號手機選錯帳號）：403，但不得撤銷擁有者的授權。
    const denied = await gmailCall(app, "POST", {
      token: intruder.token,
      json: connectBody({ clientMutationId: "cm_intruder" }),
    });
    expect(denied.status).toBe(403);
    expect(google.revoked).toEqual([]);

    // 兩小時後擁有者刷新：授權還在（被撤銷的話 Google 會回 invalid_grant → 已過期）。
    time.set(NOW_MS + 2 * 3600_000);
    expect((await gmailCall(app, "GET", { token: owner.token })).body).toMatchObject({ state: STATES["connected"] });
  });

  it("授權碼無效或已用過：明確錯誤、什麼都不存，也不蓋掉既有連接", async () => {
    const account = await newAccount();
    const google = googleFor(account.subject, { exchange: { ok: false, error: "invalid_grant" } });
    const app = makeApp({ now: () => NOW_MS, googleFetch: google.fetch });
    const { token } = account;

    const rejected = await gmailCall(app, "POST", { token, json: connectBody() });
    expect(rejected.status).toBe(400);
    expect(rejected.body).toEqual({ error: { code: "bad_request", message: "Google 授權碼無效或已用過，請重新連接" } });
    expect((await gmailCall(app, "GET", { token })).body).toEqual({ state: STATES["not_connected"] });
    expect(google.revoked).toEqual([]);
    expect(await storageContains(account.workspace, REFRESH_TOKEN)).toBe(false);

    // 已連接之後又送一個用過的授權碼（新的 client_mutation_id）：這次失敗，但既有連接不受影響。
    const connected = googleFor(account.subject);
    const connectedApp = makeApp({ now: () => NOW_MS, googleFetch: connected.fetch });
    expect((await gmailCall(connectedApp, "POST", { token, json: connectBody() })).status).toBe(200);
    connected.exchange = { ok: false, error: "invalid_grant" };
    const again = await gmailCall(connectedApp, "POST", {
      token,
      json: connectBody({ clientMutationId: "cm_gmail_connect_2" }),
    });
    expect(again.status).toBe(400);
    expect(again.body).toEqual({ error: { code: "bad_request", message: "Google 授權碼無效或已用過，請重新連接" } });
    expect((await gmailCall(connectedApp, "GET", { token })).body).toMatchObject({ state: STATES["connected"] });
  });

  it("同意時少了 gmail.readonly：視為未連接，什麼都不存（舊連接也清掉）", async () => {
    const account = await newAccount();
    const google = googleFor(account.subject, {
      exchange: { ok: true, refreshToken: REFRESH_TOKEN, accessToken: ACCESS_TOKEN, scopes: ["openid", "email"] },
    });
    const app = makeApp({ now: () => NOW_MS, googleFetch: google.fetch });
    const { token } = account;

    const response = await gmailCall(app, "POST", { token, json: connectBody() });

    expect(response.status).toBe(200);
    expect(response.body).toEqual({ state: STATES["not_connected"] });
    expect(google.revoked).toEqual([ACCESS_TOKEN]);
    expect(await storageContains(account.workspace, REFRESH_TOKEN)).toBe(false);

    // 先連上、再遇到取消勾選：舊連接不能留著，否則等於比使用者同意的存取更多。
    const full = googleFor(account.subject);
    const fullApp = makeApp({ now: () => NOW_MS, googleFetch: full.fetch });
    expect((await gmailCall(fullApp, "POST", { token, json: connectBody() })).status).toBe(200);
    full.exchange = { ok: true, refreshToken: REFRESH_TOKEN, accessToken: ACCESS_TOKEN, scopes: ["openid"] };
    const narrowed = await gmailCall(fullApp, "POST", { token, json: connectBody({ clientMutationId: "cm_gmail_connect_3" }) });
    expect(narrowed.body).toEqual({ state: STATES["not_connected"] });
    expect((await gmailCall(fullApp, "GET", { token })).body).toEqual({ state: STATES["not_connected"] });
  });

  it("取消讀信權限但撤銷不到 Google：保留舊連接、回 502，不刪掉還撤銷不掉的授權", async () => {
    const account = await newAccount();
    const google = googleFor(account.subject);
    const app = makeApp({ now: () => NOW_MS, googleFetch: google.fetch });
    const { token } = account;
    expect((await gmailCall(app, "POST", { token, json: connectBody() })).status).toBe(200);

    google.exchange = { ok: true, refreshToken: REFRESH_TOKEN, accessToken: ACCESS_TOKEN, scopes: ["openid"] };
    google.revokeStatus = 503;
    const blocked = await gmailCall(app, "POST", { token, json: connectBody({ clientMutationId: "cm_gmail_narrow_1" }) });
    expect(blocked.status).toBe(502);
    // 舊連接還在：不能把還撤銷不掉的授權從儲存裡刪掉。
    expect((await gmailCall(app, "GET", { token })).body).toMatchObject({ state: STATES["connected"] });
    expect(google.revoked).toEqual([]);

    // Google 回來後再試一次：撤銷成功，舊連接才清掉。
    google.revokeStatus = 200;
    const narrowed = await gmailCall(app, "POST", { token, json: connectBody({ clientMutationId: "cm_gmail_narrow_2" }) });
    expect(narrowed.body).toEqual({ state: STATES["not_connected"] });
    expect(google.revoked).toEqual([ACCESS_TOKEN]);
    expect((await gmailCall(app, "GET", { token })).body).toEqual({ state: STATES["not_connected"] });
  });

  it("Google 沒回 refresh token：回明確錯誤，不假裝接上", async () => {
    const account = await newAccount();
    const google = googleFor(account.subject, {
      exchange: { ok: true, refreshToken: null, accessToken: ACCESS_TOKEN, scopes: [READ_SCOPE] },
    });
    const app = makeApp({ now: () => NOW_MS, googleFetch: google.fetch });
    const { token } = account;

    const rejected = await gmailCall(app, "POST", { token, json: connectBody() });

    expect(rejected.status).toBe(400);
    expect(rejected.body).toEqual({ error: { code: "bad_request", message: "Google 沒有回長期授權，請重新連接" } });
    // 不撤銷：這個 access token 屬於同一個 Google 帳號的 grant，撤了會連既有連接一起作廢。
    expect(google.revoked).toEqual([]);
    expect((await gmailCall(app, "GET", { token })).body).toEqual({ state: STATES["not_connected"] });
  });

  it("重連時 Google 沒再給 refresh token：400 也不撤銷既有連接（自己原本的授權不能被自己撤掉）", async () => {
    const time = clock(NOW_MS);
    const account = await newAccount();
    const google = googleFor(account.subject);
    const app = makeApp({ now: time.now, googleFetch: google.fetch });
    expect((await gmailCall(app, "POST", { token: account.token, json: connectBody() })).status).toBe(200);

    google.exchange = { ok: true, refreshToken: null, accessToken: ACCESS_TOKEN, scopes: [READ_SCOPE] };
    const rejected = await gmailCall(app, "POST", {
      token: account.token,
      json: connectBody({ clientMutationId: "cm_gmail_reconnect_no_rt" }),
    });
    expect(rejected.status).toBe(400);
    expect(google.revoked).toEqual([]);

    time.set(NOW_MS + 2 * 3600_000);
    expect((await gmailCall(app, "GET", { token: account.token })).body).toMatchObject({ state: STATES["connected"] });
  });

  it("讀不到 Google 帳號資料（userinfo 失敗）就回 502，不存任何東西", async () => {
    const account = await newAccount();
    const google = googleFor(account.subject, { userInfoStatus: 500 });
    const app = makeApp({ now: () => NOW_MS, googleFetch: google.fetch });
    const { token } = account;

    const rejected = await gmailCall(app, "POST", { token, json: connectBody() });

    expect(rejected.status).toBe(502);
    expect(rejected.body).toEqual({ error: { code: "upstream_unavailable", message: "讀不到 Google 帳號資料，請稍後再試" } });
    expect(await storageContains(account.workspace, REFRESH_TOKEN)).toBe(false);
  });

  it("白名單外的帳號連不起來：403，名單內的照常連接", async () => {
    const account = await newAccount();
    const google = googleFor(account.subject, { email: "outsider@example.com" });
    const app = makeApp({ now: () => NOW_MS, googleFetch: google.fetch });
    const { token } = account;

    const denied = await gmailCall(app, "POST", { token, json: connectBody() });
    expect(denied.status).toBe(403);
    expect(denied.body).toEqual({ error: { code: "forbidden", message: "這個 Google 帳號沒有使用授權" } });
    expect(google.revoked).toEqual([]);

    // 名單內的帳號（預設白名單就是 tom@qinghe.example）照常連接。
    const listed = await newAccount();
    const allowed = await gmailCall(makeApp({ now: () => NOW_MS, googleFetch: googleFor(listed.subject).fetch }), "POST", {
      token: listed.token,
      json: connectBody(),
    });
    expect(allowed.status).toBe(200);
    expect(allowed.body).toMatchObject({ state: STATES["connected"] });
  });

  it("回應與日誌都不出現 refresh token、access token、授權碼或任何金鑰", async () => {
    const account = await newAccount();
    const google = googleFor(account.subject);
    const app = makeApp({ now: () => NOW_MS, googleFetch: google.fetch });
    const logs: string[] = [];
    const spy = vi.spyOn(console, "log").mockImplementation((line: unknown) => {
      logs.push(String(line));
    });
    const responses: string[] = [];
    try {
      responses.push((await gmailRaw(app, "POST", { token: account.token, json: connectBody() })).text);
      responses.push((await gmailRaw(app, "GET", { token: account.token })).text);
      responses.push((await gmailRaw(app, "DELETE", { token: account.token })).text);
    } finally {
      spy.mockRestore();
    }

    expect(logs.length).toBeGreaterThan(0);
    const haystack = [...responses, ...logs].join("\n");
    for (const secret of [REFRESH_TOKEN, ACCESS_TOKEN, AUTH_CODE, CLIENT_SECRET, ENCRYPTION_KEY]) {
      expect(haystack.includes(secret), `${secret} 不該出現在回應或日誌`).toBe(false);
    }
  });

  it("access token 過期才換新：換的時候帶的是解開後的 refresh token，換完不再問 Google", async () => {
    const time = clock(NOW_MS);
    const account = await newAccount();
    const google = googleFor(account.subject);
    const app = makeApp({ now: time.now, googleFetch: google.fetch });
    expect((await gmailCall(app, "POST", { token: account.token, json: connectBody() })).status).toBe(200);

    // 一小時後 access token 過期：狀態端點會換一次，而且送出的 refresh token 是解密後的原值。
    time.set(NOW_MS + 2 * 3600_000);
    const before = google.requests.length;
    const refreshed = await gmailCall(app, "GET", { token: account.token });
    expect(refreshed.body).toMatchObject({ state: STATES["connected"] });
    const refreshRequest = google.requests.slice(before).find((request) => request.form.get("grant_type") === "refresh_token");
    expect(refreshRequest?.form.get("refresh_token")).toBe(REFRESH_TOKEN);
    expect(refreshRequest?.form.get("client_secret")).toBe(CLIENT_SECRET);
    expect(google.requests.length).toBe(before + 1);

    // 換到的權杖存回密文，下一個狀態查詢在有效期內不再打 Google。
    const after = google.requests.length;
    expect((await gmailCall(app, "GET", { token: account.token })).body).toMatchObject({ state: STATES["connected"] });
    expect(google.requests.length).toBe(after);
  });

  it("Google 回 invalid_grant：狀態標成已過期，之後不再拿死權杖去問", async () => {
    const time = clock(NOW_MS);
    const account = await newAccount();
    const google = googleFor(account.subject);
    const app = makeApp({ now: time.now, googleFetch: google.fetch });
    expect((await gmailCall(app, "POST", { token: account.token, json: connectBody() })).status).toBe(200);

    time.set(NOW_MS + 2 * 3600_000);
    google.refresh = { ok: false, error: "invalid_grant" };
    const expired = await gmailCall(app, "GET", { token: account.token });
    expect(expired.status).toBe(200);
    expect(expired.body).toEqual({
      state: STATES["expired"],
      googleAccountEmail: EMAIL,
      scopes: [READ_SCOPE],
      connectedAt: wireTime(NOW_MS),
    });

    const calls = google.requests.length;
    expect((await gmailCall(app, "GET", { token: account.token })).body).toMatchObject({ state: STATES["expired"] });
    expect(google.requests.length).toBe(calls);
  });

  it("暫時連不上 Google 不算過期：狀態維持已連接，之後還能重試", async () => {
    const time = clock(NOW_MS);
    const account = await newAccount();
    const google = googleFor(account.subject);
    const app = makeApp({ now: time.now, googleFetch: google.fetch });
    expect((await gmailCall(app, "POST", { token: account.token, json: connectBody() })).status).toBe(200);

    time.set(NOW_MS + 2 * 3600_000);
    google.refresh = { ok: false, error: "unavailable" };
    expect((await gmailCall(app, "GET", { token: account.token })).body).toMatchObject({ state: STATES["connected"] });

    // 只是連不上：等 Google 回來就會換到新權杖，不需要使用者重新授權。
    google.refresh = { ok: true, accessToken: REFRESHED_ACCESS_TOKEN, expiresInSeconds: 3600 };
    expect((await gmailCall(app, "GET", { token: account.token })).body).toMatchObject({ state: STATES["connected"] });
    const refreshRequest = google.requests.filter((request) => request.form.get("grant_type") === "refresh_token");
    expect(refreshRequest.length).toBe(2);
  });

  it("過期刷新與重連併發：舊 refresh 的 invalid_grant 不得抹除剛連上的新憑證", async () => {
    const time = clock(NOW_MS);
    const account = await newAccount();
    const google = googleFor(account.subject);
    const app = makeApp({ now: time.now, googleFetch: google.fetch });
    expect(
      (await gmailCall(app, "POST", { token: account.token, json: connectBody({ clientMutationId: "cm_gmail_race_old" }) }))
        .status,
    ).toBe(200);

    // access token 過期：讓下一次狀態查詢卡在刷新網路中。
    time.set(NOW_MS + 2 * 3600_000);
    let release!: () => void;
    let markStarted!: () => void;
    const refreshStarted = new Promise<void>((resolve) => {
      markStarted = resolve;
    });
    const gate = new Promise<void>((resolve) => {
      release = resolve;
    });
    google.onRefresh = async (refreshToken) => {
      if (refreshToken !== REFRESH_TOKEN) return null;
      markStarted();
      await gate;
      return json({ error: "invalid_grant" }, 400);
    };

    const staleStatus = gmailCall(app, "GET", { token: account.token });
    await refreshStarted;

    // 使用者在這時候完成重新連接：新的授權碼、新的 refresh token、新的 client_mutation_id。
    const reconnected = await gmailCall(app, "POST", {
      token: account.token,
      json: connectBody({ clientMutationId: "cm_gmail_race_new" }),
    });
    expect(reconnected.status).toBe(200);

    release();
    await staleStatus;

    // 舊刷新回的 invalid_grant 只能留在舊那一版：不能把剛連上的憑證標成過期或清掉。
    google.onRefresh = null;
    const after = await gmailCall(app, "GET", { token: account.token });
    expect(after.body, "舊 refresh 的 invalid_grant 不得抹除併發重連的新憑證").toMatchObject({
      state: STATES["connected"],
      googleAccountEmail: EMAIL,
    });
  });

  it("中斷連接：向 Google 撤銷、刪掉憑證；重送結果一致且不再多撤一次", async () => {
    const account = await newAccount();
    const google = googleFor(account.subject);
    const app = makeApp({ now: () => NOW_MS, googleFetch: google.fetch });
    expect((await gmailCall(app, "POST", { token: account.token, json: connectBody() })).status).toBe(200);

    const disconnected = await gmailCall(app, "DELETE", { token: account.token });

    expect(disconnected.status).toBe(200);
    expect(disconnected.body).toEqual({ state: STATES["not_connected"] });
    // 撤銷 refresh token 等於撤銷整個授權（access token 留著也沒用）。
    const revokeRequest = google.requests.find((request) => request.path.endsWith("/revoke"));
    expect(revokeRequest?.form.get("token")).toBe(REFRESH_TOKEN);
    expect(google.revoked).toEqual([REFRESH_TOKEN]);
    // 憑證與帳號資訊都不留。
    expect(await storageContains(account.workspace, REFRESH_TOKEN)).toBe(false);
    expect(await storageContains(account.workspace, EMAIL)).toBe(false);

    const calls = google.requests.length;
    expect((await gmailCall(app, "DELETE", { token: account.token })).body).toEqual(disconnected.body);
    expect(google.requests.length).toBe(calls);
    expect(google.revoked).toEqual([REFRESH_TOKEN]);
  });

  it("連接重送同一個 client_mutation_id：回同一個結果，不再拿同一個授權碼去打 Google", async () => {
    const account = await newAccount();
    const google = googleFor(account.subject);
    const app = makeApp({ now: () => NOW_MS, googleFetch: google.fetch });

    const first = await gmailCall(app, "POST", { token: account.token, json: connectBody() });
    expect(first.status).toBe(200);
    // 手機沒收到回應而重送：授權碼已經用掉了，但同一個 client_mutation_id 應該拿到同一個結果。
    google.exchange = { ok: false, error: "invalid_grant" };
    const calls = google.requests.length;
    const replay = await gmailCall(app, "POST", { token: account.token, json: connectBody() });

    expect(replay.status).toBe(200);
    expect(replay.body).toEqual(first.body);
    expect(google.requests.length).toBe(calls);
    expect(await storageContains(account.workspace, REFRESH_TOKEN)).toBe(false);
  });

  it("加密金鑰換掉（模擬金鑰輪替）：舊密文解不開就當作已過期，不會停在「已連接假裝可用」", async () => {
    const time = clock(NOW_MS);
    const account = await newAccount();
    const app = makeApp({ now: time.now, googleFetch: googleFor(account.subject).fetch });
    expect((await gmailCall(app, "POST", { token: account.token, json: connectBody() })).status).toBe(200);

    // 同一份儲存、不同的加密金鑰；access token 也過期，才會真的去解密 refresh token。
    time.set(NOW_MS + 2 * 3600_000);
    const rotated = await gmailCall(app, "GET", {
      token: account.token,
      bindings: { GMAIL_TOKEN_ENCRYPTION_KEY: "rotated-gmail-token-encryption-key-not-real" },
    });
    expect(rotated.status).toBe(200);
    expect(rotated.body).toMatchObject({ state: STATES["expired"], googleAccountEmail: EMAIL });
  });

  it("請求格式不對：缺授權碼、缺 client_mutation_id、不是 JSON、授權碼過長一律 400，不打 Google", async () => {
    const account = await newAccount();
    const google = googleFor(account.subject);
    const app = makeApp({ now: () => NOW_MS, googleFetch: google.fetch });
    const cases: { readonly name: string; readonly json?: unknown; readonly raw?: Uint8Array }[] = [
      { name: "缺授權碼", json: { clientMutationId: "cm_gmail_missing_code" } },
      { name: "缺 client_mutation_id", json: { serverAuthCode: AUTH_CODE } },
      { name: "不是 JSON", raw: new TextEncoder().encode("not json") },
      { name: "授權碼過長", json: { clientMutationId: "cm_gmail_long", serverAuthCode: "a".repeat(4097) } },
    ];

    for (const testCase of cases) {
      const rejected = await gmailCall(app, "POST", {
        token: account.token,
        ...(testCase.json === undefined ? {} : { json: testCase.json }),
        ...(testCase.raw === undefined ? {} : { raw: testCase.raw }),
      });
      expect(rejected.status, testCase.name).toBe(400);
    }
    expect(google.requests).toEqual([]);
    expect((await gmailCall(app, "GET", { token: account.token })).body).toEqual({ state: STATES["not_connected"] });
  });

  it("撤銷時連不到 Google：保留憑證、回 502，再試一次就完成", async () => {
    const account = await newAccount();
    const google = googleFor(account.subject);
    const app = makeApp({ now: () => NOW_MS, googleFetch: google.fetch });
    expect((await gmailCall(app, "POST", { token: account.token, json: connectBody() })).status).toBe(200);

    google.revokeStatus = 503;
    const blocked = await gmailCall(app, "DELETE", { token: account.token });
    expect(blocked.status).toBe(502);
    expect(blocked.body).toEqual({
      error: { code: "upstream_unavailable", message: "還連不到 Google，憑證先保留，請再試一次中斷連接" },
    });
    expect((await gmailCall(app, "GET", { token: account.token })).body).toMatchObject({ state: STATES["connected"] });

    google.revokeStatus = 200;
    expect((await gmailCall(app, "DELETE", { token: account.token })).body).toEqual({ state: STATES["not_connected"] });
    expect(await storageContains(account.workspace, REFRESH_TOKEN)).toBe(false);
  });

  it("中斷連接時金鑰缺失或過短：500 fail closed，保留連接、不跳過撤銷就刪掉", async () => {
    const account = await newAccount();
    const google = googleFor(account.subject);
    const app = makeApp({ now: () => NOW_MS, googleFetch: google.fetch });
    expect((await gmailCall(app, "POST", { token: account.token, json: connectBody() })).status).toBe(200);

    const noKey = await gmailCall(app, "DELETE", {
      token: account.token,
      bindings: { GMAIL_TOKEN_ENCRYPTION_KEY: undefined } as unknown as Partial<Env>,
    });
    expect(noKey.status).toBe(500);
    const shortKey = await gmailCall(app, "DELETE", {
      token: account.token,
      bindings: { GMAIL_TOKEN_ENCRYPTION_KEY: "k".repeat(31) },
    });
    expect(shortKey.status).toBe(500);
    // 沒有撤銷任何東西，也沒有把還撤銷不掉的憑證刪掉。
    expect(google.revoked).toEqual([]);
    expect((await gmailCall(app, "GET", { token: account.token })).body).toMatchObject({ state: STATES["connected"] });

    // 金鑰回來後才真的撤銷並清掉（證明剛才只是保留，不是壞掉）。
    expect((await gmailCall(app, "DELETE", { token: account.token })).body).toEqual({ state: STATES["not_connected"] });
    expect(google.revoked).toEqual([REFRESH_TOKEN]);
  });

  it("A 帳號的 Gmail 狀態 B 帳號看不到，也不能替 A 中斷", async () => {
    const owner = await newAccount();
    const other = await newAccount();
    const google = googleFor(owner.subject);
    const app = makeApp({ now: () => NOW_MS, googleFetch: google.fetch });
    expect((await gmailCall(app, "POST", { token: owner.token, json: connectBody() })).status).toBe(200);

    expect((await gmailCall(app, "GET", { token: other.token })).body).toEqual({ state: STATES["not_connected"] });
    expect((await gmailCall(app, "DELETE", { token: other.token })).body).toEqual({ state: STATES["not_connected"] });
    // B 的中斷只清 B 自己的（本來就沒有），A 的連接原封不動。
    expect((await gmailCall(app, "GET", { token: owner.token })).body).toMatchObject({ state: STATES["connected"] });
    expect(google.revoked).toEqual([]);
  });

  it("連接綁帳號不綁登入：重新登入仍看得到同一個連接；失效的登入一律 401", async () => {
    const account = await newAccount();
    const google = googleFor(account.subject);
    const app = makeApp({ now: () => NOW_MS, googleFetch: google.fetch });
    expect((await gmailCall(app, "POST", { token: account.token, json: connectBody() })).status).toBe(200);

    // 換一支新登入（同一個 workspace，例如登出所有裝置後重新登入）：Gmail 連接不受影響。
    const relogin = await tokenFor(account.workspace);
    expect((await gmailCall(app, "GET", { token: relogin })).body).toMatchObject({ state: STATES["connected"] });

    // 失效（過期）的登入打這三條一律 401，而且拿不到新登入、看不到任何 Gmail 狀態。
    const futureApp = makeApp({ now: () => NOW_MS + 365 * 24 * 3600_000, googleFetch: google.fetch });
    for (const method of ["GET", "POST", "DELETE"]) {
      const denied = await gmailCall(futureApp, method, {
        token: account.token,
        ...(method === "POST" ? { json: connectBody({ clientMutationId: "cm_gmail_expired" }) } : {}),
      });
      expect(denied.status, method).toBe(401);
      expect(denied.body, method).toEqual({ error: { code: "unauthorized", message: "session token 已過期" } });
      expect(denied.headers.get("x-missy-session"), method).toBeNull();
    }
  });

  it("已撤銷的 30 天正式登入：三條端點都 401，壞本文或缺金鑰也先 401", async () => {
    const account = await newAccount();
    const google = googleFor(account.subject);
    const app = makeApp({ now: () => NOW_MS, googleFetch: google.fetch });
    // 正式登入是 30 天：剩餘時間還長，middleware 不會先驗世代，驗世代只能靠路由自己先做。
    const token = await tokenFor(account.workspace, DEVICE_A, 30 * 24 * 60 * 60);
    expect((await gmailCall(app, "POST", { token, json: connectBody() })).status).toBe(200);
    expect((await call(app, "POST", "/v1/session/logout-all", { token })).status).toBe(204);

    for (const method of ["GET", "DELETE"]) {
      expect((await gmailCall(app, method, { token })).status, method).toBe(401);
    }
    const valid = await gmailCall(app, "POST", { token, json: connectBody() });
    expect(valid.status, "合法 POST").toBe(401);
    expect(valid.headers.get("x-missy-session"), "已撤銷的登入不能換到新登入").toBeNull();

    // 先驗登入再解析本文、再讀設定：壞本文／缺金鑰只能是 401，不能是 400／500。
    const emptyBody = await gmailCall(app, "POST", { token, json: {} });
    expect(emptyBody.status, "已撤銷的登入送空本文").toBe(401);
    const malformed = await gmailCall(app, "POST", { token, raw: new TextEncoder().encode("not json") });
    expect(malformed.status, "已撤銷的登入送壞本文").toBe(401);
    const noKey = await gmailCall(app, "POST", {
      token,
      json: connectBody(),
      bindings: { GMAIL_TOKEN_ENCRYPTION_KEY: undefined } as unknown as Partial<Env>,
    });
    expect(noKey.status, "已撤銷的登入不該回 500 洩漏設定狀態").toBe(401);

    // 全程沒有再打 Google（授權碼只在自己連接那一次用掉）。
    const exchanges = google.requests.filter((request) => request.form.get("grant_type") === "authorization_code");
    expect(exchanges.length).toBe(1);
  });

  it("登出所有裝置不會中斷 Gmail：重新登入仍看得到同一個連接（舊登入照樣 401）", async () => {
    const account = await newAccount();
    const google = googleFor(account.subject);
    const app = makeApp({ now: () => NOW_MS, googleFetch: google.fetch });
    expect((await gmailCall(app, "POST", { token: account.token, json: connectBody() })).status).toBe(200);

    expect((await call(app, "POST", "/v1/session/logout-all", { token: account.token })).status).toBe(204);
    // 舊登入立刻失效：三條 Gmail 端點都 401，連狀態都看不到（POST 連本文壞掉也是 401）。
    for (const method of ["GET", "DELETE"]) {
      expect((await gmailCall(app, method, { token: account.token })).status, method).toBe(401);
    }
    expect(
      (await gmailCall(app, "POST", { token: account.token, json: connectBody({ clientMutationId: "cm_gmail_revoked" }) }))
        .status,
    ).toBe(401);
    expect((await gmailCall(app, "POST", { token: account.token, json: {} })).status).toBe(401);

    // 同一個 Google 帳號重新登入（世代 +1）：Gmail 連接是另一個東西，不受影響、也沒有被撤銷。
    const workspaceId = WorkspaceId.parse(account.workspace);
    const deviceId = DeviceId.parse("device_record_phone");
    if (!workspaceId || !deviceId) throw new Error("測試的 workspace／device id 不合法");
    const relogin = await signSessionToken(env.DEV_TOKEN_SECRET, { workspaceId, deviceId, generation: 1, ttlSeconds: 3600 });
    const after = await gmailCall(app, "GET", { token: relogin });
    expect(after.status).toBe(200);
    expect(after.body).toMatchObject({ state: STATES["connected"], googleAccountEmail: EMAIL });
    expect(google.revoked).toEqual([]);
  });

  it("沒有加密金鑰或 client secret 就 fail closed：500，不落任何憑證、也不打 Google", async () => {
    const UNSET_ENCRYPTION_KEY = { GMAIL_TOKEN_ENCRYPTION_KEY: undefined } as unknown as Partial<Env>;
    const UNSET_CLIENT_SECRET = { GOOGLE_OAUTH_CLIENT_SECRET: undefined } as unknown as Partial<Env>;
    const account = await newAccount();
    const google = googleFor(account.subject);
    const app = makeApp({ now: () => NOW_MS, googleFetch: google.fetch });

    const noKey = await gmailCall(app, "POST", {
      token: account.token,
      json: connectBody(),
      bindings: UNSET_ENCRYPTION_KEY,
    });
    expect(noKey.status).toBe(500);
    expect(noKey.body).toEqual({
      error: {
        code: "internal",
        message: "伺服器設定錯誤：GMAIL_TOKEN_ENCRYPTION_KEY 未設定或短於 32 字元",
      },
    });
    expect(await storageContains(account.workspace, REFRESH_TOKEN)).toBe(false);

    // 短金鑰（31 字元）也是設定錯誤：fail closed 500、不打 Google、什麼都不存。
    const shortKey = await gmailCall(app, "POST", {
      token: account.token,
      json: connectBody({ clientMutationId: "cm_gmail_short_key" }),
      bindings: { GMAIL_TOKEN_ENCRYPTION_KEY: "k".repeat(31) },
    });
    expect(shortKey.status).toBe(500);
    expect(shortKey.body).toEqual({
      error: { code: "internal", message: "伺服器設定錯誤：GMAIL_TOKEN_ENCRYPTION_KEY 未設定或短於 32 字元" },
    });
    expect(await storageContains(account.workspace, REFRESH_TOKEN)).toBe(false);

    const noSecret = await gmailCall(app, "POST", {
      token: account.token,
      json: connectBody(),
      bindings: UNSET_CLIENT_SECRET,
    });
    expect(noSecret.status).toBe(500);
    expect(noSecret.body).toMatchObject({ error: { code: "internal" } });
    // 設定不完整就完全不打 Google：連授權碼都沒送出去。
    expect(google.requests).toEqual([]);
  });
});
