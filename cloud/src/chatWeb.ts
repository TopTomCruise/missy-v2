/**
 * 票 #530：對話裡的網址。
 * 決定「讀哪個網址、記還是只回答」的是對話模型，它只看得到使用者打的話；
 * 網頁由程式抓、交給讀網頁模型，回來的只有回答的字或公司資料條目。
 */
import { CompanyInfoSourceKind } from "../../contract/gen/ts/missy/v2/company_info_pb.js";
import { bestExcerptTurn, COMPANY_INFO_OLD_APP_REPLY, groundedIn, type CompanyInfoPlanned } from "./chatCompanyInfo";
import { taipeiDay } from "./chatLookups";
import type { ChatContext } from "./chatProtocol";
import {
  COMPANY_INFO_DEFAULT_CATEGORY,
  MAX_COMPANY_INFO_CATEGORY_CHARS,
  MAX_COMPANY_INFO_CONTENT_CHARS,
  MAX_COMPANY_INFO_EXCERPT_CHARS,
  MAX_COMPANY_INFO_ITEMS_PER_BATCH,
  MAX_COMPANY_INFO_SOURCE_LABEL_CHARS,
  MAX_COMPANY_INFO_SOURCE_REF_CHARS,
  extractSearchTerms,
  type CompanyInfoDraftInput,
} from "./companyInfo";
import type { TokenUsage } from "./draftProtocol";
import type { TraceId, WorkspaceId } from "./ids";
import { decodedLink, maskPhones, urlHasPhone, urlPhoneHider } from "./phoneMask";
import type { WebReaderClient } from "./providers/llm";
import { toTaiwanTraditional } from "./providers/opencc";
import { parseWebUrl, type WebPage, type WebPageProblem, type WebPageReader } from "./providers/webPage";
import { MAX_WEB_REPLY_CHARS, type WebReading } from "./webReading";

/** 一句話裡抓網頁（含相關頁）最多花多久。 */
export const WEB_FETCH_BUDGET_MS = 25_000;
export const MAX_RELATED_PAGES = 3;

export const WEB_WHICH_URL_REPLY = "要讀哪個網址？把網址貼給我。";
export const WEB_PHONE_IN_URL_REPLY = "這個網址裡有一串像電話的數字，我沒有送出去，所以讀不了。可以把內容直接貼給我。";
export const WEB_UNAVAILABLE_REPLY = "我現在還讀不了網頁。可以把內容直接貼給我。";
export const WEB_NOT_READ_REPLY = "網頁讀到了，但我現在整理不出來。稍後再貼一次。";
export const WEB_NOTHING_TO_SAVE_REPLY = "網頁上沒有看到可以記的公司或產品資料。";

export const WEB_PROBLEM_REPLIES: Readonly<Record<WebPageProblem, string>> = {
  blocked: "這個網址我不能讀。請貼公開網站的網址。",
  unreachable: "這個網頁抓不到。請確認網址，或稍後再貼一次。",
  slow: "這個網頁回應太慢，我沒讀完。稍後再貼一次。",
  too_large: "這個網頁太大，我讀不了。可以改貼單一產品頁，或直接貼文字。",
  login: "這個網頁要登入才看得到，我讀不到。可以把內容直接貼給我。",
  empty: "這個網頁讀不到文字。可以把內容直接貼給我。",
  not_page: "這個網址不是一般網頁，我讀不了。可以把內容直接貼給我。",
};

export interface ChatWeb {
  readonly pages: WebPageReader;
  readonly reader: WebReaderClient;
}

export interface ChatWebAsk {
  readonly url: string;
  readonly use: "save" | "answer";
}

/** 收尾工具的 `web`；缺欄位或看不懂就當沒要讀。 */
export function webAskOf(final: Record<string, unknown>): ChatWebAsk | null {
  const web = final["web"];
  if (typeof web !== "object" || web === null) return null;
  const { url, use } = web as Record<string, unknown>;
  return typeof url === "string" && url.trim() !== "" && (use === "save" || use === "answer") ? { url, use } : null;
}

