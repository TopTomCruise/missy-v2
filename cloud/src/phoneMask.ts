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
 * 票 #530：網址只給模型認「是哪一個」，抓取用原網址，多遮不會讓使用者少看到東西。
 * 整段解到沒有編碼、拿掉數字之間的所有符號後，出現台灣手機或市話的形狀就算有號碼。
 */
const ENCODED = /%[0-9a-f]{2}/i;
const ENCODED_RUN = /(?:%[0-9a-f]{2})+/gi;
const MAX_DECODE_PASSES = 10;
/** 解出來的換行與控制字元當空白。 */
const UNSEEN = /[\s\p{C}]/gu;
const BETWEEN_DIGITS = /(?<=\d)[^\p{L}\p{N}]+(?=\d)/gu;
const PHONE_DIGITS = /09\d{8}|0[2-8]\d{7,8}|8860?[2-9]\d{7,8}/;

export function urlHasPhone(url: string): boolean {
  let text = url;
  for (let pass = 0; pass < MAX_DECODE_PASSES && ENCODED.test(text); pass += 1) {
    text = text.replace(ENCODED_RUN, (run) =>
      new TextDecoder().decode(Uint8Array.from(run.slice(1).split("%"), (hex) => Number.parseInt(hex, 16))),
    );
  }
  // 包太多層解不完：當作有。
  if (ENCODED.test(text)) return true;
  const plain = text.normalize("NFKC");
  return maskPhones(plain) !== plain || PHONE_DIGITS.test(plain.replace(BETWEEN_DIGITS, ""));
}

/** 空白與中文標點隔開的一段；網址和帶編碼的字都整個落在一段裡（引號、角括號可能就是號碼的分隔，不切）。 */
const RUN = /[^\s，。！？、；：「」『』（）《》【】]+/g;
/** 這一段是網址的寫法（含相對路徑、查詢字串、帶編碼的字）。一般文字不在此列。 */
const URL_LIKE = /%[0-9a-f]{2}|:\/\/|^\/|[?&][^=]*=|tel:|(?:[a-z0-9-]+\.)+[a-z]{2,}/i;
/** 前後黏著的中文、引號、括號、句點不是網址；緊跟在「/」「=」後面的中文是（「&name=王先生」）。 */
const AROUND = /^([\p{Script=Han}"'<([{]*)(.*?)((?<![/=]\p{Script=Han}*)[\p{Script=Han}"'>.,;:!?)\]}]*)$/su;
const URL_START = /(?:https?:\/\/)?(?:[a-z0-9-]+\.)+[a-z]{2,}(?::\d+)?(?:\/|(?=[?#]))|https?:\/\//i;
const HIDDEN = /〔電話網址(\d+)〕/g;

/**
 * 有號碼的網址換成代號（主機名稱沒有號碼就留著，讓模型認得是哪一站），之後換得回原網址。
 * 同樣的字照同樣順序送進來，代號就一樣。
 */
export function urlPhoneHider() {
  /** url＝他打的那一整個網址；tail＝代號背後那一截原文。 */
  const hidden: { url: string; tail: string }[] = [];
  const codeFor = (url: string, tail: string): string => {
    const at = hidden.findIndex((entry) => entry.url === url);
    return `〔電話網址${(at === -1 ? hidden.push({ url, tail }) - 1 : at) + 1}〕`;
  };
  return {
    hide: (text: string): string =>
      text.replace(RUN, (run) => {
        const [, before = "", url = "", after = ""] = AROUND.exec(run) ?? [];
        if (!URL_LIKE.test(url) || !urlHasPhone(url)) return run;
        const start = URL_START.exec(url);
        const origin = start === null ? "" : url.slice(0, start.index + start[0].length);
        const kept = urlHasPhone(origin) ? "" : origin;
        return `${before}${kept}${codeFor(url.slice(start?.index ?? 0), url.slice(kept.length))}${after}`;
      }),
    /** 模型回的網址帶代號時，是他打的哪一個。 */
    urlOf: (words: string): string | null => {
      const [match] = words.matchAll(HIDDEN);
      return match === undefined ? null : (hidden[Number(match[1]) - 1]?.url ?? null);
    },
    restore: (words: string): string => words.replace(HIDDEN, (whole, at: string) => hidden[Number(at) - 1]?.tail ?? whole),
  };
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
