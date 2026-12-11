#!/usr/bin/env node
// 雲端專屬的機械規則。CI 與本機都跑 `npm run lint`，不依賴外部 linter，
// 因為真正要守住的幾條都跟這個專案的架構有關（DO 不收正文、日誌不含內容、T1 不寄信）。
import { readdirSync, readFileSync, statSync, existsSync } from "node:fs";
import { dirname, join, relative, resolve } from "node:path";
import { fileURLToPath } from "node:url";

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
  if (rel === "src/workspace-do.ts" && /Ephemeral/.test(source)) {
    failures.push(`${rel}: DO 不得引用 Ephemeral（正文只能留在 Worker 記憶體裡）`);
  }

  // 4. T1 不接任何外部 API：供應商只有假的，程式裡不該出現對外 fetch。
  //    Worker 自己的 `fetch(request, env, ctx)` 入口與 `app.fetch(...)` 不算外呼。
  const externalFetch = source
    .split("\n")
    .filter((line) => /fetch\s*\(/.test(line))
    .filter((line) => !/^\s*(async\s+)?fetch\s*\(/.test(line))
    .filter((line) => !line.includes("app.fetch(") && !line.includes("appFetch("));
  if (externalFetch.length > 0) {
    failures.push(`${rel}: 出現對外 fetch；T1 只能走 ZDR 白名單的假供應商`);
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

// 6. 每個需要觀測/授權的路由都要標 route 名稱（日誌才有可讀的 route 欄位）。
for (const file of files) {
  const rel = relative(ROOT, file).replaceAll("\\", "/");
  if (rel !== "src/app.ts") continue;
  const source = readFileSync(file, "utf8");
  const routeStarts = [...source.matchAll(/^ {2}app\.(get|post|put|delete)\(\s*"([^"]+)"/gm)];
  for (const match of routeStarts) {
    const path = match[2];
    if (path === "/healthz") continue;
    const rest = source.slice(match.index, match.index + 900);
    if (!rest.includes('c.set("route"')) {
      failures.push(`src/app.ts: 路由 ${path} 沒有設定 route 名稱（結構化日誌會退化成 health）`);
    }
  }
}

// 7. 本機密鑰不得進版控：.dev.vars 要有範例檔，且被 .gitignore 擋掉。
const gitignore = readFileSync(join(ROOT, "..", ".gitignore"), "utf8");
if (!/^\.dev\.vars$/m.test(gitignore)) failures.push("根目錄 .gitignore 必須擋掉 .dev.vars");
if (!existsSync(join(ROOT, ".dev.vars.example"))) failures.push("缺少 cloud/.dev.vars.example");

if (failures.length > 0) {
  for (const failure of failures) console.error(`FAIL ${failure}`);
  process.exit(1);
}
console.log(`cloud lint：${files.length} 個檔案通過（無 any、日誌唯讀結構化欄位、DO 無正文、無外部 fetch、無寄送路由）。`);
