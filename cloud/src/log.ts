import type { ErrorClass } from "./errors";
import type { TraceId, WorkspaceId } from "./ids";

/**
 * 結構化日誌只接受這組欄位，沒有 `details?: unknown` 這種逃生門。
 * 因此「逐字稿、信件正文、token、聯絡人個資」在型別上就進不來：
 * 多傳一個 key 會讓 `tsc` 直接紅燈（見 test/types.test.ts）。
 * 需要除錯的新欄位，必須先在這裡加一個明確的窄型別（例如額度數字），
 * 不能改成自由字串。
 */
export type RouteName =
  | "health"
  | "google_session"
  | "dev_session"
  | "terms_list"
  | "terms_upsert"
  | "terms_forget"
  | "segment_put"
  | "transcription_get"
  | "draft_create"
  | "draft_get"
  | "letter_edit"
  | "letter_attachment_edit"
  | "letter_rewrite"
  | "pending_answer"
  | "todo_action"
  | "suggestion_decision";

export interface LogEvent {
  readonly evt: "request";
  readonly traceId: TraceId;
  readonly workspaceId: WorkspaceId | null;
  readonly route: RouteName;
  readonly method: string;
  readonly path: string;
  readonly status: number;
  readonly latencyMs: number;
  readonly errorClass: ErrorClass | "none";
  /** 只放配額用的計數，不是內容。 */
  readonly audioMs: number | null;
  readonly tokens: number | null;
}

export function logRequest(event: LogEvent): void {
  console.log(JSON.stringify(event));
}

/**
 * 上游刪除失敗的專用事件。逐字稿與音訊取回後必須刪掉才符合「上游不留」，
 * 刪不掉不能只吞掉錯誤：這裡留下資源種類、次數與狀態碼，但不含任何內容或金鑰。
 */
export interface UpstreamCleanupEvent {
  readonly evt: "upstream_cleanup";
  readonly traceId: TraceId;
  readonly workspaceId: WorkspaceId;
  readonly upstream: "soniox";
  readonly resource: "transcription" | "file";
  readonly status: number | null;
  readonly attempts: number;
  readonly errorClass: "delete_failed";
}

export function logUpstreamCleanup(event: UpstreamCleanupEvent): void {
  console.log(JSON.stringify(event));
}
