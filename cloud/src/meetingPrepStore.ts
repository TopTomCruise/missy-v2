/**
 * 票 #435：會前準備的唯讀資料收集器。只讀這個帳號（WorkspaceDO）的 SQLite；
 * 絕不寫入任何建議或對應。
 */
import { BrandFactState, PendingStatus } from "../../contract/gen/ts/missy/v2/pending_pb.js";
import { FacetEvidenceStatus } from "../../contract/gen/ts/missy/v2/meddic_pb.js";
import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { lastContacts } from "./chatDirectory";
import { queryHistory, STAGE_LABELS } from "./chatHistory";
import { taipeiDay, textOf, type Row } from "./chatLookups";
import { isClosedStage } from "./dealExpectedClose";
import {
  MAX_MEETING_PREP_DEALS,
  MAX_PREP_QUESTIONS,
  MAX_PREP_RECORDS,
  type MeetingPrepContext,
  type MeetingPrepDealCandidate,
  type MeetingPrepQuestionCandidate,
  type MeetingPrepRecord,
} from "./meetingPrepPlan";
import type { SqlExecutor } from "./migrations";

const MEDDIC_ORDER = ["M", "E", "D1", "D2", "I", "C"] as const;
const MEDDIC_LABELS: Readonly<Record<string, string>> = {
  M: "量化指標",
  E: "預算決策者",
  D1: "決策標準",
  D2: "決策流程",
  I: "痛點",
  C: "內部支持者",
};

const rowsOf = (sql: SqlExecutor, query: string, ...args: (string | number)[]): Row[] =>
  sql.exec(query, ...args).toArray() as Row[];

const RECORD_KINDS = new Set(["meeting", "note", "update", "fact"]);

