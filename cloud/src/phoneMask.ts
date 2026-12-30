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

/**
 * 票 #530：網址常把字寫成百分比編碼（「%200912…」），直接遮認不出號碼。
 * 解到沒有編碼為止（重複編碼也算）；不成 UTF-8 的位元組變「�」，英數照樣現形。
 */
const ENCODED_RUN = /(?:%[0-9a-f]{2})+/gi;
const ENCODED = /%[0-9a-f]{2}/i;
const MAX_DECODE_PASSES = 8;
/** 解出來的換行與控制字元當空白。 */
const UNSEEN = /[\s\p{C}]/gu;

function decodePercent(text: string): string {
  let current = text;
  for (let pass = 0; pass < MAX_DECODE_PASSES && ENCODED.test(current); pass += 1) {
    current = current.replace(ENCODED_RUN, (run) =>
      new TextDecoder().decode(Uint8Array.from(run.slice(1).split("%"), (hex) => Number.parseInt(hex, 16))).replace(UNSEEN, " "),
    );
  }
  // 包太多層、解不完的那幾段整段拿掉，不讓號碼藏著送出去。
  return current.split(/(\s+)/).map((part) => (ENCODED.test(part) ? "" : part)).join("");
}

/**
 * 連結整條解得開才回解碼後的字；解不開（不是 UTF-8、落單的 %、包太多層）回 null，呼叫端不給模型看。
 */
export function decodedLink(value: string): string | null {
  let current = value;
  try {
    for (let pass = 0; pass < MAX_DECODE_PASSES; pass += 1) {
      current = decodeURIComponent(current);
      if (!ENCODED.test(current)) return current.replace(UNSEEN, " ");
    }
  } catch {
    return null;
  }
  return null;
}

/** 路徑、查詢字串或完整網址的那一段。只有這種地方的「+」是空白；「3000+4500」是相加。 */
const URL_RUN = /\S+/g;
const LOOKS_LIKE_URL = /^\/|[?=&]|:\/\//;

/** 「+886…」是國碼，原樣就認得，不換掉。 */
const plusAsSpace = (line: string): string => line.replace(URL_RUN, (run) => (LOOKS_LIKE_URL.test(run) ? run.replace(/\+(?!886)/g, " ") : run));

/** 解碼後再遮：解開才看得到號碼的那一行，給遮過的解碼字；沒有的一個字都不動（「折扣%50」不會被解壞）。 */
export function maskDecodedPhones(text: string, code: (number: string) => string = () => MASKED_PHONE): string {
  return text
    .split("\n")
    .map((line) => {
      const plain = decodePercent(plusAsSpace(line));
      const masked = maskPhones(plain, code);
      return masked === plain ? maskPhones(line, code) : masked;
    })
    .join("\n");
}

/**
 * 使用者打的話與歷史：明文號碼手機送出前已經遮了（票 #374），這裡只處理帶編碼或「+」的那幾段。
 * 解出的空白寫回「%20」，網址仍是一整段。
 */
export const maskHiddenPhones = (text: string): string =>
  text.replace(/\S+/g, (run) => {
    if (!ENCODED.test(run) && !run.includes("+")) return run;
    const masked = maskDecodedPhones(run);
    return masked === run ? run : masked.replaceAll(" ", "%20");
  });
