import { DraftSource } from "../../contract/gen/ts/missy/v2/draft_request_pb.js";
import { MAX_REMEMBERED_TERMS_IN_DRAFT, type DraftSourceKind } from "./draftProtocol";

/** 契約的來源 → prompt 名詞（票 #184）。草稿的結構與其他欄位都不看這一欄。 */
const DRAFT_SOURCE_KINDS: Readonly<Record<DraftSource, DraftSourceKind>> = {
  [DraftSource.UNSPECIFIED]: "unspecified",
  [DraftSource.MEETING]: "meeting",
  [DraftSource.PHONE_CALL]: "phone_call",
  [DraftSource.LINE_CALL]: "line_call",
  [DraftSource.IMPORTED_AUDIO]: "imported_audio",
};

/**
 * 列舉在線路上是開放集合，但值只認契約裡的那五個：不認得的數值回 null（路由在查草稿與扣額度之前就 400）。
 * 缺欄位或 0 才是「未指定」，照今天的「會議」措詞。
 */
export function draftSourceKind(source: DraftSource): DraftSourceKind | null {
  return DRAFT_SOURCE_KINDS[source] ?? null;
}

/** 手機帶來的已記住詞只是這次請求的輸入：去掉空白、重複與超長，最多 200 個；不進 DB、不進日誌。 */
export function draftRememberedTerms(raw: readonly string[]): string[] {
  const seen = new Set<string>();
  const terms: string[] = [];
  for (const value of raw) {
    const term = [...value.trim()].slice(0, 80).join("");
    if (term.length === 0 || seen.has(term)) continue;
    seen.add(term);
    terms.push(term);
    if (terms.length >= MAX_REMEMBERED_TERMS_IN_DRAFT) break;
  }
  return terms;
}