export function readMeetingPrepContext(
  sql: SqlExecutor,
  input: { readonly title: string; readonly confirmedDealId: string; readonly today: string },
  nowMs: number,
): MeetingPrepContext {
  const today = input.today || taipeiDay.format(nowMs);
  const contacts = lastContacts(sql, nowMs);
  const dealRows = rowsOf(
    sql,
    `SELECT deal.deal_id, deal.brand_id, deal.short_name, deal.stage, brand.display_name
       FROM deal
       JOIN brand ON brand.brand_id = deal.brand_id
      ORDER BY deal.updated_at DESC, deal.rowid DESC`,
  );

  const toCandidate = (row: Row): MeetingPrepDealCandidate => {
    const brandId = textOf(row, "brand_id");
    return {
      dealId: textOf(row, "deal_id"),
      brandId,
      brandName: textOf(row, "display_name"),
      dealName: textOf(row, "short_name"),
      stage: STAGE_LABELS[Number(row["stage"])] ?? "潛在",
      lastContact: contacts.get(brandId) ?? "",
    };
  };

  const openDeals = dealRows
    .filter((row) => !isClosedStage(Number(row["stage"]) as DealStage))
    .slice(0, MAX_MEETING_PREP_DEALS)
    .map(toCandidate);

  const confirmedRow =
    input.confirmedDealId !== ""
      ? dealRows.find((row) => textOf(row, "deal_id") === input.confirmedDealId)
      : undefined;
  const confirmedDeal = confirmedRow === undefined ? null : toCandidate(confirmedRow);

  if (confirmedDeal === null) {
    return {
      today,
      title: input.title,
      confirmedDeal: null,
      openDeals,
      records: [],
      questions: [],
      hasHistory: false,
    };
  }

  const brandId = confirmedDeal.brandId;
  const dealId = confirmedDeal.dealId;
  const history = queryHistory(sql, brandId)
    .filter((entry) => entry.dealId === dealId || entry.dealId === "")
    .filter((entry) => RECORD_KINDS.has(entry.kind))
    .sort((a, b) => b.date.localeCompare(a.date));

  const mailRows = rowsOf(
    sql,
    `SELECT message_id, day, summary, excerpt FROM mail_record WHERE deal_id = ? ORDER BY received_ms DESC LIMIT 5`,
    dealId,
  );
  const mailRecords: MeetingPrepRecord[] = mailRows.map((row) => ({
    date: textOf(row, "day"),
    kind: "mail",
    text: textOf(row, "summary") || textOf(row, "excerpt"),
    draftId: "",
  }));

  const records: MeetingPrepRecord[] = [
    ...history.map((entry) => ({
      date: entry.date,
      kind: entry.kind,
      text: entry.text,
      draftId: entry.draftId,
    })),
    ...mailRecords,
  ]
    .filter((record) => record.text.trim() !== "")
    .sort((a, b) => b.date.localeCompare(a.date))
    .slice(0, MAX_PREP_RECORDS);

  // 可問清單：1) 未答待查；2) 客戶希望（待確認）；3) MEDDIC 缺口。
  const questions: MeetingPrepQuestionCandidate[] = [];

  const openPending = rowsOf(
    sql,
    `SELECT p.pending_id, p.draft_id, p.question_key, p.reason
       FROM pending p
       JOIN draft d ON d.draft_id = p.draft_id
      WHERE d.deal_id = ? AND p.status = ?
        AND NOT EXISTS (SELECT 1 FROM suppression s WHERE s.brand_id = ? AND s.question_key = p.question_key)
      ORDER BY p.rowid DESC`,
    dealId,
    PendingStatus.OPEN,
    brandId,
  );
  for (const row of openPending) {
    const key = textOf(row, "question_key");
    questions.push({
      id: textOf(row, "pending_id"),
      kind: "pending",
      category: MEDDIC_ORDER.includes(key as (typeof MEDDIC_ORDER)[number]) ? key : "",
      text: textOf(row, "reason"),
      reason: "上次待確認",
      sourceLabel: "會後待查",
      draftId: textOf(row, "draft_id"),
    });
  }

  const hopes = rowsOf(
    sql,
    `SELECT brand_fact_id, draft_id, text FROM brand_fact WHERE deal_id = ? AND state = ? ORDER BY rowid DESC LIMIT 5`,
    dealId,
    BrandFactState.CUSTOMER_HOPE,
  );
  for (const row of hopes) {
    questions.push({
      id: `hope:${textOf(row, "brand_fact_id")}`,
      kind: "hope",
      category: "",
      text: textOf(row, "text"),
      reason: "客戶希望（尚未確認）",
      sourceLabel: "客戶希望",
      draftId: textOf(row, "draft_id"),
    });
  }

  // MEDDIC 哪些面向還沒有已確認或有原話的證據。
  const evidenceRows = rowsOf(
    sql,
    `SELECT e.facet_key, e.status
       FROM evidence e
       JOIN draft d ON d.draft_id = e.draft_id
      WHERE d.deal_id = ?`,
    dealId,
  );
  const documentedFacets = new Set<string>();
  const pendingFacets = new Set<string>();
  for (const row of evidenceRows) {
    const facet = textOf(row, "facet_key");
    const status = Number(row["status"]) as FacetEvidenceStatus;
    if (
      status === FacetEvidenceStatus.CONFIRMED ||
      status === FacetEvidenceStatus.USER ||
      status === FacetEvidenceStatus.EVIDENCE
    ) {
      documentedFacets.add(facet);
    } else if (status === FacetEvidenceStatus.PENDING) {
      pendingFacets.add(facet);
    }
  }
  const hasAnyDraft = rowsOf(sql, "SELECT 1 FROM draft WHERE deal_id = ? LIMIT 1", dealId).length > 0;
  if (hasAnyDraft || records.length > 0) {
    for (const facet of MEDDIC_ORDER) {
      if (documentedFacets.has(facet) || pendingFacets.has(facet)) continue;
      questions.push({
        id: `meddic:${facet}`,
        kind: "meddic",
        category: facet,
        text: `確認${MEDDIC_LABELS[facet] ?? facet}`,
        reason: "還沒有原話依據",
        sourceLabel: `MEDDIC ${facet}`,
        draftId: "",
      });
    }
  }

  return {
    today,
    title: input.title,
    confirmedDeal,
    openDeals,
    records,
    questions: questions.slice(0, MAX_PREP_QUESTIONS),
    hasHistory: records.length > 0 || hasAnyDraft,
  };
}
