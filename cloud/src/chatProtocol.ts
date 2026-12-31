/**
 * 票 #374：Missy 對話。這裡是純函式：請求怎麼收、給模型看什麼、模型回的東西哪些算數。
 * 雲端只聽懂，不寫業務資料、不存對話內容；模型輸出是不可信資料。
 */

import capabilities from "../../contract/ai-capabilities.json";
import { MAX_BRAND_DISPLAY_NAME_CHARS, normalizeBrandDisplayName } from "./brands";
import { MAX_CONTACT_NAME_CHARS, MAX_CONTACT_TITLE_CHARS } from "./contacts";
import { MAX_DEAL_SHORT_NAME_CHARS, normalizeDealShortName } from "./deals";
import { meLine, mergedProfile, onlyProfile, profileShow, profileUpdate, UNKEPT_REPLY, withoutRepeatedShow, type ProfileContext, type ProfilePlanned } from "./chatProfile";
import { bare, fold } from "./chatText";
import { DECLINING, followedBy, withoutClaims, withoutDoneTalk, withoutNoTool, withoutUnbacked } from "./chatClaims";
import type { ChatAsk } from "./chatOptions";
import { dueWithinTable, droppedTimeWords, MAX_TODO_TEXT_CHARS, timeDroppedReply } from "./chatTodos";
import { formatDateTable } from "./draftProtocol";
import { MASKED_PHONE } from "./phoneMask";
import { toTaiwanTraditional } from "./providers/opencc";
import { companyInfoCountLine, companyInfoSave, companyInfoUpdate, mergedCompanyInfo, type CompanyInfoContext, type CompanyInfoPlanned } from "./chatCompanyInfo";
import type { CompanyInfoRecord } from "./companyInfo";
import type { ChatRecordKind } from "./chatDirectory";
import type { ChatDraftAssignPlanned, MeetingContext } from "./chatMeetings";
import { parseWatchCreate, type DraftedWatch, type WatchPlanned } from "./chatWatches";
import { conversationTurns, webAnswerLines } from "./webReading";
import { fileLine } from "./chatFile";

export { chatTurns, MAX_CHAT_MESSAGE_CHARS, MAX_CHAT_MESSAGES, type ChatTurnsCheck } from "./chatTurns";

export interface ChatCatalogEntry {
  readonly action: string;
  /** 給使用者看的短名（做不到時列出我能做什麼）。 */
  readonly label: string;
  /** 給模型看的說明與欄位。 */
  readonly prompt: string;
  /** 指向某一筆（票 #420）：`none` 不收 `fields.target`。 */
  readonly target: string;
}

/** 模型能用的動作只有這一份：`contract/ai-capabilities.json` 裡寫了 `chat` 的那幾列。 */
export const CHAT_CATALOG: readonly ChatCatalogEntry[] = capabilities.actions.flatMap((row) =>
  "chat" in row && row.chat !== undefined ? [{ action: row.action, label: row.chat.label, prompt: row.chat.prompt, target: row.chat.target }] : [],
);

import type { AskedTodo, ChatAskedEntry, ChatContext, ChatRecordText, ChatShownEntry, ChatTarget, ChatTurn, ShownCard } from "./chatTypes";

export type { AskedTodo, ChatAskedEntry, ChatContext, ChatRecordText, ChatShownEntry, ChatTarget, ChatTurn, ShownCard } from "./chatTypes";

export const MAX_CHAT_ACTIONS = 5;

export type ChatPlannedAction =
  | {
      readonly action: "todoAsk.answer";
      readonly todoId: string;
      readonly kind: "done" | "notYet" | "skip";
      readonly dueDate: string;
      readonly text: string;
    }
  | { readonly action: "brand.create"; readonly displayName: string; readonly createDuplicate: boolean }
  | { readonly action: "brand.rename"; readonly brandIds: readonly string[]; readonly displayName: string; readonly allowDuplicate: boolean }
  | { readonly action: "recording.start" }
  | { readonly action: "dealUpdate.submit"; readonly dealId: string }
  | ({ readonly action: "contact.create"; readonly brand: ChatBrandRef } & ContactWords)
  | {
      readonly action: "deal.create";
      readonly brand: ChatBrandRef;
      readonly shortName: string;
      readonly allowDuplicate: boolean;
      readonly separate: boolean;
    }
  | {
      readonly action: "todo.add";
      readonly brand: ChatBrandRef;
      readonly text: string;
      readonly dueDate: string;
      readonly dealName: string;
      /** 指到的那一筆掛的商機（票 #420）；沒有是空字串。 */
      readonly dealId: string;
      /** 這一則同時要開、這件要掛上去的那一個商機。 */
      readonly dealActionIndex?: number;
      /** 照上一則讀檔回覆的第幾點建（0＝整則）：[text] 是空的，字由手機照抄（票 #527）。 */
      readonly fileItem?: number;
    }
  | {
      readonly action: "todo.changeDue";
      readonly todoId: string;
      readonly text: string;
      readonly dueDate: string;
      readonly previousDueDate: string;
      readonly previousDueAt: string;
      readonly baseRevision: number;
      readonly dealId: string;
      readonly draftId: string;
    }
  | WatchPlanned
  | ProfilePlanned | ChatDraftAssignPlanned | CompanyInfoPlanned;

/** 聯絡人要寫進去的字：都取自使用者打過的話；電話只有代號。 */
export interface ContactWords {
  readonly name: string;
  readonly email: string;
  readonly phones: readonly string[];
  readonly title: string;
  readonly lineName: string;
  readonly company: string;
  readonly allowDuplicate: boolean;
}

/** 放哪一家：現有的品牌，或這一則裡要建的那一個動作（從 0 起）。 */
export type ChatBrandRef = { readonly brandId: string } | { readonly brandActionIndex: number };

/** 還沒排順序之前，「這一則要建的那一家」先記名字。 */
type NamedBrand = { readonly brandId: string } | { readonly newName: string };
type Drafted<T> = T extends { readonly brand: ChatBrandRef } ? Omit<T, "brand"> & { readonly brand: NamedBrand } : T;
type DraftedAction = Drafted<ChatPlannedAction>;

