/**
 * 票 #419：「電話不送給模型」。查到的字（待辦、商機名稱）可能含號碼，給模型前換掉。
 * 樣式與手機的 `PhoneMask.NUMBER` 相同；金額、日期、年份區間不換。
 */

const GAP = "[ \\-]{0,3}";
const EXTENSION = "(?:[ ]{0,2}(?:分機|轉接|轉|[Ee][Xx][Tt]\\.?|#)[ ]{0,2}\\d{1,6})?";

const NUMBER = new RegExp(
  [
    `(?<!\\d)(?:(?:\\+|00)886|886(?=[ \\-]))${GAP}(?:\\(0\\)|0)?${GAP}[2-9](?:${GAP}\\d){7,8}(?!\\d)${EXTENSION}`,
    `(?<!\\d)09(?:${GAP}\\d){8}(?!\\d)${EXTENSION}`,
    `(?<!\\d)\\(?0[2-8]\\)?(?:${GAP}\\d){7,8}(?!\\d)${EXTENSION}`,
    `(?<=(?:電話|市話|手機|號碼)[是:]{0,2}[ ]{0,3})[2-8](?:${GAP}\\d){6,7}(?!\\d)${EXTENSION}`,
    `(?<![\\d\\-])(?<!\\d{4} )[2-8]\\d{3} \\d{4}(?![\\d\\-])(?![ ]\\d{4})(?![./,]\\d{3}(?!\\d))${EXTENSION}`,
    `(?<![\\d\\-])(?!(?<=\\d[.,])\\d{3}-)[2-8]\\d{2,3}-\\d{4}(?![\\d\\-])(?![./,]\\d{3}(?!\\d))${EXTENSION}`,
  ].join("|"),
  "g",
);

const YEARS = /^(?:19|20)\d\d[ -](?:19|20)\d\d$/;
const MONEY_BEFORE = /(?:\$|NT|預算|金額|價格?)[ ]{0,2}$/;
const MONEY_AFTER = /^[ ]{0,2}(?:元|萬|千|塊|%)/;

/** 全形數字、括號和各種橫線轉半形（一個字換一個字，位置不變）；清單同手機的 `PhoneMask.halfWidth`。 */
const halfWidth = (text: string): string =>
  text
    .replace(/[\uFF01-\uFF5E]/g, (char) => String.fromCharCode(char.charCodeAt(0) - 0xfee0))
    .replaceAll("\u3000", " ")
    .replace(/[\u2010-\u2015\u2212]/g, "-");

/** 沒編號的代號只出自查詢結果；手機換不回來，回話裡要換掉。 */
export const MASKED_PHONE = "〔電話〕";

/** [code] 決定號碼換成什麼；要換得回來的呼叫端自己記號碼。 */
export function maskPhones(text: string, code: (number: string) => string = () => MASKED_PHONE): string {
  const plain = halfWidth(text);
  let out = "";
  let done = 0;
  for (const match of plain.matchAll(NUMBER)) {
    const value = match[0];
    const end = match.index + value.length;
    const written = /^[0(+]|^886/.test(value);
    if (!written && (YEARS.test(value) || MONEY_BEFORE.test(plain.slice(0, match.index)) || MONEY_AFTER.test(plain.slice(end)))) continue;
    out += `${text.slice(done, match.index)}${code(text.slice(match.index, end))}`;
    done = end;
  }
  return out + text.slice(done);
}
