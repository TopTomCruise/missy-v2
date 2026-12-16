import { describe, expect, it } from "vitest";

import { createApp, PUBLIC_PATHS } from "../src/app";
import { createFakeProviders, type Providers } from "../src/providers/index";

import { fakeUpstream } from "./fake-upstream";
import {
  DEVICE_A,
  call,
  callRaw,
  makeApp,
  quotaUsage,
  resetGlobalUsage,
  tokenFor,
  uniqueWorkspace,
  uploadSegments,
  workspaceRows,
  type TestApp,
} from "./support";

/**
 * 通則（#69）：除了下面明確列出的公開端點，**每一條**已認證端點都先驗登入才做事。
 *
 * 端點清單不手寫：直接讀 Hono 實際的路由表，所以新端點（例如 #100 的 `GET /v1/deals`）
 * 一註冊就自動被這條規則涵蓋，不必有人記得回來加一行。
 *
 * 兩次退修的成因都是「登入驗得比副作用晚」：PR #52 的分段上傳先解析本文、扣全域配額再打上游；
 * PR #64 的 Gmail 連接先讀設定、換權杖再驗世代。這裡用同一支已撤銷／已過期的登入，
 * 搭配錯誤的本文與缺的設定打每一條路徑，斷言 401 且什麼事都沒發生。
 */

/** 30 天：離換發門檻還很遠，所以只有「路由自己有沒有先驗世代」會決定結果。 */
const THIRTY_DAYS = 30 * 24 * 60 * 60;

/**
 * 不需要 session 的端點，逐條寫為什麼。清單是白名單：其餘路由一律預期 401，
 * 新增公開端點就必須在這裡留下理由，不會靜默被排除。
 */
const PUBLIC_ROUTES: readonly { readonly method: string; readonly path: string; readonly why: string }[] = [
  {
    method: "GET",
    path: "/healthz",
    why: "健康檢查與供應商白名單：部署與監控在不帶任何憑證的情況下要能讀，內容只有 endpoint／model／region／trust。",
  },
  {
    method: "POST",
    path: "/v1/dev/session",
    why: "本機 dev 登入端點：它的工作就是「發 session」，呼叫時本來就沒有 session（ENV 不是 local 時一律 404）。",
  },
  {
    method: "POST",
    path: "/v1/auth/google",
    why: "Google 登入端點：以 Google ID token 證明身分，拿到 Missy session 之前本來就沒有 session。",
  },
];

/** 路由參數的具體值：格式合法，讓「不是 401」只可能來自這條路由自己。 */
const PARAM_VALUES: Record<string, string> = {
  recordingId: "rec_auth_first",
  index: "0",
  draftId: "draft_auth_first",
  brandId: "brand_auth_first",
  dealId: "deal_auth_first",
  letterId: "letter_auth_first",
  pendingId: "pending_auth_first",
  todoId: "todo_auth_first",
  suggestionId: "sugg_auth_first",
};

/** 壞掉的 JSON：任何先解析本文的端點都會回 400（不是 401），測試因此看得到順序錯了。 */
const BROKEN_BODY = new TextEncoder().encode('{"mutation": 壞掉,}');

/** 缺的設定：先讀設定的端點（Gmail 連接、Google 名單）會回 500／403 而不是 401。 */
const MISSING_CONFIG = {
  GOOGLE_OAUTH_CLIENT_ID: "",
  GOOGLE_OAUTH_CLIENT_SECRET: "",
  GMAIL_TOKEN_ENCRYPTION_KEY: "",
  ALLOWED_GOOGLE_EMAILS: "",
} as const;

interface Route {
  readonly method: string;
  readonly path: string;
}

/** 實際路由表扣掉公開端點。`ALL` 是中介層註冊，不是端點。 */
function coveredRoutes(): Route[] {
  const publicKeys = new Set(PUBLIC_ROUTES.map((route) => `${route.method} ${route.path}`));
  return makeApp()
    .routes.filter((route) => route.method !== "ALL")
    .map((route) => ({ method: route.method, path: route.path }))
    .filter((route) => !publicKeys.has(`${route.method} ${route.path}`));
}

function concreteUrl(path: string): string {
  return path.replaceAll(/:([A-Za-z]+)/g, (_match, name: string) => {
    const value = PARAM_VALUES[name];
    // 新端點帶了沒看過的參數：寧可讓測試紅，也不要送出一個必然 404 的路徑。
    if (value === undefined) throw new Error(`測試沒有 ${name} 的範例值，請補進 PARAM_VALUES`);
    return value;
  });
}

function envelopeFor(route: Route): { readonly headers: Record<string, string>; readonly raw?: Uint8Array } {
  if (route.method === "GET" || route.method === "DELETE") return { headers: {} };
  // 分段上傳在讀本文之前先看標頭：標頭合法才會走到「解析本文」那一步。
  if (route.method === "PUT" && route.path === "/v1/recordings/:recordingId/segments/:index") {
    return {
      headers: {
        "content-type": "application/octet-stream",
        "x-local-digest": "sha256_auth_first",
        "x-segment-start-ms": "0",
        "x-segment-end-ms": "600000",
      },
      raw: BROKEN_BODY,
    };
  }
  return { headers: { "content-type": "application/json" }, raw: BROKEN_BODY };
}

