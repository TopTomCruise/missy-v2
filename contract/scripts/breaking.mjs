#!/usr/bin/env node
// main 還沒有 proto 時，buf breaking 會因為「找不到模組」而紅，這不是契約破壞。
// 先確認 main 已有 proto，再把那個版本匯出到暫存目錄比對；比對基準固定是 main。
// 用匯出而不是 git ref，是因為 buf 的 git 輸入在模組有子目錄時會解析錯 import 根。
import { execFileSync, spawnSync } from "node:child_process";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";

const root = fileURLToPath(new URL("..", import.meta.url));
const baseline = "main";

let files = "";
try {
  files = execFileSync("git", ["ls-tree", "-r", "--name-only", baseline, "--", "proto"], {
    cwd: root,
    encoding: "utf8",
  });
} catch {
  console.error("讀不到 main 分支；請先 git fetch origin main:refs/heads/main。");
  process.exit(1);
}

if (!files.split("\n").some((path) => path.endsWith(".proto"))) {
  console.log("main 尚無 proto：這是第一次新增契約，略過 buf breaking。");
  process.exit(0);
}

const temp = mkdtempSync(join(tmpdir(), "missy-contract-baseline-"));
try {
  const archive = execFileSync("git", ["archive", baseline, "proto"], { cwd: root });
  // 用 cwd 而不是 -C：Windows 的 tar 會把 C:\ 誤認成遠端主機。
  const untar = spawnSync("tar", ["-x"], { cwd: temp, input: archive, stdio: ["pipe", "ignore", "inherit"] });
  if (untar.status !== 0) {
    console.error("解不開 main 的契約快照，無法比對。");
    process.exit(1);
  }
  const buf =
    process.platform === "win32"
      ? join(root, "node_modules", "@bufbuild", "buf-win32-x64", "bin", "buf.exe")
      : "buf";
  execFileSync(buf, ["breaking", "--against", join(temp, "proto")], { cwd: root, stdio: "inherit" });
} finally {
  rmSync(temp, { recursive: true, force: true });
}
