/**
 * 票 #530：假網站與假 DNS。抓網頁走的是正式的 `createWebPageReader`（位址檢查、轉址、大小與時間限制都是真的），
 * 只有 `fetch` 與網域解析換成這裡。
 */
import { createWebPageReader, type WebPageReader, type WebPageReaderOptions } from "../src/providers/webPage";

export const PUBLIC_IP = "93.184.216.34";

export interface FakePage {
  readonly status?: number;
  readonly type?: string;
  readonly headers?: Record<string, string>;
  readonly body?: string | Uint8Array | ReadableStream<Uint8Array>;
  /** 不回應，等到中止。 */
  readonly hang?: boolean;
}

export const html = (body: string, title = ""): FakePage => ({
  body: `<!doctype html><html><head><title>${title}</title></head><body>${body}</body></html>`,
});

export const redirect = (location: string, status = 302): FakePage => ({ status, headers: { location } });

export interface FakeSite {
  readonly reader: WebPageReader;
  /** 真的連出去的網址，依順序。 */
  readonly fetched: string[];
  /** 查過 DNS 的主機名稱，依順序。 */
  readonly resolved: string[];
}

export function fakeSite(
  pages: Record<string, FakePage>,
  options: Omit<WebPageReaderOptions, "fetch" | "resolve"> & {
    /** 每次查詢回什麼位址；沒給＝公開位址。`count`＝這個主機第幾次查（從 1 起）。 */
    readonly dns?: (host: string, count: number) => readonly string[];
  } = {},
): FakeSite {
  const fetched: string[] = [];
  const resolved: string[] = [];
  const { dns, ...limits } = options;
  const reader = createWebPageReader({
    ...limits,
    resolve: async (host) => {
      resolved.push(host);
      return dns === undefined ? [PUBLIC_IP] : dns(host, resolved.filter((other) => other === host).length);
    },
    fetch: async (input, init) => {
      const url = typeof input === "string" ? input : input instanceof URL ? input.href : input.url;
      fetched.push(url);
      const page = pages[url];
      if (page === undefined) return new Response("找不到", { status: 404, headers: { "content-type": "text/html" } });
      if (page.hang === true) {
        return new Promise<Response>((_resolve, reject) => {
          init?.signal?.addEventListener("abort", () => reject(new DOMException("aborted", "AbortError")), { once: true });
        });
      }
      const status = page.status ?? 200;
      return new Response(status >= 300 && status < 400 ? null : (page.body ?? ""), {
        status,
        headers: { "content-type": page.type ?? "text/html; charset=utf-8", ...page.headers },
      });
    },
  });
  return { reader, fetched, resolved };
}
