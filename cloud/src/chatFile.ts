/**
 * 票 #527：對話裡傳的檔案。
 * 決定「記、只回答、先問」的是對話模型（或他按的那顆鈕），它只知道有附檔案、看不到內容；
 * 頁面交給讀檔模型，回來的只有回答的字、重點、看不清楚的值，或公司資料條目。
 * 檔案不落地：只在這次請求的記憶體裡。
 */
import { ChatFileUse as ChatFileUseWire, type ChatFile, type ChatTurnRequest } from "../../contract/gen/ts/missy/v2/chat_pb.js";
import { CompanyInfoSourceKind } from "../../contract/gen/ts/missy/v2/company_info_pb.js";
import { groundedIn, type CompanyInfoPlanned } from "./chatCompanyInfo";
import { taipeiDay } from "./chatLookups";
import { wholeOnPage } from "./chatWeb";
import {
  COMPANY_INFO_DEFAULT_CATEGORY,
  MAX_COMPANY_INFO_CATEGORY_CHARS,
  MAX_COMPANY_INFO_CONTENT_CHARS,
  MAX_COMPANY_INFO_EXCERPT_CHARS,
  MAX_COMPANY_INFO_ITEMS_PER_BATCH,
  MAX_COMPANY_INFO_SOURCE_LABEL_CHARS,
  type CompanyInfoChoiceRecord,
  type CompanyInfoDraftInput,
} from "./companyInfo";
import type { TokenUsage } from "./draftProtocol";
import { ApiError } from "./errors";
import type { FileItem, FileReading, FileUnclear } from "./fileReading";
import type { TraceId, WorkspaceId } from "./ids";
import type { FileReaderClient, LlmFailure } from "./providers/llm";
import { toTaiwanTraditional } from "./providers/opencc";
import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";

/** PDF 一次最多送幾頁（手機分批）；圖片固定一頁。 */
export const MAX_CHAT_PDF_BATCH_PAGES = 8;
export const MAX_CHAT_FILE_PAGE_BYTES = 4 * 1024 * 1024;
/** 估額度用：一張縮到 2048 的圖大約這麼多 token。 */
const ESTIMATED_TOKENS_PER_PAGE = 2_000;
export const estimateFileTokens = (file: ChatFileContext | undefined): number => (file?.attached?.pages.length ?? 0) * ESTIMATED_TOKENS_PER_PAGE;

export type ChatFileUse = "answer" | "save";

export interface ChatFileInput {
  readonly name: string;
  /** [page]：PDF 的第幾頁；圖片是 0。 */
  readonly pages: readonly { readonly jpegBase64: string; readonly checkCode: string; readonly page: number }[];
  /** PDF 整份幾頁；圖片是 0。 */
  readonly pageCount: number;
  /** 他在手機上核對過的值：只給讀檔模型。 */
  readonly checked: readonly string[];
}

export interface ChatFileContext {
  /** 這次帶上來的檔案。 */
  readonly attached?: ChatFileInput;
  /** 他按了快捷鈕：用途已定。 */
  readonly use?: ChatFileUse;
  /** 這段對話傳過檔案、這次沒帶上來。 */
  readonly earlier?: boolean;
}

/** 給決定要做什麼的模型：只說有沒有檔案，檔名與內容不給（票 #527）。 */
export function fileLine(file: ChatFileContext | undefined): { attachment?: string; earlierFile?: true } {
  if (file?.attached !== undefined) return { attachment: file.attached.pageCount > 0 ? "PDF" : "圖片" };
  return file?.earlier === true ? { earlierFile: true } : {};
}

/** 讀檔時要告訴手機的事，與手機不等了的訊號。 */
export interface ChatFileHooks {
  readonly onFileState: (state: "reading" | "queued") => void;
  readonly signal: AbortSignal;
}

