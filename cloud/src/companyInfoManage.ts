/**
 * 票 #526：使用者管理公司資料（停用、開回、刪除、救回、30 天後清掉），以及停用或刪除後
 * 舊對話裡的內容不再給模型。資料、搜尋與修改仍是 `companyInfo.ts` 那一套。
 */
import { create, toJson } from "@bufbuild/protobuf";

import {
  ChangeCompanyInfoStateRequestSchema,
  ChangeCompanyInfoStateResultSchema,
  CompanyInfoAction,
  CompanyInfoState,
  ListCompanyInfoResponseSchema,
} from "../../contract/gen/ts/missy/v2/company_info_pb.js";
import type { MutationRef } from "../../contract/gen/ts/missy/v2/mutation_pb.js";
import { openBody, type CheckedBody } from "./body";
import { textOf, type Row } from "./chatLookups";
import type { ChatTurn } from "./chatProtocol";
import {
  COMPANY_INFO_CHANGED_ELSEWHERE,
  COMPANY_INFO_NOT_FOUND,
  companyInfoContentKey,
  indexCompanyInfoTerms,
  LISTED_STATES,
  MAX_COMPANY_INFO_EXCERPT_CHARS,
  rowToRecord,
  SELECT_COLUMNS,
  toProtoItem,
} from "./companyInfo";
import { ApiError } from "./errors";
import { isSafeIdPart } from "./ids";
import type { SqlExecutor } from "./migrations";

/** 「最近刪除」保留多久；過了就真的清掉。 */
export const COMPANY_INFO_KEEP_DELETED_MS = 30 * 24 * 60 * 60_000;

const expiredBefore = (nowMs: number): string => new Date(nowMs - COMPANY_INFO_KEEP_DELETED_MS).toISOString();

/** 管理頁要的整份：待確認排最前、再使用中、已停用；另附還救得回的「最近刪除」。 */
export function companyInfoLibraryWire(sql: SqlExecutor, nowMs: number): string {
  const items = sql
    .exec(
      `SELECT ${SELECT_COLUMNS} FROM company_info WHERE state IN (${LISTED_STATES})
       ORDER BY CASE state WHEN ${CompanyInfoState.REVIEW} THEN 0 WHEN ${CompanyInfoState.ACTIVE} THEN 1 ELSE 2 END, updated_at DESC, rowid DESC`,
    )
    .toArray() as Row[];
  const deleted = sql
    .exec(
      `SELECT ${SELECT_COLUMNS} FROM company_info
       WHERE state = ${CompanyInfoState.DELETED} AND restore_state IS NOT NULL AND deleted_at > ?
       ORDER BY deleted_at DESC, rowid DESC`,
      expiredBefore(nowMs),
    )
    .toArray() as Row[];
  const response = create(ListCompanyInfoResponseSchema, {
    items: items.map((row) => toProtoItem(rowToRecord(row))),
    total: items.length,
    deleted: deleted.map((row) => toProtoItem(rowToRecord(row))),
  });
  return JSON.stringify(toJson(ListCompanyInfoResponseSchema, response));
}

export interface CompanyInfoStateInput {
  readonly clientMutationId: string;
  readonly infoId: string;
  readonly baseRevision: number;
  readonly action: CompanyInfoAction;
}

export function companyInfoStateRequest(raw: CheckedBody<typeof ChangeCompanyInfoStateRequestSchema>): CompanyInfoStateInput {
  const request = openBody(ChangeCompanyInfoStateRequestSchema, raw);
  if (!isSafeIdPart(request.clientMutationId)) throw ApiError.badRequest("client_mutation_id 格式不正確");
  if (!isSafeIdPart(request.infoId)) throw ApiError.badRequest("info_id 格式不正確");
  const baseRevision = Number(request.baseRevision);
  if (!Number.isSafeInteger(baseRevision) || baseRevision < 1) throw ApiError.badRequest("base_revision 格式不正確");
  if (request.action === CompanyInfoAction.UNSPECIFIED || CompanyInfoAction[request.action] === undefined) {
    throw ApiError.badRequest("action 格式不正確");
  }
  return { clientMutationId: request.clientMutationId, infoId: request.infoId, baseRevision, action: request.action };
}

