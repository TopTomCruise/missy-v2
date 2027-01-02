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
  | "todo_ask_list"
  | "deal_note_create"
  | "deal_note_edit"
  | "deal_note_delete"
  | "deal_note_undo_create"
  | "deal_update_create"
  | "deal_update_list"
  | "deal_update_apply"
  | "draft_assign"
  | "draft_auto_undo"
  | "draft_todo_assign"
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
  | "term_judge"
  | "profile_get"
  | "profile_update"
  | "profile_audio"
  | "chat_voice"
  | "company_info_list"
  | "company_info_search"
  | "company_info_batch"
  | "company_info_update"
  | "company_info_undo"
  | "company_info_library"
  | "company_info_state"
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
  | "unmatched"
  | "first_run"
  | "onboarding_demo";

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
  writeLog(event);
}

export function logRequest(event: LogEvent): void {
  writeLog(event);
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
  writeLog(event);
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
  writeLog(event);
}

/** 半夜整理「今天先追」的結果（票 #431）：只有固定代碼與計數。 */
export interface MorningBriefEvent {
  readonly evt: "morning_brief";
  readonly workspaceId: WorkspaceId;
  readonly outcome: "stored" | "no_candidates" | "quota" | "model_failed" | "error";
  readonly tokens: number | null;
}

export function logMorningBrief(event: MorningBriefEvent): void {
  writeLog(event);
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
  writeLog(event);
}

/** 一直讀不到、超過讀信範圍而放棄的信（票 #602）：只記封數。 */
export function logMailGiveUp(event: {
  readonly evt: "mail_give_up";
  readonly workspaceId: WorkspaceId;
  readonly inbox: number;
  readonly sent: number;
}): void {
  writeLog(event);
}

/** 記錄失敗（例如序列化或輸出被攔截）不能影響原本功能；這裡吞掉錯誤、不等待。 */
function writeLog(event: object): void {
  try {
    console.log(JSON.stringify(event));
  } catch {
    // 量測不是業務路徑：寫不出來就算了。
  }
}

/** 模型呼叫的用途（固定代碼，不是 prompt 或內容）。 */
export type ModelCallPurpose =
  | "chat"
  | "draft"
  | "rewrite"
  | "todo_reply"
  | "deal_update"
  | "brand_import"
  | "import_opportunities"
  | "meeting_prep"
  | "term_judge"
  | "morning_brief"
  | "mail_judge"
  | "mail_follow_up"
  | "profile_audio"
  | "call_judgement"
  | "event_judgement"
  | "web_read"
  | "file_read"
  | "todo_ask_judge"
  | "draft_names"
  | "onboarding_demo";

/** 一次嘗試的結束原因；供應商沒回報的結束原因（finishReason）另外是 null。 */
export type ModelCallEndReason =
  | "ok"
  | "timeout"
  | "aborted"
  | "interrupted"
  | "network"
  | "stream_error"
  | "truncated"
  | "http_error"
  | "busy"
  | "exhausted"
  | "redirect"
  | "input_rejected"
  | "model_config"
  | "empty_content"
  | "invalid_json"
  | "no_ack"
  | "unusable";

/** 供應商回報的 finish_reason，只留白名單；沒回報＝null（未知），不填 0 或空字串。 */
export type ModelCallFinishReason = "stop" | "length" | "tool_calls" | "content_filter" | "function_call" | "other" | null;

/**
 * 一次模型呼叫嘗試（票 #511）：只記用途、模型、時間與用量數字。
 * 逐字稿、prompt、回覆內容、姓名、品牌、Email、電話與金鑰在型別上就沒有欄位可放。
 * 供應商沒回報的用量一律 null（未知），不填 0。
 */
export interface ModelCallEvent {
  readonly evt: "model_call";
  readonly traceId: TraceId;
  readonly workspaceId: WorkspaceId | null;
  readonly purpose: ModelCallPurpose;
  readonly model: string;
  readonly attempt: number;
  readonly firstTokenMs: number | null;
  readonly durationMs: number;
  readonly inputTokens: number | null;
  readonly outputTokens: number | null;
  readonly totalTokens: number | null;
  readonly reusedTokens: number | null;
  readonly thinkingTokens: number | null;
  readonly endReason: ModelCallEndReason;
  readonly finishReason: ModelCallFinishReason;
}

export function logModelCall(event: ModelCallEvent): void {
  writeLog(event);
}

/** 聊天：使用者送出到第一個看得到的字（完整回應送出的時間）與整次耗時。 */
export interface ChatTimingEvent {
  readonly evt: "chat_timing";
  readonly traceId: TraceId;
  readonly workspaceId: WorkspaceId;
  readonly outcome: "ok" | "failed";
  readonly userSendToFirstVisibleMs: number | null;
  readonly totalMs: number;
}

export function logChatTiming(event: ChatTimingEvent): void {
  writeLog(event);
}

/** 會後整理：音傳完到草稿好的各段耗時；只有毫秒數字與結果代碼，沒有逐字稿或草稿內容。 */
export interface MeetingTimingEvent {
  readonly evt: "meeting_timing";
  readonly traceId: TraceId;
  readonly workspaceId: WorkspaceId;
  readonly outcome: "ok" | "failed";
  readonly draftAttempt: number;
  readonly audioUploadedToTranscribedMs: number | null;
  readonly transcribedToDraftStartMs: number | null;
  readonly draftModelMs: number | null;
  readonly draftWriteMs: number | null;
  readonly audioUploadedToDraftReadyMs: number | null;
}

export function logMeetingTiming(event: MeetingTimingEvent): void {
  writeLog(event);
}
