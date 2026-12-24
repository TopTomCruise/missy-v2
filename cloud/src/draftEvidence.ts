// 草稿的 MEDDIC 依據與待查怎麼從資料列組成契約訊息；草稿詳情與商機快照（票 #411）共用。
import { create, fromJson, type JsonValue } from "@bufbuild/protobuf";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";

import { DealMeddicEvidenceSchema, type DealMeddicEvidence } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { LocalSourceRefSchema, type LocalSourceRef } from "../../contract/gen/ts/missy/v2/local_source_pb.js";
import { FacetEvidenceSchema, type FacetEvidence, type FacetEvidenceStatus } from "../../contract/gen/ts/missy/v2/meddic_pb.js";
import { PendingQuestionSchema, type PendingAnswerKind, type PendingQuestion, type PendingStatus } from "../../contract/gen/ts/missy/v2/pending_pb.js";
import type { SqlExecutor } from "./migrations";
import { jsonArray, maybeText, num, text } from "./rows";

export function sourceRefFrom(raw: string | null): LocalSourceRef | null {
  return raw === null ? null : fromJson(LocalSourceRefSchema, JSON.parse(raw) as JsonValue, { ignoreUnknownFields: true });
}

export function pendingMessage(item: unknown, workspaceId: string, draftId: string): PendingQuestion {
  const nearest = sourceRefFrom(maybeText(item, "nearest_source_ref_json"));
  return create(PendingQuestionSchema, {
    workspaceId,
    pendingId: text(item, "pending_id"),
    draftId,
    reason: text(item, "reason"),
    ...(nearest ? { nearestSourceRef: nearest } : {}),
    status: num(item, "status") as PendingStatus,
    brandFactId: maybeText(item, "brand_fact_id") ?? "",
    revision: BigInt(num(item, "revision")),
    questionKey: text(item, "question_key"),
    confirmable: num(item, "confirmable") === 1,
    answeredWith: num(item, "answered_with") as PendingAnswerKind,
  });
}

export function facetEvidenceMessage(item: unknown, workspaceId: string, draftId: string): FacetEvidence {
  const refs = jsonArray(text(item, "source_refs_json")).map((ref) => fromJson(LocalSourceRefSchema, ref));
  const laterUntil = maybeText(item, "later_until");
  const confirmedAt = maybeText(item, "confirmed_at");
  return create(FacetEvidenceSchema, {
    workspaceId,
    evidenceId: text(item, "evidence_id"),
    draftId,
    facetKey: text(item, "facet_key"),
    status: num(item, "status") as FacetEvidenceStatus,
    point: text(item, "point"),
    sourceRefs: refs,
    pendingId: maybeText(item, "pending_id") ?? "",
    ...(laterUntil === null ? {} : { laterUntil: timestampFromDate(new Date(laterUntil)) }),
    ...(confirmedAt === null ? {} : { confirmedAt: timestampFromDate(new Date(confirmedAt)) }),
    revision: BigInt(num(item, "revision")),
  });
}

/** 這一案各場草稿的 MEDDIC 依據；改歸案就跟著草稿走。 */
export function dealMeddic(sql: SqlExecutor, workspaceId: string, dealId: string): DealMeddicEvidence[] {
  return sql
    .exec(
      `SELECT evidence.*, draft.recording_id AS recording_id, COALESCE(draft.started_at, draft.created_at) AS occurred_at
         FROM evidence JOIN draft ON draft.draft_id = evidence.draft_id
        WHERE draft.deal_id = ? ORDER BY draft.rowid, evidence.rowid`,
      dealId,
    )
    .toArray()
    .map((row) => {
      const draftId = text(row, "draft_id");
      const pendingId = maybeText(row, "pending_id");
      const pendingRow =
        pendingId === null ? undefined : sql.exec("SELECT * FROM pending WHERE pending_id = ? AND draft_id = ?", pendingId, draftId).toArray()[0];
      const factId = pendingRow === undefined ? null : maybeText(pendingRow, "brand_fact_id");
      const fact = factId === null ? undefined : sql.exec("SELECT text FROM brand_fact WHERE brand_fact_id = ?", factId).toArray()[0];
      return create(DealMeddicEvidenceSchema, {
        evidence: facetEvidenceMessage(row, workspaceId, draftId),
        recordingId: text(row, "recording_id"),
        occurredAt: timestampFromDate(new Date(text(row, "occurred_at"))),
        ...(pendingRow === undefined ? {} : { pending: pendingMessage(pendingRow, workspaceId, draftId) }),
        answer: fact === undefined ? "" : text(fact, "text"),
      });
    });
}
