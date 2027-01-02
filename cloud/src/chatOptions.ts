/**
 * 票 #436、#499：Missy 問選擇題時，問句下面的選項。模型只給明確問題類型與代號／按鈕上的字；
 * 哪些算數、要不要退回讓它先查，都由明確欄位與資料驗證決定，不再用中文句型猜。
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

/** 模型明確標示這句在問哪一類問題（取代句型猜測）。 */
export const CHAT_QUESTION_KINDS = [
  "none",
  "pick_brand",
  "pick_record",
  "confirm_side_effect",
  "choice",
  "open",
] as const;

export type ChatQuestionKind = (typeof CHAT_QUESTION_KINDS)[number];

/** 缺漏或未知值一律當 `"none"`（fail-closed：不亂給按鈕）。 */
export function readQuestionKind(value: unknown): ChatQuestionKind {
  return CHAT_QUESTION_KINDS.find((kind) => kind === value) ?? "none";
}

export const isQuestion = (kind: ChatQuestionKind): boolean => kind !== "none";

/** 模型給的一個選項：代號指到某一筆，其他是按鈕上的字。 */
export type RawOption = { readonly code: string } | { readonly label: string };

export interface OptionLookup {
  /** 這次查到或畫面上拿出過的那一筆；不是就 false。 */
  known(code: string): boolean;
  /** 查到的名稱對到哪一個代號（模型把名字寫成按鈕時用）。 */
  codeNamed(name: string): string | null;
}

/** 內部記錄代碼格式白名單（b/t/d/p/x + 數字）。 */
const RECORD_CODE = /^[btdpx]\d+$/;

/** 去重、去掉指不到任何一筆的代號與太長的字，最多 4 個。寄出／刪除確認一律回空陣列。 */
export function rawOptions(
  value: unknown,
  lookup: OptionLookup,
  questionKind: ChatQuestionKind = "choice",
): RawOption[] {
  if (questionKind === "confirm_side_effect") return [];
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
        : word !== "" && [...word].length <= MAX_LABEL_CHARS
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

/** 不到兩個不給；不是選擇題、開放式問題、或寄出／刪除確認一律不給。 */
export function offered<T>(questionKind: ChatQuestionKind, options: readonly T[]): readonly T[] {
  if (!isQuestion(questionKind) || questionKind === "open" || questionKind === "confirm_side_effect") return [];
  if (options.length < MIN_CHAT_OPTIONS) return [];
  return options.slice(0, MAX_CHAT_OPTIONS);
}

const LOOK_FIRST =
  "問哪一個之前要先查：呼叫 search_brands、search_deals、search_contacts 或 search_todos 再決定。查到好幾筆就把代號放進 options 讓他挑（不要替他挑）；只查到一筆就不要問，直接用那一筆做完或回答。";
const GIVE_OPTIONS =
  "問哪一個要讓他用按的：options 放查到的那幾筆的代號（商機用 search_deals 的 d 代號、品牌用 b 代號；還沒拿到就先呼叫對應的 search_* 工具）；只查到一筆就不要問，直接用那一筆做完或回答。";
const ONLY_ONE = "只有一筆就不要問：直接用那一筆做完或回答。";

/**
 * 收尾前擋一次（票 #436、#499）：沒有動作、明確標為 `pick_record` 或 `pick_brand` 而沒有給查到的那幾筆。
 * 回傳要給模型看的原因；null＝照收。
 */
export function askObjection(args: unknown, lookup: OptionLookup & { looked(): boolean }): string | null {
  if (typeof args !== "object" || args === null) return null;
  const { questionKind, actions, options } = args as Record<string, unknown>;
  const kind = readQuestionKind(questionKind);
  if (kind !== "pick_record" && kind !== "pick_brand") return null;
  if (Array.isArray(actions) && actions.length > 0) return null;
  const records = rawOptions(options, lookup, kind).filter((option) => "code" in option);
  if (records.length >= MIN_CHAT_OPTIONS) return null;
  if (records.length === 1) return ONLY_ONE;
  return lookup.looked() ? GIVE_OPTIONS : LOOK_FIRST;
}
