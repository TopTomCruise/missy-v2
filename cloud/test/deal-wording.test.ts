import { describe, expect, it } from "vitest";

/**
 * 票 #368：會說給使用者聽的雲端文字（錯誤訊息、給模型的輸出指示）一律叫「商機」。
 * 去掉註解後剩下的中文只會在字串裡，所以直接掃整個 src。
 */
const SOURCES = import.meta.glob<string>("../src/**/*.ts", { query: "?raw", import: "default", eager: true });

/** 「案情」是另一個詞：「更新案情」裡的「新案」不算。 */
const BANNED = /個案|案子|新案(?!情)|歸案/;

/** 去掉 `//` 與 `/* *\/` 註解；字串裡的 `//`（網址）不算註解。行號不變。 */
function withoutComments(source: string): string {
  let out = "";
  let quote = "";
  let block = false;
  for (let i = 0; i < source.length; i++) {
    const c = source.charAt(i);
    if (block) {
      if (source.startsWith("*/", i)) {
        block = false;
        i++;
      } else if (c === "\n") out += c;
    } else if (quote !== "") {
      out += c;
      if (c === "\\") out += source.charAt(++i);
      else if (c === quote) quote = "";
    } else if (source.startsWith("//", i)) {
      while (i + 1 < source.length && source.charAt(i + 1) !== "\n") i++;
    } else if (source.startsWith("/*", i)) {
      block = true;
      i++;
    } else {
      if (c === '"' || c === "'" || c === "`") quote = c;
      out += c;
    }
  }
  return out;
}

function offenders(name: string, text: string): string[] {
  return text
    .split("\n")
    .map((line, index) => (BANNED.test(line) ? `${name}:${index + 1} ${line.trim()}` : ""))
    .filter((line) => line !== "");
}

describe("用詞（#368）", () => {
  it("掃描器認得註解與字串", () => {
    const source = ['// 案子：註解', '/* 個案 */ const a = "https://x // 案子";', 'const b = "商機"; // 個案', 'const c = "已更新案情";', 'const d = "開新案";'].join("\n");
    expect(offenders("s", withoutComments(source))).toEqual(['s:2 const a = "https://x // 案子";', 's:5 const d = "開新案";']);
  });

  it("雲端字串不再把商機叫成案", () => {
    const files = Object.entries(SOURCES);
    expect(files.length, "掃到的檔案太少，路徑可能錯了").toBeGreaterThan(10);
    const found = files.flatMap(([name, source]) => offenders(name, withoutComments(source)));
    expect(found).toEqual([]);
  });
});
