import type { CallJudgementOutcome } from "./callJudgement";
import type { ErrorClass } from "./errors";
import type { TraceId, WorkspaceId } from "./ids";
import type { DraftRun } from "./providers/llm";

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
  | "gmail_status"
  | "gmail_connect"
  | "gmail_disconnect"
  | "gmail_expiry_ack"
  | "mails_waiting"
  | "mail_circle"
  | "mail_doorbell"
  | "mail_pending_action"
  | "dev_session"
  | "logout_all"
  | "push_device_register"
  | "push_device_revoke"
  | "segment_put"
  | "segment_skip"
  | "call_judgement"
  | "calendar_event_judgements"
  | "transcription_get"
  | "transcription_pull"
  | "transcription_confirm"
  | "draft_create"
  | "draft_get"
  | "private_deletion"
  | "draft_deletion"
  | "deal_create"
  | "deal_list"
  | "deal_list_all"
  | "deal_get"
  | "deal_rename"
  | "deal_stage"
  | "deal_close_set"
  | "deal_close_undo"
  | "deal_close_decide"
  | "deal_progress_set"
  | "deal_progress_dismiss"
  | "deal_progress_decide"
  | "deal_note_create"
  | "deal_note_edit"
  | "deal_note_delete"
  | "deal_note_undo_create"
  | "deal_update_create"
  | "deal_update_list"
  | "deal_update_apply"
  | "draft_assign"
  | "draft_auto_undo"
  | "brief_get"
  | "brief_action"
  | "watches_list"
  | "watch_create"
  | "watch_update"
  | "watch_stop"
  | "watch_resume"
  | "watch_undo_create"
  | "watch_trigger_meeting"
  | "meeting_prep"
  | "chat_turn"
  | "brand_list"
  | "brand_create"
  | "brand_undo_create"
  | "brand_import_analyze"
  | "import_opportunities_generate"
  | "import_opportunities_list"
  | "import_opportunity_action"
  | "deal_undo_create"
  | "todo_create"
  | "todo_undo_create"
  | "contact_list"
  | "contact_create"
  | "contact_edit"
  | "contact_delete"
  | "brand_rename"
  | "brand_note"
  | "draft_brand_assign"
  | "letter_edit"
  | "letter_attachment_edit"
  | "letter_rewrite"
  | "pending_answer"
  | "todo_action"
  | "fact_action"
  | "suggestion_decision"
  | "unmatched";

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
  /** 通話判斷的結果類別（沒有呼叫／失敗時不記）；不含機率、理由或音檔。 */
  readonly judgement?: CallJudgementOutcome;
  /** 行程判斷只記筆數與結果類別；不含標題、例子、來源行程或其他內容。 */
  readonly eventJudgements?: EventJudgementLog;
}

export interface EventJudgementLog {
  readonly events: number;
  readonly business: number;
  readonly notBusiness: number;
  readonly uncertain: number;
}

/**
 * 一次草稿生成（票 #401）：耗時、上游呼叫次數、第幾次勝出、token 數與失敗代碼。
 * 只有數字與固定代碼，沒有逐字稿、草稿、品牌、檔名或核對碼。
 */
export interface DraftLogEvent extends DraftRun {
  readonly evt: "draft";
  readonly traceId: TraceId;
  readonly workspaceId: WorkspaceId;
  readonly durationMs: number;
}

export function logDraft(event: DraftLogEvent): void {
  console.log(JSON.stringify(event));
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

/**
 * 待刪資源超過 24 小時仍刪不掉。只留資源種類與次數，沒有 id、詞彙或逐字稿；
 * 由 WorkspaceDO 的 alarm 在第一次跨過 24 小時時記一次，避免每次重試都洗版。
 */
export interface UpstreamCleanupStuckEvent {
  readonly evt: "upstream_cleanup_stuck";
  readonly traceId: TraceId;
  readonly workspaceId: WorkspaceId;
  readonly upstream: "soniox";
  readonly resource: "transcription" | "file";
  readonly attempts: number;
  readonly errorClass: "delete_stuck";
}

export function logUpstreamCleanupStuck(event: UpstreamCleanupStuckEvent): void {
  console.log(JSON.stringify(event));
}

/** 半夜整理「今天先追」的結果（票 #431）：只有固定代碼與計數。 */
export interface MorningBriefEvent {
  readonly evt: "morning_brief";
  readonly workspaceId: WorkspaceId;
  readonly outcome: "stored" | "no_candidates" | "quota" | "model_failed" | "error";
  readonly tokens: number | null;
}

export function logMorningBrief(event: MorningBriefEvent): void {
  console.log(JSON.stringify(event));
}

/** 背景讀信（票 #433）：只記代碼與封數，寄件人、主旨、內容在型別上就進不來。 */
export interface MailReadEvent {
  readonly evt: "mail_read";
  readonly workspaceId: WorkspaceId;
  readonly outcome: "read" | "unavailable" | "model_unavailable" | "timeout" | "page_token_expired" | "disconnected" | "error";
  readonly listed: number;
  readonly read: number;
}

export function logMailRead(event: MailReadEvent): void {
  console.log(JSON.stringify(event));
}