export interface ChatPlan {
  readonly reply: string;
  /** 有動作時：每一筆都寫成功手機才顯示，取代 reply（票 #420）。 */
  readonly doneReply: string;
  /** 有動作時程式寫的那幾句；有一筆沒寫成功，手機只顯示這句和自己的結果。 */
  readonly notes: string;
  /** 程式自己要交代的那句（沒照做、期限沒填），不含模型的任何字（票 #421）。 */
  readonly program?: string;
  /** 記不住習慣那句（模型判斷）：接在模型的話後面，程式不挑哪句該留；整句重寫時（查紀錄）由呼叫端再接。 */
  readonly after?: string;
  readonly actions: readonly ChatPlannedAction[];
  /** 回的那句是誰問的（票 #436）：`model`＝用模型給的選項；程式問的帶自己的；沒有這欄＝沒有選項。 */
  readonly ask?: ChatAsk | "model";
}

/** 給模型指名品牌用的短代號；照清單順序，只在這一次呼叫裡有效。 */
const brandCode = (index: number): string => `b${index + 1}`;

/** 包成 JSON：使用者打的換行或引號冒充不了另一則對話。 */
export function buildChatUserMessage(context: ChatContext, shown: readonly ChatShownEntry[] = [], picked?: string, extra: object = {}): string {
  const current = context.brands.findIndex((brand) => brand.brandId === context.currentBrandId);
  return JSON.stringify({
    dates: formatDateTable(context.now ?? new Date()),
    brands: context.brands.map((brand, index) => ({ code: brandCode(index), name: brand.displayName })),
    ...(current < 0 ? {} : { currentBrand: brandCode(current) }),
    ...(shown.length === 0 ? {} : { shown }),
    ...(picked === undefined ? {} : { picked }),
    ...meLine(context),
    ...companyInfoCountLine(context), ...extra,
    ...fileLine(context.file),
    conversation: conversationTurns(context.turns),
  });
}

function asObject(value: unknown): Record<string, unknown> | null {
  return typeof value === "object" && value !== null && !Array.isArray(value) ? (value as Record<string, unknown>) : null;
}

const CANNOT_REPLY = `這件事我還做不到。我目前能${CHAT_CATALOG.map((entry) => entry.label).join("、")}。`;
const ASK_NAME_REPLY = "要新增的品牌叫什麼名字？";
const ASK_WHICH_REPLY = "你要改哪一個品牌的名字？";
const ASK_NEW_NAME_REPLY = "要改成什麼名字？";
const NAME_TOO_LONG_REPLY = `品牌名稱最多 ${MAX_BRAND_DISPLAY_NAME_CHARS} 字，換個短一點的好嗎？`;
const ASK_CONTACT_NAME_REPLY = "聯絡人叫什麼名字？";
const CONTACT_NAME_TOO_LONG_REPLY = `聯絡人姓名最多 ${MAX_CONTACT_NAME_CHARS} 字，換個短一點的好嗎？`;
const ASK_DEAL_NAME_REPLY = "商機要叫什麼名字？";
const DEAL_NAME_TOO_LONG_REPLY = `商機名稱最多 ${MAX_DEAL_SHORT_NAME_CHARS} 字，換個短一點的好嗎？`;
const ASK_TODO_REPLY = "待辦要記什麼事？";
const ASK_WHICH_TODO_REPLY = "要改哪一件待辦？";
const ASK_WHEN_TODO_REPLY = "要改到哪一天？";
const UNSURE_WHEN_TODO_REPLY = "我不確定是哪一天，期限沒有改。";
export const TODO_ANSWER_OLD_APP_REPLY = "更新 App 後才能用打字回報；現在請到待辦上按完成、稍後或移除。";
const ASK_TODO_ANSWER_REPLY = "你要回報哪一件待辦？";
const ANSWER_KINDS = ["done", "notYet", "skip"] as const;
const dueDroppedReply = (words: string): string => `${words === "" ? "" : `「${words}」`}我不確定是哪一天，期限先沒填。`;
const overLimitReply = (left: number): string => `一次最多做 ${MAX_CHAT_ACTIONS} 件事，還有 ${left} 件沒做，再跟我說一次。`;
export const GONE_REPLY = "找不到你指的那一筆，可能已經刪掉了。";
const NOTHING_REPLY = "我還沒做任何事。可以再說一次你要什麼嗎？";
const NOT_FOUND_REPLY = "我沒查到可以回答的，換個說法再問一次。";

/** Missy 上一次說的話裡有沒有提到這個名字：沒問過同名，就不接受「還是要」。 */
function askedAbout(name: string, turns: readonly ChatTurn[]): boolean {
  const last = turns.filter((turn) => turn.role === "missy").at(-1);
  return last !== undefined && fold(last.text).folded.includes(fold(name).folded);
}

/**
 * 模型給的名字只用來找位置：回傳的是使用者自己打的那幾個字；沒打過就是 null。
 * 他打過一模一樣的字就用那個；整段對話都沒有才忽略大小寫、空格、台／臺（不然「acme 改名成 ACME」會抓回舊名）。
 */
function typedByUser(name: string, turns: readonly ChatTurn[]): string | null {
  const traditional = toTaiwanTraditional(name);
  const needle = fold(traditional).folded;
  const exact = fold(name).folded;
  if (exact.length === 0) return null;
  const said = turns.filter((turn) => turn.role === "user");
  const same = [name.trim(), traditional.trim()].find((candidate) => said.some((turn) => turn.text.includes(candidate)));
  if (same !== undefined) return same;
  for (let index = turns.length - 1; index >= 0; index--) {
    const turn = turns[index];
    if (turn === undefined || turn.role !== "user") continue;
    const text = fold(turn.text);
    for (const candidate of [exact, needle]) {
      const start = text.folded.indexOf(candidate);
      if (start < 0) continue;
      const from = text.at[start];
      const to = text.at[start + candidate.length - 1];
      if (from !== undefined && to !== undefined) return text.chars.slice(from, to + 1).join("");
    }
  }
  return null;
}

