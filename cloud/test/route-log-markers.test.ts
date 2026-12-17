/**
 * 票 #150：日誌標記（route／path）必須屬於它自己那條路由。
 *
 * 基準反例不手寫：路由清單直接取 Hono 實際路由表，逐條產生「把這條自己的標記拿掉」的原始碼，
 * 斷言檢查一定攔得下來。舊版是從路由宣告往後讀固定字元數找 `c.set("route", ...)`，
 * 會借到下一個 handler 的標記：25 條非 `/healthz` 路由裡有 14 條拿掉標記仍然放行。
 */
import { describe, expect, it } from "vitest";

import appSource from "../src/app.ts?raw";
import logSource from "../src/log.ts?raw";
import { checkRouteLogMarkers, parseRouteNames } from "../scripts/routeLogMarkers.mjs";

import { makeApp } from "./support";

const REPORT = checkRouteLogMarkers({ appSource, logSource });

/** 每一條路由在問題訊息裡的自稱；用「」包起來才不會被更長的路徑前綴誤中。 */
function needle(method: string, path: string): string {
  return `「${method} ${path}」`;
}

/** Hono 實際路由表：`ALL` 是中介層註冊，不是端點。 */
function runtimeRoutes(): string[] {
  return makeApp()
    .routes.filter((route) => route.method !== "ALL")
    .map((route) => `${route.method} ${route.path}`)
    .sort();
}

function problemsAfterRemoving(begin: number, end: number): readonly string[] {
  return checkRouteLogMarkers({
    appSource: `${appSource.slice(0, begin)}${appSource.slice(end)}`,
    logSource,
  }).problems;
}

/** 在 createApp 後面再接一條路由：模擬「有人新增了路由，但沒跟上標記」。 */
function problemsAfterAppending(extra: string): readonly string[] {
  return checkRouteLogMarkers({ appSource: `${appSource}\n${extra}\n`, logSource }).problems;
}

describe("日誌標記一一對應到自己的路由（#150）", () => {
  it("合法路由照常通過：現在的原始碼沒有任何問題", () => {
    expect(REPORT.problems).toEqual([]);
  });

  it("原始碼解析出來的路由表就是 Hono 實際路由表：沒有漏抓、也沒有多抓", () => {
    expect(REPORT.routes.map((route) => `${route.method} ${route.path}`).sort()).toEqual(runtimeRoutes());
  });

  it("每條路由都抓得到自己的名稱，且名稱都是 RouteName 的成員", () => {
    expect(REPORT.routes.length).toBeGreaterThan(20);
    const declared = new Set(parseRouteNames(logSource));
    const unknown = REPORT.routes.filter((route) => route.name === null || !declared.has(route.name)).map(
      (route) => `${route.method} ${route.path}`,
    );
    expect(unknown).toEqual([]);
  });

  // 基準反例：逐條從原始碼拿掉那條路由自己的標記，檢查一定要紅。
  for (const route of REPORT.routes) {
    it(`${route.method} ${route.path}：拿掉自己的日誌標記，檢查一定紅`, () => {
      if (route.markerStart === null || route.markerEnd === null) {
        throw new Error(`${route.method} ${route.path} 抓不到自己的標記位置，基準反例做不出來`);
      }
      const hits = problemsAfterRemoving(route.markerStart, route.markerEnd).filter((problem) =>
        problem.includes(needle(route.method, route.path)),
      );
      expect(hits, `拿掉 ${route.method} ${route.path} 的日誌標記之後仍然放行`).not.toEqual([]);
    });
  }

  it("新增一條沒標記的路由：檢查紅，指得出是哪一條", () => {
    const problems = problemsAfterAppending('registerRoute(app, { method: "GET", path: "/v1/extra" }, async (c) => c.json({ ok: true }));');
    expect(problems.filter((problem) => problem.includes(needle("GET", "/v1/extra")))).not.toEqual([]);
  });

  it("名稱不是字串字面值（拼出來的、或引用變數）：一樣算沒有自己的標記", () => {
    const problems = problemsAfterAppending(
      'registerRoute(app, { method: "GET", path: "/v1/extra", name: "brand" + "_list" }, async (c) => c.json({ ok: true }));',
    );
    expect(problems.filter((problem) => problem.includes(needle("GET", "/v1/extra")))).not.toEqual([]);
  });

  it("新增一條繞過 registerRoute 的路由：檢查紅，不會靜默漏掉日誌標記", () => {
    const problems = problemsAfterAppending('app.get("/v1/bypass", (c) => c.json({ ok: true }));');
    expect(problems.filter((problem) => problem.includes(needle("GET", "/v1/bypass")))).not.toEqual([]);
  });

  it("兩條路由共用同一個名稱：檢查紅，否則日誌會把兩條記成同一條", () => {
    const problems = problemsAfterAppending(
      'registerRoute(app, { method: "GET", path: "/v1/extra", name: "brand_list" }, async (c) => c.json({ ok: true }));',
    );
    expect(problems.filter((problem) => problem.includes("共用日誌名稱 brand_list"))).not.toEqual([]);
  });

  it("名稱不在 RouteName 裡：檢查紅，日誌型別與實況不能各說各話", () => {
    const problems = problemsAfterAppending(
      'registerRoute(app, { method: "GET", path: "/v1/extra", name: "brand_typo" }, async (c) => c.json({ ok: true }));',
    );
    expect(problems.filter((problem) => problem.includes("brand_typo") && problem.includes("RouteName"))).not.toEqual([]);
  });

  it("log.ts 多了一個沒有路由在用的名稱：檢查紅，一一對應是雙向的", () => {
    const problems = checkRouteLogMarkers({
      appSource,
      logSource: logSource.replace('| "health"', '| "health"\n  | "ghost_route"'),
    }).problems;
    expect(problems.filter((problem) => problem.includes("ghost_route"))).not.toEqual([]);
  });
});