/** 停用、開回、刪除、救回（呼叫端包在交易內）；版號不符回 409，不蓋掉別處的改動。 */
export function changeCompanyInfoState(
  sql: SqlExecutor,
  mutation: MutationRef,
  input: CompanyInfoStateInput,
  nowIso: string = new Date().toISOString(),
): string {
  const row = (
    sql.exec(`SELECT ${SELECT_COLUMNS}, restore_state FROM company_info WHERE info_id = ?`, input.infoId).toArray() as Row[]
  )[0];
  if (row === undefined) throw ApiError.notFound(COMPANY_INFO_NOT_FOUND);
  const current = rowToRecord(row);
  const deleted = current.state === CompanyInfoState.DELETED;
  const restorable = deleted && row["restore_state"] !== null && textOf(row, "deleted_at") > expiredBefore(Date.parse(nowIso));
  if (input.action === CompanyInfoAction.RESTORE ? !restorable : deleted) throw ApiError.notFound(COMPANY_INFO_NOT_FOUND);
  if (current.revision !== input.baseRevision) throw ApiError.conflict(COMPANY_INFO_CHANGED_ELSEWHERE);

  let state: CompanyInfoState;
  let restoreState: number | null = null;
  switch (input.action) {
    case CompanyInfoAction.DISABLE:
      state = CompanyInfoState.DISABLED;
      break;
    case CompanyInfoAction.ENABLE:
      // 停用前還沒確認的，開回來仍是待確認。
      state = textOf(row, "review_choices") === "" ? CompanyInfoState.ACTIVE : CompanyInfoState.REVIEW;
      break;
    case CompanyInfoAction.DELETE:
      state = CompanyInfoState.DELETED;
      restoreState = current.state;
      break;
    case CompanyInfoAction.RESTORE:
      state = Number(row["restore_state"]) as CompanyInfoState;
      break;
    default:
      throw ApiError.badRequest("action 格式不正確");
  }
  const revision = current.revision + 1;
  const deletedAt = state === CompanyInfoState.DELETED ? nowIso : null;
  sql.exec(
    "UPDATE company_info SET state = ?, restore_state = ?, deleted_at = ?, revision = ?, updated_at = ? WHERE info_id = ?",
    state,
    restoreState,
    deletedAt,
    revision,
    nowIso,
    input.infoId,
  );
  if (state === CompanyInfoState.DELETED) sql.exec("DELETE FROM company_info_term WHERE info_id = ?", input.infoId);
  else indexCompanyInfoTerms(sql, input.infoId, current.category, current.content);

  const item = toProtoItem({ ...current, state, revision, updatedAt: nowIso, deletedAt: deletedAt ?? "" });
  return JSON.stringify(toJson(ChangeCompanyInfoStateResultSchema, create(ChangeCompanyInfoStateResultSchema, { item, mutation })));
}

/** 下一次要清的時間；沒有刪除中的資料就是 null。 */
export function nextCompanyInfoPurgeMs(sql: SqlExecutor): number | null {
  const row = sql.exec(`SELECT MIN(deleted_at) AS oldest FROM company_info WHERE state = ${CompanyInfoState.DELETED}`).one() as Row;
  const oldest = Date.parse(textOf(row, "oldest"));
  return Number.isFinite(oldest) ? oldest + COMPANY_INFO_KEEP_DELETED_MS : null;
}

/** 重放回執裡跟著存的內文也要清掉；編號、版號留著，重送同一個動作仍有回應、不會寫回來。 */
function blank(value: unknown, gone: ReadonlySet<string>): void {
  if (Array.isArray(value)) {
    for (const entry of value) blank(entry, gone);
    return;
  }
  if (typeof value !== "object" || value === null) return;
  const node = value as Record<string, unknown>;
  const item = node["item"] as Record<string, unknown> | undefined;
  if (typeof item?.["infoId"] === "string" && gone.has(item["infoId"])) {
    delete node["previousCategory"];
    delete node["previousContent"];
  }
  if (typeof node["infoId"] === "string" && gone.has(node["infoId"])) {
    for (const field of ["category", "content", "source", "reviewChoices"]) delete node[field];
  }
  for (const child of Object.values(node)) blank(child, gone);
}