/** 收尾工具的 `file`；看不懂就當沒給。 */
export function fileAskOf(final: Record<string, unknown>): ChatFileUse | "ask" | null {
  const file = final["file"];
  if (typeof file !== "object" || file === null) return null;
  const use = (file as Record<string, unknown>)["use"];
  return use === "answer" || use === "save" || use === "ask" ? use : null;
}

export type ChatFileOutcomeKind =
  | { readonly outcome: "needed"; readonly use?: ChatFileUse }
  | { readonly outcome: "ask" }
  /** [reply]：同一句還做了別的事時，讀到的回答放這裡，不併進會留下來的回覆。 */
  /** [hasAnswer]：那句回覆是讀出來的回答，不是「讀不出來」之類的提示（手機只有它能記成待辦）。 */
  | {
      readonly outcome: "read";
      readonly use: ChatFileUse;
      readonly points: readonly FilePointFound[];
      readonly unclear: readonly FileUnclearFound[];
      readonly reply?: string;
      readonly hasAnswer?: true;
      /** PDF：這次送了、模型沒看到的頁。 */
      readonly unreadPages?: readonly number[];
    };

/** [page] 0＝圖片，或模型沒標對頁碼。 */
export interface FilePointFound {
  readonly text: string;
  readonly page: number;
}

export interface FileUnclearFound {
  readonly label: string;
  readonly value: string;
  readonly hint: string;
  readonly page: number;
}

export const FILE_LATER_REPLY = "現在讀不了檔案，過一陣子再試。檔案一天後會清掉，超過一天要重傳。";
export const FILE_ASK_REPLY = "收到這份了。要記成公司資料，還是只看這次？";
export const FILE_UNCLEAR_REPLY = "這張翻拍有點糊，標起來的人名、公司名和數字請確認一下，我先不當成確定。";
export const FILE_UNREADABLE_REPLY = "這張看不清楚，我讀不出內容。換一張清楚一點的好嗎？";
export const FILE_NOTHING_REPLY = "這份裡沒看到可以回答的內容。";
export const FILE_SUMMARY_REPLY = "幫你整理好重點了。";
export const FILE_SAVED_REPLY = "記好了，之後問產品或寫信都會用到。";
export const FILE_NOTHING_TO_SAVE_REPLY = "這份裡沒看到可以記的公司或產品資料。";

const MAX_FILE_REPLY_CHARS = 600;
const MAX_FILE_POINTS = 5;
const MAX_FILE_POINT_CHARS = 200;
const MAX_FILE_UNCLEAR = 6;
const MAX_UNCLEAR_LABEL_CHARS = 12;
const MAX_UNCLEAR_VALUE_CHARS = 40;
const MAX_UNCLEAR_HINT_CHARS = 60;

const clip = (value: string, max: number): string => [...value.trim()].slice(0, max).join("");

const isJpeg = (bytes: Uint8Array): boolean => bytes.length > 3 && bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff;

function base64(bytes: Uint8Array): string {
  let binary = "";
  for (let at = 0; at < bytes.length; at += 0x8000) binary += String.fromCharCode(...bytes.subarray(at, at + 0x8000));
  return btoa(binary);
}

