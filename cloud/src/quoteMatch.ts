// 原句比對：「那句話真的在原文」的唯一一份規則（「更新狀況」與會後草稿共用）。

interface QuoteMatchIndex {
  readonly normalized: string;
  readonly starts: readonly number[];
  readonly ends: readonly number[];
}

const QUOTE_PUNCTUATION_EQUIVALENTS: Readonly<Record<string, string>> = {
  "。": ".",
  "、": ",",
};

function normalizeQuoteCharacter(character: string): string {
  return [...character.normalize("NFKC")]
    .map((part) => QUOTE_PUNCTUATION_EQUIVALENTS[part] ?? part)
    .join("");
}

/** 原句比對用的正規化：連續空白與換行壓成一格，並記住每個字元對回輸入的範圍。 */
function normalizeForQuoteMatch(source: string): QuoteMatchIndex {
  let normalized = "";
  const starts: number[] = [];
  const ends: number[] = [];
  let pendingSpaceStart: number | null = null;
  let pendingSpaceEnd = 0;
  let offset = 0;
  const append = (text: string, start: number, end: number): void => {
    normalized += text;
    for (let index = 0; index < text.length; index++) {
      starts.push(start);
      ends.push(end);
    }
  };
  for (const character of source) {
    const start = offset;
    offset += character.length;
    if (/\s/u.test(character)) {
      if (pendingSpaceStart === null) pendingSpaceStart = start;
      pendingSpaceEnd = offset;
      continue;
    }
    if (pendingSpaceStart !== null) {
      if (normalized.length > 0) append(" ", pendingSpaceStart, pendingSpaceEnd);
      pendingSpaceStart = null;
    }
    append(normalizeQuoteCharacter(character), start, offset);
  }
  return { normalized, starts, ends };
}

/** 回傳輸入裡對應的原句原文；正規化後找不到就回 null。 */
export function findOriginalQuote(inputText: string, quote: string): string | null {
  const needle = normalizeForQuoteMatch(quote).normalized;
  if (needle.length === 0) return null;
  const haystack = normalizeForQuoteMatch(inputText);
  const at = haystack.normalized.indexOf(needle);
  if (at < 0) return null;
  const start = haystack.starts[at];
  const end = haystack.ends[at + needle.length - 1];
  if (start === undefined || end === undefined) return null;
  return inputText.slice(start, end);
}
