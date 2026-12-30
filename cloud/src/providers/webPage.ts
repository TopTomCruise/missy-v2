/**
 * 票 #530：雲端抓使用者給的公開網頁。
 */
import { isPublicAddress, isPublicWebUrl } from "./webAddress";
import { readHtml } from "./webText";

export type WebPageProblem = "blocked" | "unreachable" | "slow" | "too_large" | "login" | "empty" | "not_page";

export interface WebLink {
  readonly url: string;
  readonly label: string;
}

export interface WebPage {
  /** 轉址之後實際讀到的那一頁。 */
  readonly url: string;
  readonly title: string;
  readonly text: string;
  /** 同一個網站上還可以讀的頁。 */
  readonly links: readonly WebLink[];
}

export type WebPageResult = { readonly ok: true; readonly page: WebPage } | { readonly ok: false; readonly problem: WebPageProblem };

export type ResolveHost = (host: string, signal: AbortSignal) => Promise<readonly string[]>;

export interface WebReadOptions {
  /** 整句話的最後期限；比單頁時限早就照它。 */
  readonly deadlineAt?: number;
  /** 只能留在這個網站（讀相關頁時）：轉出去就不讀。 */
  readonly within?: string;
}

export interface WebPageReader {
  read(url: string, options?: WebReadOptions): Promise<WebPageResult>;
}

export interface WebPageReaderOptions {
  readonly fetch?: typeof fetch;
  readonly resolve?: ResolveHost;
  /** 單一網頁（含轉址與讀完內容）最多多久。 */
  readonly timeoutMs?: number;
  /** 解壓後的內容上限。 */
  readonly maxBytes?: number;
}

export const WEB_PAGE_TIMEOUT_MS = 10_000;
export const WEB_PAGE_MAX_BYTES = 2 * 1024 * 1024;
const MAX_REDIRECTS = 3;
/** 少於這麼多字（不算空白）當作什麼都沒讀到。 */
const MIN_TEXT_CHARS = 10;
/** 有密碼欄又只有這麼一點字：整頁就是登入框。 */
const LOGIN_PAGE_CHARS = 300;
const PAGE_TYPES = new Set(["", "text/html", "application/xhtml+xml", "text/plain"]);
const LOGIN_PATH = /(?:^|\/)(?:log[-_]?in|sign[-_]?in|sso|auth)(?:[./]|$)/i;
const MAX_TEXT_CHARS = 20_000;
const MAX_LINKS = 40;
const MAX_URL_CHARS = 2048;
const NOT_PAGES = /\.(?:7z|avi|bmp|csv|docx?|exe|gif|gz|ico|jpe?g|mov|mp3|mp4|pdf|png|pptx?|rar|svg|webp|xlsx?|zip)$/i;

/** 他打的字變成網址：沒寫協定的當 https。看不懂回 null。 */
export function parseWebUrl(raw: string): URL | null {
  const value = raw.trim();
  if (value === "" || value.length > MAX_URL_CHARS) return null;
  const schemed = /^[a-z][a-z0-9+.-]*:\/\//i.test(value) || /^(?:about|blob|data|file|ftp|javascript|mailto):/i.test(value);
  try {
    const url = new URL(schemed ? value : `https://${value}`);
    url.hash = "";
    return url;
  } catch {
    return null;
  }
}

const site = (host: string): string => host.replace(/^www\./, "");

function sameSiteLinks(page: URL, links: readonly { readonly href: string; readonly label: string }[]): WebLink[] {
  const found = new Map<string, WebLink>();
  for (const link of links) {
    let url: URL;
    try {
      url = new URL(link.href, page);
    } catch {
      continue;
    }
    url.hash = "";
    if (url.protocol !== "http:" && url.protocol !== "https:") continue;
    if (site(url.hostname) !== site(page.hostname) || url.href === page.href || NOT_PAGES.test(url.pathname)) continue;
    if (!found.has(url.href)) found.set(url.href, { url: url.href, label: link.label });
    if (found.size >= MAX_LINKS) break;
  }
  return [...found.values()];
}

/** 走 HTTPS 問 Cloudflare 的公開 DNS：Worker 自己查不到網域指到哪裡。 */
export function createPublicDnsResolver(fetchImpl: typeof fetch = fetch): ResolveHost {
  return async (host, signal) => {
    const ask = async (type: "A" | "AAAA"): Promise<string[]> => {
      const response = await fetchImpl(`https://cloudflare-dns.com/dns-query?name=${encodeURIComponent(host)}&type=${type}`, {
        headers: { accept: "application/dns-json" },
        signal,
      });
      if (!response.ok) throw new Error("DNS 查詢失敗");
      const body = (await response.json()) as { readonly Status?: unknown; readonly Answer?: unknown };
      if (body.Status !== 0) throw new Error("DNS 查詢失敗");
      const records = Array.isArray(body.Answer) ? (body.Answer as readonly { readonly type?: unknown; readonly data?: unknown }[]) : [];
      // 1＝A、28＝AAAA；CNAME 之類不是位址。
      return records.flatMap((record) => ((record.type === 1 || record.type === 28) && typeof record.data === "string" ? [record.data] : []));
    };
    return (await Promise.all([ask("A"), ask("AAAA")])).flat();
  };
}