/** 手機送來的檔案：頁數、大小、格式、核對碼不對就整個拒絕。錯誤訊息不帶檔名。 */
export function chatFileOf(file: ChatFile): ChatFileInput {
  const pdf = file.pageCount > 0;
  if (file.pages.length === 0 || file.pages.length > (pdf ? MAX_CHAT_PDF_BATCH_PAGES : 1)) throw ApiError.badRequest("檔案頁數不正確");
  // PDF 的頁碼要照順序、在總頁數內；圖片不帶。
  let last = 0;
  const pages = file.pages.map((page) => {
    if (page.jpeg.byteLength > MAX_CHAT_FILE_PAGE_BYTES) throw ApiError.badRequest("檔案的圖片太大");
    if (!isJpeg(page.jpeg) || !/^\d{6}$/.test(page.checkCode)) throw ApiError.badRequest("檔案格式不正確");
    if (pdf ? page.page <= last || page.page > file.pageCount : page.page !== 0) throw ApiError.badRequest("檔案頁碼不正確");
    last = page.page;
    return { jpegBase64: base64(page.jpeg), checkCode: page.checkCode, page: page.page };
  });
  if (new Set(pages.map((page) => page.checkCode)).size !== pages.length) throw ApiError.badRequest("檔案格式不正確");
  // PDF 的值前面有「第 N 頁・」，截短只算後面的欄位與值。
  const checked = file.checked.slice(0, MAX_FILE_UNCLEAR).map((value) => {
    const where = /^第\s\d+\s頁・/.exec(value)?.[0] ?? "";
    return where + clip(value.slice(where.length), MAX_UNCLEAR_LABEL_CHARS + MAX_UNCLEAR_VALUE_CHARS + 8);
  });
  return { name: file.name, pages, pageCount: file.pageCount, checked };
}

const USES: Partial<Record<ChatFileUseWire, ChatFileUse>> = {
  [ChatFileUseWire.ANSWER]: "answer",
  [ChatFileUseWire.SAVE]: "save",
};

/** 請求裡跟檔案有關的部分；沒附也沒傳過就什麼都不放。 */
export function chatFileContext(request: ChatTurnRequest): { readonly file?: ChatFileContext } {
  if (request.file === undefined) return request.hasFile ? { file: { earlier: true } } : {};
  const use = USES[request.fileUse];
  return { file: { attached: chatFileOf(request.file), ...(use === undefined ? {} : { use }) } };
}

/** 比對「這個值有沒有寫進句子」：全半形、空白、千分位不算差別。 */
const loose = (words: string): string => words.normalize("NFKC").replace(/[\s,]/g, "").toLowerCase();

/** 模型說的核對碼 → 實際送出的那一頁；對不上是 0。 */
type PageOf = (code: string) => number;

function answered(reading: FileReading, pageOf: PageOf): { readonly said: string; readonly points: readonly FilePointFound[]; readonly unclear: readonly FileUnclearFound[]; readonly hasAnswer?: true } {
  if (reading.status === "unreadable") return { said: FILE_UNREADABLE_REPLY, points: [], unclear: [] };
  const unclear = reading.unclear.slice(0, MAX_FILE_UNCLEAR).map((entry) => ({
    label: clip(toTaiwanTraditional(entry.label), MAX_UNCLEAR_LABEL_CHARS),
    value: clip(toTaiwanTraditional(entry.value), MAX_UNCLEAR_VALUE_CHARS),
    hint: clip(toTaiwanTraditional(entry.hint), MAX_UNCLEAR_HINT_CHARS),
    page: pageOf(entry.code),
  }));
  // 看不清楚的值不能同時又在重點裡講得像確定的。
  const doubted = unclear.map((entry) => loose(entry.value)).filter((value) => value !== "");
  const points = reading.points
    .map((point) => ({ text: clip(toTaiwanTraditional(point.text), MAX_FILE_POINT_CHARS), page: pageOf(point.code) }))
    .filter((point) => !doubted.some((value) => loose(point.text).includes(value)))
    .slice(0, MAX_FILE_POINTS);
  if (unclear.length > 0) return { said: FILE_UNCLEAR_REPLY, points, unclear };
  const reply = clip(toTaiwanTraditional(reading.reply), MAX_FILE_REPLY_CHARS);
  if (reply !== "") return { said: reply, points, unclear, hasAnswer: true };
  return { said: points.length > 0 ? FILE_SUMMARY_REPLY : FILE_NOTHING_REPLY, points, unclear };
}

/**
 * 看不清楚那一處的選項：每個都帶選了以後的完整內容（手機整段換上，不在文字裡找數字）。
 * 對不起來就不給按，仍然是待確認。
 */
