import { createExecutionContext, env, waitOnExecutionContext } from "cloudflare:test";
import { describe, expect, it } from "vitest";

import { createApp, PUBLIC_PATHS } from "../src/app";
import { createFakeProviders, type Providers } from "../src/providers/index";

import { fakeUpstream } from "./fake-upstream";
import { toneWav } from "./profile-wav";
import {
  DEVICE_A,
  call,
  callRaw,
  draftRequestJson,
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
 *
 * 還有第二種「晚」：本文自己就傳很久（分段上傳的音訊上限 25 MB）。請求送進來時登入還有效、
 * 驗也通過了，但本文還在傳的期間「登出所有裝置」把它撤銷，本文落地後才接著扣額度、打上游。
 * 所以下面另有一組「慢速本文」：每個會讀本文的端點都在本文傳到一半時撤銷登入，
 * 斷言 401 且沒有額度、外呼、寫入。端點同樣從路由表取。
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
  contactId: "contact_auth_first",
  dealId: "deal_auth_first",
  noteId: "note_auth_first",
  letterId: "letter_auth_first",
  pendingId: "pending_auth_first",
  todoId: "todo_auth_first",
  brandFactId: "bfact_auth_first",
  itemId: "brief_auth_first",
  mailId: "mail_auth_first",
  watchId: "watch_auth_first",
  opportunityId: "impopp_auth_first",
  questionId: "ask_auth_first",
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
        "x-recording-started-at": "1797000000000",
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
function countedProviders(): { readonly providers: Providers; readonly calls: { stt: number; llm: number; judgement: number } } {
  const base = createFakeProviders();
  const calls = { stt: 0, llm: 0, judgement: 0 };
  const providers: Providers = {
    stt: {
      async transcribe(input) {
        calls.stt += 1;
        return base.stt.transcribe(input);
      },
      async submit(input) {
        calls.stt += 1;
        return base.stt.submit(input);
      },
      async poll(input) {
        return base.stt.poll(input);
      },
      async discard(input) {
        return base.stt.discard(input);
      },
    },
    llm: {
      async chat(input) {
        calls.llm += 1;
        return base.llm.chat(input);
      },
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
      async brandImport(input) {
        calls.llm += 1;
        return base.llm.brandImport(input);
      },
      async importOpportunities(input) {
        calls.llm += 1;
        return base.llm.importOpportunities(input);
      },
      async dealUpdate(input) {
        calls.llm += 1;
        return base.llm.dealUpdate(input);
      },
    },
    judgement: {
      configured: true,
      async judge(input) {
        calls.judgement += 1;
        return base.judgement.judge(input);
      },
      async judgeEvents(input) {
        calls.judgement += 1;
        return base.judgement.judgeEvents(input);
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

// ---------------------------------------------------------------- 慢速本文

/** 不讀本文的 POST／PUT：沒有「本文傳到一半」的窗口，不在慢速本文的範圍。 */
const NO_BODY_ROUTES: readonly { readonly method: string; readonly path: string; readonly why: string }[] = [
  {
    method: "POST",
    path: "/v1/session/logout-all",
    why: "登出所有裝置沒有本文：它只把登入世代 +1，請求不必等本文就完成。",
  },
  {
    method: "POST",
    path: "/v1/brands/:brandId/undo-create",
    why: "收回剛建立的品牌沒有本文：要收哪一個只看路徑。",
  },
  {
    method: "POST",
    path: "/v1/deals/:dealId/undo-create",
    why: "收回剛建立的商機沒有本文：要收哪一個只看路徑。",
  },
  {
    method: "POST",
    path: "/v1/notes/:noteId/undo-create",
    why: "收回匯入剛建的往來沒有本文：要收哪一筆只看路徑。",
  },
  {
    method: "POST",
    path: "/v1/gmail/expiry-notice/ack",
    why: "標記授權過期刪前提醒已看沒有本文：對象就是這個帳號的 Gmail 連接。",
  },
  {
    method: "POST",
    path: "/v1/recordings/:recordingId/segments/:index/skip",
    why: "略過某一段沒有本文：哪一場第幾段都在路徑上。",
  },
];

/**
 * 會讀本文的已認證端點：路由表上的 POST／PUT 扣掉 `NO_BODY_ROUTES`。
 * 新端點只要是 POST／PUT 就一定進這組，不必有人記得回來加一行。
 */
const BODY_ROUTES = ROUTES.filter(
  (route) =>
    (route.method === "POST" || route.method === "PUT") &&
    !NO_BODY_ROUTES.some((skip) => skip.method === route.method && skip.path === route.path),
);

interface BodyFixture {
  /** 一份「登入還有效就會被做完」的本文；長度與內容不重要，能不能走到副作用才重要。 */
  readonly body: string | Uint8Array;
  readonly headers?: Record<string, string>;
  /** 這條端點需要才給；沒給就沿用測試預設（例如故意讓 Gmail 的設定是缺的）。 */
  readonly bindings?: Record<string, string>;
}

function mutationBody(clientMutationId: string, entityId: string): Record<string, unknown> {
  return { workspace_id: "unused", client_mutation_id: clientMutationId, entity_id: entityId, base_revision: "0" };
}

/**
 * 每條會讀本文的端點一份樣本。樣本不必讓請求成功，只要「不是空字串」「不是先被 400 擋掉」，
 * 這樣撤銷後才會走到我們要看的那些人（配額、上游、DO 寫入）。
 */
const BODY_FIXTURES: Record<string, BodyFixture> = {
  "POST /v1/gmail/connection": {
    body: JSON.stringify({ clientMutationId: "cm_slow_gmail", serverAuthCode: "slow-auth-code" }),
    headers: { "content-type": "application/json" },
    // 設定齊全，撤銷後才會走到「向 Google 換權杖」那一步。
    bindings: {
      GOOGLE_OAUTH_CLIENT_ID: "slow-client",
      GOOGLE_OAUTH_CLIENT_SECRET: "slow-client-secret",
      GMAIL_TOKEN_ENCRYPTION_KEY: "slow-gmail-encryption-key-not-real-0123456789",
    },
  },
  "POST /v1/recordings/:recordingId/call-judgement": {
    body: new Uint8Array([1, 2, 3, 4]),
    headers: { "content-type": "application/octet-stream" },
  },
  "POST /v1/profile": {
    body: JSON.stringify({ client_mutation_id: "cm_slow_profile", changes: [{ field: "USER_PROFILE_FIELD_COMPANY", value: "慢速本文公司" }] }),
    headers: { "content-type": "application/json" },
  },
  "POST /v1/profile/audio": {
    body: toneWav(1),
    headers: { "content-type": "audio/wav" },
  },
  "POST /v1/chat/turns": {
    body: JSON.stringify({ request_id: "req_slow_chat", messages: [{ role: "CHAT_ROLE_USER", text: "新增山霧美業" }] }),
    headers: { "content-type": "application/json" },
  },
  "POST /v1/calendar/event-judgements": {
    body: JSON.stringify({
      events: [
        {
          occurrence_key: "work|ev_slow|0",
          title: "慢速行程",
          start_ms: "1797559200000",
          end_ms: "1797562800000",
        },
      ],
      examples: [],
    }),
    headers: { "content-type": "application/json" },
  },
  "PUT /v1/recordings/:recordingId/segments/:index": {
    body: new Uint8Array(4096).fill(7),
    headers: {
      "content-type": "application/octet-stream",
      "x-recording-started-at": "1797000000000",
      "x-local-digest": "sha256_slow_body",
      "x-segment-start-ms": "0",
      "x-segment-end-ms": "600000",
    },
  },
  "POST /v1/recordings/:recordingId/draft": { body: JSON.stringify(draftRequestJson()) },
  "PUT /v1/push/devices": {
    body: JSON.stringify({ token: "fcm_slow_body_token_0123456789" }),
    headers: { "content-type": "application/json" },
  },
  "POST /v1/recordings/:recordingId/transcription/confirm": {
    body: JSON.stringify({ draftId: "" }),
    headers: { "content-type": "application/json" },
  },
  "POST /v1/recordings/:recordingId/private-deletion": {
    body: JSON.stringify({ mutation: mutationBody("cm_slow_private", "rec_auth_first") }),
  },
  "POST /v1/recordings/:recordingId/draft-deletion": {
    body: JSON.stringify({
      mutation: mutationBody("cm_slow_draft_deletion", "rec_auth_first"),
      scope: "DRAFT_DELETION_SCOPE_DRAFT_ONLY",
    }),
  },
  "POST /v1/contacts": {
    body: JSON.stringify({
      mutation: mutationBody("cm_slow_contact", "ws_slow_body"),
      brand_ids: ["brand_auth_first"],
      name: "慢速本文聯絡人",
      email: "slow-contact@example.com",
      title: "經理",
    }),
  },
  "POST /v1/contacts/:contactId/edits": {
    body: JSON.stringify({
      mutation: mutationBody("cm_slow_contact_edit", "contact_auth_first"),
      brand_ids: ["brand_auth_first"],
      name: "慢速本文聯絡人",
      email: "slow-contact@example.com",
    }),
  },
  "POST /v1/contacts/:contactId/delete": { body: JSON.stringify({ mutation: mutationBody("cm_slow_contact_delete", "contact_auth_first") }) },
  "POST /v1/company-info/search": { body: JSON.stringify({ query: "SL-240" }) },
  "POST /v1/company-info/batch": {
    body: JSON.stringify({
      client_mutation_id: "cm_slow_ci_batch",
      items: [{ category: "價格", content: "慢速本文公司資料", source: { kind: "COMPANY_INFO_SOURCE_KIND_PASTE", label: "貼上的文字", date: "2026-12-29" } }],
    }),
  },
  "POST /v1/company-info/update": {
    body: JSON.stringify({ client_mutation_id: "cm_slow_ci_update", info_id: "cinfo_auth_first", base_revision: 1, category: "價格", content: "慢速本文更新" }),
  },
  "POST /v1/company-info/state": {
    body: JSON.stringify({ client_mutation_id: "cm_slow_ci_state", info_id: "cinfo_auth_first", base_revision: 1, action: "COMPANY_INFO_ACTION_DELETE" }),
  },
  "POST /v1/company-info/undo": {
    body: JSON.stringify({ client_mutation_id: "cm_slow_ci_undo", items: [{ info_id: "cinfo_auth_first", base_revision: 1 }] }),
  },
  "POST /v1/brands": { body: JSON.stringify({ request_id: "brand_req_slow_body", display_name: "慢速本文品牌" }) },
  "POST /v1/brand-imports/analyze": { body: JSON.stringify({ rows: [{ row: 1, cells: ["慢速本文品牌"] }] }) },
  "POST /v1/brand-imports/opportunities": {
    body: JSON.stringify({ batch_id: "slow_batch", today: "2026-12-25", candidates: [] }),
  },
  "POST /v1/brand-imports/opportunities/:opportunityId/actions": {
    body: JSON.stringify({ mutation: mutationBody("cm_slow_opp", "impopp_auth_first"), kind: "IMPORT_OPPORTUNITY_ACTION_KIND_SNOOZE" }),
  },
  "POST /v1/brands/:brandId/renames": { body: JSON.stringify(mutationBody("cm_slow_brand", "brand_auth_first")) },
  "POST /v1/drafts/:draftId/brand-assignments": {
    body: JSON.stringify(mutationBody("cm_slow_brand_assign", "draft_auth_first")),
  },
  "POST /v1/brands/:brandId/deals": { body: JSON.stringify(mutationBody("cm_slow_deal", "brand_auth_first")) },
  "POST /v1/deals/:dealId/renames": { body: JSON.stringify(mutationBody("cm_slow_deal_rename", "deal_auth_first")) },
  "POST /v1/deals/:dealId/stage": { body: JSON.stringify(mutationBody("cm_slow_deal_stage", "deal_auth_first")) },
  "POST /v1/deals/:dealId/expected-close": { body: JSON.stringify(mutationBody("cm_slow_close_set", "deal_auth_first")) },
  "POST /v1/deals/:dealId/expected-close/undo": { body: JSON.stringify(mutationBody("cm_slow_close_undo", "deal_auth_first")) },
  "POST /v1/deals/:dealId/expected-close/suggestion": { body: JSON.stringify(mutationBody("cm_slow_close_decide", "deal_auth_first")) },
  "POST /v1/deals/:dealId/progress": { body: JSON.stringify(mutationBody("cm_slow_progress", "deal_auth_first")) },
  "POST /v1/deals/:dealId/progress/dismiss-suggestion": { body: JSON.stringify(mutationBody("cm_slow_progress_dismiss", "deal_auth_first")) },
  "POST /v1/deals/:dealId/progress/candidates": { body: JSON.stringify(mutationBody("cm_slow_progress_decide", "deal_auth_first")) },
  "POST /v1/brands/:brandId/note": { body: JSON.stringify(mutationBody("cm_slow_brand_note", "brand_auth_first")) },
  "POST /v1/deals/:dealId/notes": { body: JSON.stringify(mutationBody("cm_slow_note_add", "deal_auth_first")) },
  "POST /v1/deals/:dealId/todos": { body: JSON.stringify(mutationBody("cm_slow_todo_add", "deal_auth_first")) },
  "POST /v1/todos/:todoId/undo-create": { body: JSON.stringify({ remove_deal: true }) },
  "POST /v1/notes/:noteId/edits": { body: JSON.stringify(mutationBody("cm_slow_note_edit", "note_auth_first")) },
  "POST /v1/notes/:noteId/delete": { body: JSON.stringify(mutationBody("cm_slow_note_delete", "note_auth_first")) },
  "POST /v1/deals/:dealId/update-suggestions": {
    body: JSON.stringify({ text: "林經理說本季先暫緩", clientMutationId: "cm_slow_update" }),
  },
  "POST /v1/deals/:dealId/update-suggestions/:suggestionId/apply": {
    body: JSON.stringify(mutationBody("cm_slow_update_apply", "sugg_auth_first")),
  },
  "POST /v1/drafts/:draftId/assignments": {
    body: JSON.stringify(mutationBody("cm_slow_assign", "draft_auth_first")),
  },
  "POST /v1/drafts/:draftId/auto-actions/undo": {
    body: JSON.stringify(mutationBody("cm_slow_auto_undo", "draft_auth_first")),
  },
  "POST /v1/drafts/:draftId/auto-actions/assign": {
    body: JSON.stringify({ ...mutationBody("cm_slow_auto_assign", "draft_auth_first"), todo_id: "todo_auth_first", deal_id: "deal_auth_first" }),
  },
  "POST /v1/letters/:letterId/edits": { body: JSON.stringify(mutationBody("cm_slow_letter", "letter_auth_first")) },
  "POST /v1/letters/:letterId/attachments": {
    body: JSON.stringify(mutationBody("cm_slow_attachment", "letter_auth_first")),
  },
  "POST /v1/letters/:letterId/rewrite": { body: JSON.stringify({ field: "subject", ask: "shorter" }) },
  "POST /v1/pending/:pendingId/answers": {
    body: JSON.stringify({ mutation: mutationBody("cm_slow_pending", "pending_auth_first"), kind: "PENDING_ANSWER_KIND_CONFIRM" }),
  },
  "POST /v1/todos/:todoId/actions": {
    body: JSON.stringify({ mutation: mutationBody("cm_slow_todo", "todo_auth_first"), kind: "TODO_ACTION_KIND_ADD" }),
  },
  "POST /v1/brief/items/:itemId/actions": {
    body: JSON.stringify({ mutation: mutationBody("cm_slow_brief", "brief_auth_first"), kind: "MORNING_BRIEF_ACTION_KIND_SNOOZE" }),
  },
  "POST /v1/terms/judge": {
    body: JSON.stringify({ kind: "TERM_EDIT_KIND_BRAND_NAME", before: "許海科技", after: "旭海科技" }),
  },
  "POST /v1/meeting-prep": {
    body: JSON.stringify({ occurrenceKey: "cal|ev_auth|0", title: "晴禾週會" }),
  },
  "POST /v1/mails/pending/:mailId/actions": {
    body: JSON.stringify({ client_mutation_id: "cm_slow_mail_pending", kind: "PENDING_MAIL_ACTION_KIND_NOT_CUSTOMER" }),
  },
  "POST /v1/mails/doorbell": {
    body: JSON.stringify({ name: "林經理" }),
  },
  "POST /v1/watches": {
    body: JSON.stringify({ client_mutation_id: "cm_slow_watch_create", brand_id: "brand_auth_first", kind: "WATCH_KIND_QUIET_DAYS", quiet_days: 3 }),
  },
  "POST /v1/watches/:watchId/update": {
    body: JSON.stringify({ client_mutation_id: "cm_slow_watch_update", quiet_days: 5 }),
  },
  "POST /v1/watches/:watchId/stop": {
    body: JSON.stringify({ client_mutation_id: "cm_slow_watch_stop" }),
  },
  "POST /v1/watches/:watchId/resume": {
    body: JSON.stringify({ client_mutation_id: "cm_slow_watch_resume" }),
  },
  "POST /v1/watches/:watchId/undo-create": {
    body: JSON.stringify({ client_mutation_id: "cm_slow_watch_undo" }),
  },
  "POST /v1/watches/:watchId/trigger-meeting": {
    body: JSON.stringify({ client_mutation_id: "cm_slow_watch_meeting", change_kind: "cancelled", change_summary: "已取消" }),
  },
  "POST /v1/facts/:brandFactId/actions": {
    body: JSON.stringify({
      mutation: mutationBody("cm_slow_fact", "bfact_auth_first"),
      kind: "BRAND_FACT_ACTION_KIND_PROMOTE_TO_CONFIRMED",
    }),
  },
  "POST /v1/suggestions/:suggestionId/decisions": {
    body: JSON.stringify({ mutation: mutationBody("cm_slow_suggestion", "sugg_auth_first") }),
  },
  "POST /v1/progress-asks/:questionId/answer": {
    body: JSON.stringify({
      mutation: mutationBody("cm_slow_progress_ask_answer", "ask_auth_first"),
      answerText: "送了",
      chosenIntent: "PROGRESS_ASK_INTENT_DONE",
    }),
  },
  "POST /v1/progress-asks/:questionId/undo": {
    body: JSON.stringify({ mutation: mutationBody("cm_slow_progress_ask_undo", "ask_auth_first") }),
  },
  "POST /v1/progress-asks/evaluate-draft": {
    body: JSON.stringify({ draftId: "draft_auth_first" }),
  },
};

interface SlowBodyOutcome {
  readonly kind: "read-body" | "never-read";
  readonly status: number;
  readonly before: { quota: { audioMs: number; tokens: number }; calls: { stt: number; llm: number; judgement: number }; upstream: number; rows: string };
  readonly after: { quota: { audioMs: number; tokens: number }; calls: { stt: number; llm: number; judgement: number }; upstream: number; rows: string };
}

/**
 * 送一個「本文慢慢才到」的請求：伺服器開始讀本文之後，等 `revokeWhileReading` 決定要不要撤銷，
 * 記下基準，才把本文放行。回傳前後的配額、供應商呼叫、上游請求數與 DO 內容。
 */
async function slowBodyRequest(
  route: Route,
  fixture: BodyFixture,
  options: { readonly revokeWhileReading: boolean },
): Promise<SlowBodyOutcome> {
  await resetGlobalUsage();
  const { providers, calls } = countedProviders();
  const upstream = fakeUpstream(() => ({ json: {} }));
  const app = createApp({ providers, googleFetch: upstream.fetch });
  const workspace = uniqueWorkspace("ws_slow_body");
  const token = await tokenFor(workspace, DEVICE_A, THIRTY_DAYS);

  let readStarted!: () => void;
  const reading = new Promise<void>((resolve) => {
    readStarted = resolve;
  });
  let release!: () => void;
  const released = new Promise<void>((resolve) => {
    release = resolve;
  });
  const bytes = typeof fixture.body === "string" ? new TextEncoder().encode(fixture.body) : fixture.body;
  const body = new ReadableStream<Uint8Array>(
    {
      async pull(controller) {
        // 伺服器已經開始讀本文，但本文還沒到：這就是要撤銷登入的那一刻。
        readStarted();
        await released;
        controller.enqueue(bytes);
        controller.close();
      },
    },
    { highWaterMark: 0 },
  );

  const headers = new Headers(fixture.headers ?? {});
  headers.set("authorization", `Bearer ${token}`);
  const request = new Request(`https://missy.test${concreteUrl(route.path)}`, {
    method: route.method,
    headers,
    body,
    duplex: "half",
  } as RequestInit);
  const bindings = fixture.bindings === undefined ? env : ({ ...env, ...fixture.bindings } as typeof env);
  const ctx = createExecutionContext();
  const pending = Promise.resolve(app.fetch(request, bindings, ctx));

  const first = await Promise.race([
    reading.then(() => "reading" as const),
    pending.then(() => "finished" as const),
  ]);
  if (first === "finished") {
    await waitOnExecutionContext(ctx);
    const response = await pending;
    // 沒讀本文就沒有「本文傳到一半」的窗口；呼叫端決定要不要接受這個結果。
    return {
      kind: "never-read",
      status: response.status,
      before: { quota: { audioMs: 0, tokens: 0 }, calls: { stt: 0, llm: 0, judgement: 0 }, upstream: 0, rows: "" },
      after: { quota: { audioMs: 0, tokens: 0 }, calls: { stt: 0, llm: 0, judgement: 0 }, upstream: 0, rows: "" },
    };
  }

  if (options.revokeWhileReading) {
    // 本文還在傳的時候按「登出所有裝置」：從這裡開始，這個登入已經不能用了。
    expect((await call(app, "POST", "/v1/session/logout-all", { token })).status).toBe(204);
  }
  const before = {
    quota: await quotaUsage(),
    calls: { ...calls },
    upstream: upstream.requests.length,
    rows: await workspaceRows(workspace),
  };
  release();
  const response = await pending;
  await waitOnExecutionContext(ctx);
  return {
    kind: "read-body",
    status: response.status,
    before,
    after: { quota: await quotaUsage(), calls: { ...calls }, upstream: upstream.requests.length, rows: await workspaceRows(workspace) },
  };
}

describe("慢速本文（#69 退修）：本文傳到一半撤銷登入", () => {
  it("每個會讀本文的已認證端點都有本文樣本：新端點不能靠 400 混過去", () => {
    const missing = BODY_ROUTES.filter((route) => BODY_FIXTURES[`${route.method} ${route.path}`] === undefined);
    expect(missing.map((route) => `${route.method} ${route.path}`)).toEqual([]);
  });

  it("不讀本文的 POST／PUT 只有列出來的那幾條，而且真的存在", () => {
    const registered = new Set(makeApp().routes.map((route) => `${route.method} ${route.path}`));
    for (const route of NO_BODY_ROUTES) {
      expect(registered, `不讀本文的清單寫了不存在的 ${route.method} ${route.path}`).toContain(
        `${route.method} ${route.path}`,
      );
      expect(BODY_ROUTES.map((item) => `${item.method} ${item.path}`)).not.toContain(`${route.method} ${route.path}`);
    }
  });

  for (const route of BODY_ROUTES) {
    it(`${route.method} ${route.path}：本文傳到一半撤銷登入 → 401，沒有額度、外呼、寫入`, async () => {
      const fixture = BODY_FIXTURES[`${route.method} ${route.path}`];
      if (fixture === undefined) throw new Error(`缺 ${route.method} ${route.path} 的本文樣本`);

      const outcome = await slowBodyRequest(route, fixture, { revokeWhileReading: true });
      if (outcome.kind === "never-read") {
        expect.fail(`${route.method} ${route.path} 沒有讀本文：確認它真的不需要本文，是的話加進 NO_BODY_ROUTES`);
      }
      expect(outcome.status, "本文落地時登入已被撤銷，不該再被當成有效登入處理").toBe(401);
      expect(outcome.after.calls, "不應呼叫任何供應商（轉寫或模型）").toEqual(outcome.before.calls);
      expect(outcome.after.upstream, "不應對上游發出任何請求").toBe(outcome.before.upstream);
      expect(outcome.after.quota, "不應扣掉任何額度").toEqual(outcome.before.quota);
      expect(outcome.after.rows, "不應寫入任何一列").toBe(outcome.before.rows);
    });
  }

  // 對照組：證明這兩份本文真的會走到副作用；沒有這一條，上面的 401 也可能只是「本文根本沒用」。
  for (const key of ["PUT /v1/recordings/:recordingId/segments/:index", "POST /v1/gmail/connection"]) {
    it(`對照組：${key} 沒有撤銷時，慢速本文照樣走到副作用`, async () => {
      const route = BODY_ROUTES.find((item) => `${item.method} ${item.path}` === key);
      const fixture = BODY_FIXTURES[key];
      if (route === undefined || fixture === undefined) throw new Error(`找不到 ${key} 的路由或本文樣本`);

      const outcome = await slowBodyRequest(route, fixture, { revokeWhileReading: false });
      expect(outcome.status, "有效的登入應走到路由").not.toBe(401);
      const sideEffect =
        outcome.after.quota.audioMs > outcome.before.quota.audioMs ||
        outcome.after.upstream > outcome.before.upstream ||
        outcome.after.calls.stt > outcome.before.calls.stt ||
        outcome.after.calls.llm > outcome.before.calls.llm ||
        outcome.after.calls.judgement > outcome.before.calls.judgement;
      expect(sideEffect, "對照組要證明這份本文真的會被處理，否則撤銷那一條證明不了什麼").toBe(true);
    });
  }
});