/** 假的供應商加計數：任何轉寫或模型呼叫都會被看到，不必知道是哪一條路由叫的。 */
function countedProviders(): { readonly providers: Providers; readonly calls: { stt: number; llm: number } } {
  const base = createFakeProviders();
  const calls = { stt: 0, llm: 0 };
  const providers: Providers = {
    stt: {
      async transcribe(input) {
        calls.stt += 1;
        return base.stt.transcribe(input);
      },
    },
    llm: {
      async draft(input) {
        calls.llm += 1;
        return base.llm.draft(input);
      },
      async rewrite(input) {
        calls.llm += 1;
        return base.llm.rewrite(input);
      },
      async todoReply(input) {
        calls.llm += 1;
        return base.llm.todoReply(input);
      },
    },
  };
  return { providers, calls };
}

function errorCodeOf(text: string): string | null {
  try {
    return (JSON.parse(text) as { error?: { code?: string } }).error?.code ?? null;
  } catch {
    return null;
  }
}

const ROUTES = coveredRoutes();

describe("已認證端點一律先驗登入（#69）", () => {
  it("路由表扣掉公開端點之後還有端點要驗，公開清單沒有多出實際不存在的路徑", () => {
    expect(ROUTES.length).toBeGreaterThan(20);
    const registered = new Set(makeApp().routes.map((route) => `${route.method} ${route.path}`));
    for (const route of PUBLIC_ROUTES) {
      expect(registered, `公開清單寫了不存在的 ${route.method} ${route.path}`).toContain(`${route.method} ${route.path}`);
    }
    for (const route of ROUTES) expect(route.method, "路由表不該有 OPTIONS").not.toBe("OPTIONS");
  });

  it("原始碼的免驗清單與這裡寫的理由一致：新增公開端點不能只改一邊", () => {
    const documented = PUBLIC_ROUTES.filter((route) => route.path.startsWith("/v1/"))
      .map((route) => route.path)
      .sort();
    expect(documented).toEqual([...PUBLIC_PATHS].sort());
    const registered = new Set(makeApp().routes.map((route) => route.path));
    for (const path of PUBLIC_PATHS) expect(registered, `免驗清單寫了不存在的 ${path}`).toContain(path);
  });

  it("帶有效登入又真的做事時，workspaceRows 看得到寫入：上面的「沒有寫入」不是永遠成立", async () => {
    const app = makeApp();
    const workspace = uniqueWorkspace("ws_auth_first_probe");
    const token = await tokenFor(workspace, DEVICE_A, THIRTY_DAYS);
    const before = await workspaceRows(workspace);
    await uploadSegments(app, token, "rec_auth_first_probe", 1);
    expect(await workspaceRows(workspace)).not.toBe(before);
  });

  for (const route of ROUTES) {
    it(`${route.method} ${route.path}：已撤銷與過期的登入都 401，且不解析本文、不讀設定、不扣配額、不外呼、不寫入`, async () => {
      await resetGlobalUsage();
      const { providers, calls } = countedProviders();
      const upstream = fakeUpstream(() => ({ json: {} }));
      const app: TestApp = createApp({ providers, googleFetch: upstream.fetch });
      const url = concreteUrl(route.path);
      const envelope = envelopeFor(route);

      // 對照組：同一支有效的登入走得到這條路由（可能 400／404，但不是 401）。
      // 沒有這一條，下面的 401 也可能只是「所有請求都 401」。
      // 對照組用另一個 workspace：`POST /v1/session/logout-all` 自己就會撤銷，
      // 不能把待測的登入一起撤掉。
      const control = uniqueWorkspace("ws_auth_first_ok");
      const live = await tokenFor(control, DEVICE_A, THIRTY_DAYS);
      const liveResult = await callRaw(app, route.method, url, { token: live, ...envelope, bindings: MISSING_CONFIG });
      expect(liveResult.status, "有效的登入應走到路由，由路由自己判斷這份本文").not.toBe(401);

      // 已撤銷：簽章與到期日都還在，只有登入世代被「登出所有裝置」推進了。
      const workspace = uniqueWorkspace("ws_auth_first");
      const revoked = await tokenFor(workspace, DEVICE_A, THIRTY_DAYS);
      const logout = await call(app, "POST", "/v1/session/logout-all", { token: revoked });
      expect(logout.status, "撤銷登入本身要先成功").toBe(204);
      // 過期：簽章有效，exp 已過。
      const expired = await tokenFor(workspace, DEVICE_A, -60);

      const callsBefore = { ...calls };
      const upstreamBefore = upstream.requests.length;
      const rowsBefore = await workspaceRows(workspace);
      // 沒抓到任何表的話，「沒有寫入」就永遠成立；先確認 dump 真的看得到 DO 的內容。
      expect(rowsBefore, "workspaceRows 應讀得到 DO 的表").toContain("session_generation");
      const quotaBefore = await quotaUsage();

      for (const [label, token] of [
        ["已撤銷", revoked],
        ["過期", expired],
      ] as const) {
        const result = await callRaw(app, route.method, url, { token, ...envelope, bindings: MISSING_CONFIG });
        expect(result.status, `${label}的登入應該在做事之前就 401`).toBe(401);
        expect(errorCodeOf(result.text), `${label}的登入要回契約的 unauthorized`).toBe("unauthorized");
        expect(result.headers.get("x-missy-session"), `${label}的登入不應換到新登入`).toBeNull();
      }

      expect({ ...calls }, "不應呼叫任何供應商（轉寫或模型）").toEqual(callsBefore);
      expect(upstream.requests.length, "不應對上游發出任何請求").toBe(upstreamBefore);
      expect(await quotaUsage(), "不應扣掉任何額度").toEqual(quotaBefore);
      expect(await workspaceRows(workspace), "不應寫入任何一列").toBe(rowsBefore);
    });
  }
});