/** [note]：照做，但有一件要跟他說（例如期限沒填）。 */
type Materialized =
  | { readonly ok: true; readonly action: DraftedAction; readonly note?: string }
  | { readonly ok: false; readonly reply: string; readonly ask?: ChatAsk };

/** 整句只有名字、Missy 上一句也不是在問名字：他沒說要做什麼，模型猜的不算。 */
function onlyNamed(name: string, turns: readonly ChatTurn[]): boolean {
  const latest = turns.at(-1);
  if (latest === undefined || bare(latest.text) !== bare(name)) return false;
  const asked = turns.filter((turn) => turn.role === "missy").at(-1)?.text ?? "";
  return !(/[？?]|嗎/.test(asked) && /品牌|聯絡人|商機|待辦|名|哪一|什麼事/.test(asked));
}

const confirm = (reply: string): Materialized => ({ ok: false, reply, ask: { kind: "yesNo" } });

const whichBrand = (reply: string, brands: readonly { readonly brandId: string }[]): Materialized => ({
  ok: false,
  reply,
  ask: { kind: "brands", brandIds: brands.map((brand) => brand.brandId) },
});

function brandCreate(fields: Record<string, unknown> | null, context: ChatContext): Materialized {
  const raw = fields?.["displayName"];
  if (typeof raw !== "string") return { ok: false, reply: ASK_NAME_REPLY };
  const typed = typedByUser(raw, context.turns);
  const name = normalizeBrandDisplayName(typed ?? "");
  if (!name.ok) return { ok: false, reply: name.problem === "too_long" ? NAME_TOO_LONG_REPLY : ASK_NAME_REPLY };
  if (onlyNamed(name.value, context.turns)) return confirm(`你是要新增品牌「${name.value}」嗎？`);
  const createDuplicate = fields?.["createDuplicate"] === true && askedAbout(name.value, context.turns);
  return { ok: true, action: { action: "brand.create", displayName: name.value, createDuplicate } };
}

/** 名字裡含他打的那幾個字的品牌；完整相同的優先。 */
function brandsNamed(said: string, context: ChatContext): ChatContext["brands"] {
  const needle = bare(said);
  if ([...needle].length < 2) return [];
  const exact = context.brands.filter((brand) => bare(brand.displayName) === needle);
  return exact.length > 0 ? exact : context.brands.filter((brand) => bare(brand.displayName).includes(needle));
}

/**
 * 要改哪幾家。他打的舊名對得到就以字面為準：完整相同的優先，否則名字裡含這幾個字的全部算（不替他挑）；
 * 對不到（「剛剛那一家」之類）才照模型給的代號。
 */
function renameTargets(fields: Record<string, unknown>, context: ChatContext, target: ChatTarget | undefined): string[] {
  const said = typeof fields["oldName"] === "string" ? typedByUser(fields["oldName"], context.turns) : null;
  const matches = brandsNamed(said ?? "", context).map((brand) => brand.brandId);
  // 他打的舊名對到好幾家時，模型指的那一筆就是挑哪一家。
  const pointed = matches.filter((brandId) => target?.brandIds.includes(brandId));
  if (pointed.length > 0) return pointed;
  if (matches.length > 0) return matches;
  if (target !== undefined) return [...target.brandIds];
  const codes = new Set(Array.isArray(fields["brandCodes"]) ? fields["brandCodes"] : []);
  return context.brands.filter((_brand, index) => codes.has(brandCode(index))).map((brand) => brand.brandId);
}

function brandRename(fields: Record<string, unknown> | null, context: ChatContext, _creating: readonly string[], { target }: Pointed): Materialized {
  const raw = fields?.["displayName"];
  const typed = typeof raw === "string" ? typedByUser(raw, context.turns) : null;
  const name = normalizeBrandDisplayName(typed ?? "");
  if (!name.ok) return { ok: false, reply: name.problem === "too_long" ? NAME_TOO_LONG_REPLY : ASK_NEW_NAME_REPLY };
  const oldName = fields?.["oldName"];
  // 他只說要改哪一家、沒說改成什麼時，模型常把舊名再填一次。
  if (typeof oldName === "string" && typedByUser(oldName, context.turns) === typed) return { ok: false, reply: ASK_NEW_NAME_REPLY };
  const brandIds = renameTargets(fields ?? {}, context, target);
  if (brandIds.length === 0) return whichBrand(ASK_WHICH_REPLY, context.brands);
  const allowDuplicate = fields?.["allowDuplicate"] === true && askedAbout(name.value, context.turns);
  return { ok: true, action: { action: "brand.rename", brandIds, displayName: name.value, allowDuplicate } };
}

/** 他打過的那幾個字；沒打過、太長就留空（不因為一欄不對丟掉整位）。 */
function typedField(value: unknown, context: ChatContext, max: number): string {
  const typed = typeof value === "string" ? typedByUser(value, context.turns)?.trim() : undefined;
  return typed === undefined || [...typed].length > max ? "" : typed;
}

