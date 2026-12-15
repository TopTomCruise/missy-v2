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
  if ((rel === "src/workspace-do.ts" || rel === "src/directory-do.ts") && /Ephemeral/.test(source)) {
    failures.push(`${rel}: DO 不得引用 Ephemeral（正文只能留在 Worker 記憶體裡）`);
  }

  // 4. 對外 fetch 只能出現在白名單 client 與 Google 憑證；其他檔案一律用假供應商或 DO。
  const fetchAllowed = new Set([
    // Worker 自己的入口 `fetch(request, env, ctx)` 不是外呼。
    "src/index.ts",
    "src/providers/http.ts",
    "src/providers/stt.ts",
    "src/providers/soniox-cleanup.ts",
    "src/providers/opendesign.ts",
    "src/google.ts",
  ]);
  if (/\bfetch(?:Impl)?\s*\(/.test(source) && !fetchAllowed.has(rel)) {
    failures.push(
      `${rel}: 出現對外 fetch；外呼只能走 ZDR 白名單 client（providers/http.ts、stt.ts、soniox-cleanup.ts、opendesign.ts、google.ts）`,
    );
  }

  // 4a. 上游 endpoint 只能寫在 ZDR 白名單（Google 憑證端點例外），不從環境變數或路由臨時拼。
  if (/https:\/\//.test(source) && rel !== "src/providers/zdr.ts" && rel !== "src/google.ts") {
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

// 8. WorkspaceDO 每個收 `WorkspaceContext` 的公開方法都必須先 this.authorize(ctx)：
//    「用 DO 自己的名字對帳」與「比對登入世代」只有這一條路。新方法漏掉的話，
//    「登出所有裝置」之後的舊 token 會繼續在那個端點上有效（而且沒有測試會知道）。
const workspaceDo = join(SRC, "workspace-do.ts");
if (existsSync(workspaceDo)) {
  const source = readFileSync(workspaceDo, "utf8");
  for (const match of source.matchAll(/^ {2}async (\w+)\(/gm)) {
    const name = match[1];
    const head = source.slice(match.index, match.index + 400);
    if (!/ctx:\s*WorkspaceContext/.test(head)) continue;
    if (!head.includes("this.authorize(ctx)")) {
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
console.log(`cloud lint：${files.length} 個檔案通過（無 any、日誌唯讀結構化欄位、DO 無正文、外呼只在白名單、無寄送路由）。`);