/** 台灣的舊網站還有 Big5：照網頁自己說的編碼讀，認不得才當 UTF-8。 */
function decodePage(bytes: Uint8Array, contentType: string): string {
  const head = new TextDecoder("utf-8").decode(bytes.subarray(0, 2048));
  const label = /charset\s*=\s*["']?([\w:-]+)/i.exec(contentType)?.[1] ?? /<meta[^>]{0,200}charset\s*=\s*["']?([\w:-]+)/i.exec(head)?.[1] ?? "utf-8";
  try {
    return new TextDecoder(label).decode(bytes);
  } catch {
    return new TextDecoder("utf-8").decode(bytes);
  }
}

/** 邊讀邊數；超過上限回 null。不信 `content-length` 以外的任何宣稱。 */
async function readBody(response: Response, maxBytes: number, signal: AbortSignal): Promise<Uint8Array | null> {
  if (Number(response.headers.get("content-length") ?? 0) > maxBytes) {
    await response.body?.cancel();
    return null;
  }
  if (response.body === null) return new Uint8Array();
  const reader = response.body.getReader();
  const stop = (): void => void reader.cancel().catch(() => undefined);
  signal.addEventListener("abort", stop, { once: true });
  const chunks: Uint8Array[] = [];
  let size = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    size += value.byteLength;
    if (size > maxBytes) {
      await reader.cancel();
      return null;
    }
    chunks.push(value);
  }
  const bytes = new Uint8Array(size);
  let at = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, at);
    at += chunk.byteLength;
  }
  return bytes;
}

export function createWebPageReader(options: WebPageReaderOptions = {}): WebPageReader {
  const fetchImpl = options.fetch ?? fetch;
  const resolve = options.resolve ?? createPublicDnsResolver(fetchImpl);

  /** 這個網域現在指到的是不是全部都公開。查不到丟錯。 */
  const allPublic = async (url: URL, signal: AbortSignal): Promise<boolean> => {
    const addresses = await resolve(url.hostname, signal);
    if (addresses.length === 0) throw new Error("沒有位址");
    return addresses.every(isPublicAddress);
  };

  const timeoutMs = options.timeoutMs ?? WEB_PAGE_TIMEOUT_MS;
  const maxBytes = options.maxBytes ?? WEB_PAGE_MAX_BYTES;

  /**
   * 每一跳都自己走：檢查網址與 DNS → 連線（不自動跟轉址）→ 再查一次 DNS。
   * fetch 沒辦法指定要連哪個位址，查完到連上之間網域可能換指向；連完再查一次，抓到換過就整份丟掉。
   * 最後一道是 Workers 的對外連線本來就到不了私有網路（`global_fetch_strictly_public`）。
   */
  async function load(first: URL, signal: AbortSignal, within: string | undefined): Promise<WebPageResult> {
    const no = (problem: WebPageProblem): WebPageResult => ({ ok: false, problem });
    let url = first;
    for (let hop = 0; hop <= MAX_REDIRECTS; hop += 1) {
      if (!isPublicWebUrl(url)) return no("blocked");
      if (within !== undefined && site(url.hostname) !== site(within)) return no("unreachable");
      if (hop > 0 && (LOGIN_PATH.test(url.pathname) || /^(?:accounts|login|sso)\./.test(url.hostname))) return no("login");
      if (!(await allPublic(url, signal))) return no("blocked");
      // 不帶 cookie、帳密或任何能認出使用者的標頭。
      const response = await fetchImpl(url.href, {
        redirect: "manual",
        signal,
        headers: { accept: "text/html,application/xhtml+xml;q=0.9,text/plain;q=0.8", "accept-language": "zh-TW,zh;q=0.9,en;q=0.5", "user-agent": "MissyBot/1.0" },
      });
      const give = async (problem: WebPageProblem): Promise<WebPageResult> => {
        await response.body?.cancel();
        return no(problem);
      };
      if (!(await allPublic(url, signal))) return give("blocked");
      if (response.status >= 300 && response.status < 400) {
        await response.body?.cancel();
        const location = response.headers.get("location");
        const next = location === null ? null : URL.parse(location, url.href);
        if (next === null) return no("unreachable");
        next.hash = "";
        url = next;
        continue;
      }
      if (response.status === 401 || response.status === 403 || response.status === 407) return give("login");
      if (!response.ok) return give("unreachable");
      const contentType = response.headers.get("content-type") ?? "";
      if (!PAGE_TYPES.has(contentType.split(";")[0]!.trim().toLowerCase())) return give("not_page");
      const bytes = await readBody(response, maxBytes, signal);
      if (bytes === null) return no("too_large");
      const parsed = readHtml(decodePage(bytes, contentType));
      const characters = parsed.text.replace(/\s/g, "").length;
      if (parsed.asksPassword && characters < LOGIN_PAGE_CHARS) return no("login");
      if (characters < MIN_TEXT_CHARS) return no("empty");
      const text = [...parsed.text].slice(0, MAX_TEXT_CHARS).join("");
      return { ok: true, page: { url: url.href, title: parsed.title, text, links: sameSiteLinks(url, parsed.links) } };
    }
    return no("unreachable");
  }

  return {
    async read(raw, limits = {}) {
      const url = parseWebUrl(raw);
      if (url === null) return { ok: false, problem: "blocked" };
      const controller = new AbortController();
      const budget = Math.min(timeoutMs, (limits.deadlineAt ?? Number.POSITIVE_INFINITY) - Date.now());
      const timer = setTimeout(() => controller.abort(), Math.max(1, budget));
      // DNS 或讀內容卡住時不一定理會中止訊號：時間到就不等了。
      const expired = new Promise<never>((_resolve, reject) => {
        controller.signal.addEventListener("abort", () => reject(new Error("逾時")), { once: true });
      });
      try {
        return await Promise.race([load(url, controller.signal, limits.within), expired]);
      } catch {
        // 例外訊息帶網址，不往外丟也不記。
        return { ok: false, problem: controller.signal.aborted ? "slow" : "unreachable" };
      } finally {
        clearTimeout(timer);
      }
    },
  };
}
