/**
 * 對外 fetch 白名單規則（供 checkRules.mjs 與測試共用，沒有 node: 匯入）。
 * 只有通過 ZDR 白名單 client 的外呼檔案可以出現直接 fetch。
 */
export const FETCH_ALLOWED = new Set([
  // Worker 自己的入口 `fetch(request, env, ctx)` 不是外呼。
  "src/index.ts",
  "src/providers/http.ts",
  "src/providers/stt.ts",
  "src/providers/soniox-cleanup.ts",
  "src/providers/openkodo.ts",
  "src/providers/fcm.ts",
  "src/google.ts",
  // 票 #530：抓使用者給的公開網頁與公開 DNS；位址、轉址、大小與時間限制在同一個檔。
  "src/providers/webPage.ts",
]);

const DIRECT_FETCH = /\bfetch(?:Impl)?\s*\(/;

export function fetchWhitelistProblems(rel, source) {
  if (!DIRECT_FETCH.test(source) || FETCH_ALLOWED.has(rel)) return [];
  return [
    `${rel}: 出現對外 fetch；外呼只能走 ZDR 白名單 client（providers/http.ts、stt.ts、soniox-cleanup.ts、openkodo.ts、fcm.ts、google.ts、webPage.ts）`,
  ];
}
