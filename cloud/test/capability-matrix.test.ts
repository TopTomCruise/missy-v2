import { describe, expect, it } from "vitest";

import capabilitiesRaw from "../../contract/ai-capabilities.json?raw";

import { makeApp } from "./support";

/**
 * 票 #282：人機能力對照表。雲端每一條會寫資料的路由都要在表裡，表裡也不能留下已不存在的路由。
 * 路由清單直接讀 Hono 的實際路由表，不靠人記；不寫資料的 POST 只有下面白名單，逐條寫理由。
 */

interface Row {
  readonly action: string;
  readonly ai: string;
  readonly reason?: string;
  readonly ticket?: string;
  readonly evidence?: string;
  readonly sources: readonly string[];
}

const table = JSON.parse(capabilitiesRaw) as { readonly actions?: unknown };

function rows(): readonly Row[] {
  if (!Array.isArray(table.actions)) throw new Error("對照表缺少 actions 陣列");
  return table.actions.map((raw, index) => {
    if (typeof raw !== "object" || raw === null || Array.isArray(raw)) {
      throw new Error(`actions[${index}] 不是物件`);
    }
    const item = raw as Record<string, unknown>;
    if (typeof item["action"] !== "string") throw new Error(`actions[${index}].action 不是字串`);
    if (typeof item["ai"] !== "string") throw new Error(`actions[${index}].ai 不是字串`);
    if (!Array.isArray(item["sources"]) || item["sources"].some((source) => typeof source !== "string")) {
      throw new Error(`actions[${index}].sources 必須是字串陣列`);
    }
    return {
      action: item["action"],
      ai: item["ai"],
      ...(typeof item["reason"] === "string" ? { reason: item["reason"] } : {}),
      ...(typeof item["ticket"] === "string" ? { ticket: item["ticket"] } : {}),
      ...(typeof item["evidence"] === "string" ? { evidence: item["evidence"] } : {}),
      sources: item["sources"] as readonly string[],
    } satisfies Row;
  });
}

/** 不寫任何資料的路由：不是使用者改資料的動作，或只回判斷結果。 */
const NON_WRITING_ROUTES: Readonly<Record<string, string>> = {
  "POST /v1/dev/session": "本機開發登入端點：只簽 dev token、正式環境 404，不寫業務資料。",
  "POST /v1/brand-imports/analyze": "只回名單整理結果，不寫任何資料列、不存原檔；加入由手機走品牌、聯絡人、備註的路由。",
  "POST /v1/calendar/event-judgements": "只回行程判斷結果，不寫任何資料列。",
  "POST /v1/chat/turns": "只回要做哪些動作，不寫任何資料列、不存對話內容；動作由手機走各自的寫入路由。",
  "POST /v1/chat/voice": "只把說的話轉成文字，不寫任何資料列、不存錄音；之後跟打字一樣走 POST /v1/chat/turns。",
  "POST /v1/company-info/search": "只讀查詢公司資料（用本文送查詢詞避免進網址紀錄），不寫任何資料列。",
  "POST /v1/onboarding/demo": "只回虛構的示範客戶，不寫任何資料列；手機放暫存設定、結束就清掉。",
  "POST /v1/profile/audio": "只回聽出要改哪幾欄，不寫任何資料列、不存錄音；寫入由手機走 POST /v1/profile。",
  "POST /v1/recordings/:recordingId/call-judgement": "只回通話類型判斷結果，不寫任何資料列。",
  "POST /v1/terms/judge": "只回哪些詞是聽錯字，不寫任何資料列、不存改前改後的文字；詞表只在手機。",
};

function routeKeys(): Set<string> {
  return new Set(makeApp().routes.map((route) => `${route.method} ${route.path}`));
}

function writeRouteKeys(): string[] {
  const registered = routeKeys();
  return [...registered]
    .filter((key) => !key.startsWith("GET ") && !key.startsWith("ALL "))
    .filter((key) => NON_WRITING_ROUTES[key] === undefined)
    .sort();
}

function cloudSources(rowsToCheck: readonly Row[]): Set<string> {
  return new Set(
    rowsToCheck
      .flatMap((row) => row.sources)
      .filter((source) => source.startsWith("cloud:"))
      .map((source) => source.slice("cloud:".length)),
  );
}

describe("人機能力對照表（#282）", () => {
  it("對照表欄位與狀態規則正確", () => {
    const all = rows();
    expect(all.length).toBeGreaterThan(0);
    const actionNames = all.map((row) => row.action);
    expect(new Set(actionNames).size, `action 名稱重複：${actionNames.join(", ")}`).toBe(actionNames.length);
    const allowed = new Set(["supported", "human-only", "planned"]);
    for (const row of all) {
      expect(row.action, "action 命名不合法").toMatch(/^[a-z][a-zA-Z0-9]*(\.[a-zA-Z0-9]+)+$/);
      expect(allowed.has(row.ai), `${row.action} 的 ai 不是 supported／human-only／planned：${row.ai}`).toBe(true);
      expect(row.sources.length, `${row.action} 沒有任何來源`).toBeGreaterThan(0);
      for (const source of row.sources) {
        expect(source, `${row.action} 的來源格式不對`).toMatch(/^(android|cloud):.+/);
      }
      if (row.ai === "human-only") {
        expect((row.reason ?? "").trim().length, `${row.action} 是 human-only 但沒有 reason`).toBeGreaterThan(0);
      }
      if (row.ai === "planned") {
        expect(row.ticket ?? "", `${row.action} 是 planned 但 ticket 不是 #票號`).toMatch(/^#\d+$/);
      }
      if (row.ai === "supported") {
        expect((row.evidence ?? "").trim().length, `${row.action} 是 supported 但沒有指出雲端或 prompt 對應處`).toBeGreaterThan(0);
      }
    }
  });

  it("路由表扣掉不寫資料的路由還有寫入端點，排除清單每條都存在", () => {
    const registered = routeKeys();
    const writes = writeRouteKeys();
    expect(writes.length, "掃到的寫入路由太少，路由表解析可能壞了").toBeGreaterThan(15);
    for (const [key, why] of Object.entries(NON_WRITING_ROUTES)) {
      expect(registered.has(key), `不寫資料清單列了不存在的 ${key}（${why}）`).toBe(true);
      expect(writes.includes(key), `${key} 不該被排除在寫入路由之外`).toBe(false);
    }
    expect(writes.every((key) => !key.startsWith("GET "))).toBe(true);
  });

  it("每個雲端寫入路由都在表裡且表裡沒有已不存在的路由", () => {
    const allRegistered = routeKeys();
    const writes = writeRouteKeys();
    const listed = cloudSources(rows());

    const missing = writes.filter((key) => !listed.has(key));
    const unknown = [...listed].filter((key) => !allRegistered.has(key));
    const excludedButListed = [...listed].filter((key) => NON_WRITING_ROUTES[key] !== undefined);
    const malformed = [...listed].filter((key) => !/^(GET|POST|PUT|DELETE|PATCH) \//.test(key));

    expect(missing, `雲端寫入路由沒列進對照表：${missing.join(", ")}`).toEqual([]);
    expect(unknown, `對照表列了不存在的雲端路由：${unknown.join(", ")}`).toEqual([]);
    expect(excludedButListed, `對照表列了已標成不寫資料的路由：${excludedButListed.join(", ")}`).toEqual([]);
    expect(malformed, `對照表的雲端來源格式不對：${malformed.join(", ")}`).toEqual([]);
  });
});
