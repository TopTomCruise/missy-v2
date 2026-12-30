import { describe, expect, it } from "vitest";

import {
  canUndoCareItemContribution,
  projectCareItem,
  type CareItemBase,
  type CareItemContribution,
} from "../src/careItems";

const baseNew = (text: string, occurredAt: string): CareItemBase => ({
  text,
  occurredAt,
  source: null,
  isLegacy: false,
  humanEdited: false,
  humanEditedSeq: null,
  humanActionSeq: null,
});

const contrib = (overrides: Partial<CareItemContribution> & Pick<CareItemContribution, "contributionId" | "draftId" | "text" | "changeKind" | "occurredAt">): CareItemContribution => ({
  quote: overrides.text,
  startMs: 1_000,
  endMs: 5_000,
  factSeq: 1,
  undone: false,
  ...overrides,
});

describe("客戶在意的事純投影（票 #539）", () => {
  it("同一件事換說法：保留原本標題，多一筆這次的出處", () => {
    const projected = projectCareItem(baseNew("五店同月上線", "2026-12-20T02:00:00.000Z"), [
      contrib({ contributionId: "d1:0", draftId: "draft_1", text: "五店同月上線", changeKind: "new", occurredAt: "2026-12-20T02:00:00.000Z", quote: "我們希望五間店可以在同一個月一起上線比較好管理" }),
      contrib({ contributionId: "d2:0", draftId: "draft_2", text: "五間門市一起開", changeKind: "same", occurredAt: "2026-12-21T02:00:00.000Z", quote: "再確認一次五間門市要在同一個月一起開起來喔" }),
    ]);
    expect(projected.text).toBe("五店同月上線");
    expect(projected.sources).toHaveLength(2);
    expect(projected.sources.map((s) => s.draftId)).toEqual(["draft_2", "draft_1"]);
  });

  it("改變心意或講得更具體：換成最新會議說法，舊出處留著", () => {
    const projected = projectCareItem(baseNew("五店同月上線", "2026-12-20T02:00:00.000Z"), [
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
    const earlyReverse = { ...early, changeKind: "updated" as const };
    const lateReverse = { ...late, changeKind: "new" as const };

    const normal = projectCareItem(baseNew(early.text, early.occurredAt), [early, late]);
    const reversed = projectCareItem(baseNew(late.text, late.occurredAt), [lateReverse, earlyReverse]);

    expect(reversed.text).toBe(normal.text);
    expect(reversed.text).toBe("改為三店先上線");
    expect(reversed.sources).toEqual(normal.sources);
  });

  it("兩場會議內容一樣但先後順序相反：標題與出處仍一致", () => {
    const early = contrib({ contributionId: "d1:0", draftId: "draft_1", text: "五店同月上線", changeKind: "new", occurredAt: "2026-12-20T02:00:00.000Z" });
    const late = contrib({ contributionId: "d2:0", draftId: "draft_2", text: "五間門市一起開", changeKind: "same", occurredAt: "2026-12-21T02:00:00.000Z" });
    const earlyReverse = { ...early, changeKind: "same" as const };
    const lateReverse = { ...late, changeKind: "new" as const };

    const normal = projectCareItem(baseNew(early.text, early.occurredAt), [early, late]);
    const reversed = projectCareItem(baseNew(late.text, late.occurredAt), [lateReverse, earlyReverse]);

    expect(reversed.text).toBe(normal.text);
    expect(reversed.text).toBe("五店同月上線");
    expect(reversed.sources).toEqual(normal.sources);
  });

  it("使用者自己改過字：只加出處，不動他寫的字，且主出處保留業務補充", () => {
    const supplement = {
      kind: "business_supplement" as const,
      draftId: "",
      quote: "林經理改口說先上兩店",
      startMs: 0,
      endMs: 0,
      occurredAt: "2026-12-20T05:00:00.000Z",
    };
    const base: CareItemBase = {
      text: "兩店試營運",
      occurredAt: "2026-12-20T05:00:00.000Z",
      source: supplement,
      isLegacy: true,
      humanEdited: true,
      humanEditedSeq: 5,
      humanActionSeq: 5,
    };
    const projected = projectCareItem(base, [
      contrib({ contributionId: "d2:0", draftId: "draft_2", text: "改為四店", changeKind: "updated", occurredAt: "2026-12-21T02:00:00.000Z", factSeq: 6 }),
    ]);
    expect(projected.text).toBe("兩店試營運");
    expect(projected.primarySource).toEqual(supplement);
    expect(projected.sources.map((s) => s.draftId)).toEqual(["draft_2", ""]);
  });

  it("復原：沒被後面改過可復原並回到合併前；合併後人改過則拒絕復原", () => {
    const before: CareItemBase = { ...baseNew("五店同月上線", "2026-12-20T02:00:00.000Z"), humanActionSeq: 1 };
    const merged = contrib({ contributionId: "d2:0", draftId: "draft_2", text: "改為三店先上線", changeKind: "updated", occurredAt: "2026-12-21T02:00:00.000Z", factSeq: 2 });
    expect(canUndoCareItemContribution(before, merged)).toBe("allow");

    const afterHumanEdit: CareItemBase = { ...before, humanActionSeq: 3 };
    expect(canUndoCareItemContribution(afterHumanEdit, merged)).toBe("conflict_human_modified");

    expect(canUndoCareItemContribution(before, { ...merged, undone: true })).toBe("already_undone");
  });

  it("舊卡片不自動改；有新會議合併進來後可更新，復原回到舊卡片原本的字與出處", () => {
    const legacySource = {
      kind: "meeting" as const,
      draftId: "draft_old",
      quote: "原本存的長句摘錄",
      startMs: 12_000,
      endMs: 0,
      occurredAt: "2026-12-01T02:00:00.000Z",
    };
    const legacy: CareItemBase = {
      text: "原本存的標題一字不動",
      occurredAt: "2026-12-01T02:00:00.000Z",
      source: legacySource,
      isLegacy: true,
      humanEdited: false,
      humanEditedSeq: null,
      humanActionSeq: null,
    };
    const unchanged = projectCareItem(legacy, []);
    expect(unchanged.text).toBe("原本存的標題一字不動");
    expect(unchanged.sources).toEqual([legacySource]);

    const c2 = contrib({ contributionId: "d2:0", draftId: "draft_2", text: "改為三店", changeKind: "updated", occurredAt: "2026-12-21T02:00:00.000Z" });
    const updated = projectCareItem(legacy, [c2]);
    expect(updated.text).toBe("改為三店");
    expect(updated.sources).toHaveLength(2);

    const undone = projectCareItem(legacy, [{ ...c2, undone: true }]);
    expect(undone.text).toBe("原本存的標題一字不動");
    expect(undone.sources).toEqual([legacySource]);
  });
});
