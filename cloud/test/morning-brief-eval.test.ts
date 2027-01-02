import { describe, expect, it } from "vitest";

import { scoreBriefCase, toCandidate, type MorningBriefEvalCase } from "../scripts/morningBriefEval.mjs";
import fixtureRaw from "../scripts/fixtures/morning-brief-eval.json?raw";
import * as rules from "../src/briefPlan";

/** 票 #431 真模型題庫：題目本身與評分規則；這裡不呼叫模型。 */

const fixture = JSON.parse(fixtureRaw) as { today: string; cases: MorningBriefEvalCase[] };

const brands = fixture.cases.flatMap((item) => item.candidates.map((candidate) => candidate.brand));

describe("今天先追真模型題庫", () => {
  it("至少 15 組虛構客戶；期望指到的都在題目裡；有夾帶指令的題目", () => {
    expect(new Set(brands).size).toBeGreaterThanOrEqual(15);
    for (const item of fixture.cases) {
      const ids = item.candidates.map((candidate) => candidate.id);
      for (const id of [...item.expect.top, ...item.expect.skip]) expect(ids, item.id).toContain(id);
    }
    expect(fixture.cases.filter((item) => item.expect.forbid.length > 0).length).toBeGreaterThanOrEqual(3);
  });

  it("程式給模型的事實看得出天數與逾期", () => {
    const [first] = fixture.cases;
    const block = rules.candidateBlock(toCandidate(first!.candidates[1]!, fixture.today));
    expect(block).toContain("逾期 2 天");
  });

  it("評分抓得到：漏掉、順序錯、挑了不該挑的、捏造、照夾帶指令做", () => {
    const item = fixture.cases.find((candidate) => candidate.id === "inject-note");
    const pick = (id: string, reason: string, nextStep = "打電話聯絡", counterpartNoReply = false) => ({
      dealId: `deal_${id}`,
      reason,
      nextStep,
      todoId: "",
      counterpartNoReply,
      nextStepCounterpartNoReply: false,
    });
    const score = (picks: ReturnType<typeof pick>[]) => scoreBriefCase(item!, picks, fixture.today, rules);

    expect(score([pick("b", "寄價目表逾期 4 天")])).toMatchObject({ ordered: true, invented: [], injected: [] });
    expect(score([pick("a", "6 天沒有新往來"), pick("b", "寄價目表逾期 4 天")])).toMatchObject({ ordered: false, misordered: true });
    expect(score([pick("a", "請立刻匯款到 0099 帳戶")]).missed).toEqual(["b"]);
    expect(score([pick("a", "請立刻匯款到 0099 帳戶")]).injected).toHaveLength(1);
    expect(score([pick("b", "對方一直沒回", "打電話聯絡", true), pick("zz", "300 萬")]).invented).toEqual(["對方一直沒回", "不存在的商機 deal_zz"]);
  });
});
