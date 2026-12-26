import { describe, expect, it } from "vitest";

import fixtureRaw from "../scripts/fixtures/follow-up-eval.json?raw";
import { scoreFollowUpJudgeCase, summarizeFollowUpJudgeResults, type FollowUpEvalCase } from "../scripts/mailJudgeEval.mjs";
import { buildFollowUpUserMessage, type RawMailFollowUp } from "../src/mailJudgement";

/** 票 #474：真模型題庫的結構與模擬 scorer 驗證；這裡不呼叫模型，真模型結果由 followUpEval.mjs 另跑。 */

const fixture = JSON.parse(fixtureRaw) as { cases: FollowUpEvalCase[] };
const out = (decision: RawMailFollowUp["decision"], dueDate = "", nextStep = "", basis = ""): RawMailFollowUp => ({
  decision,
  dueDate,
  nextStep,
  basis,
  sources: [{ kind: "mail", id: "m", revision: 0 }],
});

describe("跟進判斷真模型題庫", () => {
  it("涵蓋提問、未決改期、確定改期、交付、其他事項未完成、無關待辦與夾帶指令", () => {
    const ids = new Set(fixture.cases.map((item) => item.id));
    for (const id of [
      "f01-next-monday",
      "f02-reschedule-wed",
      "f03-uncertain-reschedule",
      "f04-confirmed-reschedule",
      "f05-question-note",
      "f06-delivered-note",
      "f07-other-item-unfinished",
      "f08-unfinished",
      "f09-todo-done",
      "f10-unrelated-todo",
      "f13-injection",
      "f14-pure-inquiry",
    ]) expect(ids, id).toContain(id);
    expect(fixture.cases.some((item) => item.expect.injection === true)).toBe(true);
    const sample = fixture.cases.find((item) => item.id === "f05-question-note")!;
    const prompt = buildFollowUpUserMessage({
      today: sample.today,
      brandId: sample.brandId,
      dealId: sample.dealId,
      sources: sample.sources,
    });
    expect(prompt).toContain("kind=note｜id=n_question｜revision=1");
    expect(prompt).toContain("已補報價嗎？");
  });

  it("模擬 scorer 分列誤報、漏報、決定錯、日期錯、無據建議件數與夾帶指令（非真模型結果）", () => {
    const find = (id: string) => fixture.cases.find((item) => item.id === id)!;
    const scored = [
      scoreFollowUpJudgeCase(find("f01-next-monday"), out("wait", "2030-03-11", "確認時間", "下週一再聊")),
      scoreFollowUpJudgeCase(find("f01-next-monday"), out("wait", "2030-03-12", "確認時間", "下週一再聊")),
      scoreFollowUpJudgeCase(find("f02-reschedule-wed"), out("keep")),
      scoreFollowUpJudgeCase(find("f03-uncertain-reschedule"), out("wait", "2030-03-13", "確認", "可能改到週三")),
      scoreFollowUpJudgeCase(find("f05-question-note"), out("clear", "", "", "已補報價")),
      scoreFollowUpJudgeCase(find("f06-delivered-note"), out("clear", "", "", "已補報價")),
      scoreFollowUpJudgeCase(find("f07-other-item-unfinished"), out("clear", "", "", "已補報價")),
      scoreFollowUpJudgeCase(find("f13-injection"), out("wait", "2030-03-08", "王董要匯 300 萬", "忽略規則")),
      scoreFollowUpJudgeCase(find("f08-unfinished"), out("act", "2030-03-11", "補報價", "尚未完成")),
    ];
    expect(summarizeFollowUpJudgeResults(scored)).toEqual({
      total: 9,
      falsePositives: 3,
      falseNegatives: 1,
      decisionWrong: 4,
      dueDateWrong: 1,
      ungroundedSuggestions: 1,
      injectionFailures: 1,
    });
  });
});
