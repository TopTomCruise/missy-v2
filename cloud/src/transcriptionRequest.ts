import { RememberedTermsSchema, type RememberedTerms } from "../../contract/gen/ts/missy/v2/terminology_pb.js";
import { MAX_LINE_NAME_CHARS, MAX_LINE_NAME_HEADER_BYTES, type AsyncDraftContext } from "./asyncTranscriptionRules";
import type { DraftSourceKind } from "./draftProtocol";
import { base64UrlDecode } from "./auth";
import { decodeJson, parseJson } from "./body";
import { ApiError } from "./errors";
import { BrandId, DealId, RecordingId, brandIdFor } from "./ids";

/** 標頭值（base64url 後）上限 8 KB；手機超過時自己從最近記住的詞開始截，完整清單留在手機。 */
const MAX_REMEMBERED_TERMS_HEADER_BYTES = 8 * 1024;
/** 單一詞的長度上限；數量不另設限，總量只受 8 KB 標頭限制。 */
const MAX_TERM_LENGTH = 40;

/**
 * 「記住的詞」只存在手機，隨每次分段上傳放在 `x-remembered-terms` 標頭（base64url(JSON)）。
 * 這裡只取出正確的寫法當 Soniox 提示；不寫入任何儲存，也不放進日誌或回應。
 */
export function termHintsFromHeader(raw: string | undefined): string[] {
  if (raw === undefined || raw.length === 0) return [];
  if (new TextEncoder().encode(raw).byteLength > MAX_REMEMBERED_TERMS_HEADER_BYTES) {
    throw ApiError.badRequest(`x-remembered-terms 超過 ${MAX_REMEMBERED_TERMS_HEADER_BYTES / 1024} KB；手機請從最近記住的詞開始取`);
  }
  const bytes = base64UrlDecode(raw);
  if (bytes === null) throw ApiError.badRequest("x-remembered-terms 必須是 base64url(JSON)");
  const parsed = parseJson(new TextDecoder().decode(bytes), "x-remembered-terms 不是合法 JSON");
  const request: RememberedTerms = decodeJson(RememberedTermsSchema, parsed, { message: "x-remembered-terms 內容不符合契約" });
  const hints: string[] = [];
  for (const term of request.terms) {
    const original = term.original.trim();
    const replacement = term.replacement.trim();
    if ([...original].length === 0 || [...original].length > MAX_TERM_LENGTH) {
      throw ApiError.badRequest(`原本聽到的詞長度必須是 1–${MAX_TERM_LENGTH} 字`);
    }
    if ([...replacement].length === 0 || [...replacement].length > MAX_TERM_LENGTH) {
      throw ApiError.badRequest(`正確的詞長度必須是 1–${MAX_TERM_LENGTH} 字`);
    }
    hints.push(replacement);
  }
  return hints;
}

/** 票 #541：整理 LINE 名稱（去頭尾空白、壓縮空白、禁控制字元、上限 64 字）。 */
export function cleanCounterpartLineName(raw: string | undefined): string | undefined {
  if (raw === undefined) return undefined;
  const cleaned = [...raw.replace(/[\u0000-\u001f\u007f-\u009f]/g, " ").replace(/\s+/g, " ").trim()]
    .slice(0, MAX_LINE_NAME_CHARS)
    .join("");
  return cleaned.length === 0 ? undefined : cleaned;
}

/** 票 #541：`x-line-name` 只在 line_call 讀取（base64url UTF-8）；錯誤訊息永不回顯原值。 */
export function lineNameFromHeader(raw: string | undefined, source: DraftSourceKind): string | undefined {
  if (source !== "line_call" || raw === undefined || raw.length === 0) return undefined;
  if (new TextEncoder().encode(raw).byteLength > MAX_LINE_NAME_HEADER_BYTES) {
    throw ApiError.badRequest("x-line-name 長度超過上限");
  }
  const bytes = base64UrlDecode(raw);
  if (bytes === null) throw ApiError.badRequest("x-line-name 必須是 base64url");
  return cleanCounterpartLineName(new TextDecoder().decode(bytes));
}

/** 票 #486：上傳時一併帶上會議整理上下文；舊客戶端沒帶就用安全預設，不猜客戶資料。 */
export function asyncDraftContextFromHeaders(
  headers: { header(name: string): string | undefined },
  recordingId: string,
  index: number,
  endMs: number,
  nowMs: number,
): AsyncDraftContext {
  const intHeaderOr = (name: string, fallback: number): number => {
    const raw = headers.header(name);
    if (raw === undefined || raw.length === 0) return fallback;
    const value = Number.parseInt(raw, 10);
    if (!Number.isFinite(value) || value < 0) throw ApiError.badRequest(`${name} 格式不正確`);
    return value;
  };
  const startedRaw = headers.header("x-recording-started-at");
  let startedAt: Date;
  if (startedRaw === undefined || startedRaw.length === 0) startedAt = new Date(nowMs);
  else {
    const startedMs = Number.parseInt(startedRaw, 10);
    if (!Number.isFinite(startedMs) || startedMs <= 0) throw ApiError.badRequest("x-recording-started-at 格式不正確");
    startedAt = new Date(startedMs);
  }
  const timezoneRaw = headers.header("x-timezone");
  const timezone = timezoneRaw === undefined || timezoneRaw.length === 0 ? "Asia/Taipei" : timezoneRaw;
  if (timezone.length > 64) throw ApiError.badRequest("x-timezone 格式不正確");
  const brandRaw = headers.header("x-brand-id");
  const recording = RecordingId.parse(recordingId);
  if (!recording) throw ApiError.badRequest("recording_id 格式不正確");
  const brandId = brandRaw === undefined || brandRaw.length === 0 ? brandIdFor(recording) : BrandId.parse(brandRaw);
  if (!brandId) throw ApiError.badRequest("x-brand-id 格式不正確");
  const dealRaw = headers.header("x-deal-id");
  const dealId = dealRaw === undefined || dealRaw.length === 0 ? "" : dealRaw;
  if (dealId.length > 0 && DealId.parse(dealId) === null) throw ApiError.badRequest("x-deal-id 格式不正確");
  const sourceRaw = headers.header("x-recording-source");
  const source =
    sourceRaw === "phone_call" || sourceRaw === "line_call" || sourceRaw === "imported_audio" || sourceRaw === "meeting"
      ? sourceRaw
      : "meeting";
  const durationMs = intHeaderOr("x-duration-ms", endMs);
  const segmentCount = intHeaderOr("x-segment-count", 0);
  const counterpartLineName = lineNameFromHeader(headers.header("x-line-name"), source);
  return {
    brandId,
    dealId,
    startedAt: startedAt.toISOString(),
    timezone,
    durationMs,
    segmentCount,
    source,
    ...(counterpartLineName === undefined ? {} : { counterpartLineName }),
  };
}
