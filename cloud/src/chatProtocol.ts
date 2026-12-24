/**
 * 票 #374：Missy 對話。這裡是純函式：請求怎麼收、給模型看什麼、模型回的東西哪些算數。
 * 雲端只聽懂，不寫業務資料、不存對話內容；模型輸出是不可信資料。
 */

import capabilities from "../../contract/ai-capabilities.json";
import { MAX_BRAND_DISPLAY_NAME_CHARS, normalizeBrandDisplayName } from "./brands";
import { MAX_CONTACT_NAME_CHARS, MAX_CONTACT_TITLE_CHARS } from "./contacts";
import { MAX_DEAL_SHORT_NAME_CHARS, normalizeDealShortName } from "./deals";
import { dueWithinTable, MAX_TODO_TEXT_CHARS } from "./chatTodos";
import { formatDateTable } from "./draftProtocol";
import { MASKED_PHONE } from "./phoneMask";
import { toTaiwanTraditional } from "./providers/opencc";
import type { ChatRecordKind } from "./chatDirectory";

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

export interface ChatTurn {
  readonly role: "user" | "missy";
  readonly text: string;
}

export interface ChatContext {
  readonly turns: readonly ChatTurn[];
  /** 這個帳號的品牌（雲端自己讀的）。 */
  readonly brands: readonly { readonly brandId: string; readonly displayName: string }[];
  /** 打開對話時所在的品牌；不是這個帳號的就當沒有。 */
  readonly currentBrandId?: string;
  /** 換算「下週三」用的現在時間；沒給就是呼叫當下。 */
  readonly now?: Date;
  /** 最近幾則訊息裡的卡片，照畫面由上到下（票 #420）。 */
  readonly recentCards?: readonly ShownCard[];
}

export interface ShownCard {
  readonly kind: ChatRecordKind;
  readonly id: string;
  /** 1＝最近一次拿出的。 */
  readonly turnsAgo: number;
}

/** 給模型看的一張卡：刪掉的沒有名稱，代號解不回任何東西。 */
export interface ChatShownEntry {
  readonly message: number;
  readonly order: number;
  readonly kind: ChatRecordKind;
  readonly code?: string;
  readonly name?: string;
  readonly brand?: string;
  readonly deal?: string;
  readonly due?: string;
  readonly done?: boolean;
  readonly deleted?: boolean;
}

/** 代號指的那一筆。 */
export interface ChatTarget {
  readonly brandIds: readonly string[];
  /** 掛在哪個商機；沒有是空字串。 */
  readonly dealId: string;
  readonly dealName: string;
}

export interface ChatRecordText {
  readonly brandIds: readonly string[];
  readonly text: string;
}

/** 一次帶幾則對話、每則幾個字；超過丟最舊的。手機用同一組數字（ChatLimits）。 */
export const MAX_CHAT_MESSAGES = 12;
export const MAX_CHAT_MESSAGE_CHARS = 2000;

export type ChatTurnsCheck =
  | { readonly ok: true; readonly turns: readonly ChatTurn[] }
  | { readonly ok: false; readonly reason: string };

/** 最後一則是使用者這次打的話：太長就擋下請他縮短；更早的只是背景，太長就截掉後面。 */
export function chatTurns(messages: readonly ChatTurn[]): ChatTurnsCheck {
  const last = messages.at(-1);
  if (last === undefined || last.role !== "user" || last.text.trim().length === 0) {
    return { ok: false, reason: "最後一則必須是你打的話" };
  }
  if ([...last.text].length > MAX_CHAT_MESSAGE_CHARS) {
    return { ok: false, reason: `一次最多 ${MAX_CHAT_MESSAGE_CHARS} 字，請縮短後再送` };
  }
  const turns = messages
    .slice(-MAX_CHAT_MESSAGES)
    .map((turn) => ({ role: turn.role, text: [...turn.text].slice(0, MAX_CHAT_MESSAGE_CHARS).join("") }));
  return { ok: true, turns };
}

export const MAX_CHAT_ACTIONS = 5;

export type ChatPlannedAction =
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
    };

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
  readonly actions: readonly ChatPlannedAction[];
}

/** 給模型指名品牌用的短代號；照清單順序，只在這一次呼叫裡有效。 */
const brandCode = (index: number): string => `b${index + 1}`;

