import { describe, expect, it } from "vitest";

import { FETCH_ALLOWED, fetchWhitelistProblems } from "../scripts/fetchWhitelist.mjs";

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
    expect(problems[0]).toContain("（providers/http.ts、stt.ts、soniox-cleanup.ts、openkodo.ts、google.ts）");
    expect(problems[0]).not.toContain("opendesign.ts");
  });

  it("白名單內的 client 仍放行，其他檔案直接 fetch 一律失敗", () => {
    expect(fetchWhitelistProblems("src/providers/openkodo.ts", 'await fetchImpl("x");')).toEqual([]);
    expect(fetchWhitelistProblems("src/providers/opendesign.ts", 'await fetchImpl("x");')).toHaveLength(1);
    expect(fetchWhitelistProblems("src/providers/http.ts", "fetch(url);")).toEqual([]);
    expect(fetchWhitelistProblems("src/callJudgement.ts", 'await fetch("x");')).toHaveLength(1);
    expect(fetchWhitelistProblems("src/providers/zdr.ts", 'await fetchImpl("x");')).toHaveLength(1);
  });
});