function choicesOf(item: FileItem, content: string): CompanyInfoChoiceRecord[] {
  const check = item.check!;
  const options = check.options.map((option) => ({ value: toTaiwanTraditional(option.value), content: toTaiwanTraditional(option.content).trim() }));
  const written = new Set(options.map((option) => option.content));
  const sound =
    options.length >= 2 &&
    written.size === options.length &&
    options[0]!.content === content &&
    options.every(
      (option) =>
        option.value !== "" &&
        [...option.content].length <= MAX_COMPANY_INFO_CONTENT_CHARS &&
        option.content.includes(option.value) &&
        wholeOnPage(option.content, `${item.quote}\n${option.value}`),
    );
  const label = clip(toTaiwanTraditional(check.label), MAX_COMPANY_INFO_CATEGORY_CHARS);
  if (!sound || label === "") return [];
  return [{ label, options: options.map((option) => option.value), contents: options.map((option) => option.content) }];
}

/** 出處寫檔名；PDF 再寫第幾頁（頁碼不能被長檔名擠掉）。 */
function sourceLabel(fileName: string, page: number): string {
  const tail = page > 0 ? ` 第 ${page} 頁` : "";
  return `${clip(fileName, MAX_COMPANY_INFO_SOURCE_LABEL_CHARS - [...tail].length) || "傳的檔案"}${tail}`;
}

function companyInfoFrom(reading: FileReading, fileName: string, now: Date, pageOf: PageOf): { readonly drafts: readonly CompanyInfoDraftInput[]; readonly note: string } {
  const drafts: CompanyInfoDraftInput[] = [];
  let unmatched = 0;
  let long = 0;
  let doubted = 0;
  // 模型有時不照指示放 check，只在 unclear 標疑值：那一則一樣不能當成確定（票 #527 驗收）。
  const unsure = reading.unclear.map((entry) => ({ label: clip(toTaiwanTraditional(entry.label), MAX_COMPANY_INFO_CATEGORY_CHARS), value: loose(toTaiwanTraditional(entry.value)) }));
  for (const item of reading.items.slice(0, MAX_COMPANY_INFO_ITEMS_PER_BATCH)) {
    const content = toTaiwanTraditional(item.content).trim();
    if ([...content].length > MAX_COMPANY_INFO_CONTENT_CHARS) {
      long += 1;
      continue;
    }
    const category = clip(toTaiwanTraditional(item.category), MAX_COMPANY_INFO_CATEGORY_CHARS) || COMPANY_INFO_DEFAULT_CATEGORY;
    const quote = toTaiwanTraditional(item.quote);
    // 寫入的數字、代碼要對得上讀出的原文（沿用票 #530）。
    if (!groundedIn(content, quote) || !wholeOnPage(`${category}\n${content}`, quote)) {
      unmatched += 1;
      continue;
    }
    const flagged = unsure.some((entry) => entry.label === category || (entry.value !== "" && loose(`${content}\n${quote}`).includes(entry.value)));
    if (item.check !== undefined || flagged) doubted += 1;
    drafts.push({
      category,
      content,
      source: {
        kind: CompanyInfoSourceKind.FILE,
        label: sourceLabel(fileName, pageOf(item.code)),
        ref: "",
        date: taipeiDay.format(now),
        excerpt: clip(quote, MAX_COMPANY_INFO_EXCERPT_CHARS),
      },
      ...(item.check !== undefined ? { reviewChoices: choicesOf({ ...item, quote }, content) } : flagged ? { reviewChoices: [] } : {}),
    });
  }
  const over = Math.max(0, reading.items.length - MAX_COMPANY_INFO_ITEMS_PER_BATCH);
  const note = [
    doubted > 0 ? `有 ${doubted} 則看不太清楚，先放在待確認。` : "",
    unmatched > 0 ? `有 ${unmatched} 則跟原文對不上，沒有記。` : "",
    long > 0 ? `有 ${long} 則超過 ${MAX_COMPANY_INFO_CONTENT_CHARS} 字，沒有記。` : "",
    over > 0 ? `一次最多記 ${MAX_COMPANY_INFO_ITEMS_PER_BATCH} 則，還有 ${over} 則沒記。` : "",
  ].join("");
  return { drafts, note };
}

