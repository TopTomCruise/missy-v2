/**
 * 票 #539：客戶在意的事（brand_fact）純投影與復原判斷。
 * 唯一真相是出處列（contributions）：會議一列、使用者手填或改字也一列。
 * 卡片的字、主要出處、出處清單、還在不在，全部只從出處列算。
 */

export type CareItemChangeKind = "new" | "same" | "updated" | "human_edit";
export type CareItemSourceKind = "meeting" | "business_supplement" | "pending_answer";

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
  readonly sourceKind: CareItemSourceKind;
  readonly quote: string;
  readonly startMs: number;
  readonly endMs: number;
  readonly occurredAt: string;
  readonly factSeq: number;
  readonly undone: boolean;
}

export type CareItemContributionState = "applied" | "undone" | "kept" | "superseded";
export type CareItemUndoDecision = "allow" | "already_undone" | "conflict_human_modified";

export interface CareItemProjection {
  readonly text: string;
  readonly primarySource: CareItemSource | null;
  readonly sources: readonly CareItemSource[];
  readonly alive: boolean;
  readonly contributionStates: Readonly<Record<string, CareItemContributionState>>;
}

/** 草稿刪掉、但已確認而留下文字的列：不再屬於任何一場，也沒有原話。 */
function isDetached(item: CareItemContribution): boolean {
  return item.draftId === "" && item.sourceKind !== "business_supplement";
}

/**
 * 卡片歸哪一場：有已脫鉤的確認內容就歸商機（空字串），否則歸還有效的最新一場。
 * 只剩業務補充時回 null：補充是跟著卡片走的，撐不起一張原本由會議產生的卡。
 */
export function careItemOwner(contributions: readonly CareItemContribution[]): string | null {
  const roots = contributions
    .filter((item) => !item.undone && item.sourceKind !== "business_supplement")
    .sort(compareCareItemContributions);
  if (roots.some(isDetached)) return "";
  return (roots.filter((item) => item.sourceKind === "meeting").at(-1) ?? roots.at(-1))?.draftId ?? null;
}

function isHumanEdit(item: CareItemContribution): boolean {
  return item.sourceKind === "pending_answer" || item.sourceKind === "business_supplement";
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

function contributionToSource(item: CareItemContribution): CareItemSource | null {
  if (item.sourceKind === "pending_answer" || isDetached(item)) return null;
  return {
    kind: item.sourceKind,
    draftId: item.sourceKind === "business_supplement" ? "" : item.draftId,
    quote: item.quote,
    startMs: item.sourceKind === "business_supplement" ? 0 : item.startMs,
    endMs: item.sourceKind === "business_supplement" ? 0 : item.endMs,
    occurredAt: item.occurredAt,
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

function latestHumanSeq(contributions: readonly CareItemContribution[]): number | null {
  let latest: number | null = null;
  for (const item of contributions) {
    if (item.undone || !isHumanEdit(item)) continue;
    if (latest === null || item.factSeq > latest) latest = item.factSeq;
  }
  return latest;
}

export function canUndoCareItemContribution(
  humanActionSeq: number | null,
  contributions: readonly CareItemContribution[],
  target: CareItemContribution,
): CareItemUndoDecision {
  if (target.undone) return "already_undone";
  if (humanActionSeq !== null && humanActionSeq > target.factSeq) {
    return "conflict_human_modified";
  }
  const lastHuman = latestHumanSeq(contributions);
  if (lastHuman !== null && lastHuman > target.factSeq) {
    return "conflict_human_modified";
  }
  return "allow";
}

/**
 * 單一真相投影：全部只從出處列算，不讀快取欄位。
 * - 沒有任何有效出處列 → alive = false，不顯示、不回傳失效出處。
 * - 有使用者列（pending_answer / business_supplement）→ 文字鎖住為最新使用者列，會議列只補出處。
 * - 只有會議列 → 依會議時間排序，最早設初始標題，較晚 updated 覆寫，same 保留原標題（正逆序收斂一致）。
 */
export function projectCareItem(
  contributions: readonly CareItemContribution[],
  humanActionSeq: number | null = null,
): CareItemProjection {
  const active = contributions.filter((item) => !item.undone).slice().sort(compareCareItemContributions);
  const contributionStates: Record<string, CareItemContributionState> = {};

  if (active.length === 0) {
    for (const item of contributions) {
      if (item.undone) contributionStates[item.contributionId] = "undone";
    }
    return {
      text: "",
      primarySource: null,
      sources: [],
      alive: false,
      contributionStates,
    };
  }

  const humanEdits = active.filter(isHumanEdit).sort((left, right) =>
    (left.factSeq - right.factSeq) || compareCareItemContributions(left, right),
  );
  const meetings = active.filter((item) => item.sourceKind === "meeting");
  const latestHuman = humanEdits.at(-1);

  let text: string;
  if (latestHuman !== undefined) {
    text = latestHuman.text;
  } else {
    text = meetings[0]!.text;
    let sawUpdated = meetings[0]!.changeKind === "updated";
    for (const item of meetings.slice(1)) {
      if (item.changeKind === "updated") {
        text = item.text;
        sawUpdated = true;
      } else if (sawUpdated && item.changeKind === "new") {
        text = item.text;
      }
    }
  }

  const sourcesDesc: CareItemSource[] = [];
  for (const item of active.slice().reverse()) {
    // 使用者後續以待查補答取代業務補充時，舊的業務補充不再冒充主要出處。
    if (
      latestHuman?.sourceKind === "pending_answer" &&
      item.sourceKind === "business_supplement" &&
      item.factSeq < latestHuman.factSeq
    ) {
      continue;
    }
    const source = contributionToSource(item);
    if (source === null) continue;
    if (!sourcesDesc.some((existing) => isSameSource(existing, source))) {
      sourcesDesc.push(source);
    }
  }
  sourcesDesc.sort((left, right) =>
    compareTimeAsc(
      { occurredAt: right.occurredAt, draftId: right.draftId, id: right.quote },
      { occurredAt: left.occurredAt, draftId: left.draftId, id: left.quote },
    ),
  );

  const primarySource: CareItemSource | null =
    latestHuman?.sourceKind === "business_supplement"
      ? contributionToSource(latestHuman)
      : (sourcesDesc[0] ?? null);

  const latestMeeting = meetings.at(-1);
  const lastHumanSeq = latestHuman?.factSeq ?? null;
  for (const item of contributions) {
    if (item.undone) {
      contributionStates[item.contributionId] = "undone";
    } else if (
      item.sourceKind === "meeting" &&
      ((humanActionSeq !== null && humanActionSeq > item.factSeq) ||
        (lastHumanSeq !== null && lastHumanSeq > item.factSeq))
    ) {
      contributionStates[item.contributionId] = "kept";
    } else if (latestMeeting?.contributionId === item.contributionId || item.changeKind === "same" || isHumanEdit(item)) {
      contributionStates[item.contributionId] = "applied";
    } else {
      contributionStates[item.contributionId] = "superseded";
    }
  }

  return { text, primarySource, sources: sourcesDesc, alive: true, contributionStates };
}
