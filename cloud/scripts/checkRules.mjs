#!/usr/bin/env node
// 雲端專屬的機械規則。CI 與本機都跑 `npm run lint`，不依賴外部 linter，
// 因為真正要守住的幾條都跟這個專案的架構有關（DO 不收正文、日誌不含內容、T1 不寄信）。
import { readdirSync, readFileSync, statSync, existsSync } from "node:fs";
import { dirname, join, relative, resolve } from "node:path";
import { fileURLToPath } from "node:url";

import { fetchWhitelistProblems } from "./fetchWhitelist.mjs";
import { semanticKeywordProblems } from "./noKeywordSemantic.mjs";
import { parseProblems } from "./parseRules.mjs";
import { checkRouteLogMarkers } from "./routeLogMarkers.mjs";
import { pathParamProblems, urlProblems } from "./urlRules.mjs";

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const SRC = join(ROOT, "src");
const failures = [];

function walk(dir) {
  const files = [];
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const path = join(dir, entry.name);
    if (statSync(path).isDirectory()) files.push(...walk(path));
    else if (path.endsWith(".ts")) files.push(path);
  }
  return files;
}

const files = walk(SRC);

for (const file of files) {
  const rel = relative(ROOT, file).replaceAll("\\", "/");
  const source = readFileSync(file, "utf8");

  // 1. 禁 explicit any：strict 擋不住註解型別，這裡補上。
  if (/(?::\s*any\b|\bas\s+any\b|<any>)/.test(source)) {
    failures.push(`${rel}: 出現 explicit any，請用 unknown 收斂後再驗證`);
  }

  // 2. 只有 log.ts 可以直接寫 stdout；其餘走結構化日誌，避免內容外洩。
  if (rel !== "src/log.ts" && /console\.(log|error|warn|info|debug)\s*\(/.test(source)) {
    failures.push(`${rel}: 只有 src/log.ts 可以輸出日誌；其他檔案請用 logRequest`);
  }

  // 3. Durable Object 不得接收原音或逐字稿正文：Ephemeral 不能跨 RPC 邊界。
  if ((rel === "src/workspace-do.ts" || rel === "src/directory-do.ts") && /Ephemeral/.test(source)) {
    failures.push(`${rel}: DO 不得引用 Ephemeral（正文只能留在 Worker 記憶體裡）`);
  }

  // 4. 對外 fetch 只能出現在白名單 client 與 Google 憑證；其他檔案一律用假供應商或 DO。
  for (const problem of fetchWhitelistProblems(rel, source)) failures.push(problem);

  // 4c. 請求本文只在 body.ts 讀與解析（票 #405）。
  for (const problem of parseProblems(rel, source)) failures.push(problem);

  // 4d. 網址會進紀錄（票 #401）：不從網址參數讀資料。
  for (const problem of urlProblems(rel, source)) failures.push(problem);

  // 4e. 擋新增中文語意關鍵字規則（票 #499）：語意改由模型明確欄位回傳。
  for (const problem of semanticKeywordProblems(rel, source)) failures.push(problem);

  // 4a. 上游 endpoint 只能寫在 ZDR 白名單（Google 憑證端點例外），不從環境變數或路由臨時拼。
  //     webPage.ts（票 #530）寫的是公開 DNS 端點與補在使用者網址前的協定。
  if (/https:\/\//.test(source) && rel !== "src/providers/zdr.ts" && rel !== "src/google.ts" && rel !== "src/providers/fcm.ts" && rel !== "src/providers/webPage.ts") {
    failures.push(`${rel}: 出現寫死的 URL；endpoint 只准放在 providers/zdr.ts（Google 憑證端點在 google.ts）`);
  }

  // 4b. 驗簽後的 session 只能由 auth.ts 產生，其他地方不得自行造一個。
  if (rel !== "src/auth.ts" && /VerifiedSession\.fromClaims\(/.test(source)) {
    failures.push(`${rel}: VerifiedSession 只能由 verifySessionToken() 產生`);
  }

  // 5. 寄信屬 T3：T1 不得先長出寄送路由或寄送欄位。
  if (/["'`][^"'`]*\/(?:send|send-email|dispatch)\b/.test(source)) {
    failures.push(`${rel}: 出現寄送路由字樣；寄信屬 T3，T1 不建`);
  }
}

// 6. 每條路由的日誌標記都只屬於它自己（票 #150）。
//    舊版從路由宣告往後讀 900 字元找 `c.set("route", ...)`：短 handler 會借到下一個 handler 的
//    標記（draft_get 借到 brand_list），稽核 25 條有 14 條拿掉標記仍然放行。
//    現在只認 `registerRoute(app, { method, path, name }, handler)`：名稱與路徑在同一個呼叫裡綁定，
//    檢查逐個呼叫掃自己的引數範圍。「原始碼解析到的路由表＝Hono 實際路由表」由
//    cloud/test/route-log-markers.test.ts 守著（那邊才拿得到真的路由表）。
const appSource = readFileSync(join(SRC, "app.ts"), "utf8");
const { routes: markedRoutes, problems: markingProblems } = checkRouteLogMarkers({
  appSource,
  logSource: readFileSync(join(SRC, "log.ts"), "utf8"),
});
for (const problem of markingProblems) failures.push(problem);
for (const problem of pathParamProblems(markedRoutes.map((route) => route.path))) failures.push(problem);
// 一條都解析不到就等於這條規則沒跑；寧可紅燈，也不要安靜地什麼都沒檢查。
if (markedRoutes.length === 0) {
  failures.push("src/app.ts: 解析不到任何 registerRoute(...)，路由標記檢查等於沒跑");
}

// 7. 本機密鑰不得進版控：.dev.vars 要有範例檔，且被 .gitignore 擋掉。
const gitignore = readFileSync(join(ROOT, "..", ".gitignore"), "utf8");
if (!/^\.dev\.vars$/m.test(gitignore)) failures.push("根目錄 .gitignore 必須擋掉 .dev.vars");
if (!existsSync(join(ROOT, ".dev.vars.example"))) failures.push("缺少 cloud/.dev.vars.example");

// 8. WorkspaceDO 每個收 `WorkspaceContext` 的公開方法都必須先 this.authorize(ctx)：
//    「用 DO 自己的名字對帳」與「比對登入世代」只有這一條路。新方法漏掉的話，
//    「登出所有裝置」之後的舊 token 會繼續在那個端點上有效（而且沒有測試會知道）。
//    邊界是「到下一個方法為止」，不是固定字元數：讀固定字元數會讓短 method 借到下一個
//    method 的 this.authorize(ctx)，跟票 #150 的日誌標記是同一種錯。
const workspaceDo = join(SRC, "workspace-do.ts");
if (existsSync(workspaceDo)) {
  const source = readFileSync(workspaceDo, "utf8");
  for (const match of source.matchAll(/^ {2}async (\w+)\(/gm)) {
    const name = match[1];
    const nextMethod = source.indexOf("\n  async ", match.index + 1);
    const body = source.slice(match.index, nextMethod < 0 ? source.length : nextMethod);
    if (!/ctx:\s*WorkspaceContext/.test(body)) continue;
    if (!body.includes("this.authorize(ctx)")) {
      failures.push(`${relPath(workspaceDo)}: ${name} 收了 WorkspaceContext 卻沒有先 this.authorize(ctx)（租戶對帳＋登入世代）`);
    }
  }
}

function relPath(path) {
  return relative(ROOT, path).replaceAll("\\", "/");
}

if (failures.length > 0) {
  for (const failure of failures) console.error(`FAIL ${failure}`);
  process.exit(1);
}
console.log(
  `cloud lint：${files.length} 個檔案通過（無 any、日誌唯讀結構化欄位、DO 無正文、外呼只在白名單、無寄送路由、${markedRoutes.length} 條路由的日誌標記各自對應）。`,
);
