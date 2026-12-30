import { DealUpdateStatus } from "../../contract/gen/ts/missy/v2/deal_update_pb.js";
import { DeletePrivateDraftSchema, DraftDeletionScope } from "../../contract/gen/ts/missy/v2/draft_request_pb.js";
import { BrandFactState, PendingStatus } from "../../contract/gen/ts/missy/v2/pending_pb.js";
import { TodoState } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import { checkBody, parseObject, readText, type CheckedBody } from "./body";
import { parseStoredApplyOutcomes } from "./dealUpdateApply";
import type { DealUpdatePlanItem } from "./dealUpdateProtocol";
import { forgetDraftQuotes } from "./dealExpectedClose";
import { forgetDraftProgress } from "./dealProgress";
import { forgetDraftStage } from "./dealStageAuto";
import { forgetBrandBrief } from "./morningBrief";
import { detachDraftFromCareItems } from "./careItemSql";
import { ApiError } from "./errors";
import { isSafeIdPart } from "./ids";
import type { SqlExecutor } from "./migrations";

/**
 * 通話標成私人時（票 #415），帶 `draft_id` 欄位的每一張表刪或留。
 * 新表沒在這裡做決定，`private-deletion.test.ts` 會紅。
 */
export const DRAFT_ID_TABLES: Readonly<Record<string, "delete" | "keep">> = {
  draft: "delete", // 這場本身
  summary: "delete", // 整理出的結論
  summary_point: "delete", // 重點與原話摘錄
  pending: "delete", // 待查題目
  todo: "delete", // 待辦（含已完成、改過的）；更新狀況另外新增的先搬走，見下面
  letter: "delete", // 信稿（寄出紀錄不在雲端，收不回）
  evidence: "delete", // MEDDIC 依據
  brand_fact: "delete", // 案情（含人確認、改過的）：出處就是這一場
  brand_fact_contribution: "delete", // 票 #539：這場會議對客戶在意的事的出處；卡片若還有別場出處會先留下
  draft_close_estimate: "delete", // 這場估的成交日與那句話
  draft_progress_candidate: "delete", // 這場建議勾的推進項目與那句話（你按過寫進清單的值照留）
  draft_stage_candidate: "delete", // 這場講到的階段與那句話
  draft_stage_decision: "delete", // 使用者對這場階段的決定
  draft_progress_decision: "delete", // 使用者對這場推進項目的決定
  draft_auto_brand: "delete", // 票 #510：這場自動新建品牌的事實紀錄
  draft_auto_deal: "delete", // 票 #510：這場自動新建商機的事實紀錄
  draft_similar_candidate: "delete", // 票 #510：這場名稱相近的既有品牌／商機候選
  draft_suggested_counterpart: "delete", // 票 #541：這場模型聽出的對方聯絡人建議（不含電話或 LINE 名稱）
  deal_stage_change: "keep", // 階段紀錄只增不改；自動改的那一列復原時刪，私人刪除只清原句與出處
  transcription_job: "delete", // 票 #486：非同步轉錄工作列記了 draft_id，草稿刪除時一起清
};

type Row = Record<string, string | number | null>;

export type DeletionScope = "private_call" | "draft_only";

/**
 * 兩條刪除路由專用的原始 JSON scope 驗證：在 ProtoJSON 把不認得的列舉字串丟成 UNSPECIFIED 前先看原始值。
 * 只接受省略（僅舊路由）或契約上的名稱，數字／未知字串／錯配一律 400；不含其他路由的解析政策。
 */
export async function checkedDeletionBody(
  req: { text(): Promise<string> },
  draftOnlyRoute: boolean,
): Promise<CheckedBody<typeof DeletePrivateDraftSchema>> {
  const text = await readText(req);
  const body = parseObject(text);
  if (Object.prototype.hasOwnProperty.call(body, "scope")) {
    const scope = body["scope"];
    const expected = draftOnlyRoute ? "DRAFT_DELETION_SCOPE_DRAFT_ONLY" : "DRAFT_DELETION_SCOPE_UNSPECIFIED";
    if (typeof scope !== "string" || scope !== expected) throw ApiError.badRequest("刪除範圍 scope 與路由不符或不認得");
  } else if (draftOnlyRoute) {
    throw ApiError.badRequest("草稿刪除必須指定 DRAFT_ONLY scope");
  }
  return checkBody(DeletePrivateDraftSchema, text);
}

