import { expect, it } from "vitest";

import { materializeBrief } from "../src/briefPlan";
import { materializeMeetingPrep } from "../src/meetingPrepPlan";

const deal = { dealId: "d", brandId: "b", brandName: "山嵐", dealName: "茶包", stage: "報價", lastContact: "2030-03-09" };
const claim = "客戶沒回覆";

/** PR #654 獨立審查退修重現（票 #499）：早報下一步與會前準備不能無據放行客戶未回覆說法。 */
it("早報下一步不能無據說客戶沒回覆", () => {
  const [card] = materializeBrief(
    [{ dealId: "d", reason: "已寄報價", counterpartNoReply: false, nextStep: `${claim}，再追一次`, todoId: "" }],
    [{ ...deal, quietDays: 1, expectedClose: "", closePassedDays: 0, todos: [], records: ["已寄報價"], dontSuggest: [], removed: [], carried: "", sentNoReplyDays: null }],
  );
  expect(card?.nextStep).toBe("聯絡山嵐，把下一步定下來");
});

it("會前摘要和推薦理由不能無據說客戶沒回覆", () => {
  const ctx = {
    today: "2030-03-10",
    title: "山嵐茶包",
    openDeals: [deal],
    questions: [],
    hasHistory: true,
    records: [{ date: deal.lastContact, kind: "note", text: "已寄報價", draftId: "" }],
  };
  const output = { lastTalked: claim, suggestedDeals: [{ dealId: "d", reason: claim }], questionOrder: [] };
  expect.soft(materializeMeetingPrep({ ...ctx, confirmedDeal: deal }, output).lastTalked?.text).toBe("已寄報價");
  expect(materializeMeetingPrep({ ...ctx, confirmedDeal: null }, output).suggestedDeals[0]?.reason).toBe("標題可能對應「山嵐」");
});

it("有明確 false 或真實寄出未回證據時才放行", () => {
  const [explicitFalse] = materializeBrief(
    [{ dealId: "d", reason: "已寄報價", counterpartNoReply: false, nextStep: "明天再確認", nextStepCounterpartNoReply: false, todoId: "" }],
    [{ ...deal, quietDays: 1, expectedClose: "", closePassedDays: 0, todos: [], records: ["已寄報價"], dontSuggest: [], removed: [], carried: "", sentNoReplyDays: null }],
  );
  expect(explicitFalse?.nextStep).toBe("明天再確認");

  const [withEvidence] = materializeBrief(
    [{ dealId: "d", reason: claim, counterpartNoReply: true, nextStep: `${claim}，再追一次`, nextStepCounterpartNoReply: true, todoId: "" }],
    [{ ...deal, quietDays: 5, expectedClose: "", closePassedDays: 0, todos: [], records: ["已寄報價"], dontSuggest: [], removed: [], carried: "", sentNoReplyDays: 5 }],
  );
  expect(withEvidence?.reason).toBe(claim);
  expect(withEvidence?.nextStep).toBe(`${claim}，再追一次`);

  const prepCtx = {
    today: "2030-03-10",
    title: "山嵐茶包",
    openDeals: [deal],
    questions: [],
    hasHistory: true,
    records: [{ date: deal.lastContact, kind: "note", text: "已寄報價", draftId: "" }],
  };
  const explicitOutput = {
    lastTalked: "已寄報價",
    lastTalkedCounterpartNoReply: false,
    suggestedDeals: [{ dealId: "d", reason: "標題對應山嵐", counterpartNoReply: false }],
    questionOrder: [],
  };
  expect(materializeMeetingPrep({ ...prepCtx, confirmedDeal: deal }, explicitOutput).lastTalked?.estimated).toBe(true);
  expect(materializeMeetingPrep({ ...prepCtx, confirmedDeal: null }, explicitOutput).suggestedDeals[0]?.reason).toBe("標題對應山嵐");
});
