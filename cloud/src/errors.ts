import { create, toJson } from "@bufbuild/protobuf";

import { MutationInProgressResponseSchema, MutationInProgressSchema } from "../../contract/gen/ts/missy/v2/http_pb.js";

/**
 * API 錯誤碼是契約的一部分（手機只認這些英文字串，不讀訊息文字）。
 * 狀態碼在此固定，路由層不得各自決定，否則同一種失敗會出現兩種 HTTP 語義。
 */
export type ErrorCode =
  | "unauthorized"
  | "forbidden"
  | "workspace_mismatch"
  | "bad_request"
  | "not_found"
  | "conflict"
  | "expired"
  | "mutation_in_progress"
  | "quota_exceeded"
  | "unsupported_action"
  | "upstream_unavailable"
  /** 讀檔供應商這陣子讀不了（票 #527）：不是沒送到，手機留著檔案讓他晚點再試。 */
  | "reader_unavailable"
  | "internal";

export type ErrorClass = "auth" | "validation" | "not_found" | "conflict" | "expired" | "progress" | "quota" | "unsupported" | "upstream" | "internal";

export interface QuotaDetails {
  readonly kind: "audio_minutes" | "llm_tokens";
  readonly limit: number;
  readonly used: number;
  readonly resetsAt: string;
}

export class ApiError extends Error {
  readonly code: ErrorCode;
  readonly status: number;
  readonly errorClass: ErrorClass;
  readonly details: QuotaDetails | null;
  /**
   * 同一個動作還在處理（`mutation_in_progress`）：多久之後再送同一個 id 才看得結果。
   * 手機據此排自動重試，不是當成被拒絕。
   */
  readonly retryAfterMs: number | null;

  constructor(
    code: ErrorCode,
    message: string,
    options: { status?: number; details?: QuotaDetails; retryAfterMs?: number } = {},
  ) {
    super(message);
    this.name = "ApiError";
    this.code = code;
    this.status = options.status ?? STATUS_BY_CODE[code];
    this.errorClass = CLASS_BY_CODE[code];
    this.details = options.details ?? null;
    this.retryAfterMs = options.retryAfterMs ?? null;
  }

  static unauthorized(reason: string): ApiError {
    return new ApiError("unauthorized", reason);
  }

  /** 憑證是好的（例如 Google 驗簽通過），但這個帳號沒有使用授權。 */
  static forbidden(reason: string): ApiError {
    return new ApiError("forbidden", reason);
  }

  /** mutation.workspace_id 與 token 不符：跨租戶寫入嘗試，一律拒絕且不透露對方狀態。 */
  static workspaceMismatch(): ApiError {
    return new ApiError("workspace_mismatch", "workspace_id 與登入憑證不符");
  }

  static badRequest(reason: string): ApiError {
    return new ApiError("bad_request", reason);
  }

  static notFound(reason: string): ApiError {
    return new ApiError("not_found", reason);
  }

  static conflict(reason: string): ApiError {
    return new ApiError("conflict", reason);
  }

  /** 同一個 client_mutation_id 的建議已過期清除；不重算、不扣額度，請用新編號重新送出。 */
  static expired(reason = "這筆更新建議已過期，請重新送出"): ApiError {
    return new ApiError("expired", reason);
  }

  /**
   * 同一個 `client_mutation_id` 已經有一筆在處理：第二筆什麼都不做（票 #164）。
   * 409 而不是 200：這次沒有結果可回，但也不是被拒絕；手機看到這個碼就排自動重試，
   * 用同一個 id 再送，等第一筆寫完就拿得到同一張回執。
   */
  static inProgress(retryAfterMs: number): ApiError {
    return new ApiError("mutation_in_progress", "這個動作還在處理，請稍後再送", {
      retryAfterMs: Math.max(1, Math.trunc(retryAfterMs)),
    });
  }

  static unsupported(reason: string): ApiError {
    return new ApiError("unsupported_action", reason);
  }

  static quota(details: QuotaDetails): ApiError {
    return new ApiError("quota_exceeded", "今日額度已用完", { details });
  }
}

const STATUS_BY_CODE: Record<ErrorCode, number> = {
  unauthorized: 401,
  forbidden: 403,
  workspace_mismatch: 403,
  bad_request: 400,
  not_found: 404,
  conflict: 409,
  expired: 410,
  mutation_in_progress: 409,
  quota_exceeded: 429,
  unsupported_action: 422,
  upstream_unavailable: 502,
  reader_unavailable: 503,
  internal: 500,
};

