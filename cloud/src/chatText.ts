/** 對話裡比對使用者打過的字用的正規化：忽略空白、全半形與大小寫、台／臺。 */

/** `at[i]` 是摺疊後第 i 個單位在原文的第幾個字，對到了才切得回使用者原本打的那一段。 */
export function fold(text: string): { readonly folded: string; readonly chars: readonly string[]; readonly at: readonly number[] } {
  const chars = [...text];
  const at: number[] = [];
  let folded = "";
  chars.forEach((char, index) => {
    const unit = char.normalize("NFKC").toLowerCase().replaceAll("臺", "台").replace(/\s/g, "");
    folded += unit;
    for (let i = 0; i < unit.length; i++) at.push(index);
  });
  return { folded, chars, at };
}

/** 再拿掉標點和符號。 */
export const bare = (text: string): string => fold(text).folded.replace(/[\p{P}\p{S}]/gu, "");