/** 只清刪除滿 30 天的：資料列、索引，和回執裡的內文。沒過期的一律不動。 */
export function purgeExpiredCompanyInfo(sql: SqlExecutor, nowMs: number): void {
  const gone = new Set(
    (
      sql
        .exec(`SELECT info_id FROM company_info WHERE state = ${CompanyInfoState.DELETED} AND deleted_at <= ?`, expiredBefore(nowMs))
        .toArray() as Row[]
    ).map((row) => textOf(row, "info_id")),
  );
  if (gone.size === 0) return;
  for (const infoId of gone) {
    sql.exec("DELETE FROM company_info_term WHERE info_id = ?", infoId);
    sql.exec("DELETE FROM company_info WHERE info_id = ?", infoId);
  }
  const receipts = sql
    .exec("SELECT client_mutation_id, receipt_json FROM receipt WHERE operation IN ('company_info_batch', 'company_info_update', 'company_info_state')")
    .toArray() as Row[];
  for (const receipt of receipts) {
    const before = textOf(receipt, "receipt_json");
    const parsed = JSON.parse(before) as unknown;
    blank(parsed, gone);
    const after = JSON.stringify(parsed);
    if (after !== before) sql.exec("UPDATE receipt SET receipt_json = ? WHERE client_mutation_id = ?", after, textOf(receipt, "client_mutation_id"));
  }
}

/** 短到會誤傷一般句子的內容不拿來比對。 */
const MIN_MATCHED_KEY_CHARS = 6;

export interface SpokenTurn extends ChatTurn {
  readonly companyInfoIds: readonly string[];
}

/**
 * 停用、刪除（含待確認）的公司資料不能靠舊對話回到模型眼前：
 * 之前的訊息只要記下或引用過那一則、貼的就是那一段原文、或原句照抄它的內容，整則不帶。
 * 最後一則是使用者這次打的話，永遠保留。
 */
export function withoutRetiredCompanyInfo(sql: SqlExecutor, turns: readonly SpokenTurn[]): ChatTurn[] {
  const rows = sql.exec("SELECT info_id, state, content_hash, source_excerpt FROM company_info").toArray() as Row[];
  const usable = rows.filter((row) => Number(row["state"]) === CompanyInfoState.ACTIVE);
  const usableIds = new Set(usable.map((row) => textOf(row, "info_id")));
  const usableKeys = new Set(usable.map((row) => textOf(row, "content_hash")));
  // 同樣內容另有一則啟用中（刪掉後又貼一次），就不算停用了。
  const retired = rows.filter((row) => Number(row["state"]) !== CompanyInfoState.ACTIVE && !usableKeys.has(textOf(row, "content_hash")));
  const retiredContent = retired.map((row) => textOf(row, "content_hash")).filter((key) => key.length >= MIN_MATCHED_KEY_CHARS);
  const retiredExcerpts = new Set(
    retired.map((row) => companyInfoContentKey(textOf(row, "source_excerpt"))).filter((key) => key.length >= MIN_MATCHED_KEY_CHARS),
  );
  const mentionsRetired = (turn: SpokenTurn): boolean => {
    if (turn.companyInfoIds.some((id) => !usableIds.has(id))) return true;
    const key = companyInfoContentKey(turn.text);
    if (retiredContent.some((content) => key.includes(content))) return true;
    return retiredExcerpts.has(companyInfoContentKey([...turn.text.trim()].slice(0, MAX_COMPANY_INFO_EXCERPT_CHARS).join("")));
  };
  return turns
    .filter((turn, index) => index === turns.length - 1 || !mentionsRetired(turn))
    .map((turn) => ({ role: turn.role, text: turn.text, ...(turn.fromFile === true ? { fromFile: true } : {}) }));
}
