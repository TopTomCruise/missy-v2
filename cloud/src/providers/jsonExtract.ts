/**
 * Command Code 不帶 `response_format` 時，模型可能在 JSON 物件外多包 ``` 或前後說明文字；
 * 只在直接 `JSON.parse` 失敗時抽出唯一的合法 JSON 物件，核對碼與形狀檢查由呼叫端照舊執行。
 * 由呼叫端傳入 `parse`，讓 `JSON.parse` 仍只留在原本的邊界檔（parseRules）。
 */
export function extractWrappedJsonObject(text: string, parse: (raw: string) => unknown): unknown {
  const direct = parse(text);
  if (direct !== undefined) return direct;
  const fenced = fencedBlock(text);
  if (fenced !== null) {
    const parsed = parse(fenced);
    if (parsed !== undefined) return parsed;
  }
  return singleBalancedJsonObject(text, parse);
}

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function fencedBlock(text: string): string | null {
  const open = text.match(/```(?:json)?[ \t]*\r?\n/i);
  if (open === null || open.index === undefined) return null;
  const start = open.index + open[0].length;
  const close = text.lastIndexOf("```");
  if (close < start) return null;
  return text.slice(start, close).trim();
}

function singleBalancedJsonObject(text: string, parse: (raw: string) => unknown): unknown {
  let found: unknown = undefined;
  let count = 0;
  let i = 0;
  while (i < text.length) {
    const start = text.indexOf("{", i);
    if (start < 0) break;
    const end = balancedObjectEnd(text, start);
    if (end < 0) {
      i = start + 1;
      continue;
    }
    const parsed = parse(text.slice(start, end + 1));
    if (isPlainObject(parsed)) {
      count += 1;
      if (count > 1) return undefined;
      found = parsed;
      i = end + 1;
    } else {
      i = start + 1;
    }
  }
  return count === 1 ? found : undefined;
}

function balancedObjectEnd(text: string, start: number): number {
  let depth = 0;
  let inString = false;
  let escaped = false;
  for (let i = start; i < text.length; i += 1) {
    const ch = text[i];
    if (inString) {
      if (escaped) escaped = false;
      else if (ch === "\\") escaped = true;
      else if (ch === '"') inString = false;
      continue;
    }
    if (ch === '"') inString = true;
    else if (ch === "{") depth += 1;
    else if (ch === "}") {
      depth -= 1;
      if (depth === 0) return i;
    }
  }
  return -1;
}
