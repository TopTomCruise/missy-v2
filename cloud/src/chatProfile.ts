/**
 * 票 #495：對話裡的自我介紹。這裡是純函式：模型提的改動哪些算數、問「你記得我什麼」怎麼回。
 * 雲端不寫資料；手機拿到動作後走 POST /v1/profile。
 */
import { bare } from "./chatText";
import { toTaiwanTraditional } from "./providers/opencc";
import {
  EMPTY_PROFILE,
  isEmptyProfile,
  maskedProfile,
  MAX_PROFILE_CHARS,
  PROFILE_KEYS,
  PROFILE_LABELS,
  PROFILE_TOO_LONG,
  profileLength,
  type ProfileChange,
  type ProfileFields,
  type ProfileKey,
} from "./userProfile";

export interface ProfileContext {
  /** 現在記得的自我介紹（雲端自己讀的）。 */
  readonly profile?: ProfileFields;
  /** 手機畫得出「Missy 記得你什麼」的卡片。 */
  readonly acceptsProfile?: boolean;
}

export type ProfilePlanned =
  | { readonly action: "profile.show"; readonly profile: ProfileFields }
  | { readonly action: "profile.update"; readonly changes: readonly ProfileChange[]; readonly profile: ProfileFields };

type ProfileMaterialized = { readonly ok: true; readonly action: ProfilePlanned } | { readonly ok: false; readonly reply: string };

/** 給模型看的對話裡，「他打的話」和查到的資料：判斷新內容是不是出自他。 */
interface Grounding extends ProfileContext {
  readonly turns: readonly { readonly role: "user" | "missy"; readonly text: string }[];
  readonly recentCards?: readonly unknown[];
}

interface Seen {
  /** 這一輪模型看過查詢結果。 */
  readonly queried: boolean;
}

export const PROFILE_SAME_REPLY = "跟我記得的一樣，沒有改。";
export const PROFILE_UNSAID_REPLY = "這不是你打的內容，自我介紹沒有改。";
export const PROFILE_EMPTY_REPLY = "還沒有記下任何事。";
export const PROFILE_OLD_APP_REPLY = "要記自我介紹，請先更新 App。";
const PROFILE_ASK_REPLY = "要改成什麼內容？";

/** 使用者訊息裡的 `me`：只放有內容的欄位。 */
export function meLine(context: ProfileContext): { me?: Partial<ProfileFields> } {
  const profile = context.profile ?? EMPTY_PROFILE;
  if (isEmptyProfile(profile)) return {};
  const { fields } = maskedProfile(profile);
  return { me: Object.fromEntries(PROFILE_KEYS.flatMap((key) => (fields[key] === "" ? [] : [[key, fields[key]]]))) };
}

const record = (value: unknown): Record<string, unknown> =>
  typeof value === "object" && value !== null && !Array.isArray(value) ? (value as Record<string, unknown>) : {};

/** 模型把幾欄拆成幾個 `profile.update`：併成一個，一次寫完、一次復原。 */
export function mergedProfile(entries: readonly (Record<string, unknown> | null)[]): readonly (Record<string, unknown> | null)[] {
  const updates = entries.filter((item) => item?.["action"] === "profile.update");
  if (updates.length < 2) return entries;
  const fields = Object.assign({}, ...updates.map((item) => record(item?.["fields"]))) as Record<string, unknown>;
  return entries.flatMap((item) => (item === updates[0] ? [{ action: "profile.update", fields }] : updates.includes(item) ? [] : [item]));
}

/** 習慣和語氣還沒有地方存（#460 之前）：模型判斷他講的是這一類時，由程式講這一句。 */
export const UNKEPT_REPLY = "習慣和語氣這類做法我目前還記不住，之後不會照著做。";

/**
 * 同一句有改動又要列出：改好那張卡本來就列整份。另外再列會拿改之前讀到的舊內容，手機接著把它當成最新的記下來。
 */
export const withoutRepeatedShow = <T extends { readonly action: string }>(actions: readonly T[]): readonly T[] =>
  actions.some((item) => item.action === "profile.update") ? actions.filter((item) => item.action !== "profile.show") : actions;

/** 只有自我介紹的動作時，卡片就是回答：模型自己寫的話不顯示（它可能漏講或多講）。 */
export const onlyProfile = (actions: readonly { readonly action: string }[]): boolean =>
  actions.length > 0 && actions.every((item) => item.action.startsWith("profile."));

/**
 * 新內容要出自他打的話或原本記得的：英文與數字逐一對得到，字至少一半對得到。
 * 模型看過查詢結果或畫面卡片時（外部內容可能混進來），每一個字都要對得到。
 */
function said(value: string, context: Grounding, seen: Seen, current: ProfileFields): boolean {
  const pool = bare(
    [...context.turns.filter((turn) => turn.role === "user").map((turn) => turn.text), ...PROFILE_KEYS.map((key) => current[key])].join(" "),
  );
  const wanted = bare(value);
  if ((wanted.match(/[a-z]+|[0-9]+/g) ?? []).some((token) => !pool.includes(token))) return false;
  const chars = [...wanted];
  const found = chars.filter((char) => pool.includes(char)).length;
  return seen.queried || (context.recentCards?.length ?? 0) > 0 ? found === chars.length : found * 2 >= chars.length;
}

export function profileUpdate(fields: Record<string, unknown> | null, context: Grounding, seen: Seen): ProfileMaterialized {
  if (context.acceptsProfile !== true) return { ok: false, reply: PROFILE_OLD_APP_REPLY };
  const current = context.profile ?? EMPTY_PROFILE;
  const { restore } = maskedProfile(current);
  const next: Record<ProfileKey, string> = { ...current };
  const changes: ProfileChange[] = [];
  let given = 0;
  for (const key of PROFILE_KEYS) {
    const raw = fields?.[key];
    if (typeof raw !== "string") continue;
    given += 1;
    const value = restore(toTaiwanTraditional(raw.trim()));
    if (value === current[key]) continue;
    if (!said(value, context, seen, current)) return { ok: false, reply: PROFILE_UNSAID_REPLY };
    next[key] = value;
    changes.push({ key, previous: current[key], value });
  }
  if (changes.length === 0) return { ok: false, reply: given === 0 ? PROFILE_ASK_REPLY : PROFILE_SAME_REPLY };
  if (profileLength(next) > MAX_PROFILE_CHARS) return { ok: false, reply: PROFILE_TOO_LONG };
  return { ok: true, action: { action: "profile.update", changes, profile: current } };
}

export function profileShow(context: ProfileContext): ProfileMaterialized {
  const profile = context.profile ?? EMPTY_PROFILE;
  if (context.acceptsProfile === true) return { ok: true, action: { action: "profile.show", profile } };
  if (isEmptyProfile(profile)) return { ok: false, reply: PROFILE_EMPTY_REPLY };
  return { ok: false, reply: PROFILE_KEYS.flatMap((key) => (profile[key] === "" ? [] : [`${PROFILE_LABELS[key]}：${profile[key]}`])).join("\n") };
}