/** 每條刪除路由只接受自己的 scope：舊路由省略 scope，新草稿路由必須帶 DRAFT_ONLY；未知或錯配一律 400。 */
export function deletionScopeForRoute(draftOnlyRoute: boolean, scope: DraftDeletionScope): DeletionScope {
  if (draftOnlyRoute) {
    if (scope !== DraftDeletionScope.DRAFT_ONLY) throw ApiError.badRequest("草稿刪除路由的 scope 必須是 DRAFT_ONLY");
    return "draft_only";
  }
  if (scope !== DraftDeletionScope.UNSPECIFIED) throw ApiError.badRequest("私人刪除路由的 scope 必須省略或 UNSPECIFIED");
  return "private_call";
}

function rows(sql: SqlExecutor, query: string, ...bindings: (string | number | null)[]): Row[] {
  return sql.exec(query, ...bindings).toArray() as Row[];
}

/**
 * 刪掉這場錄音的草稿與從它整理出的內容。呼叫端包在單一交易裡。
 * 品牌、商機、手動加的東西、別場的內容都不動；
 * #484 的 draft_only 另外保留已處理待辦（非 SUGGESTED）與已確認案情，只刪未確認內容。
 */
function deleteRecordingDraft(sql: SqlExecutor, recordingId: string, scope: DeletionScope): void {
  // 處理中或做完的「整理這場」記號一起拿掉：晚回來的結果寫不進去，重送也拿不到舊內容。
  sql.exec("DELETE FROM mutation_claim WHERE claim_key = ?", `recording:${recordingId}`);
  // 票 #486：私人通話的暫存逐字稿與進行中的非同步轉錄也一起清掉。
  sql.exec("DELETE FROM pending_transcript WHERE recording_id = ?", recordingId);
  sql.exec("DELETE FROM async_transcription_job WHERE recording_id = ?", recordingId);
  // 票 #541：私人刪除必須立刻清掉排隊中暫存的 LINE 名稱，避免草稿還沒產出就提早返回而永久殘留。
  sql.exec("UPDATE transcription_job SET draft_context_json = NULL WHERE recording_id = ?", recordingId);
  const draft = rows(sql, "SELECT draft_id, brand_id, deal_id, created_at FROM draft WHERE recording_id = ?", recordingId)[0];
  if (draft === undefined) return;
  const draftId = String(draft["draft_id"]);
  const brandId = String(draft["brand_id"]);
  const draftOnly = scope === "draft_only";

  // 更新狀況新增的待辦只是掛在最新草稿下，內容是業務自己打的：脫鉤保留。
  // #484 又多了：已按加入／稍後／完成／移除的待辦都是業務處理過的，也要脫鉤保留（仍留 deal_id 給商機頁）。
  const generatedPrefix = `todo_${draftId.slice("draft_".length)}_`;
  const keptTodoIds = new Set<string>();
  for (const row of rows(sql, "SELECT todo_id, state FROM todo WHERE draft_id = ?", draftId)) {
    const todoId = String(row["todo_id"]);
    const generated = todoId.startsWith(generatedPrefix) && /^\d+$/.test(todoId.slice(generatedPrefix.length));
    const keep = !generated || (draftOnly && Number(row["state"]) !== TodoState.SUGGESTED);
    if (!keep) continue;
    keptTodoIds.add(todoId);
    sql.exec("UPDATE todo SET draft_id = '' WHERE todo_id = ?", todoId);
  }

  // 票 #539：刪掉這場的出處；若某張卡片還有別場出處撐著就留下並重算出處與文字。
  const keptFactIds = detachDraftFromCareItems(sql, draftId);
  // #484：已確認案情是業務確認過的商機資料，留下並脫鉤；只清掉指回已刪草稿、待查與逐字稿出處的欄位。
  if (draftOnly) {
    for (const row of rows(sql, "SELECT brand_fact_id, state FROM brand_fact WHERE draft_id = ?", draftId)) {
      const factId = String(row["brand_fact_id"]);
      if (keptFactIds.has(factId)) continue;
      const raw = row["state"];
      const state = raw === null || raw === undefined ? BrandFactState.CONFIRMED : Number(raw);
      if (state !== BrandFactState.CONFIRMED && state !== BrandFactState.UNSPECIFIED) continue;
      keptFactIds.add(factId);
      sql.exec("UPDATE brand_fact SET draft_id = '', pending_id = NULL, source_json = NULL WHERE brand_fact_id = ?", factId);
    }
  }

  const column = (table: string, name: string): string[] =>
    rows(sql, `SELECT ${name} AS id FROM ${table} WHERE draft_id = ?`, draftId).map((row) => String(row["id"]));
  const letterIds = column("letter", "letter_id");
  const todoIds = column("todo", "todo_id").filter((id) => !keptTodoIds.has(id));
  const factIds = column("brand_fact", "brand_fact_id").filter((id) => !keptFactIds.has(id));
  const pendingIds = column("pending", "pending_id");
  const deletedIds = new Set([draftId, ...letterIds, ...todoIds, ...factIds, ...pendingIds, ...column("evidence", "evidence_id")]);
  const dealIds = new Set(
    [
      draft["deal_id"],
      ...rows(sql, "SELECT deal_id FROM todo WHERE draft_id = ?", draftId).map((row) => row["deal_id"]),
      ...rows(sql, "SELECT deal_id FROM brand_fact WHERE draft_id = ?", draftId).map((row) => row["deal_id"]),
    ].filter((id): id is string => typeof id === "string" && id.length > 0),
  );

  // 「別再問」的題目字樣是模型從這場取的；別場也按過同一題就留著。
  sql.exec(
    `DELETE FROM suppression WHERE brand_id = ?1 AND question_key IN (
       SELECT question_key FROM pending WHERE draft_id = ?2 AND status = ?3
     ) AND question_key NOT IN (
       SELECT p.question_key FROM pending p JOIN draft d ON d.draft_id = p.draft_id
        WHERE d.brand_id = ?1 AND p.draft_id <> ?2 AND p.status = ?3
     )`,
    brandId,
    draftId,
    PendingStatus.NEVER_ASK_AGAIN,
  );
  for (const todoId of todoIds) sql.exec("DELETE FROM suppression WHERE question_key = ?", `projection:todo:${todoId}`);
  for (const letterId of letterIds) sql.exec("DELETE FROM suggestion WHERE letter_id = ?", letterId);

  // 你採用過的成交日留著、原句清掉；要在刪估計之前做，才知道哪一案的版本要前進。
  const assignedDealId = typeof draft["deal_id"] === "string" ? draft["deal_id"] : null;
  forgetDraftQuotes(sql, draftId, assignedDealId);
  forgetDraftProgress(sql, draftId, assignedDealId); // 回執裡的建議要在下面整張刪回執之前拿掉
  forgetDraftStage(sql, draftId, assignedDealId);

  for (const [table, decision] of Object.entries(DRAFT_ID_TABLES)) {
    if (decision === "delete") sql.exec(`DELETE FROM ${table} WHERE draft_id = ?`, draftId);
  }
  for (const factId of factIds) {
    sql.exec("DELETE FROM brand_fact_contribution WHERE brand_fact_id = ?", factId);
  }

  pruneDealUpdates(sql, deletedIds);
  forgetBrandBrief(sql, brandId, String(draft["created_at"])); // 「今天先追」的理由可能寫到這場的事

  const mentionsDeleted = (json: string): boolean => [...deletedIds].some((id) => json.includes(JSON.stringify(id)));
  // 回執與處理記號裡存的整包回應也是副本；純回執沒有內容，不用動。
  for (const row of rows(
    sql,
    `SELECT client_mutation_id, receipt_json FROM receipt
      WHERE operation IN ('brand_fact_action', 'deal_update_apply', 'draft_auto_undo', 'draft_todo_assign')`,
  )) {
    if (mentionsDeleted(String(row["receipt_json"]))) {
      sql.exec("DELETE FROM receipt WHERE client_mutation_id = ?", row["client_mutation_id"] as string);
    }
  }
  for (const row of rows(sql, "SELECT claim_key, result_json FROM mutation_claim WHERE result_json IS NOT NULL")) {
    if (mentionsDeleted(String(row["result_json"]))) {
      sql.exec("DELETE FROM mutation_claim WHERE claim_key = ?", row["claim_key"] as string);
    }
  }
  // 模型還在跑、手上拿著刪掉內容的請求（更新狀況、改寫、待辦回覆）：拿掉記號，結果就寫不進去。
  for (const entityId of [...dealIds, ...letterIds, ...todoIds]) {
    sql.exec("DELETE FROM mutation_claim WHERE entity_id = ? AND result_json IS NULL", entityId);
  }
}

