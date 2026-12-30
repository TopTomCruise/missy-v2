import { describe, expect, it } from "vitest";

import { FETCH_ALLOWED, fetchWhitelistProblems } from "../scripts/fetchWhitelist.mjs";
import { PARSE_BUDGET, parseProblems } from "../scripts/parseRules.mjs";
import { makeApp } from "./support";
import { pathParamProblems, urlProblems } from "../scripts/urlRules.mjs";

describe("checkRules 的對外 fetch 白名單", () => {
  it("callJudgement.ts 不在白名單：直接 fetch 時檢查要失敗，錯誤訊息也不再放行它", () => {
    expect(FETCH_ALLOWED.has("src/providers/callJudgement.ts")).toBe(false);
    const problems = fetchWhitelistProblems(
      "src/providers/callJudgement.ts",
      'await fetchImpl("https://example.test");',
    );
    expect(problems).toHaveLength(1);
    expect(problems[0]).toContain("src/providers/callJudgement.ts");
    expect(problems[0]).toContain("出現對外 fetch");
    expect(problems[0]).toContain("（providers/http.ts、stt.ts、soniox-cleanup.ts、openkodo.ts、fcm.ts、google.ts、webPage.ts）");
    expect(problems[0]).not.toContain("opendesign.ts");
  });

  it("白名單內的 client 仍放行，其他檔案直接 fetch 一律失敗", () => {
    expect(fetchWhitelistProblems("src/providers/openkodo.ts", 'await fetchImpl("x");')).toEqual([]);
    expect(fetchWhitelistProblems("src/providers/opendesign.ts", 'await fetchImpl("x");')).toHaveLength(1);
    expect(fetchWhitelistProblems("src/providers/http.ts", "fetch(url);")).toEqual([]);
    expect(fetchWhitelistProblems("src/callJudgement.ts", 'await fetch("x");')).toHaveLength(1);
    expect(fetchWhitelistProblems("src/providers/zdr.ts", 'await fetchImpl("x");')).toHaveLength(1);
    expect(fetchWhitelistProblems("src/providers/fcm.ts", 'await fetchImpl("x");')).toEqual([]);
  });
});

describe("checkRules 擋新的直接解析（票 #405）", () => {
  it.each([
    'const body = await c.req.json();',
    'const raw = await c.req.text();',
    'const raw = await c.req.raw.text();',
  ])("body.ts 以外不可以直接讀本文：%s", (source) => {
    expect(parseProblems("src/newRoute.ts", source)).toHaveLength(1);
    expect(parseProblems("src/body.ts", source)).toEqual([]);
  });

  it.each(["JSON.parse(raw)", "fromJson(Schema, value)", "fromJsonString(Schema, raw)"])(
    "新檔案直接呼叫 %s 會失敗",
    (source) => {
      expect(parseProblems("src/newRoute.ts", source)[0]).toContain("src/body.ts");
    },
  );

  it("把 DO 回傳值轉出去不算，直接轉本文（raw）照算", () => {
    expect(parseProblems("src/newRoute.ts", "return jsonResponse(JSON.parse(result), 200);")).toEqual([]);
    expect(parseProblems("src/newRoute.ts", "return jsonResponse(JSON.parse(raw), 200);")).toHaveLength(1);
  });

  it("既有檔案只准到現在的數量：多一處就失敗", () => {
    const allowed = PARSE_BUDGET["src/workspace-do.ts"]!;
    expect(parseProblems("src/workspace-do.ts", "JSON.parse(row);".repeat(allowed))).toEqual([]);
    expect(parseProblems("src/workspace-do.ts", "JSON.parse(row);".repeat(allowed + 1))).toHaveLength(1);
  });
});

describe("checkRules 擋從網址參數讀資料（票 #401：紀錄平台會附上請求網址）", () => {
  it.each([
    'const q = c.req.query("phone");',
    "const all = c.req.queries();",
    'const q = c.req.raw.query("phone");',
    'const q = new URL(c.req.url).searchParams.get("q");',
    'const q = parsed.searchParams.get("q");',
    "const url = c.req.url;",
    "const q = new URL(c.req.url).search;",
    'const q = c.req.valid("query");',
  ])("這樣讀會失敗：%s", (source) => {
    expect(urlProblems("src/newRoute.ts", source)).toHaveLength(1);
  });

  it("只取 pathname、讀路徑參數與標頭不算", () => {
    const source = 'const path = new URL(c.req.url).pathname; c.req.param("draftId"); c.req.header("x-device");';
    expect(urlProblems("src/app.ts", source)).toEqual([]);
  });

  it("組對外請求的本文不算", () => {
    expect(urlProblems("src/google.ts", "const body = new URLSearchParams({ code });")).toEqual([]);
  });

  it("路徑參數只准是編號：名稱或文字的參數會失敗", () => {
    const problems = pathParamProblems(["/v1/brands/:brandName", "/v1/search/:query", "/v1/files/*"]);
    expect(problems).toHaveLength(3);
    expect(problems.join("\n")).toContain(":brandName");
  });

  it("現有路由表的路徑參數都是編號", () => {
    const paths = makeApp()
      .routes.filter((route) => route.method !== "ALL")
      .map((route) => route.path);
    expect(paths.length).toBeGreaterThan(20);
    expect(pathParamProblems(paths)).toEqual([]);
  });
});
