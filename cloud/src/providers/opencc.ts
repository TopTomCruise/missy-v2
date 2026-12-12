import { Converter } from "opencc-js/cn2t";

/**
 * Soniox 的中文固定回簡體；手機顯示與來源摘錄都要台灣正體。
 *
 * 只做 cn→tw 的字形轉換（不是 twp），逐字稿是原話，不能替換詞彙；
 * 一次轉一整行，讓「頭髮／發票」「然後」「裡面」這類一對多的字有上下文可判。
 */
const convert = Converter({ from: "cn", to: "tw" });

export function toTaiwanTraditional(text: string): string {
  return text.length === 0 ? text : convert(text);
}