/** 包成 JSON：使用者打的換行或引號冒充不了另一則對話。 */
export function buildChatUserMessage(context: ChatContext, shown: readonly ChatShownEntry[] = []): string {
  const current = context.brands.findIndex((brand) => brand.brandId === context.currentBrandId);
  return JSON.stringify({
    dates: formatDateTable(context.now ?? new Date()),
    brands: context.brands.map((brand, index) => ({ code: brandCode(index), name: brand.displayName })),
    ...(current < 0 ? {} : { currentBrand: brandCode(current) }),
    ...(shown.length === 0 ? {} : { shown }),
    conversation: context.turns.map((turn) => ({ from: turn.role, text: turn.text })),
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
const dueDroppedReply = (words: string): string => `${words === "" ? "" : `「${words}」`}我不確定是哪一天，期限先沒填。`;
const overLimitReply = (left: number): string => `一次最多做 ${MAX_CHAT_ACTIONS} 件事，還有 ${left} 件沒做，再跟我說一次。`;
const GONE_REPLY = "找不到你指的那一筆，可能已經刪掉了。";
const NOTHING_REPLY = "我還沒做任何事。可以再說一次你要什麼嗎？";
const NOT_FOUND_REPLY = "我沒查到可以回答的，換個說法再問一次。";

/**
 * 做完的話只能由手機依實際結果寫。模型的說法列不完，所以反著守：
 * 講到動作的一段，只有看得出是提問、做不到或邀請時才留下。
 */
const ACTION_WORD = /新增|建|加|開始|開啟|開好|打開|錄|收音|更新|刪|移除|改|寄|記|存|弄|列入|放進|寫入|登記|設定|處理|完成|搞定|好了|在[^，,。]*清單|清單[^，,。]*了/;
/** 出現這些就是在講結果，「想、要、可以」之類的字救不回來。 */
const RESULT_WORD = /已|了(?!解)|完成|成功|搞定|好了|正在/;
const INVITING = /想|要|請|可以|能|如果|還是|需要|是否/;
const DECLINING = /不能|不會|不行|不了|不到|不在|不支援|還不|無法|沒辦法|沒有辦法|自己/;
/** 「先幫你記成待辦」：這一則真的要記待辦時是實話，手機接著就寫。 */
const NOTED_TODO = /記(?:成|為|進|到|下)?待辦/;
/** 「新增品牌」後面不接名字＝在介紹能做什麼，不是在說某一家。 */
const CAPABILITY = /新增品牌(?=[、或和與及。！!]|$)/;

/** 品牌名裡的字（建、記、清單…）不是動作：比對前先遮掉已知的名字。 */
function claimsDone(clause: string, brandNames: readonly string[], notesTodo: boolean): boolean {
  const masked = withoutNames(clause, brandNames);
  if (!ACTION_WORD.test(masked) || /[？?]$|嗎/.test(masked) || DECLINING.test(masked)) return false;
  if (notesTodo && NOTED_TODO.test(masked) && !RESULT_WORD.test(masked)) return false;
  return RESULT_WORD.test(masked) || !(INVITING.test(masked) || CAPABILITY.test(masked));
}

/** 一句裡點名三樣以上能做的事、又沒有講結果：是在介紹能力，逗號切開的每一段都不算宣稱。 */
const listsCapabilities = (sentence: string): boolean =>
  !RESULT_WORD.test(sentence) && CHAT_CATALOG.filter((entry) => sentence.includes(entry.label)).length >= 3;

/** 「建議、參加、增加、記錄、記得」裡的字不是在做事。 */
const ADD = "(?<![參增追])加";
const BUILD = "建(?!議)";
const NOTE = "記(?![得錄者])";

/** Missy 講自己：「我／幫你／替你」，中間可以夾「已經、先、把…」（「幫我記的」是在講他自己）。 */
const SELF = "(?:(?<![幫替給讓叫請跟])我|幫你|替你)(?:已經|已|先|也|都|剛剛|剛|就|正在|這邊|幫你|替你|把[^，,。]{0,12}?)*";
/** 清單上沒有任何動作做得到的那幾個字（票 #420）。 */
const NO_TOOL = "寄|刪|移除";
const NO_TOOL_WORD = new RegExp(NO_TOOL);
const SELF_NO_TOOL = new RegExp(`${SELF}(?:${NO_TOOL})`);
const SELF_DID = new RegExp(
  SELF +
    `(?:新增|${BUILD}|加|開始|開啟|開好|打開|錄|收音|更新|刪|移除|改|寄|${NOTE}|存|弄|列入|放進|寫入|登記|設定|處理|搞定|完成|送|排(?!在))`,
);
const DONE_SUFFIX = /[加建記改開弄](?:好|進去|下來)/;

/** 這一輪的動作用哪些動詞講結果。 */
const ACTION_VERBS: Readonly<Record<ChatPlannedAction["action"], string>> = {
  "todo.add": `新增|${ADD}|${NOTE}|${BUILD}|列入|放進`,
  "brand.create": `新增|${ADD}|${BUILD}`,
  "contact.create": `新增|${ADD}|${BUILD}`,
  "deal.create": `新增|${ADD}|${BUILD}|開(?![會始])`,
  "brand.rename": "改(?!版)",
  "recording.start": "開始|開啟|打開|開好|(?<![紀記])錄",
  "dealUpdate.submit": "更新|送出",
};

/** 遮掉名字裡的字再比；長的先遮，短名不會把長名切開。 */
const withoutNames = (clause: string, names: readonly string[]): string =>
  [...names]
    .sort((a, b) => b.length - a.length)
    .reduce((text, name) => (name.length < 2 ? text : text.replaceAll(name, "〇")), clause);

const clausesOf = (reply: string): string[] => reply.match(/[^，,。！!？?；;\n]+[，,。！!？?；;]*/g) ?? [];

const tidy = (clauses: readonly string[]): string => clauses.join("").replace(/[，,；;]$/, "。");

/**
 * 查過資料的那一句（票 #419）：事實照模型說，「已完成」「已寄出」是在講資料；只拿掉
 * Missy 說自己做完的、以及用這一輪動作的動詞講結果的那一小段。分不出來就留著。
 * `names` 是品牌名和這次查到的商機、待辦、聯絡人文字：裡面的字（建置、加盟）不是動作。
 */
function withoutDoneTalk(reply: string, names: readonly string[], actions: readonly ChatPlannedAction[]): string {
  const verbs = actions.map((action) => ACTION_VERBS[action.action]).join("|");
  const claimed = (clause: string): boolean => {
    const masked = withoutNames(clause, names);
    if (/[？?]$|嗎/.test(masked) || DECLINING.test(masked)) return false;
    const resulted = RESULT_WORD.test(masked) || DONE_SUFFIX.test(masked);
    if (!resulted) return false;
    // 「你上週加過的」是在講他做過的事；「加到你的待辦」的你不是做事的人。
    return SELF_DID.test(masked) || (verbs !== "" && new RegExp(verbs).test(masked) && !/(?<![幫替到進])你(?!的)/.test(masked));
  };
  const clauses = clausesOf(reply);
  const kept = clauses.filter((clause) => !claimed(clause));
  return kept.length === clauses.length ? reply : tidy(kept);
}

/**
 * 每一筆都寫成功手機才顯示的那句（票 #420）：講這一輪動作的話到時候是真的，照留；
 * 只拿掉清單上這一輪沒有的動作宣稱（寄出、刪除這類）。
 */
function withoutUnbacked(reply: string, names: readonly string[], actions: readonly ChatPlannedAction[], queried: boolean): string {
  const verbs = new RegExp(actions.map((action) => ACTION_VERBS[action.action]).join("|"));
  const notesTodo = actions.some((action) => action.action === "todo.add");
  const unbacked = (clause: string): boolean => {
    const masked = withoutNames(clause, names);
    if (verbs.test(masked)) return false;
    if (!queried) return claimsDone(clause, names, notesTodo);
    if (/[？?]$|嗎/.test(masked) || DECLINING.test(masked)) return false;
    return SELF_DID.test(masked) && (RESULT_WORD.test(masked) || DONE_SUFFIX.test(masked));
  };
  const clauses = clausesOf(reply);
  const kept = clauses.filter((clause) => !unbacked(clause));
  return kept.length === clauses.length ? reply : tidy(kept);
}

/** 照抄的內容：在引號裡，或前面先講了「記、加」而中間沒有另起一件事。「已寄合約，也記下了」不是。 */
const withoutCopies = (clause: string, copies: readonly string[]): string =>
  copies.reduce((text, copy) => {
    const unquoted = text.replaceAll(`「${copy}」`, "〇");
    const at = unquoted.indexOf(copy);
    const cited = at >= 0 && /[記加列放建開](?:[下好]了?|了)?[^已了也並又]*$/.test(unquoted.slice(0, at));
    return cited ? unquoted.replace(copy, "〇") : unquoted;
  }, clause);

/**
 * 寄出、刪除、移除清單上沒有（票 #420）：和做得到的事講在同一段也拿掉。查過資料的那一輪只拿掉
 * Missy 講自己的（「報價單 12/20 已寄出」是資料）；沒查的整段看，`copies` 是這一輪要寫進去的字。
 */
function withoutNoTool(reply: string, brandNames: readonly string[], actions: readonly ChatPlannedAction[], queried: boolean): string {
  const copies = actions.flatMap((action) =>
    action.action === "todo.add" ? [action.text] : action.action === "deal.create" ? [action.shortName] : [],
  );
  const claimed = (clause: string): boolean => {
    const masked = withoutNames(clause, brandNames);
    if (/[？?]$|嗎/.test(masked) || DECLINING.test(masked)) return false;
    const about = SELF_NO_TOOL.test(masked) || (!queried && NO_TOOL_WORD.test(withoutCopies(masked, copies)));
    return about && (RESULT_WORD.test(masked) || !INVITING.test(masked));
  };
  const clauses = clausesOf(reply);
  const kept = clauses.filter((clause) => !claimed(clause));
  return kept.length === clauses.length ? reply : tidy(kept);
}

/** 查到的答案接上手機要補的那句；要補的是提問時，原句裡的提問拿掉（整段只問一個）。 */
function followedBy(spoken: string, added: string): string {
  const facts = /[？?]/.test(added) ? clausesOf(spoken).filter((clause) => !/[？?]|嗎/.test(clause)).join("") : spoken;
  const said = facts.replace(/[，,；;]$/, "");
  return `${said === "" || /[。！!？?]$/.test(said) ? said : `${said}。`}${added}`;
}

/** 沒有宣稱就照原句；有的話只留下提問與做不到，連「好的」這類附和也一起拿掉。 */
function withoutClaims(reply: string, brandNames: readonly string[], notesTodo: boolean): string {
  if ((reply.match(/[^。！!？?]+/g) ?? []).every(listsCapabilities)) return reply;
  const clauses = clausesOf(reply);
  if (!clauses.some((clause) => claimsDone(clause, brandNames, notesTodo))) return reply;
  const kept = clauses.filter(
    (clause) =>
      !claimsDone(clause, brandNames, notesTodo) &&
      (/[？?]|嗎/.test(clause) || DECLINING.test(clause) || (notesTodo && NOTED_TODO.test(clause))),
  );
  return tidy(kept);
}

/** Missy 上一次說的話裡有沒有提到這個名字：沒問過同名，就不接受「還是要」。 */
function askedAbout(name: string, turns: readonly ChatTurn[]): boolean {
  const last = turns.filter((turn) => turn.role === "missy").at(-1);
  return last !== undefined && fold(last.text).folded.includes(fold(name).folded);
}

/**
 * 比對用的摺疊字串：忽略空白、全半形與大小寫、台／臺。`at[i]` 是第 i 個單位在原文的第幾個字，
 * 對到了才切得回使用者原本打的那一段。
 */
function fold(text: string): { readonly folded: string; readonly chars: readonly string[]; readonly at: readonly number[] } {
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
  | { readonly ok: false; readonly reply: string };

const bare = (text: string): string => fold(text).folded.replace(/[\p{P}\p{S}]/gu, "");

/** 整句只有名字、Missy 上一句也不是在問名字：他沒說要做什麼，模型猜的不算。 */
function onlyNamed(name: string, turns: readonly ChatTurn[]): boolean {
  const latest = turns.at(-1);
  if (latest === undefined || bare(latest.text) !== bare(name)) return false;
  const asked = turns.filter((turn) => turn.role === "missy").at(-1)?.text ?? "";
  return !(/[？?]|嗎/.test(asked) && /品牌|聯絡人|商機|待辦|名|哪一|什麼事/.test(asked));
}

function brandCreate(fields: Record<string, unknown> | null, context: ChatContext): Materialized {
  const raw = fields?.["displayName"];
  if (typeof raw !== "string") return { ok: false, reply: ASK_NAME_REPLY };
  const typed = typedByUser(raw, context.turns);
  const name = normalizeBrandDisplayName(typed ?? "");
  if (!name.ok) return { ok: false, reply: name.problem === "too_long" ? NAME_TOO_LONG_REPLY : ASK_NAME_REPLY };
  if (onlyNamed(name.value, context.turns)) return { ok: false, reply: `你是要新增品牌「${name.value}」嗎？` };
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
  if (brandIds.length === 0) return { ok: false, reply: ASK_WHICH_REPLY };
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
): { readonly ok: true; readonly brand: NamedBrand } | { readonly ok: false; readonly reply: string } {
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
    if (match === undefined) return { ok: false, reply: `還沒有「${said.trim()}」這個品牌，要先新增嗎？` };
    if (others.length > 0) return { ok: false, reply: `「${name}」要${verb}在${which(matches.map((brand) => brand.brandId))}？` };
    return { ok: true, brand: { brandId: match.brandId } };
  }
  if (target !== undefined) {
    const [only, ...more] = target.brandIds;
    if (only !== undefined && more.length === 0) return { ok: true, brand: { brandId: only } };
    return { ok: false, reply: `「${name}」要${verb}在${more.length > 0 ? which(target.brandIds) : "哪個品牌"}？` };
  }
  const [onlyNew, ...moreNew] = creating;
  if (onlyNew !== undefined && moreNew.length === 0) return { ok: true, brand: { newName: onlyNew } };
  const inferred =
    context.brands.find((_brand, index) => brandCode(index) === fields["brandCode"]) ??
    context.brands.find((brand) => brand.brandId === context.currentBrandId);
  return inferred === undefined
    ? { ok: false, reply: `「${name}」要${verb}在哪個品牌？` }
    : { ok: true, brand: { brandId: inferred.brandId } };
}

function contactCreate(fields: Record<string, unknown> | null, context: ChatContext, creating: readonly string[], { target }: Pointed): Materialized {
  const raw = fields?.["name"];
  const name = typeof raw === "string" ? (typedByUser(raw, context.turns)?.trim() ?? "") : "";
  if (fields === null || name === "") return { ok: false, reply: ASK_CONTACT_NAME_REPLY };
  if ([...name].length > MAX_CONTACT_NAME_CHARS) return { ok: false, reply: CONTACT_NAME_TOO_LONG_REPLY };
  if (onlyNamed(name, context.turns)) return { ok: false, reply: `你是要新增聯絡人「${name}」嗎？` };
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
  if (onlyNamed(name.value, context.turns)) return { ok: false, reply: `你是要在這個品牌開商機「${name.value}」嗎？` };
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
  const copies = data.map(bare).filter((copy) => [...copy].length >= 2).sort((a, b) => b.length - a.length);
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

function todoAdd(fields: Record<string, unknown> | null, context: ChatContext, creating: readonly string[], { target, records }: Pointed): Materialized {
  const raw = fields?.["text"];
  const text = typeof raw === "string" ? toTaiwanTraditional(raw.trim()).replaceAll(MASKED_PHONE, "電話") : "";
  if (fields === null || text === "" || [...text].length > MAX_TODO_TEXT_CHARS) return { ok: false, reply: ASK_TODO_REPLY };
  const where = namedBrand(fields, text, "記", context, creating, target);
  const brandId = where.ok && "brandId" in where.brand ? where.brand.brandId : "";
  const data = records.flatMap((record) => (record.brandIds.includes(brandId) ? [record.text] : []));
  if (!todoWords(text, context, data, brandId)) return { ok: false, reply: ASK_TODO_REPLY };
  if (onlyNamed(text, context.turns)) return { ok: false, reply: `你是要新增待辦「${text}」嗎？` };
  if (!where.ok) return where;
  // 他講時間用的那幾個字：有講但換不成日期表裡的某一天，或模型給了日期卻沒附原話，就說明沒填。
  const words = typeof fields["dueWords"] === "string" ? (typedByUser(fields["dueWords"], context.turns)?.trim() ?? "") : "";
  const dueDate = words === "" ? "" : dueWithinTable(fields["dueDate"], context.now ?? new Date());
  const dealName = typedField(fields["dealName"], context, MAX_DEAL_SHORT_NAME_CHARS);
  // 指到的那一筆掛在某個商機：沒有另外指名別的商機就掛同一個。
  const same = target !== undefined && target.brandIds.includes(brandId) && (dealName === "" || bare(dealName) === bare(target.dealName));
  const action: DraftedAction = { action: "todo.add", brand: where.brand, text, dueDate, dealName, dealId: same ? target.dealId : "" };
  const dropped = dueDate === "" && (words !== "" || (typeof fields["dueDate"] === "string" && fields["dueDate"] !== ""));
  return dropped ? { ok: true, action, note: dueDroppedReply(words) } : { ok: true, action };
}

/** 模型這一個動作指的那一筆（沒指就沒有）與看得到的資料。 */
interface Pointed {
  readonly target?: ChatTarget | undefined;
  readonly records: readonly ChatRecordText[];
}

type Materializer = (fields: Record<string, unknown> | null, context: ChatContext, creating: readonly string[], pointed: Pointed) => Materialized;

const MATERIALIZERS: Readonly<Record<string, Materializer>> = {
  "brand.create": brandCreate,
  "contact.create": contactCreate,
  "deal.create": dealCreate,
  "todo.add": todoAdd,
  "brand.rename": brandRename,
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
      const what = action.action === "deal.create" ? action.shortName : action.action === "todo.add" ? action.text : action.name;
      // 同一家不同商機、或指著不同的兩筆（兩位聯絡人）的同一句話是兩件事。
      const deal = action.action === "todo.add" ? `${action.dealId}:${pointed}` : "";
      return `${action.action}:${where}:${deal}:${fold(what).folded}`;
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
  if (action.action === "todo.add") return 2;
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
  const entries = (Array.isArray(plan["actions"]) ? plan["actions"] : []).map(asObject);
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
      continue;
    }
    const code = targetCode(item);
    const target = code === "" ? undefined : (sentence.targets?.get(code) ?? null);
    // 指的那一筆沒了就不做，不退到別筆。
    if (target === null) {
      problem ??= GONE_REPLY;
      continue;
    }
    const result = materialize(asObject(item?.["fields"]), context, [...new Set(creating)], { target, records: sentence.records ?? [] });
    if (result.ok) {
      actions.push(result.action);
      pointed.set(result.action, code);
      note ??= result.note ?? null;
    } else problem ??= result.reply;
  }
  const result = ordered(actions, pointed);
  if (result.left > 0) problem ??= overLimitReply(result.left);
  const said = typeof plan["reply"] === "string" ? toTaiwanTraditional(plan["reply"].trim()) : "";
  const planned = placed(result.actions);
  const notesTodo = planned.some((action) => action.action === "todo.add");
  const names = context.brands.map((brand) => brand.displayName);
  // 查資料的回答本來就有「已成交」「都完成了」這類字（票 #419）：查過就只拿掉講自己做完的那段。
  const known = [...names, ...(sentence.records ?? []).map((record) => record.text)];
  const filtered = sentence.queried ? withoutDoneTalk(said, known, planned) : withoutClaims(said, known, notesTodo);
  // 沒有動作就是在回答：答案裡的「寄」多半是資料（待辦原文），照原本的過濾就好。
  const spoken = planned.length === 0 ? filtered : withoutNoTool(filtered, names, planned, sentence.queried);
  // 期限沒填要說，但他叫你做、你做不到的那句也不能被蓋掉。
  const noted = note === null ? spoken : `${DECLINING.test(spoken) ? spoken.replace(/[。！!]?$/, "。") : ""}${note}`;
  // 查過資料的那一句，事實不能被「要問哪一家」「期限沒填」蓋掉。
  const added = problem ?? note;
  const reply = sentence.queried && added !== null ? followedBy(spoken, added) : (problem ?? noted);
  const silent = reply === "" && planned.length === 0 && sentence.cards === 0;
  // 有東西沒照做就沒有「做完那句」：模型以為全做了。
  const backed = planned.length === 0 || problem !== null ? "" : withoutUnbacked(said, known, planned, sentence.queried);
  const done = withoutNoTool(backed, names, planned, sentence.queried);
  return {
    reply: silent ? (sentence.queried ? NOT_FOUND_REPLY : NOTHING_REPLY) : reply,
    doneReply: note === null || done === "" ? done : followedBy(done, note),
    notes: planned.length === 0 ? "" : (problem ?? note ?? ""),
    actions: planned,
  };
}