export interface ChatFileRequest {
  readonly file: ChatFileInput;
  readonly use: ChatFileUse;
  /** 他這次打的話。 */
  readonly question: string;
  readonly reader: FileReaderClient | undefined;
  readonly workspaceId: WorkspaceId;
  readonly traceId: TraceId;
  readonly deadlineAt: number;
  readonly now: Date;
  readonly onState?: ((state: "reading" | "queued") => void) | undefined;
  readonly signal?: AbortSignal | undefined;
}

export type ChatFileAnswer =
  | {
      readonly ok: true;
      /** 要跟他說的話；記成功、沒有要補充的就是空字串。 */
      readonly said: string;
      readonly file: ChatFileOutcomeKind;
      readonly action?: CompanyInfoPlanned;
      readonly usage?: TokenUsage;
    }
  | { readonly ok: false; readonly failure: LlmFailure; readonly usage?: TokenUsage };

/** 沒讀到就是失敗：絕不拿沒看過檔案的話回他（「文件沒寫」）。 */
export async function answerFromFile(request: ChatFileRequest): Promise<ChatFileAnswer> {
  const { file, use, reader } = request;
  if (reader === undefined) return { ok: false, failure: SummarizeFailure.UPSTREAM_UNAVAILABLE };
  request.onState?.("reading");
  const answer = await reader.readFile({
    workspaceId: request.workspaceId,
    traceId: request.traceId,
    question: request.question,
    use,
    pages: file.pages,
    ...(file.checked.length === 0 ? {} : { checked: file.checked }),
    deadlineAt: request.deadlineAt,
    onQueued: () => request.onState?.("queued"),
    ...(request.signal === undefined ? {} : { signal: request.signal }),
  });
  const usage = answer.usage === undefined ? {} : { usage: answer.usage };
  if (!answer.ok) return { ok: false, failure: answer.failure, ...usage };
  const reading = answer.value;
  const pageOf: PageOf = (code) => file.pages.find((page) => page.checkCode === code)?.page ?? 0;
  // PDF 整批糊到讀不出來的，也算那幾頁沒讀到：不能當成文件沒寫。
  const lost = file.pageCount === 0 ? [] : reading.status === "unreadable" ? file.pages.map((page) => page.page) : reading.unseen.map(pageOf);
  const unread = lost.length === 0 ? {} : { unreadPages: lost };
  if (use === "answer") {
    const { said, hasAnswer, ...found } = answered(reading, pageOf);
    // PDF 的回答在重點裡（帶頁碼），那句開頭由手機組，不是「讀出來的回答」。
    return { ok: true, said, file: { outcome: "read", use, ...found, ...(file.pageCount > 0 || hasAnswer === undefined ? {} : { hasAnswer }), ...unread }, ...usage };
  }
  const read: ChatFileOutcomeKind = { outcome: "read", use, points: [], unclear: [], ...unread };
  const pdf = file.pageCount > 0;
  if (reading.status === "unreadable") return { ok: true, said: pdf ? "" : FILE_UNREADABLE_REPLY, file: read, ...usage };
  const { drafts, note } = companyInfoFrom(reading, file.name, request.now, pageOf);
  const action = drafts.length === 0 ? {} : { action: { action: "companyInfo.save", items: drafts } as const };
  // PDF 分批送：提醒另外放在 file 裡給手機併起來講；「沒看到」讀完整份才由手機說。
  if (pdf) return { ok: true, said: "", file: note === "" ? read : { ...read, reply: note }, ...action, ...usage };
  return { ok: true, said: drafts.length === 0 && note === "" ? FILE_NOTHING_TO_SAVE_REPLY : note, file: read, ...action, ...usage };
}