const CLASS_BY_CODE: Record<ErrorCode, ErrorClass> = {
  unauthorized: "auth",
  forbidden: "auth",
  workspace_mismatch: "auth",
  bad_request: "validation",
  not_found: "not_found",
  conflict: "conflict",
  expired: "expired",
  mutation_in_progress: "progress",
  quota_exceeded: "quota",
  unsupported_action: "unsupported",
  upstream_unavailable: "upstream",
  reader_unavailable: "upstream",
  internal: "internal",
};

export interface ApiErrorBody {
  readonly error: {
    readonly code: ErrorCode;
    readonly message: string;
    readonly details?: QuotaDetails;
    /** 只有 `mutation_in_progress` 會帶：多久之後可以重送同一個 id。 */
    readonly retryAfterMs?: number;
  };
}

/** 409 的本文由契約產生（contract/proto/missy/v2/http.proto）：欄位名只有那一份。 */
function inProgressBody(error: ApiError): unknown {
  return toJson(
    MutationInProgressResponseSchema,
    create(MutationInProgressResponseSchema, {
      error: create(MutationInProgressSchema, {
        code: error.code,
        message: error.message,
        retryAfterMs: error.retryAfterMs ?? 1,
      }),
    }),
  );
}

const ERROR_CODES: readonly ErrorCode[] = [
  "unauthorized",
  "forbidden",
  "workspace_mismatch",
  "bad_request",
  "not_found",
  "conflict",
  "expired",
  "mutation_in_progress",
  "quota_exceeded",
  "unsupported_action",
  "upstream_unavailable",
  "reader_unavailable",
  "internal",
];

function isErrorCode(value: unknown): value is ErrorCode {
  return typeof value === "string" && (ERROR_CODES as readonly string[]).includes(value);
}

function isQuotaDetails(value: unknown): value is QuotaDetails {
  if (typeof value !== "object" || value === null) return false;
  const record = value as Record<string, unknown>;
  return (
    (record["kind"] === "audio_minutes" || record["kind"] === "llm_tokens") &&
    typeof record["limit"] === "number" &&
    typeof record["used"] === "number" &&
    typeof record["resetsAt"] === "string"
  );
}

/**
 * Durable Object RPC 會保留錯誤的自訂欄位但換掉原型；不轉回來的話，
 * 路由會把「找不到這份草稿」當成 500，手機就分不出是可重試還是真的壞了。
 */
export function toApiError(error: unknown): ApiError {
  if (error instanceof ApiError) return error;
  // 手機送來壞掉的 JSON 或契約認不得的列舉值，是客戶端問題（400），不是伺服器壞了。
  if (error instanceof SyntaxError) return ApiError.badRequest("請求本文不是合法 JSON");
  if (error instanceof Error && error.message.startsWith("cannot decode message")) {
    return ApiError.badRequest("請求內容不符合契約");
  }
  if (typeof error !== "object" || error === null) return new ApiError("internal", "伺服器內部錯誤");
  const record = error as Record<string, unknown>;
  const code = record["code"];
  if (record["name"] !== "ApiError" || !isErrorCode(code)) return new ApiError("internal", "伺服器內部錯誤");
  const message = typeof record["message"] === "string" ? record["message"] : "請求失敗";
  const status = typeof record["status"] === "number" ? record["status"] : undefined;
  const details = isQuotaDetails(record["details"]) ? record["details"] : undefined;
  const retryAfterMs = typeof record["retryAfterMs"] === "number" ? record["retryAfterMs"] : undefined;
  return new ApiError(code, message, {
    ...(status === undefined ? {} : { status }),
    ...(details === undefined ? {} : { details }),
    ...(retryAfterMs === undefined ? {} : { retryAfterMs }),
  });
}

export function errorBody(error: ApiError): unknown {
  // 「還在處理」的信封住契約裡（handover 的 409 是新的線路格式，不是舊的錯誤信封）。
  if (error.code === "mutation_in_progress") return inProgressBody(error);
  const body: ApiErrorBody = {
    error: {
      code: error.code,
      message: error.message,
      ...(error.details ? { details: error.details } : {}),
      ...(error.retryAfterMs === null ? {} : { retryAfterMs: error.retryAfterMs }),
    },
  };
  return body;
}
