import { env } from "cloudflare:test";
import { afterEach, describe, expect, it, vi } from "vitest";

import type { Env } from "../src/env";

import { DEVICE_A, callRaw, makeApp, tokenFor, uniqueWorkspace } from "./support";

/**
 * 票 #405：請求本文壞掉時，回應與紀錄都不含本文的任何內容。
 *
 * workerd 會把 Durable Object 丟出的每一個例外連訊息印出來，而解析器的例外訊息帶著本文片段。
 * 所以除了回應與 console，這裡也盯著每一次 DO 呼叫：壞本文不可以讓任何一次呼叫丟例外。
 *
 * 端點清單讀 Hono 實際的路由表：新的寫入端點一註冊就被涵蓋。
 */

const SECRET = "晴禾報價九萬八";

/** 兩種壞法：不是 JSON（V8 的訊息帶本文片段），以及是 JSON 但不合契約（protobuf 的訊息帶欄位值）。 */
const BAD_BODIES = [
  { kind: "不是合法 JSON", text: `{"note": ${SECRET},}` },
  { kind: "不合契約", text: JSON.stringify(SECRET) },
] as const;

/** 不解析 JSON 本文的寫入端點，逐條寫為什麼；其餘一律要回 400。 */
const NO_JSON_BODY: Readonly<Record<string, string>> = {
  "PUT /v1/recordings/:recordingId/segments/:index": "本文是音訊位元組",
  "POST /v1/recordings/:recordingId/call-judgement": "本文是音訊位元組",
  "POST /v1/session/logout-all": "不讀本文",
  "POST /v1/brands/:brandId/undo-create": "不讀本文",
  "POST /v1/deals/:dealId/undo-create": "不讀本文",
  "POST /v1/notes/:noteId/undo-create": "不讀本文",
  "POST /v1/gmail/expiry-notice/ack": "不讀本文",
  "POST /v1/recordings/:recordingId/segments/:index/skip": "不讀本文",
};

const PARAM_VALUES: Record<string, string> = {
  recordingId: "rec_bad_body",
  index: "0",
  draftId: "draft_bad_body",
  brandId: "brand_bad_body",
  contactId: "contact_bad_body",
  dealId: "deal_bad_body",
  noteId: "note_bad_body",
  letterId: "letter_bad_body",
  pendingId: "pending_bad_body",
  todoId: "todo_bad_body",
  brandFactId: "bfact_bad_body",
  suggestionId: "sugg_bad_body",
  itemId: "brief_bad_body",
  mailId: "mail_bad_body",
  watchId: "watch_bad_body",
  opportunityId: "impopp_bad_body",
  questionId: "ask_bad_body",
};

const ROUTES = makeApp()
  .routes.filter((route) => route.method !== "ALL" && route.method !== "GET" && route.method !== "DELETE")
  .map((route) => ({ key: `${route.method} ${route.path}`, method: route.method, path: route.path }))
  .filter((route) => !(route.key in NO_JSON_BODY));

function concreteUrl(path: string): string {
  return path.replaceAll(/:([A-Za-z]+)/g, (_match, name: string) => {
    const value = PARAM_VALUES[name];
    if (value === undefined) throw new Error(`測試沒有 ${name} 的範例值，請補進 PARAM_VALUES`);
    return value;
  });
}

/** 轉呼叫真的 WorkspaceDO，記下每一次丟出的例外（那些就是會被印出來的訊息）。 */
function watchedWorkspace(thrown: string[]): Env["WORKSPACE"] {
  const real = env.WORKSPACE;
  return {
    idFromName: (name: string) => real.idFromName(name),
    get: (id: DurableObjectId) => {
      const stub = real.get(id) as unknown as Record<string, (...args: unknown[]) => Promise<unknown>>;
      return new Proxy(
        {},
        {
          get: (_target, property) => {
            if (typeof property !== "string" || property === "then") return undefined;
            return async (...args: unknown[]) => {
              try {
                return await stub[property]!(...args);
              } catch (error) {
                thrown.push(`${property}: ${String(error)}`);
                throw error;
              }
            };
          },
        },
      );
    },
  } as unknown as Env["WORKSPACE"];
}

afterEach(() => vi.restoreAllMocks());

describe("壞掉的請求本文不出現在回應與紀錄裡（票 #405）", () => {
  it("路由表裡有寫入端點可掃，免掃清單沒有多出不存在的路徑", () => {
    expect(ROUTES.length).toBeGreaterThan(20);
    const registered = new Set(makeApp().routes.map((route) => `${route.method} ${route.path}`));
    for (const key of Object.keys(NO_JSON_BODY)) expect(registered).toContain(key);
  });

  describe.each(BAD_BODIES)("本文$kind", ({ text }) => {
    it.each(ROUTES)("$key 回 400，沒有 DO 例外，輸出裡沒有本文", async ({ method, path }) => {
      const logged: string[] = [];
      for (const level of ["log", "info", "warn", "error", "debug"] as const) {
        vi.spyOn(console, level).mockImplementation((...args: unknown[]) => void logged.push(args.map(String).join(" ")));
      }
      const thrown: string[] = [];
      const workspace = uniqueWorkspace("ws_dev_badbody");

      const response = await callRaw(makeApp(), method, concreteUrl(path), {
        token: await tokenFor(workspace, DEVICE_A),
        headers: { "content-type": "application/json" },
        raw: new TextEncoder().encode(text),
        bindings: { WORKSPACE: watchedWorkspace(thrown) },
      });

      expect(response.status, response.text).toBe(400);
      expect(thrown).toEqual([]);
      for (const output of [response.text, ...logged]) {
        expect(output).not.toContain(SECRET.slice(0, 2));
      }
    });
  });
});