/** 更新建議裡指到刪掉內容的項目拿掉；套用結果的序號跟著重排。 */
function pruneDealUpdates(sql: SqlExecutor, deletedIds: ReadonlySet<string>): void {
  for (const row of rows(sql, "SELECT suggestion_id, status, items_json, apply_result_json FROM deal_update_suggestion")) {
    const items = JSON.parse(String(row["items_json"])) as DealUpdatePlanItem[];
    const kept = items.map((item, index) => ({ item, index })).filter(({ item }) => !deletedIds.has(targetOf(item)));
    if (kept.length === items.length) continue;
    const stored = parseStoredApplyOutcomes(row["apply_result_json"] === null ? null : String(row["apply_result_json"]));
    const outcomes =
      stored === null
        ? null
        : kept.flatMap(({ index }, next) => {
            const outcome = stored.find((candidate) => candidate.index === index);
            return outcome === undefined ? [] : [{ ...outcome, index: next }];
          });
    const status = Number(row["status"]);
    sql.exec(
      "UPDATE deal_update_suggestion SET items_json = ?, apply_result_json = ?, status = ? WHERE suggestion_id = ?",
      JSON.stringify(kept.map(({ item }) => item)),
      outcomes === null ? null : JSON.stringify(outcomes),
      kept.length === 0 && status === DealUpdateStatus.PENDING ? DealUpdateStatus.NO_SUGGESTION : status,
      row["suggestion_id"] as string,
    );
  }
}

