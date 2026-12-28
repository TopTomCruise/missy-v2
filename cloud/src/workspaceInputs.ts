import { ContactState } from "../../contract/gen/ts/missy/v2/contact_pb.js";
import {
  MAX_CONTACT_BRANDS,
  MAX_CONTACT_NAME_CHARS,
  MAX_CONTACT_TITLE_CHARS,
  type ContactInputProblem,
} from "./contacts";
import { MAX_BRAND_DISPLAY_NAME_CHARS, normalizeBrandDisplayName, type BrandAssignmentProblem } from "./brands";
import { MAX_DEAL_SHORT_NAME_CHARS, normalizeDealShortName, type AssignmentProblem } from "./deals";
import { ApiError } from "./errors";

export function contactStateFromDb(value: number): ContactState {
  switch (value) {
    case ContactState.ACTIVE:
      return ContactState.ACTIVE;
    case ContactState.DELETED:
      return ContactState.DELETED;
    default:
      throw new Error(`SQLite contact.state 不是契約列舉：${value}`);
  }
}

const CONTACT_INPUT_REASON: Record<ContactInputProblem, string> = {
  name_or_email_required: "姓名或 Email 至少填一項",
  name_too_long: `姓名最多 ${MAX_CONTACT_NAME_CHARS} 字`,
  name_control_chars: "姓名不可含換行或其他控制字元",
  title_too_long: `職稱最多 ${MAX_CONTACT_TITLE_CHARS} 字`,
  title_control_chars: "職稱不可含換行或其他控制字元",
  email_invalid: "Email 格式不正確",
  brand_count: `品牌需 1–${MAX_CONTACT_BRANDS} 個`,
};

export function contactInputErrorReason(problem: ContactInputProblem): string {
  return CONTACT_INPUT_REASON[problem];
}

/** 品牌顯示名稱不合法就 400；是哪一種問題由 brands.ts 的純函式決定，這裡只轉成 HTTP 錯誤。 */
const BRAND_NAME_REASON: Record<Exclude<BrandAssignmentProblem, "unknown_brand">, string> = {
  empty: "品牌名稱不可空白",
  too_long: `品牌名稱最多 ${MAX_BRAND_DISPLAY_NAME_CHARS} 字`,
  control_chars: "品牌名稱不可含換行或其他控制字元",
};

export function brandNameErrorReason(problem: Exclude<BrandAssignmentProblem, "unknown_brand">): string {
  return BRAND_NAME_REASON[problem];
}

export function brandDisplayName(raw: string): string {
  const name = normalizeBrandDisplayName(raw);
  if (!name.ok) throw ApiError.badRequest(BRAND_NAME_REASON[name.problem]);
  return name.value;
}

/** 短名稱不合法就 400；是哪一種問題由 deals.ts 的純函式決定，這裡只轉成 HTTP 錯誤。 */
const SHORT_NAME_REASON: Record<Exclude<AssignmentProblem, "unknown_deal" | "other_brand" | "new_deal_brand_mismatch">, string> = {
  empty: "商機的短名稱不可空白",
  too_long: `商機的短名稱最多 ${MAX_DEAL_SHORT_NAME_CHARS} 字`,
  control_chars: "商機的短名稱不可含換行或其他控制字元",
};

export function shortNameErrorReason(problem: Exclude<AssignmentProblem, "unknown_deal" | "other_brand" | "new_deal_brand_mismatch">): string {
  return SHORT_NAME_REASON[problem];
}

export function dealShortName(raw: string): string {
  const name = normalizeDealShortName(raw);
  if (!name.ok) throw ApiError.badRequest(SHORT_NAME_REASON[name.problem]);
  return name.value;
}
