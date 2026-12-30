import { describe, expect, it } from "vitest";

import {
  canUndoCareItemContribution,
  projectCareItem,
  type CareItemContribution,
} from "../src/careItems";

const contrib = (
  overrides: Partial<CareItemContribution> &
    Pick<CareItemContribution, "contributionId" | "draftId" | "text" | "changeKind" | "occurredAt">,
): CareItemContribution => ({
  sourceKind: "meeting",
  quote: overrides.text,
  startMs: 1_000,
  endMs: 5_000,
  factSeq: 1,
  undone: false,
  ...overrides,
});

describe("客戶在意的事單一真相投影（票 #539）", () => {
  it("同一件事換說法：保留原本標題，多一筆這次的出處", () => {
    const projected = projectCareItem([
      contrib({
        contributionId: "d1:0",
        draftId: "draft_1",
        text: "五店同月上線",
        changeKind: "new",
        occurredAt: "2026-12-20T02:00:00.000Z",
        quote: "我們希望五間店可以在同一個月一起上線比較好管理",
      }),
      contrib({
        contributionId: "d2:0",
        draftId: "draft_2",
        text: "五間門市一起開",
        changeKind: "same",
        occurredAt: "2026-12-21T02:00:00.000Z",
        quote: "再確認一次五間門市要在同一個月一起開起來喔",
      }),
    ]);
    expect(projected.alive).toBe(true);
    expect(projected.text).toBe("五店同月上線");
    expect(projected.sources).toHaveLength(2);
    expect(projected.sources.map((s) => s.draftId)).toEqual(["draft_2", "draft_1"]);
  });

  it("改變心意或講得更具體：換成最新會議說法，舊出處留著", () => {
    const projected = projectCareItem([
      contrib({ contributionId: "d1:0", draftId: "draft_1", text: "五店同月上線", changeKind: "new", occurredAt: "2026-12-20T02:00:00.000Z" }),
      contrib({ contributionId: "d2:0", draftId: "draft_2", text: "改為三店先上線", changeKind: "updated", occurredAt: "2026-12-21T02:00:00.000Z" }),
    ]);
    expect(projected.text).toBe("改為三店先上線");
    expect(projected.sources).toHaveLength(2);
    expect(projected.sources.map((s) => s.draftId)).toEqual(["draft_2", "draft_1"]);
  });

  it("兩場會議先後到達順序相反：最新說法與出處列表完全一致（以會議時間為準）", () => {
    const early = contrib({ contributionId: "d1:0", draftId: "draft_1", text: "五店同月上線", changeKind: "new", occurredAt: "2026-12-20T02:00:00.000Z" });
    const late = contrib({ contributionId: "d2:0", draftId: "draft_2", text: "改為三店先上線", changeKind: "updated", occurredAt: "2026-12-21T02:00:00.000Z" });

    const normal = projectCareItem([early, late]);
    const reversed = projectCareItem([{ ...late, changeKind: "new" }, { ...early, changeKind: "updated" }]);

    expect(reversed.text).toBe(normal.text);
    expect(reversed.text).toBe("改為三店先上線");
    expect(reversed.sources).toEqual(normal.sources);
  });

  it("兩場會議內容一樣但先後順序相反：標題與出處仍一致", () => {
    const early = contrib({ contributionId: "d1:0", draftId: "draft_1", text: "五店同月上線", changeKind: "new", occurredAt: "2026-12-20T02:00:00.000Z" });
    const late = contrib({ contributionId: "d2:0", draftId: "draft_2", text: "五間門市一起開", changeKind: "same", occurredAt: "2026-12-21T02:00:00.000Z" });

    const normal = projectCareItem([early, late]);
    const reversed = projectCareItem([{ ...late, changeKind: "new" }, { ...early, changeKind: "same" }]);

    expect(reversed.text).toBe(normal.text);
    expect(reversed.text).toBe("五店同月上線");
    expect(reversed.sources).toEqual(normal.sources);
  });

  it("使用者自己改過字（業務補充）：只加會議出處，不動他寫的字，且主出處保留業務補充", () => {
    const supplement = contrib({
      contributionId: "supp:1",
      draftId: "",
      sourceKind: "business_supplement",
      changeKind: "human_edit",
      text: "兩店試營運",
      quote: "林經理改口說先上兩店",
      startMs: 0,
      endMs: 0,
      occurredAt: "2026-12-20T05:00:00.000Z",
      factSeq: 5,
    });
    const meeting = contrib({
      contributionId: "d2:0",
      draftId: "draft_2",
      text: "改為四店",
      changeKind: "updated",
      occurredAt: "2026-12-21T02:00:00.000Z",
      factSeq: 6,
    });
    const projected = projectCareItem([supplement, meeting], 5);
    expect(projected.text).toBe("兩店試營運");
    expect(projected.primarySource?.kind).toBe("business_supplement");
    expect(projected.sources.map((s) => s.draftId)).toEqual(["draft_2", ""]);
  });

  it("使用者手填待查答案：沒有會議出處時來源為空；合併後會議復原不殘留失效原話", () => {
    const answer = contrib({
      contributionId: "ans:1",
      draftId: "",
      sourceKind: "pending_answer",
      changeKind: "human_edit",
      text: "去化目標兩成",
      quote: "",
      startMs: 0,
      endMs: 0,
      occurredAt: "2026-12-20T02:00:00.000Z",
      factSeq: 1,
    });
    const merged = contrib({
      contributionId: "d3:0",
      draftId: "draft_3",
      text: "去化目標三成",
      changeKind: "updated",
      occurredAt: "2026-12-21T02:00:00.000Z",
      factSeq: 2,
    });
    const duringMerge = projectCareItem([answer, merged], 1);
    expect(duringMerge.text).toBe("去化目標兩成");
    expect(duringMerge.sources.map((s) => s.quote)).toEqual(["去化目標三成"]);

    const afterUndo = projectCareItem([answer, { ...merged, undone: true }], 1);
    expect(afterUndo.alive).toBe(true);
    expect(afterUndo.text).toBe("去化目標兩成");
    expect(afterUndo.primarySource).toBeNull();
    expect(afterUndo.sources).toEqual([]);
  });

  it("沒有任何有效出處列時 alive=false，不回傳任何失效標題或出處", () => {
    const undone = contrib({
      contributionId: "d2:0",
      draftId: "draft_2",
      text: "三店上線",
      changeKind: "updated",
      occurredAt: "2026-12-21T02:00:00.000Z",
      undone: true,
    });
    const projected = projectCareItem([undone], null);
    expect(projected.alive).toBe(false);
    expect(projected.text).toBe("");
    expect(projected.primarySource).toBeNull();
    expect(projected.sources).toEqual([]);
  });

  it("復原判斷：合併後人改狀態或補答都拒絕復原", () => {
    const merged = contrib({ contributionId: "d2:0", draftId: "draft_2", text: "改為三店先上線", changeKind: "updated", occurredAt: "2026-12-21T02:00:00.000Z", factSeq: 2 });
    expect(canUndoCareItemContribution(1, [merged], merged)).toBe("allow");
    expect(canUndoCareItemContribution(3, [merged], merged)).toBe("conflict_human_modified");

    const reAnswer = contrib({
      contributionId: "ans:2",
      draftId: "",
      sourceKind: "pending_answer",
      changeKind: "human_edit",
      text: "去化目標四成",
      quote: "",
      occurredAt: "2026-12-22T02:00:00.000Z",
      factSeq: 3,
    });
    expect(canUndoCareItemContribution(null, [merged, reAnswer], merged)).toBe("conflict_human_modified");
    expect(canUndoCareItemContribution(null, [{ ...merged, undone: true }], { ...merged, undone: true })).toBe("already_undone");
  });
});
