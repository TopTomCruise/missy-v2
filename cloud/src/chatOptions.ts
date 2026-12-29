/**
 * 票 #436：Missy 問選擇題時，問句下面的選項。模型只給代號或按鈕上的字（不可信資料）；
 * 哪些算數、要不要退回讓它先查，都由這裡決定。
 */

/** 一次最多幾個；少於兩個就不是選擇題。 */
export const MAX_CHAT_OPTIONS = 4;
const MIN_CHAT_OPTIONS = 2;
const MAX_LABEL_CHARS = 16;

/** 程式自己問的題目（要記在哪一家、要不要先新增）：選項由程式給。 */
export type ChatAsk =
  | { readonly kind: "brands"; readonly brandIds: readonly string[] }
  | { readonly kind: "yesNo" };

export const YES_NO_LABELS: readonly string[] = ["要", "不用"];

/** 在問「哪一家、哪一個」那種要指到某一筆的問題；「哪一天」「哪一種」不算。 */
const WHICH_RECORD = /哪(?:一)?(?:家|位|筆|件|案|張)|哪(?:一)?個(?:品牌|商機|案|客戶|聯絡人|窗口|待辦|[？?]|$)|哪一個(?:呢)?[？?]/;
/** 寄出、刪除的確認是原畫面那顆鈕的事。 */
const CONFIRMING = /(?:要|確定|確認|是否)[^，。？?]{0,10}(?:寄出|寄給|寄嗎|刪除|刪掉|移除|送出)/;
/** 整顆鈕就是「寄出／刪掉」才算；「寄出報價單」是一件事的內容。 */
const CONFIRM_LABEL = /^(?:確定|確認|立即|直接)?(?:寄出|刪除|刪掉|移除|送出)(?:吧|它|這封|這筆|信)?$/;
/** 引號裡是他自己的字（待辦內容、名稱），不代表這句在確認什麼。 */
const QUOTED = /「[^」]*」/g;

export const isQuestion = (reply: string): boolean => /[？?]/.test(reply);

/** 模型給的一個選項：代號指到某一筆，其他是按鈕上的字。 */
export type RawOption = { readonly code: string } | { readonly label: string };

export interface OptionLookup {
  /** 這次查到或畫面上拿出過的那一筆；不是就 false。 */
  known(code: string): boolean;
  /** 查到的名稱對到哪一個代號（模型把名字寫成按鈕時用）。 */
  codeNamed(name: string): string | null;
}

const RECORD_CODE = /^[btdpx]\d+$/;

/** 去重、去掉指不到任何一筆的代號與太長的字，最多 4 個。 */
export function rawOptions(value: unknown, lookup: OptionLookup): RawOption[] {
  const picked: RawOption[] = [];
  const seen = new Set<string>();
  for (const item of Array.isArray(value) ? value : []) {
    if (typeof item !== "string") continue;
    const word = item.trim();
    const code = RECORD_CODE.test(word) ? word : lookup.codeNamed(word);
    const option: RawOption | null =
      code !== null
        ? lookup.known(code)
          ? { code }
          : null
        : word !== "" && [...word].length <= MAX_LABEL_CHARS && !CONFIRM_LABEL.test(word)
          ? { label: word }
          : null;
    if (option === null) continue;
    const key = "code" in option ? option.code : option.label.replace(/\s/g, "");
    if (seen.has(key)) continue;
    seen.add(key);
    picked.push(option);
  }
  return picked.slice(0, MAX_CHAT_OPTIONS);
}

/** 不到兩個不給。寄出、刪除的確認也不給；每個選項都是某一筆時是在挑哪一筆，不是確認。 */
export function offered<T>(reply: string, options: readonly T[]): readonly T[] {
  if (!isQuestion(reply) || options.length < MIN_CHAT_OPTIONS) return [];
  const picking = options.every((option) => typeof option === "object" && option !== null && "card" in option);
  if (!picking && CONFIRMING.test(reply.replace(QUOTED, "「」"))) return [];
  return options.slice(0, MAX_CHAT_OPTIONS);
}

const LOOK_FIRST =
  "問哪一個之前要先查：呼叫 search_brands、search_deals、search_contacts 或 search_todos 再決定。查到好幾筆就把代號放進 options 讓他挑（不要替他挑）；只查到一筆就不要問，直接用那一筆做完或回答。";
const GIVE_OPTIONS =
  "問哪一個要讓他用按的：options 放查到的那幾筆的代號（商機用 search_deals 的 d 代號、品牌用 b 代號；還沒拿到就先呼叫對應的 search_* 工具）；只查到一筆就不要問，直接用那一筆做完或回答。";
const ONLY_ONE = "只有一筆就不要問：直接用那一筆做完或回答。";

/**
 * 收尾前擋一次（票 #436）：沒有動作、卻在問「哪一家、哪一個」而沒有給查到的那幾筆。
 * 回傳要給模型看的原因；null＝照收。
 */
export function askObjection(args: unknown, lookup: OptionLookup & { looked(): boolean }): string | null {
  if (typeof args !== "object" || args === null) return null;
  const { reply, actions, options } = args as Record<string, unknown>;
  if (typeof reply !== "string" || !isQuestion(reply) || !WHICH_RECORD.test(reply)) return null;
  if (Array.isArray(actions) && actions.length > 0) return null;
  const records = rawOptions(options, lookup).filter((option) => "code" in option);
  if (records.length >= MIN_CHAT_OPTIONS) return null;
  if (records.length === 1) return ONLY_ONE;
  return lookup.looked() ? GIVE_OPTIONS : LOOK_FIRST;
}
