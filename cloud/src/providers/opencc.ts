import { Converter } from "opencc-js/cn2t";

/**
 * Soniox 的中文固定回簡體；手機顯示與來源摘錄都要台灣正體。
 *
 * 只做 cn→tw 的字形轉換（不是 twp），逐字稿是原話，不能替換詞彙；
 * 一次轉一整行，讓「頭髮／發票」「然後」「裡面」這類一對多的字有上下文可判。
 */
const convert = Converter({ from: "cn", to: "tw" });

/** OpenCC 的 tw 採字典正字；業務日常寫的是另一個字，含原本就寫「台」的輸入也不該被改掉。 */
const EVERYDAY: readonly (readonly [string, string])[] = [
  ["臺", "台"],
  ["瞭解", "了解"],
  ["賬", "帳"],
];

export function toTaiwanTraditional(text: string): string {
  if (text.length === 0) return text;
  return EVERYDAY.reduce((result, [dictionary, everyday]) => result.replaceAll(dictionary, everyday), convert(text));
}
