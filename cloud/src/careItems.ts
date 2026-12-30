/**
 * 票 #539：客戶在意的事（brand_fact）純投影與復原判斷。
 * 不碰 SQL 或 protobuf；由會議時間決定最新說法，不看處理先後順序。
 */

export type CareItemChangeKind = "new" | "same" | "updated";

export interface CareItemSource {
  readonly kind: "meeting" | "business_supplement";
  readonly draftId: string;
  readonly quote: string;
  readonly startMs: number;
  readonly endMs: number;
  readonly occurredAt: string;
}

export interface CareItemContribution {
  readonly contributionId: string;
  readonly draftId: string;
  readonly text: string;
  readonly changeKind: CareItemChangeKind;
  readonly quote: string;
  readonly startMs: number;
  readonly endMs: number;
  readonly occurredAt: string;
  readonly factSeq: number;
  readonly undone: boolean;
}

export interface CareItemBase {
  readonly text: string;
  readonly occurredAt: string;
  readonly source: CareItemSource | null;
  readonly isLegacy: boolean;
  readonly humanEdited: boolean;
  readonly humanEditedSeq: number | null;
  readonly humanActionSeq: number | null;
}

export type CareItemContributionState = "applied" | "undone" | "kept" | "superseded";

export type CareItemUndoDecision = "allow" | "already_undone" | "conflict_human_modified";

export interface CareItemProjection {
  readonly text: string;
  readonly primarySource: CareItemSource | null;
  readonly sources: readonly CareItemSource[];
  readonly alive: boolean;
  readonly ownerDraftId: string | null;
  readonly contributionStates: Readonly<Record<string, CareItemContributionState>>;
}

function compareTimeAsc(
  left: { readonly occurredAt: string; readonly draftId: string; readonly id: string },
  right: { readonly occurredAt: string; readonly draftId: string; readonly id: string },
): number {
  const lt = Date.parse(left.occurredAt);
  const rt = Date.parse(right.occurredAt);
  const timeCmp =
    Number.isFinite(lt) && Number.isFinite(rt)
      ? lt - rt
      : left.occurredAt.localeCompare(right.occurredAt);
  return timeCmp || left.draftId.localeCompare(right.draftId) || left.id.localeCompare(right.id);
}

export function compareCareItemContributions(left: CareItemContribution, right: CareItemContribution): number {
  return compareTimeAsc(
    { occurredAt: left.occurredAt, draftId: left.draftId, id: left.contributionId },
    { occurredAt: right.occurredAt, draftId: right.draftId, id: right.contributionId },
  );
}

function contributionToSource(contribution: CareItemContribution): CareItemSource {
  return {
    kind: "meeting",
    draftId: contribution.draftId,
    quote: contribution.quote,
    startMs: contribution.startMs,
    endMs: contribution.endMs,
    occurredAt: contribution.occurredAt,
  };
}

function isSameSource(left: CareItemSource, right: CareItemSource): boolean {
  return (
    left.kind === right.kind &&
    left.draftId === right.draftId &&
    left.startMs === right.startMs &&
    left.quote === right.quote
  );
}

export function canUndoCareItemContribution(
  base: CareItemBase,
  contribution: CareItemContribution,
): CareItemUndoDecision {
  if (contribution.undone) return "already_undone";
  if (base.humanActionSeq !== null && base.humanActionSeq > contribution.factSeq) {
    return "conflict_human_modified";
  }
  return "allow";
}

/**
 * 由基底與所有出處投影出目前該顯示的文字、出處清單與每筆貢獻的狀態。
 * - 使用者改過字（humanEdited）：文字永遠鎖住，只附加新出處。
 * - 舊卡片（isLegacy）：沒有新會議更新時一字不動；有更新且會議時間較新才換字；換說法（same）維持原標題。
 * - 新卡片：依會議時間排序，最早的設初始標題，較晚的 updated/new 覆寫標題，same 保留原標題。
 */
export function projectCareItem(
  base: CareItemBase,
  contributions: readonly CareItemContribution[],
): CareItemProjection {
  const active = contributions.filter((item) => !item.undone).slice().sort(compareCareItemContributions);

  let text = base.text;
  if (!base.humanEdited) {
    if (base.isLegacy) {
      let titleAt = base.occurredAt;
      let titleDraft = base.source?.draftId ?? "";
      for (const item of active) {
        if (item.changeKind === "updated") {
          const cmp = compareTimeAsc(
            { occurredAt: item.occurredAt, draftId: item.draftId, id: item.contributionId },
            { occurredAt: titleAt, draftId: titleDraft, id: "" },
          );
          if (cmp >= 0) {
            text = item.text;
            titleAt = item.occurredAt;
            titleDraft = item.draftId;
          }
        }
      }
    } else if (active.length > 0) {
      text = active[0]!.text;
      let sawUpdated = active[0]!.changeKind === "updated";
      for (const item of active.slice(1)) {
        if (item.changeKind === "updated") {
          text = item.text;
          sawUpdated = true;
        } else if (sawUpdated && item.changeKind === "new") {
          text = item.text;
        }
      }
    }
  }

  const sourcesDesc: CareItemSource[] = [];
  for (const item of active.slice().reverse()) {
    const source = contributionToSource(item);
    if (!sourcesDesc.some((existing) => isSameSource(existing, source))) {
      sourcesDesc.push(source);
    }
  }
  if ((base.isLegacy || base.humanEdited) && base.source !== null) {
    if (!sourcesDesc.some((existing) => isSameSource(existing, base.source!))) {
      sourcesDesc.push(base.source);
    }
  }
  sourcesDesc.sort((left, right) =>
    compareTimeAsc(
      { occurredAt: right.occurredAt, draftId: right.draftId, id: right.quote },
      { occurredAt: left.occurredAt, draftId: left.draftId, id: left.quote },
    ),
  );

  const ownerDraftId = active.at(-1)?.draftId ?? (base.source?.kind === "meeting" && base.source.draftId !== "" ? base.source.draftId : null);
  const alive = active.length > 0 || base.isLegacy || base.humanEdited;

  const latestActive = active.at(-1);
  const contributionStates: Record<string, CareItemContributionState> = {};
  for (const item of contributions) {
    if (item.undone) {
      contributionStates[item.contributionId] = "undone";
    } else if (base.humanActionSeq !== null && base.humanActionSeq > item.factSeq) {
      contributionStates[item.contributionId] = "kept";
    } else if (latestActive?.contributionId === item.contributionId || item.changeKind === "same") {
      contributionStates[item.contributionId] = "applied";
    } else {
      contributionStates[item.contributionId] = "superseded";
    }
  }

  const primarySource: CareItemSource | null =
    base.humanEdited && base.source?.kind === "business_supplement"
      ? base.source
      : !alive
        ? null
        : (sourcesDesc[0] ?? (base.isLegacy ? base.source : null));

  return { text, primarySource, sources: alive ? sourcesDesc : [], alive, ownerDraftId, contributionStates };
}