const TYPED_URL = /(?:https?:\/\/)?(?:[a-z0-9-]+\.)+[a-z]{2,}(?::\d+)?(?:[/?#][^\s<>"'，。！？、；：「」『』（）《》【】]*)?/gi;
const TRAILING = /[.,;:!?)\]}*`]+$/;
/** 明寫了別的協定（ftp:// 之類）。 */
const OTHER_SCHEME = /\b(?!https?:\/\/)[a-z][a-z0-9+.-]*:\/\//i;

const sameTarget = (url: URL): string => `${url.host}${url.pathname.replace(/\/+$/, "")}${url.search}`;

/**
 * 模型給的網址只用來找他打的是哪一個：回傳的是他打的那一個，沒打過就是 null。
 * 網址後面常直接接中文或句點，切掉再比一次。
 */
export function typedUrl(wanted: string, turns: ChatContext["turns"]): string | null {
  // 模型看到的是代號：直接對回他打的那一個，抓的仍是原網址。
  const hider = urlPhoneHider();
  for (const turn of turns) hider.hide(turn.text);
  const hidden = hider.urlOf(wanted);
  if (hidden !== null) return turns.some((turn) => turn.role === "user" && turn.text.includes(hidden)) ? hidden : null;
  const target = parseWebUrl(wanted);
  if (target === null) return null;
  for (let index = turns.length - 1; index >= 0; index -= 1) {
    const turn = turns[index]!;
    if (turn.role !== "user") continue;
    for (const match of turn.text.matchAll(TYPED_URL)) {
      const found = match[0];
      // http(s) 會包在比到的字裡；前面還接著「://」的是別的協定，不能當網頁讀。
      if (turn.text.slice(0, match.index).endsWith("://")) continue;
      for (const candidate of [found, found.replace(TRAILING, ""), found.replace(/[^\x21-\x7e].*$/u, "").replace(TRAILING, "")]) {
        const url = parseWebUrl(candidate);
        if (url !== null && sameTarget(url) === sameTarget(target)) return candidate;
      }
    }
  }
  return null;
}

const clip = (value: string, max: number): string => [...value.trim()].slice(0, max).join("");

/** 百分比編碼解回原字；解出空白、控制字元（例如換行）或格式不合法就照原樣。 */
function decoded(value: string, decode: (value: string) => string): string {
  try {
    const plain = decode(value);
    return /[\s\p{C}]/u.test(plain) ? value : plain;
  } catch {
    return value;
  }
}

/** 出處顯示的網址：拿掉協定，中文路徑照原字。 */
export function shownUrl(raw: string): string {
  const url = new URL(raw);
  const whole = `${url.host}${url.pathname === "/" ? "" : url.pathname}${url.search}`;
  const readable = decoded(whole, decodeURI);
  return [...readable].length <= MAX_COMPANY_INFO_SOURCE_LABEL_CHARS ? readable : `${clip(readable, MAX_COMPANY_INFO_SOURCE_LABEL_CHARS - 1)}…`;
}

const pageWords = (page: WebPage): string => `${page.title}\n${page.text}`;

/**
 * 完整的數字或代碼：英數連成的一整段（中間的 . - _ / 算同一段，數字前的負號也算），要含數字。
 * 寫進公司資料的每一段都要在網頁原文上原樣找得到，沒有例外（票 #530）。
 */
const NUMBER_OR_CODE = /(?:(?<![A-Z0-9])-(?=\d))?[A-Z0-9]+(?:[._/-][A-Z0-9]+)*/g;
const numbersAndCodes = (words: string): string[] =>
  (
    words
      .normalize("NFKC")
      .toUpperCase()
      .replace(/[\u2010-\u2015\u2212]/g, "-")
      .replace(/(?<=\d),(?=\d{3})/g, "")
      .match(NUMBER_OR_CODE) ?? []
  ).filter((token) => /\d/.test(token));

export function wholeOnPage(value: string, source: string): boolean {
  const written = new Set(numbersAndCodes(source));
  return numbersAndCodes(value).every((token) => written.has(token));
}

/** 這一則出自哪一頁：短標與內容的數字、代碼和大部分的字都要在同一頁上；符合的裡面挑字最接近的。 */
function pageOf(category: string, content: string, pages: readonly WebPage[]): WebPage | null {
  const wanted = extractSearchTerms(content);
  let best: WebPage | null = null;
  let bestScore = -1;
  for (const page of pages) {
    if (!groundedIn(content, pageWords(page)) || !wholeOnPage(`${category}\n${content}`, pageWords(page))) continue;
    const terms = new Set(extractSearchTerms(pageWords(page)));
    const score = wanted.filter((term) => terms.has(term)).length;
    if (score > bestScore) {
      best = page;
      bestScore = score;
    }
  }
  return best;
}

type ReadItems = Extract<WebReading, { kind: "read" }>["items"];

function companyInfoFrom(items: ReadItems, pages: readonly WebPage[], now: Date): { readonly drafts: readonly CompanyInfoDraftInput[]; readonly note: string } {
  const drafts: CompanyInfoDraftInput[] = [];
  let unmatched = 0;
  let long = 0;
  for (const item of items.slice(0, MAX_COMPANY_INFO_ITEMS_PER_BATCH)) {
    const content = toTaiwanTraditional(item.content).trim();
    if ([...content].length > MAX_COMPANY_INFO_CONTENT_CHARS) {
      long += 1;
      continue;
    }
    const category = clip(toTaiwanTraditional(item.category), MAX_COMPANY_INFO_CATEGORY_CHARS) || COMPANY_INFO_DEFAULT_CATEGORY;
    const page = pageOf(category, content, pages);
    if (page === null) {
      unmatched += 1;
      continue;
    }
    const lines = page.text.split("\n").map((text) => ({ role: "user" as const, text }));
    drafts.push({
      category,
      content,
      source: {
        kind: CompanyInfoSourceKind.URL,
        label: shownUrl(page.url),
        ref: clip(page.url, MAX_COMPANY_INFO_SOURCE_REF_CHARS),
        date: taipeiDay.format(now),
        excerpt: clip(bestExcerptTurn(content, lines), MAX_COMPANY_INFO_EXCERPT_CHARS),
      },
    });
  }
  const over = Math.max(0, items.length - MAX_COMPANY_INFO_ITEMS_PER_BATCH);
  const note = [
    unmatched > 0 ? `有 ${unmatched} 則跟網頁對不上，沒有記。` : "",
    long > 0 ? `有 ${long} 則超過 ${MAX_COMPANY_INFO_CONTENT_CHARS} 字，沒有記。` : "",
    over > 0 ? `一次最多記 ${MAX_COMPANY_INFO_ITEMS_PER_BATCH} 則，還有 ${over} 則沒記。` : "",
  ].join("");
  return { drafts, note };
}

/**
 * 回答裡算網址的字：帶協定的、「www.」開頭的、常見結尾的網域（型號、檔名不算）；信箱不算。
 * 路徑和查詢的中文一起算，到空白、引號、括號或中文標點為止。
 */
const LINK =
  /(?<![@A-Za-z0-9._-])(?:https?:\/\/[^\s，。！？、；：「」『』（）()《》【】<>"']+|(?:www\.(?:[A-Za-z0-9-]+\.)+[A-Za-z]{2,}|(?:[A-Za-z0-9-]+\.)+(?:(?:com|net|org|tw|cn|hk|jp|io|co|me|cc|app|shop|store|info|biz|asia|site|online|xyz|ai|dev|example)(?![A-Za-z0-9-])|[A-Za-z]{2,}(?=\/)))(?::\d+)?(?:[/?#][^\s，。！？、；：「」『』（）()《》【】<>"']*)?)/g;
/** 緊跟在英數後面的中文是接著說的話（「…/products有寫」）；跟在「/」「=」後面的是網址的一部分。 */
const SPOKEN_AFTER = /(?<=[A-Za-z0-9])\p{Script=Han}[^/.?&=%]*$/u;
const BRACKETED = /[（(【[]([^（）()【】[\]]*)[）)】\]]/g;
/** 網址拿掉後懸著的「某某：」。 */
const DANGLING_LABEL = /(^|[\s，,。；;！!？?])[^\s，,。；;！!？?：:\d]{0,8}[：:]\s*$/u;

const linkKey = (link: string): string => {
  const url = parseWebUrl(link);
  // 中文路徑的編碼大小寫不分（WordPress 的連結是小寫「%e7」）。
  return url === null ? link.toLowerCase() : sameTarget(url).replace(/^www\./, "").replace(/%[0-9a-f]{2}/gi, (code) => code.toUpperCase());
};

/** 整條網址，和去掉後面接著說的話之後的網址。 */
const linkReadings = (match: string): readonly [string, string] => {
  const whole = match.replace(TRAILING, "");
  return [whole, whole.replace(SPOKEN_AFTER, "")];
};

/**
 * 回答裡的網址只留這次讀過的頁，和讀到的內容、連結裡真的有的（票 #530）：整條路徑和查詢都要一樣。
 * 其他的拿掉，同一行的字留著，只剩標籤的行整行拿掉。
 */
function onlyReadLinks(reply: string, readUrls: readonly string[], pages: readonly WebPage[]): string[] {
  const known = new Set(
    [
      ...readUrls,
      ...pages.flatMap((page) => [page.url, ...page.links.map((link) => link.url), ...(pageWords(page).match(LINK) ?? []).flatMap(linkReadings)]),
    ].map(linkKey),
  );
  const strip = (words: string): string =>
    words.replace(LINK, (match: string) => {
      const readings = linkReadings(match);
      return readings.some((link) => known.has(linkKey(link))) ? match : match.slice(readings[1].length);
    });
  const tidy = (words: string): string => words.replace(DANGLING_LABEL, "$1").replace(/[\s，,；;]+$/u, "");
  const kept: string[] = [];
  for (const line of reply.split("\n")) {
    if (strip(line) === line) {
      kept.push(line);
      continue;
    }
    const unbracketed = line.replace(BRACKETED, (group, inner: string) => {
      if (strip(inner) === inner) return group;
      const rest = tidy(strip(inner));
      return rest === "" ? "" : `${group[0]}${rest}${group.at(-1)}`;
    });
    const rest = tidy(strip(unbracketed));
    if (/[\p{L}\p{N}]/u.test(rest)) kept.push(rest);
    // 整行拿掉時，上一行若只是等著接網址的標籤也一起拿掉。
    else if (/^[^\d]{0,12}[：:]\s*$/u.test(kept.at(-1) ?? "")) kept.pop();
  }
  return kept;
}

/** 比對模型抄的出處行與程式寫的是不是同一句。 */
const sourceKey = (line: string): string => line.replace(/https?:\/\/|[\s・•*-]/g, "").replace(":", "：");

export interface ChatWebRequest {
  readonly ask: ChatWebAsk;
  readonly context: ChatContext;
  /** 沒有就是這台伺服器沒設定讀網頁。 */
  readonly web: ChatWeb | undefined;
  readonly workspaceId: WorkspaceId;
  readonly traceId: TraceId;
  readonly deadlineAt: number;
  readonly onProgress?: ((label: string) => void) | undefined;
}

export interface ChatWebAnswer {
  /** 要跟他說的話；記成功、沒有要補充的就是空字串。 */
  readonly said: string;
  readonly action?: CompanyInfoPlanned;
  readonly usage?: TokenUsage;
}

export async function answerFromWeb(request: ChatWebRequest): Promise<ChatWebAnswer> {
  const { ask, context, web } = request;
  const url = typedUrl(ask.url, context.turns);
  // 手機送出前把像電話的數字換成代號（票 #374）：網址裡有代號就不是他打的那個網址了。
  if ((url ?? ask.url).includes("〔電話")) return { said: WEB_PHONE_IN_URL_REPLY };
  if (url === null) return { said: OTHER_SCHEME.test(context.turns.at(-1)?.text ?? "") ? WEB_PROBLEM_REPLIES.blocked : WEB_WHICH_URL_REPLY };
  if (ask.use === "save" && context.acceptsCompanyInfo !== true) return { said: COMPANY_INFO_OLD_APP_REPLY };
  if (web === undefined) return { said: WEB_UNAVAILABLE_REPLY };

  request.onProgress?.("正在讀網頁");
  const fetchBy = Math.min(request.deadlineAt, Date.now() + WEB_FETCH_BUDGET_MS);
  const first = await web.pages.read(url, { deadlineAt: fetchBy });
  if (!first.ok) return { said: WEB_PROBLEM_REPLIES[first.problem] };

  // 「電話不送給模型」（票 #419）：換成代號，回來再換回原號碼。網址的代號與對話模型看到的同一套。
  const hider = urlPhoneHider();
  for (const turn of context.turns) hider.hide(turn.text);
  const numbers: string[] = [];
  const masked = (words: string): string => maskPhones(hider.hide(words), (number) => `〔電話${numbers.push(number)}〕`);
  const restored = (words: string): string => hider.restore(words.replace(/〔電話(\d+)〕/g, (whole, at: string) => numbers[Number(at) - 1] ?? whole));

  const pages: WebPage[] = [first.page];
  // 解不開的連結不給模型看；實際抓取仍用原連結。
  const links = first.page.links.flatMap((link, index) => {
    const at = new URL(link.url);
    const raw = `${at.pathname}${at.search}`;
    const readable = decodedLink(raw);
    return readable === null ? [] : [{ code: `l${index + 1}`, url: link.url, label: link.label, raw, readable }];
  });
  let usage: TokenUsage | undefined;
  const read = async (offered: typeof links): Promise<WebReading | null> => {
    const answer = await web.reader.readWeb({
      workspaceId: request.workspaceId,
      traceId: request.traceId,
      question: masked(context.turns.at(-1)?.text ?? ""),
      use: ask.use,
      pages: pages.map((page, index) => ({ code: `p${index + 1}`, title: masked(page.title), text: masked(page.text) })),
      // 網址裡有號碼的只給連結文字。
      links: offered.map((link) => ({ code: link.code, label: masked(link.label), ...(urlHasPhone(link.raw) ? {} : { path: link.readable }) })),
      deadlineAt: request.deadlineAt,
    });
    if (answer.usage !== undefined) {
      usage = {
        promptTokens: (usage?.promptTokens ?? 0) + answer.usage.promptTokens,
        completionTokens: (usage?.completionTokens ?? 0) + answer.usage.completionTokens,
        totalTokens: (usage?.totalTokens ?? 0) + answer.usage.totalTokens,
      };
    }
    return answer.ok ? answer.value : null;
  };
  const answer = (said: string, action?: CompanyInfoPlanned): ChatWebAnswer => ({
    said,
    ...(action === undefined ? {} : { action }),
    ...(usage === undefined ? {} : { usage }),
  });

  let reading = await read(links);
  if (reading?.kind === "more") {
    const chosen = [...new Set(reading.codes)].flatMap((code) => links.filter((link) => link.code === code)).slice(0, MAX_RELATED_PAGES);
    const within = new URL(first.page.url).hostname;
    const more = await Promise.all(chosen.map((link) => web.pages.read(link.url, { deadlineAt: fetchBy, within })));
    // 相關頁讀不到就跳過：已經讀到的照樣整理。
    for (const result of more) if (result.ok && pages.every((page) => page.url !== result.page.url)) pages.push(result.page);
    reading = await read([]);
  }
  if (reading === null || reading.kind === "more") return answer(WEB_NOT_READ_REPLY);
  if (reading.status !== "ok") return answer(WEB_PROBLEM_REPLIES[reading.status]);

  if (ask.use === "answer") {
    // 讀得對不對由模型負責（由真模型題組量）；程式只保證出處是這次讀過的頁面。
    const source = `出處：${pages.map((page) => shownUrl(page.url)).join("、")}`;
    const reply = onlyReadLinks(toTaiwanTraditional(restored(reading.reply)), [url, ...pages.map((page) => page.url)], pages)
      .filter((line) => sourceKey(line) !== sourceKey(source))
      .join("\n")
      .trim();
    if (reply === "") return answer(WEB_NOT_READ_REPLY);
    const short = [...reply].length <= MAX_WEB_REPLY_CHARS ? reply : `${clip(reply, MAX_WEB_REPLY_CHARS)}…`;
    return answer(`${short}\n${source}`);
  }
  const items = reading.items.map((item) => ({ category: restored(item.category), content: restored(item.content) }));
  const { drafts, note } = companyInfoFrom(items, pages, context.now ?? new Date());
  if (drafts.length === 0) return answer(note === "" ? WEB_NOTHING_TO_SAVE_REPLY : note);
  return answer(note, { action: "companyInfo.save", items: drafts });
}