const EMAIL_TOKEN = /[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*/g;

/** 信箱照抄：要跟他打的某一整串一樣，補網域或裁尾巴都不算。 */
function typedEmail(value: unknown, context: ChatContext): string {
  if (typeof value !== "string") return "";
  const wanted = value.trim().toLowerCase();
  const typed = context.turns.filter((turn) => turn.role === "user").flatMap((turn) => turn.text.normalize("NFKC").match(EMAIL_TOKEN) ?? []);
  return typed.find((email) => email.toLowerCase() === wanted) ?? "";
}

const PHONE_CODE = /^〔電話\d+〕$/;

function typedPhones(value: unknown, context: ChatContext): string[] {
  const codes = (Array.isArray(value) ? value : []).filter(
    (code): code is string =>
      typeof code === "string" && PHONE_CODE.test(code) && context.turns.some((turn) => turn.role === "user" && turn.text.includes(code)),
  );
  return [...new Set(codes)];
}

/**
 * 聯絡人或商機放哪一家：他打的品牌名（含同一則要建的）→ 指的那一筆 → 同一則唯一要建的那家 → 對話裡看得出的代號 → 打開時所在的那家。
 * 打了名字卻對不到或對到多家，就問，不退到別家。[verb] 是問句用的「放」「開」「記」。
 */
function namedBrand(
  fields: Record<string, unknown>,
  name: string,
  verb: "放" | "開" | "記",
  context: ChatContext,
  creating: readonly string[],
  target: ChatTarget | undefined,
): { readonly ok: true; readonly brand: NamedBrand } | Extract<Materialized, { ok: false }> {
  const asked = (reply: string, ids: readonly string[]): Extract<Materialized, { ok: false }> => ({
    ok: false,
    reply,
    ask: { kind: "brands", brandIds: ids },
  });
  const which = (ids: readonly string[]): string =>
    ids.flatMap((id) => context.brands.find((brand) => brand.brandId === id)?.displayName ?? []).join("還是");
  const said = typeof fields["brandName"] === "string" ? typedByUser(fields["brandName"], context.turns) : null;
  if (said !== null) {
    const added = creating.find((candidate) => bare(candidate) === bare(said));
    if (added !== undefined) return { ok: true, brand: { newName: added } };
    const matches = brandsNamed(said, context);
    const pointed = matches.find((brand) => target?.brandIds.includes(brand.brandId));
    if (pointed !== undefined) return { ok: true, brand: { brandId: pointed.brandId } };
    const [match, ...others] = matches;
    if (match === undefined) return { ok: false, reply: `還沒有「${said.trim()}」這個品牌，要先新增嗎？`, ask: { kind: "yesNo" } };
    if (others.length > 0) {
      const ids = matches.map((brand) => brand.brandId);
      return asked(`「${name}」要${verb}在${which(ids)}？`, ids);
    }
    return { ok: true, brand: { brandId: match.brandId } };
  }
  if (target !== undefined) {
    const [only, ...more] = target.brandIds;
    if (only !== undefined && more.length === 0) return { ok: true, brand: { brandId: only } };
    const ids = more.length > 0 ? target.brandIds : context.brands.map((brand) => brand.brandId);
    return asked(`「${name}」要${verb}在${more.length > 0 ? which(target.brandIds) : "哪個品牌"}？`, ids);
  }
  const [onlyNew, ...moreNew] = creating;
  if (onlyNew !== undefined && moreNew.length === 0) return { ok: true, brand: { newName: onlyNew } };
  // 只有一家就不用問（票 #436）。
  const inferred =
    context.brands.find((_brand, index) => brandCode(index) === fields["brandCode"]) ??
    context.brands.find((brand) => brand.brandId === context.currentBrandId) ??
    (context.brands.length === 1 ? context.brands[0] : undefined);
  return inferred === undefined
    ? asked(`「${name}」要${verb}在哪個品牌？`, context.brands.map((brand) => brand.brandId))
    : { ok: true, brand: { brandId: inferred.brandId } };
}

function contactCreate(fields: Record<string, unknown> | null, context: ChatContext, creating: readonly string[], { target }: Pointed): Materialized {
  const raw = fields?.["name"];
  const name = typeof raw === "string" ? (typedByUser(raw, context.turns)?.trim() ?? "") : "";
  if (fields === null || name === "") return { ok: false, reply: ASK_CONTACT_NAME_REPLY };
  if ([...name].length > MAX_CONTACT_NAME_CHARS) return { ok: false, reply: CONTACT_NAME_TOO_LONG_REPLY };
  if (onlyNamed(name, context.turns)) return confirm(`你是要新增聯絡人「${name}」嗎？`);
  const where = namedBrand(fields, name, "放", context, creating, target);
  if (!where.ok) return where;
  return {
    ok: true,
    action: {
      action: "contact.create",
      brand: where.brand,
      name,
      email: typedEmail(fields["email"], context),
      phones: typedPhones(fields["phones"], context),
      title: typedField(fields["title"], context, MAX_CONTACT_TITLE_CHARS),
      lineName: typedField(fields["lineName"], context, MAX_CONTACT_NAME_CHARS),
      company: typedField(fields["company"], context, MAX_CONTACT_NAME_CHARS),
      allowDuplicate: fields["allowDuplicate"] === true && askedAbout(name, context.turns),
    },
  };
}

function dealCreate(fields: Record<string, unknown> | null, context: ChatContext, creating: readonly string[], { target }: Pointed): Materialized {
  const raw = fields?.["name"];
  const typed = typeof raw === "string" ? (typedByUser(raw, context.turns) ?? "") : "";
  const name = normalizeDealShortName(typed);
  if (fields === null || !name.ok) {
    return { ok: false, reply: !name.ok && name.problem === "too_long" ? DEAL_NAME_TOO_LONG_REPLY : ASK_DEAL_NAME_REPLY };
  }
  if (onlyNamed(name.value, context.turns)) return confirm(`你是要在這個品牌開商機「${name.value}」嗎？`);
  const where = namedBrand(fields, name.value, "開", context, creating, target);
  if (!where.ok) return where;
  const allowDuplicate = fields["allowDuplicate"] === true && askedAbout(name.value, context.turns);
  // 要不要另外開由模型判斷（票 #373 決定 9）：開錯了卡片上按得回去，用題庫量。
  const separate = fields["separate"] === true;
  return { ok: true, action: { action: "deal.create", brand: where.brand, shortName: name.value, allowDuplicate, separate } };
}

/**
 * 待辦內容：裡面的數字、英文字和品牌名都要是他打過的；整句至少有一半的字出自他的話
 * （模型只能摘要他講的事，不能自己編一件）。照抄這一家查到的字也算（票 #420）；
 * [data] 只給這一家的，防別家的資料寫進來。
 */
function todoWords(text: string, context: ChatContext, data: readonly string[], brandId: string): boolean {
  const said = bare(
    context.turns
      .filter((turn) => turn.role === "user")
      .map((turn) => turn.text)
      .join(" "),
  );
  const wanted = bare(toTaiwanTraditional(text));
  const copies = [...data, ...webAnswerLines(context.turns)].map(bare).filter((copy) => [...copy].length >= 2).sort((a, b) => b.length - a.length);
  if ([...wanted].length >= 2 && copies.some((copy) => copy.includes(wanted))) return true;
  const pool = [said, ...copies].join(" ");
  const tokens = wanted.match(/[a-z]+|[0-9]+/g) ?? [];
  if (tokens.some((token) => !pool.includes(token))) return false;
  const unsaidName = (name: string): boolean => wanted.includes(name) && !said.includes(name);
  if (context.brands.some((brand) => brand.brandId !== brandId && unsaidName(bare(brand.displayName)))) return false;
  const chars = [...wanted];
  const unsaid = [...copies.reduce((rest, copy) => rest.replaceAll(copy, ""), wanted)].filter((char) => !said.includes(char));
  return chars.length > 0 && (chars.length - unsaid.length) * 2 >= chars.length;
}

/**
 * 「第二點建成待辦」（票 #527）：模型只指出第幾點，檔案的字它看不到、也不由它寫。
 * 對話裡要真的有讀檔回覆；這句附了新檔案時不算，免得指到上一份。
 */
const pointsAtFile = (item: unknown, context: ChatContext): item is number =>
  typeof item === "number" && Number.isInteger(item) && item >= 0 && item <= MAX_FILE_ITEM &&
  context.file?.attached === undefined && (context.file?.earlier === true || context.turns.some((turn) => turn.fromFile === true));
const MAX_FILE_ITEM = 20;

function todoAdd(fields: Record<string, unknown> | null, context: ChatContext, creating: readonly string[], { target, records }: Pointed): Materialized {
  const item = fields?.["fileItem"] ?? undefined;
  const fileItem = pointsAtFile(item, context) ? item : undefined;
  const raw = item === undefined ? fields?.["text"] : "";
  const text = typeof raw === "string" ? toTaiwanTraditional(raw.trim()).replaceAll(MASKED_PHONE, "電話") : "";
  const missing = item === undefined ? text === "" || [...text].length > MAX_TODO_TEXT_CHARS : fileItem === undefined;
  if (fields === null || missing) return { ok: false, reply: ASK_TODO_REPLY };
  const where = namedBrand(fields, text === "" ? "這一件" : text, "記", context, creating, target);
  const brandId = where.ok && "brandId" in where.brand ? where.brand.brandId : "";
  const data = records.flatMap((record) => (record.brandIds.includes(brandId) ? [record.text] : []));
  if (fileItem === undefined && !todoWords(text, context, data, brandId)) return { ok: false, reply: ASK_TODO_REPLY };
  if (fileItem === undefined && onlyNamed(text, context.turns)) return confirm(`你是要新增待辦「${text}」嗎？`);
  if (!where.ok) return where;
  // 他講時間用的那幾個字：有講但換不成日期表裡的某一天，或模型給了日期卻沒附原話，就說明沒填。
  const words = typeof fields["dueWords"] === "string" ? (typedByUser(fields["dueWords"], context.turns)?.trim() ?? "") : "";
  const dueDate = words === "" ? "" : dueWithinTable(fields["dueDate"], context.now ?? new Date());
  const dealName = typedField(fields["dealName"], context, MAX_DEAL_SHORT_NAME_CHARS);
  // 指到的那一筆掛在某個商機：沒有另外指名別的商機就掛同一個。
  const same = target !== undefined && target.brandIds.includes(brandId) && (dealName === "" || bare(dealName) === bare(target.dealName));
  const action: DraftedAction = { action: "todo.add", brand: where.brand, text, dueDate, dealName, dealId: same ? target.dealId : "", ...(fileItem === undefined ? {} : { fileItem }) };
  const dropped = dueDate === "" && (words !== "" || (typeof fields["dueDate"] === "string" && fields["dueDate"] !== ""));
  return dropped ? { ok: true, action, note: dueDroppedReply(words) } : { ok: true, action };
}

const isAsked = (context: ChatContext, todoId: string): boolean => context.askedTodos?.some((todo) => todo.todoId === todoId) === true;

/** 打字回答正在問的那件（票 #543）：雲端只認出他回了什麼，寫入由手機走卡片三顆鈕的同一條路。 */
function todoAskAnswer(fields: Record<string, unknown> | null, context: ChatContext, _creating: readonly string[], { target }: Pointed): Materialized {
  if (fields === null || target === undefined || !isAsked(context, target.todoId)) return { ok: false, reply: ASK_TODO_ANSWER_REPLY };
  const kind = ANSWER_KINDS.find((candidate) => candidate === fields["answer"]);
  // 回答只認他這一次打的話。
  const words = typeof fields["words"] === "string" ? (typedByUser(fields["words"], context.turns.slice(-1))?.trim() ?? "") : "";
  if (kind === undefined || words === "") return { ok: false, reply: ASK_TODO_ANSWER_REPLY };
  if (context.acceptsTodoAnswers !== true) return { ok: false, reply: TODO_ANSWER_OLD_APP_REPLY };
  const dueWords = typeof fields["dueWords"] === "string" ? (typedByUser(fields["dueWords"], context.turns)?.trim() ?? "") : "";
  const dueDate = kind === "notYet" && dueWords !== "" ? dueWithinTable(fields["dueDate"], context.now ?? new Date()) : "";
  const action: DraftedAction = { action: "todoAsk.answer", todoId: target.todoId, kind, dueDate, text: target.name };
  const dropped = kind === "notYet" && dueWords !== "" && dueDate === "";
  return dropped ? { ok: true, action, note: dueDroppedReply(dueWords) } : { ok: true, action };
}

function todoChangeDue(fields: Record<string, unknown> | null, context: ChatContext, _creating: readonly string[], { target }: Pointed): Materialized {
  if (fields === null || target === undefined || target.todoId === "") return { ok: false, reply: ASK_WHICH_TODO_REPLY };
  if (target.done) return { ok: false, reply: `「${target.name}」已完成，不能改期限。` };
  if (target.changed) return { ok: false, reply: `「${target.name}」剛在別處改過，沒有改期限。` };
  const rawWords = fields["dueWords"];
  const words = typeof rawWords === "string" ? (typedByUser(rawWords, context.turns)?.trim() ?? "") : "";
  if (words === "") return { ok: false, reply: `「${target.name}」${ASK_WHEN_TODO_REPLY}` };
  const dueDate = dueWithinTable(fields["dueDate"], context.now ?? new Date());
  if (dueDate === "") return { ok: false, reply: `「${target.name}」${UNSURE_WHEN_TODO_REPLY}` };
  // 正在問的那件改期就是回「還沒」：畫面只出一張卡、一顆復原（票 #543）。舊版手機照舊改期限。
  if (context.acceptsTodoAnswers === true && isAsked(context, target.todoId)) {
    return { ok: true, action: { action: "todoAsk.answer", todoId: target.todoId, kind: "notYet", dueDate, text: target.name } };
  }
  return { ok: true, action: { action: "todo.changeDue", todoId: target.todoId, text: target.name, dueDate, previousDueDate: target.dueDate,
    previousDueAt: target.dueAt, baseRevision: target.revision, dealId: target.dealId, draftId: target.draftId } };
}

/** 模型這一個動作指的那一筆（沒指就沒有）與看得到的資料。 */
interface Pointed {
  readonly target?: ChatTarget | undefined;
  readonly records: readonly ChatRecordText[];
  readonly queried: boolean;
  readonly companyTarget?: CompanyInfoRecord | null | undefined;
}

type Materializer = (fields: Record<string, unknown> | null, context: ChatContext, creating: readonly string[], pointed: Pointed) => Materialized;

function watchCreate(fields: Record<string, unknown> | null, context: ChatContext, creating: readonly string[], { target }: Pointed): Materialized {
  const where = namedBrand(fields ?? {}, "這筆追蹤", "記", context, creating, target);
  if (!where.ok) return where;
  return parseWatchCreate(fields, context, where.brand, target);
}

const MATERIALIZERS: Readonly<Record<string, Materializer>> = {
  "brand.create": brandCreate,
  "contact.create": contactCreate,
  "deal.create": dealCreate,
  "todo.add": todoAdd,
  "todo.changeDue": todoChangeDue,
  "todoAsk.answer": todoAskAnswer,
  "watch.create": watchCreate,
  "brand.rename": brandRename,
  "profile.show": (_fields, context) => profileShow(context),
  "profile.update": (fields, context, _creating, { queried }) => profileUpdate(fields, context, { queried }),
  "companyInfo.save": (fields, context, _creating, { queried }) => companyInfoSave(fields, context, { queried }),
  "companyInfo.update": (fields, context, _creating, { queried, companyTarget }) => companyInfoUpdate(fields, context, { queried }, companyTarget),
  "recording.start": () => ({ ok: true, action: { action: "recording.start" } }),
  "dealUpdate.submit": (_fields, _context, _creating, { target }) => ({
    ok: true,
    action: { action: "dealUpdate.submit", dealId: target?.dealId ?? "" },
  }),
};

/** 清單上指向某一筆的動作收 `fields.target`；沒指是空字串。 */
function targetCode(item: Record<string, unknown> | null): string {
  const entry = CHAT_CATALOG.find((candidate) => candidate.action === item?.["action"]);
  const code = entry === undefined || entry.target === "none" ? undefined : asObject(item?.["fields"])?.["target"];
  return typeof code === "string" ? code.trim() : "";
}

/** 這一份回答指到哪些代號：收尾前要重讀的那幾筆。 */
export function targetCodes(raw: unknown): string[] {
  const actions = asObject(raw)?.["actions"];
  return (Array.isArray(actions) ? actions : []).map((item) => targetCode(asObject(item))).filter((code) => code !== "");
}

function actionKey(action: DraftedAction, pointed: string): string {
  switch (action.action) {
    case "brand.create":
      return `${action.action}:${fold(action.displayName).folded}`;
    case "brand.rename":
      return `${action.action}:${action.brandIds.join()}:${fold(action.displayName).folded}`;
    case "contact.create":
    case "deal.create":
    case "todo.add": {
      const where = "brandId" in action.brand ? action.brand.brandId : fold(action.brand.newName).folded;
      const what = action.action === "deal.create" ? action.shortName : action.action === "todo.add" ? (action.fileItem === undefined ? action.text : `檔案第 ${action.fileItem} 點`) : action.name;
      // 同一家不同商機、或指著不同的兩筆（兩位聯絡人）的同一句話是兩件事。
      const deal = action.action === "todo.add" ? `${action.dealId}:${pointed}` : "";
      return `${action.action}:${where}:${deal}:${fold(what).folded}`;
    }
    case "todoAsk.answer":
      return `${action.action}:${action.todoId}`;
    case "todo.changeDue":
      return `${action.action}:${action.todoId}:${action.dueDate}`;
    case "watch.create": {
      const where = "brandId" in action.brand ? action.brand.brandId : fold(action.brand.newName).folded;
      return `${action.action}:${where}:${action.dealId}:${action.kind}`;
    }
    default:
      return action.action;
  }
}

/**
 * 聯絡人、商機、待辦可能要放進這一則才建的品牌，待辦可能要掛在這一則才開的商機：
 * 品牌最前、待辦在聯絡人與商機之後；其他照他講的順序。
 */
function rank(action: DraftedAction): number {
  if (action.action === "todo.add" || action.action === "todo.changeDue" || action.action === "todoAsk.answer" || action.action === "watch.create") return 2;
  if ("brand" in action) return 1;
  return action.action.startsWith("brand.") ? 0 : 3;
}

/** 同一件事只做一次；開始錄音會離開畫面，一定排最後，而且不被上限擠掉。 */
function ordered(actions: readonly DraftedAction[], pointed: ReadonlyMap<DraftedAction, string>): { readonly actions: DraftedAction[]; readonly left: number } {
  const unique = new Map<string, DraftedAction>();
  for (const action of actions) {
    const key = actionKey(action, pointed.get(action) ?? "");
    if (!unique.has(key)) unique.set(key, action);
  }
  const listed = [...unique.values()];
  const all = listed.some((action) => "brand" in action) ? listed.sort((a, b) => rank(a) - rank(b)) : listed;
  const last = all.filter((action) => action.action === "recording.start");
  const rest = all.filter((action) => action.action !== "recording.start");
  return { actions: [...rest.slice(0, MAX_CHAT_ACTIONS - last.length), ...last], left: Math.max(0, all.length - MAX_CHAT_ACTIONS) };
}

/** 排好順序之後，「這一則要建的那一家」換成它是第幾個動作；那一家沒排進去就不加。 */
function placed(actions: readonly DraftedAction[]): ChatPlannedAction[] {
  const planned = actions.flatMap((action): ChatPlannedAction[] => {
    if (!("brand" in action)) return [action];
    const { brand } = action;
    if ("brandId" in brand) return [{ ...action, brand }];
    const index = actions.findIndex((other) => other.action === "brand.create" && other.displayName === brand.newName);
    return index < 0 ? [] : [{ ...action, brand: { brandActionIndex: index } }];
  });
  return planned.map((action) => (action.action === "todo.add" ? onNewDeal(action, planned) : action));
}

/** 同一家這一則剛好只開一個商機（或他指名其中一個）：待辦掛那一個。 */
function onNewDeal(todo: Extract<ChatPlannedAction, { action: "todo.add" }>, planned: readonly ChatPlannedAction[]): ChatPlannedAction {
  const where = JSON.stringify(todo.brand);
  const matches = planned.flatMap((other, index) =>
    other.action === "deal.create" &&
    JSON.stringify(other.brand) === where &&
    (todo.dealName === "" || bare(other.shortName) === bare(todo.dealName))
      ? [index]
      : [],
  );
  const [only, ...more] = matches;
  return only === undefined || more.length > 0 ? todo : { ...todo, dealId: "", dealActionIndex: only };
}

export interface ChatSentence {
  /** 這一句有真的查到過資料。 */
  readonly queried: boolean;
  /** 拿出幾張卡。 */
  readonly cards: number;
  /** 這次查到與畫面上的名稱、待辦內容。 */
  readonly records?: readonly ChatRecordText[];
  /** `targetCodes` 那幾個代號現在各是哪一筆。 */
  readonly targets?: ReadonlyMap<string, ChatTarget | null>;
  /** 他按下的那一筆（票 #436）。 */
  readonly picked?: ChatPicked;
  /** 公司資料修改目標（票 #463）：代號 → 即時讀到的公司資料。 */
  readonly companyTargets?: ReadonlyMap<string, CompanyInfoRecord | null>;
}

export interface ChatPicked {
  readonly code: string;
  readonly kind: ChatRecordKind;
  readonly id: string;
  readonly target: ChatTarget;
}

/** 模型指的那一筆是不是在他按的那一筆裡面（按品牌、指到它底下的商機算）。 */
function within(picked: ChatPicked, code: string, target: ChatTarget | null | undefined): boolean {
  if (code === picked.code) return true;
  if (target === null || target === undefined) return false;
  switch (picked.kind) {
    case "brand":
      return target.brandIds.includes(picked.id);
    case "deal":
      return target.dealId === picked.id;
    case "todo":
      // 他按的是某一件事：指到同一件事才算；指到同一案的別件要拉回他按的那一件。
      return target.todoId === picked.id || (target.todoId === "" && picked.target.dealId !== "" && target.dealId === picked.target.dealId);
    case "contact":
      return target.brandIds.every((brandId) => picked.target.brandIds.includes(brandId));
    case "watch":
      return target.brandIds.every((brandId) => picked.target.brandIds.includes(brandId));
  }
}

const points = (item: Record<string, unknown> | null): boolean =>
  CHAT_CATALOG.some((entry) => entry.action === item?.["action"] && entry.target !== "none");

/**
 * 他按了某一筆（票 #436）：只有一件要指到某一筆的事時，以他按的為準，不改做別筆。
 * 好幾件時各照模型指的。
 */
function onPicked(entries: readonly (Record<string, unknown> | null)[], sentence: ChatSentence): readonly (Record<string, unknown> | null)[] {
  const { picked } = sentence;
  if (picked === undefined || entries.filter(points).length !== 1) return entries;
  return entries.map((item) => {
    if (item === null || !points(item)) return item;
    const code = targetCode(item);
    if (within(picked, code, sentence.targets?.get(code))) return item;
    const { brandName: _name, brandCode: _code, brandCodes: _codes, oldName: _old, ...fields } = asObject(item["fields"]) ?? {};
    return { ...item, fields: { ...fields, target: picked.code } };
  });
}

/** 票 #498：名單上一家都沒有時沒有「是哪一家」可問（第一個真客戶）：他說的那一家直接建，檢查照 `brand.create`。 */
function withFirstBrand(entries: readonly (Record<string, unknown> | null)[], context: ChatContext): readonly (Record<string, unknown> | null)[] {
  if (context.brands.length > 0 || entries.some((item) => item?.["action"] === "brand.create")) return entries;
  const named = entries.flatMap((item) => {
    if (!["todo.add", "contact.create", "deal.create"].includes(String(item?.["action"]))) return [];
    const said = asObject(item?.["fields"])?.["brandName"];
    const typed = typeof said === "string" ? typedByUser(said, context.turns)?.trim() : undefined;
    return typed === undefined ? [] : [typed];
  });
  // 說了兩家以上就照舊問，不替他建一串。
  if (new Set(named.map(bare)).size !== 1) return entries;
  const fields = { displayName: named[0] };
  return brandCreate(fields, context).ok ? [{ action: "brand.create", fields }, ...entries] : entries;
}

export function materializeChatPlan(raw: unknown, context: ChatContext, sentence: ChatSentence = { queried: false, cards: 0 }): ChatPlan | null {
  const plan = asObject(raw);
  if (plan === null) return null;
  const actions: DraftedAction[] = [];
  /** 每個動作指的是哪一筆（代號）。 */
  const pointed = new Map<DraftedAction, string>();
  /** 有東西沒照做時，這句取代模型的話：它以為做得到。 */
  let problem: string | null = null;
  let note: string | null = null;
  /** `problem` 是問句時，它的選項。 */
  let asking: ChatAsk | null = null;
  const entries = withFirstBrand(onPicked(mergedCompanyInfo(mergedProfile((Array.isArray(plan["actions"]) ? plan["actions"] : []).map(asObject))), sentence), context);
  // 聯絡人、商機、待辦可能寫在品牌前面：先知道這一則要建哪幾家。
  const creating = entries.flatMap((item) => {
    if (item?.["action"] !== "brand.create") return [];
    const result = brandCreate(asObject(item["fields"]), context);
    return result.ok && result.action.action === "brand.create" ? [result.action.displayName] : [];
  });
  for (const item of entries) {
    const name = item?.["action"];
    const materialize = typeof name === "string" && Object.hasOwn(MATERIALIZERS, name) ? MATERIALIZERS[name] : undefined;
    if (materialize === undefined) {
      problem = CANNOT_REPLY;
      asking = null;
      continue;
    }
    const code = targetCode(item);
    const isCompanyUpdate = name === "companyInfo.update";
    const companyCode = isCompanyUpdate && typeof asObject(item?.["fields"])?.["target"] === "string" ? String(asObject(item?.["fields"])?.["target"]).trim() : "";
    const companyTarget = isCompanyUpdate ? (companyCode === "" ? null : (sentence.companyTargets?.get(companyCode) ?? null)) : undefined;
    const target = code === "" ? undefined : (sentence.targets?.get(code) ?? null);
    if (!isCompanyUpdate && target === null) { problem ??= GONE_REPLY; continue; }
    const result = materialize(asObject(item?.["fields"]), context, [...new Set(creating)], { target: target ?? undefined, records: sentence.records ?? [], queried: sentence.queried, companyTarget });
    if (result.ok) {
      actions.push(result.action);
      pointed.set(result.action, code);
      if (result.note !== undefined && result.note !== null) note = note === null ? result.note : `${note}${result.note}`;
    } else {
      if (problem === null) {
        problem = result.reply;
        asking = result.ask ?? null;
      } else if (result.reply !== "") problem = `${problem}${result.reply}`;
    }
  }
  const result = ordered(withoutRepeatedShow(actions), pointed);
  if (result.left > 0) problem ??= overLimitReply(result.left);
  const planned = placed(result.actions);
  // 規則二（#463）：公司資料動作不清掉模型的回答；只記資料時由提示要求 reply 留空。#495 個人輪廓不動。
  const said = typeof plan["reply"] === "string" && !onlyProfile(planned) ? toTaiwanTraditional(plan["reply"].trim()) : "";
  const todoContents = planned.flatMap((action) => (action.action === "todo.add" || action.action === "todo.changeDue" ? [action.text] : []));
  if (todoContents.length > 0) {
    const latest = context.turns.filter((turn) => turn.role === "user").at(-1)?.text ?? "";
    const modelTimes = entries.flatMap((item) => {
      const raw = asObject(item?.["fields"])?.["dueTimeWords"];
      const typed = typeof raw === "string" ? (typedByUser(raw, context.turns)?.trim() ?? "") : "";
      return typed === "" ? [] : [typed];
    });
    const watchTimes = planned.flatMap((action) => (action.action === "watch.create" && action.timeOfDay !== "" ? [action.timeOfDay] : []));
    const timeWords = droppedTimeWords(latest, modelTimes, todoContents, watchTimes);
    if (timeWords.length > 0) {
      const timeNote = timeDroppedReply(timeWords);
      note = note === null ? timeNote : `${note}${timeNote}`;
    }
  }
  const notesTodo = planned.some((action) => action.action === "todo.add");
  const names = context.brands.map((brand) => brand.displayName);
  // 查資料的回答本來就有「已成交」「都完成了」這類字（票 #419）：查過就只拿掉講自己做完的那段。
  const known = [...names, ...(sentence.records ?? []).map((record) => record.text)];
  const filtered = sentence.queried ? withoutDoneTalk(said, known, planned) : withoutClaims(said, known, notesTodo);
  // 沒有動作就是在回答：答案裡的「寄」多半是資料（待辦原文），照原本的過濾就好。
  const spoken = planned.length === 0 ? filtered : withoutNoTool(filtered, names, planned, sentence.queried);
  const unkept = plan["unkept"] === true;
  const tell = (line: string): string => (unkept ? followedBy(line, UNKEPT_REPLY) : line);
  // 期限沒填要說，但他叫你做、你做不到的那句也不能被蓋掉。
  const noted = note === null ? spoken : `${DECLINING.test(spoken) ? spoken.replace(/[。！!]?$/, "。") : ""}${note}`;
  // 查過資料的那一句，事實不能被「要問哪一家」「期限沒填」蓋掉。
  const added = problem === null && note === null ? null : `${problem ?? ""}${note ?? ""}`;
  const reply = tell(sentence.queried && added !== null ? followedBy(spoken, added) : (problem === null ? noted : `${problem}${note ?? ""}`));
  const silent = reply === "" && planned.length === 0 && sentence.cards === 0;
  // 有東西沒照做就沒有「做完那句」：模型以為全做了。
  const backed = planned.length === 0 || problem !== null ? "" : withoutUnbacked(said, known, planned, sentence.queried);
  const acted = withoutNoTool(backed, names, planned, sentence.queried);
  const done = acted === "" || note === null ? acted : followedBy(acted, note);
  const asker = planned.length > 0 || silent ? null : added === null ? "model" : asking;
  return {
    ...(asker === null ? {} : { ask: asker }),
    reply: silent ? (sentence.queried ? NOT_FOUND_REPLY : NOTHING_REPLY) : reply,
    doneReply: done === "" ? "" : tell(done),
    notes: planned.length === 0 ? "" : tell(added ?? ""),
    ...(added === null ? {} : { program: added }),
    ...(unkept ? { after: UNKEPT_REPLY } : {}),
    actions: planned,
  };
}
