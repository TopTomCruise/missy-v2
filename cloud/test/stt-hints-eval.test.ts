import { describe, expect, it } from "vitest";

import { scoreSttTranscript, summarizeSttComparison } from "../scripts/sttHintsEval.mjs";

describe("票 #577 驗收第 2 條：Soniox 提示詞 A/B 比對計分", () => {
  it("正確統計命中、漏聽與硬塞未說到的名字", () => {
    const score = scoreSttTranscript("今天跟晴禾選品對完進度，還有提到南極冷凍。", ["晴禾選品", "林怡君"], ["南極冷凍", "太平洋光電"]);
    expect(score.matched).toEqual(["晴禾選品"]);
    expect(score.missed).toEqual(["林怡君"]);
    expect(score.hallucinated).toEqual(["南極冷凍"]);
  });

  it("有提示聽對比率變高且沒硬塞才通過；變差、持平或硬塞都會建議不上第 1 點", () => {
    const improved = summarizeSttComparison([
      {
        id: "stt_01",
        status: "ok",
        without: { matched: ["林怡君"], missed: ["晴禾選品"], hallucinated: [] },
        with: { matched: ["晴禾選品", "林怡君"], missed: [], hallucinated: [] },
      },
    ]);
    expect(improved.without_ratio).toBe(0.5);
    expect(improved.with_ratio).toBe(1);
    expect(improved.verdict).toBe("變好且無硬塞");

    const hallucinated = summarizeSttComparison([
      {
        id: "stt_02",
        status: "ok",
        without: { matched: [], missed: ["晴禾選品"], hallucinated: [] },
        with: { matched: ["晴禾選品"], missed: [], hallucinated: ["南極冷凍"] },
      },
    ]);
    expect(hallucinated.verdict).toContain("有硬塞");

    const flat = summarizeSttComparison([
      {
        id: "stt_03",
        status: "ok",
        without: { matched: ["晴禾選品"], missed: [], hallucinated: [] },
        with: { matched: ["晴禾選品"], missed: [], hallucinated: [] },
      },
    ]);
    expect(flat.verdict).toContain("未變好");

    const unrun = summarizeSttComparison([{ id: "stt_04", status: "未測（缺少 SONIOX_API_KEY）" }]);
    expect(unrun.verdict).toBe("未測");
    expect(unrun.with_ratio).toBeNull();
  });
});