/** 這一項改的是哪一筆既有資料；新增類與改品牌名沒有會被刪掉的目標。 */
function targetOf(item: DealUpdatePlanItem): string {
  switch (item.kind) {
    case "replace_fact":
      return item.factId;
    case "close_todo":
    case "update_todo":
      return item.todoId;
    case "answer_pending":
      return item.pendingId;
    case "revise_letter":
      return item.letterId;
    case "add_fact":
    case "add_todo":
    case "rename_brand":
    // 依據是業務在「更新狀況」打的字，不是錄音整理出的。
    case "set_expected_close":
    case "set_progress":
      return "";
  }
}

// ------------------------------------------------------------------ 刪除記號（不含任何內容）

/**
 * 做一次刪除。呼叫端包在單一交易裡。
 * 編號已經做過、或在送達前就被撤銷的，什麼都不動。
 */
export function applyPrivateDeletion(
  sql: SqlExecutor,
  recordingId: string,
  mutation: { entityId: string; clientMutationId: string },
  scope: DeletionScope = "private_call",
): void {
  if (mutation.entityId !== recordingId) throw ApiError.badRequest("mutation.entity_id 必須等於 recording_id");
  if (!knowsRecording(sql, recordingId)) throw ApiError.notFound("找不到這場錄音");
  if (rows(sql, "SELECT 1 FROM private_deletion WHERE deletion_id = ?", mutation.clientMutationId).length > 0) return;
  sql.exec(
    "INSERT INTO private_deletion (deletion_id, recording_id, deleted_at) VALUES (?, ?, ?)",
    mutation.clientMutationId,
    recordingId,
    new Date().toISOString(),
  );
  deleteRecordingDraft(sql, recordingId, scope);
}

/**
 * 整理前：手機按「其實是工作」時只撤銷帶上來的那一次（那次刪除還沒送到也先記下來，晚到時不執行），
 * 之後仍有沒撤銷的刪除就擋。
 */
export function admitRecording(sql: SqlExecutor, recordingId: string, revokeDeletionId: string): void {
  if (revokeDeletionId !== "") {
    if (!isSafeIdPart(revokeDeletionId)) throw ApiError.badRequest("revoke_private_deletion_id 格式不正確");
    sql.exec(
      `INSERT INTO private_deletion (deletion_id, recording_id, revoked_at) VALUES (?, ?, ?)
       ON CONFLICT (deletion_id) DO UPDATE SET revoked_at = excluded.revoked_at
        WHERE private_deletion.recording_id = excluded.recording_id`,
      revokeDeletionId,
      recordingId,
      new Date().toISOString(),
    );
  }
  rejectIfPrivatelyDeleted(sql, recordingId);
}

/** 這場錄音還有沒撤銷的刪除：任何整理結果都不准寫回去。 */
export function isPrivatelyDeleted(sql: SqlExecutor, recordingId: string): boolean {
  return (
    rows(
      sql,
      "SELECT 1 FROM private_deletion WHERE recording_id = ? AND deleted_at IS NOT NULL AND revoked_at IS NULL LIMIT 1",
      recordingId,
    ).length > 0
  );
}

export function rejectIfPrivatelyDeleted(sql: SqlExecutor, recordingId: string): void {
  if (isPrivatelyDeleted(sql, recordingId)) throw ApiError.conflict("這場通話已標成私人，不再整理");
}

/** 這個帳號看過這場錄音沒有；沒看過（例如別人的）一律 404。 */
function knowsRecording(sql: SqlExecutor, recordingId: string): boolean {
  return (
    rows(
      sql,
      `SELECT 1 FROM draft WHERE recording_id = ?1
       UNION ALL SELECT 1 FROM segment WHERE recording_id = ?1
       UNION ALL SELECT 1 FROM transcription_job WHERE recording_id = ?1
       UNION ALL SELECT 1 FROM private_deletion WHERE recording_id = ?1
       UNION ALL SELECT 1 FROM mutation_claim WHERE claim_key = 'recording:' || ?1
       LIMIT 1`,
      recordingId,
    ).length > 0
  );
}
