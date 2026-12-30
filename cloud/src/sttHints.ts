/**
 * 票 #577 第 1 點：語音辨識前把本帳號已有的品牌與聯絡人「名字」併入提示詞（context.terms）。
 * 名單超過上限時，「記住的詞」最優先，其次依最近往來排序。
 * 這裡只接受名字字串：不碰 email、title、電話、LINE，也不寫資料庫或日誌。
 */
import { UNNAMED_BRAND_DISPLAY_NAME } from "./brands";
import { lastContacts } from "./chatDirectory";
import type { SqlExecutor } from "./migrations";
import { maybeText, num } from "./rows";

/** Soniox context 提示上限與單一詞長度上限（與 `providers/stt.ts` 共用同一來源）。 */
export const MAX_STT_CONTEXT_TERMS = 200;
export const MAX_STT_TERM_LENGTH = 40;

export interface SttNamedEntity {
  readonly name: string;
  readonly kind: "brand" | "contact";
  readonly lastContact: string;
  readonly updatedAt: string;
}

const CONTROL_CHARS = /[\u0000-\u001f\u007f-\u009f]/;
const EMAIL_SUBSTRING = /[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/;
const PHONE_ONLY = /^\+?[\d\s\-()]{7,24}$/;

/** 只保留乾淨、短、看起來不是個資（Email／電話／控制字元）的名字。 */
export function isSafeSttHint(raw: string): boolean {
  const term = raw.trim();
  if (term.length === 0 || term.length > MAX_STT_TERM_LENGTH) return false;
  if (term === UNNAMED_BRAND_DISPLAY_NAME) return false;
  if (CONTROL_CHARS.test(term)) return false;
  if (EMAIL_SUBSTRING.test(term)) return false;
  if (PHONE_ONLY.test(term) && term.replace(/\D/g, "").length >= 7) return false;
  return true;
}

/** 依最近往來日（新到舊，沒紀錄排最後）、品牌優先於同日聯絡人、更新時間排序並去重。 */
export function rankSttNameHints(entities: readonly SttNamedEntity[]): string[] {
  const ordered = entities
    .map((entity, index) => ({ entity, index, term: entity.name.trim() }))
    .filter((entry) => isSafeSttHint(entry.term))
    .sort((left, right) => {
      if (left.entity.lastContact !== right.entity.lastContact) {
        if (left.entity.lastContact === "") return 1;
        if (right.entity.lastContact === "") return -1;
        return left.entity.lastContact > right.entity.lastContact ? -1 : 1;
      }
      if (left.entity.kind !== right.entity.kind) {
        return left.entity.kind === "brand" ? -1 : 1;
      }
      if (left.entity.updatedAt !== right.entity.updatedAt) {
        if (left.entity.updatedAt === "") return 1;
        if (right.entity.updatedAt === "") return -1;
        return left.entity.updatedAt > right.entity.updatedAt ? -1 : 1;
      }
      return left.index - right.index;
    });
  const seen = new Set<string>();
  const out: string[] = [];
  for (const entry of ordered) {
    if (seen.has(entry.term)) continue;
    seen.add(entry.term);
    out.push(entry.term);
  }
  return out;
}

/** 合併「記住的詞」與帳號名字提示：記住的詞放最前面，去重並限制在 `limit` 內。 */
export function mergeSttHints(
  rememberedTerms: readonly string[],
  accountNameHints: readonly string[],
  limit = MAX_STT_CONTEXT_TERMS,
): string[] {
  const seen = new Set<string>();
  const out: string[] = [];
  const push = (raw: string): void => {
    const term = raw.trim();
    if (!isSafeSttHint(term) || seen.has(term)) return;
    seen.add(term);
    out.push(term);
  };
  for (const term of rememberedTerms) {
    if (out.length >= limit) return out;
    push(term);
  }
  for (const name of accountNameHints) {
    if (out.length >= limit) return out;
    push(name);
  }
  return out;
}

/**
 * 從這個帳號的 SQLite 只讀出品牌顯示名稱與活躍聯絡人姓名（刻意不 SELECT email／title），
 * 並以 `lastContacts`（與品牌清單／對話同一個來源）決定最近往來順序。
 */
export function loadSttNameHints(
  sql: SqlExecutor,
  visibleBrandRows: readonly unknown[],
  contactActiveState: number,
  nowMs: number,
): string[] {
  const last = lastContacts(sql, nowMs);
  const entities: SttNamedEntity[] = [];
  for (const row of visibleBrandRows) {
    const brandId = maybeText(row, "brand_id") ?? "";
    const displayName = maybeText(row, "display_name") ?? "";
    if (displayName.length === 0) continue;
    entities.push({
      name: displayName,
      kind: "brand",
      lastContact: last.get(brandId) ?? "",
      updatedAt: maybeText(row, "updated_at") ?? "",
    });
  }
  const contactBrands = new Map<string, string[]>();
  for (const row of sql.exec("SELECT contact_id, brand_id FROM contact_brand").toArray()) {
    const contactId = maybeText(row, "contact_id") ?? "";
    const brandId = maybeText(row, "brand_id") ?? "";
    if (contactId.length === 0 || brandId.length === 0) continue;
    const list = contactBrands.get(contactId);
    if (list === undefined) contactBrands.set(contactId, [brandId]);
    else list.push(brandId);
  }
  const contacts = sql
    .exec(
      "SELECT contact_id, name, updated_at, state FROM contact WHERE state = ? ORDER BY updated_at DESC, rowid DESC",
      contactActiveState,
    )
    .toArray();
  for (const row of contacts) {
    if (num(row, "state") !== contactActiveState) continue;
    const contactId = maybeText(row, "contact_id") ?? "";
    const name = maybeText(row, "name") ?? "";
    if (name.length === 0) continue;
    let latest = "";
    for (const brandId of contactBrands.get(contactId) ?? []) {
      const day = last.get(brandId) ?? "";
      if (day > latest) latest = day;
    }
    entities.push({
      name,
      kind: "contact",
      lastContact: latest,
      updatedAt: maybeText(row, "updated_at") ?? "",
    });
  }
  return rankSttNameHints(entities);
}
