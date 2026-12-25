// 「復原」只收回剛剛那次建立（票 #374、#375）。帳號檢查在 WorkspaceDO；呼叫端要包在同一個交易裡。
import { ContactState } from "../../contract/gen/ts/missy/v2/contact_pb.js";
import { isImportedNote, type NoteRow } from "./dealNotes";
import { ApiError } from "./errors";
import type { SqlExecutor } from "./migrations";

/**
 * 重放鍵由伺服器組（含 `/`，客戶端的 id 撞不到），回應遺失後重送拿得回同一份結果。
 * [remove] 只在第一次呼叫：檢查能不能收、刪掉、回結果。
 */
export function undoOnce(sql: SqlExecutor, key: string, operation: string, remove: () => string): string {
  const done = sql.exec("SELECT receipt_json FROM receipt WHERE client_mutation_id = ?", key).toArray()[0] as
    | Record<string, unknown>
    | undefined;
  if (done !== undefined) return String(done["receipt_json"]);
  const result = remove();
  sql.exec("INSERT INTO receipt (client_mutation_id, operation, receipt_json) VALUES (?, ?, ?)", key, operation, result);
  return result;
}

/** 底下有沒有東西：商機、聯絡人、草稿、事實任一個。 */
export function brandInUse(sql: SqlExecutor, brandId: string): boolean {
  return (
    sql
      .exec(
        `SELECT 1 FROM deal WHERE brand_id = ?1
         UNION ALL SELECT 1 FROM draft WHERE brand_id = ?1
         UNION ALL SELECT 1 FROM brand_fact WHERE brand_id = ?1
         UNION ALL SELECT 1 FROM contact_brand cb JOIN contact c ON c.contact_id = cb.contact_id
                   WHERE cb.brand_id = ?1 AND c.state = ?2
         LIMIT 1`,
        brandId,
        ContactState.ACTIVE,
      )
      .toArray().length > 0
  );
}

/**
 * 底下有沒有東西：草稿、事實、待辦、更新建議、往來紀錄、預期成交日、推進清單任一個（改名與改階段會推版本，另外擋）。
 * 紀錄看 notes_revision：寫過又刪掉也算用過。
 * 復原收掉的待辦與匯入往來（建一次、收一次＝版號走兩步）不算；[exceptTodoId] 是這一次正要收掉的那一件。
 */
export function dealInUse(sql: SqlExecutor, dealId: string, exceptTodoId = ""): boolean {
  return (
    sql
      .exec(
        `SELECT 1 FROM draft WHERE deal_id = ?1
         UNION ALL SELECT 1 FROM brand_fact WHERE deal_id = ?1
         UNION ALL SELECT 1 FROM todo WHERE deal_id = ?1 AND todo_id <> ?2
                   AND NOT EXISTS (SELECT 1 FROM receipt WHERE client_mutation_id = 'undo-create/' || todo.todo_id)
         UNION ALL SELECT 1 FROM deal_update_suggestion WHERE deal_id = ?1
         UNION ALL SELECT 1 FROM deal WHERE deal_id = ?1
           AND (notes_revision > 2 * (SELECT COUNT(*) FROM receipt
                  WHERE operation = 'deal_note_undo_create' AND json_extract(receipt_json, '$.dealId') = ?1) OR EXISTS (SELECT 1 FROM deal_expected_close WHERE deal_id = ?1 AND (date IS NOT NULL OR previous_json IS NOT NULL))
             OR EXISTS (SELECT 1 FROM deal_progress_state WHERE deal_id = ?1))
         LIMIT 1`,
        dealId,
        exceptTodoId,
      )
      .toArray().length > 0
  );
}

/** 票 #443：只收匯入的、建好之後沒人改過的那一筆。 */
export function checkNoteUndo(note: NoteRow | null): NoteRow {
  if (note === null) throw ApiError.notFound("找不到這筆紀錄");
  if (!isImportedNote(note.noteId) || note.revision !== 1) throw ApiError.conflict("這筆紀錄已經改過，不能復原");
  return note;
}
