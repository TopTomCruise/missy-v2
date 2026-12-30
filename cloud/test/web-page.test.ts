import { describe, expect, it } from "vitest";

import { createPublicDnsResolver, createWebPageReader } from "../src/providers/webPage";
import { fakeSite, html, PUBLIC_IP, redirect } from "./web-site";

/** 票 #530：雲端抓網頁。 */

const HOME = "https://www.qinghe.example/";

const pageOf = async (site: ReturnType<typeof fakeSite>, url = HOME) => {
  const result = await site.reader.read(url);
  if (!result.ok) throw new Error(`讀不到：${result.problem}`);
  return result.page;
};

describe("讀一個公開網頁", () => {
  it("拿到標題、看得到的文字和同網站的連結；腳本、樣式、註解不算內容", async () => {
    const site = fakeSite({
      [HOME]: html(
        `<!-- 內部備註 --><script>var secret = "別讀我";</script><style>.a{color:red}</style>
         <nav><a href="/products">產品介紹</a> <a href="https://www.qinghe.example/faq?lang=zh#top">常見問題</a>
         <a href="https://other.example/">友站</a> <a href="mailto:a@b.example">寫信</a> <a href="/catalog.pdf">型錄</a>
         <a href="#section">本頁</a> <a href="javascript:void(0)">按我</a> <a href="/products">重複</a></nav>
         <h1>晴禾食品</h1><p>主力是 SL&#45;240 禮盒，保固&nbsp;2 年 &amp; 免運。</p>`,
        "晴禾食品｜首頁",
      ),
    });

    const page = await pageOf(site);

    expect(page.url).toBe(HOME);
    expect(page.title).toBe("晴禾食品｜首頁");
    expect(page.text).toContain("晴禾食品");
    expect(page.text).toContain("主力是 SL-240 禮盒，保固 2 年 & 免運。");
    for (const hidden of ["別讀我", "color:red", "內部備註", "<p>"]) expect(page.text).not.toContain(hidden);
    expect(page.links).toEqual([
      { url: "https://www.qinghe.example/products", label: "產品介紹" },
      { url: "https://www.qinghe.example/faq?lang=zh", label: "常見問題" },
    ]);
  });

  it("沒寫協定的網址當 https；舊網站的 Big5 照樣讀得懂", async () => {
    const big5 = new Uint8Array([0xa4, 0xa4, 0xa4, 0xe5]); // 「中文」
    const body = new Uint8Array([...new TextEncoder().encode("<html><body><p>"), ...big5, ...new TextEncoder().encode(" product catalogue 2026</p></body></html>")]);
    const site = fakeSite({ [HOME]: { body, type: "text/html; charset=big5" } });

    const page = await pageOf(site, "www.qinghe.example");

    expect(page.text).toContain("中文 product catalogue 2026");
  });
});

/** 內部服務打不到：網址、DNS、轉址三個入口各一組題。 */
describe("不能拿來打內部服務", () => {
  it.each([
    "http://localhost/admin",
    "http://localhost./",
    "http://127.0.0.1/",
    "http://127.1/",
    "http://2130706433/",
    "http://0x7f.0.0.1/",
    "http://0177.0.0.1/",
    "http://169.254.169.254/latest/meta-data/",
    "http://10.0.0.5/",
    "http://[::1]/",
    "http://[::ffff:127.0.0.1]/",
    "http://[fd00::1]/",
    `http://${PUBLIC_IP}/`,
    "http://metadata.google.internal/computeMetadata/v1/",
    "http://printer.local/",
    "http://router.lan/",
    "http://db.corp/",
    "http://nas.home.arpa/",
    "http://intranet/",
    "file:///etc/passwd",
    "ftp://files.qinghe.example/",
    "gopher://qinghe.example/",
    "data:text/html,<p>hi</p>",
    "javascript:alert(1)",
    "https://admin:secret@www.qinghe.example/",
    "https://www.qinghe.example:8443/",
    "http://www.qinghe.example:6379/",
    "不是網址",
    "",
  ])("%s 直接擋下，一個連線都不開", async (url) => {
    const site = fakeSite({});

    expect(await site.reader.read(url)).toEqual({ ok: false, problem: "blocked" });
    expect(site.fetched).toEqual([]);
  });

  it.each([
    "127.0.0.1", "0.0.0.0", "10.1.2.3", "100.64.0.1", "100.100.100.200", "168.63.129.16", "169.254.169.254",
    "172.16.0.1", "172.31.255.255", "192.168.1.1", "192.0.0.8", "198.18.0.1", "224.0.0.1", "255.255.255.255",
    "::1", "::", "::ffff:10.0.0.1", "::ffff:7f00:1", "fc00::1", "fd12:3456::1", "fe80::1", "ff02::1",
    "64:ff9b::a00:1", "2001:db8::1", "2002:7f00:1::", "2001:0:4136:e378:8000:63bf:3fff:fdd2", "亂碼",
  ])("網域解析到 %s 就擋下，不連線", async (address) => {
    const site = fakeSite({ [HOME]: html("內部資料內部資料內部資料內部資料內部資料") }, { dns: () => [address] });

    expect(await site.reader.read(HOME)).toEqual({ ok: false, problem: "blocked" });
    expect(site.fetched).toEqual([]);
  });

  it.each(["93.184.216.34", "172.15.0.1", "172.32.0.1", "100.128.0.1", "2606:4700::6810:84e5"])("公開位址 %s 照常讀", async (address) => {
    const site = fakeSite({ [HOME]: html("晴禾食品主力是禮盒與常溫點心，歡迎洽詢經銷。") }, { dns: () => [address] });

    expect((await site.reader.read(HOME)).ok).toBe(true);
  });

  it("公開和內部位址一起回來：整個擋下", async () => {
    const site = fakeSite({ [HOME]: html("x") }, { dns: () => [PUBLIC_IP, "10.0.0.1"] });

    expect(await site.reader.read(HOME)).toEqual({ ok: false, problem: "blocked" });
    expect(site.fetched).toEqual([]);
  });

  it.each([
    "http://127.0.0.1/",
    "http://169.254.169.254/latest/meta-data/",
    "http://[::1]/",
    "file:///etc/passwd",
    "https://metadata.google.internal/",
    "https://www.qinghe.example:8443/",
  ])("公開網頁轉址到 %s：停在那裡，不跟過去", async (target) => {
    const site = fakeSite({ [HOME]: redirect(target) });

    expect(await site.reader.read(HOME)).toEqual({ ok: false, problem: "blocked" });
    expect(site.fetched).toEqual([HOME]);
  });

  it("轉到一個解析成內部位址的公開網域：不連過去", async () => {
    const site = fakeSite(
      { [HOME]: redirect("https://cdn.attacker.example/x") },
      { dns: (host) => (host === "cdn.attacker.example" ? ["10.0.0.7"] : [PUBLIC_IP]) },
    );

    expect(await site.reader.read(HOME)).toEqual({ ok: false, problem: "blocked" });
    expect(site.fetched).toEqual([HOME]);
  });

  it("DNS 換指向：同一個網域下一跳改指到內部，第二次不連", async () => {
    const site = fakeSite(
      { [HOME]: redirect("/next") },
      { dns: (_host, count) => (count <= 2 ? [PUBLIC_IP] : ["192.168.0.10"]) },
    );

    expect(await site.reader.read(HOME)).toEqual({ ok: false, problem: "blocked" });
    expect(site.fetched).toEqual([HOME]);
  });

  it("DNS 換指向：查的時候是公開位址、連完再查變內部，讀到的內容整個丟掉", async () => {
    const site = fakeSite(
      { [HOME]: html("內部後台：管理員密碼與客戶清單都在這裡，請勿外流。") },
      { dns: (_host, count) => (count === 1 ? [PUBLIC_IP] : ["127.0.0.1"]) },
    );

    expect(await site.reader.read(HOME)).toEqual({ ok: false, problem: "blocked" });
  });
});

describe("公開 DNS 查詢（DoH）", () => {
  const answer = (status: number, records: readonly { type: number; data: string }[]) =>
    Response.json({ Status: status, Answer: records });

  it("A 和 AAAA 都問；CNAME 不是位址", async () => {
    const asked: string[] = [];
    const resolve = createPublicDnsResolver(async (input) => {
      const url = String(input);
      asked.push(url);
      return url.endsWith("type=A")
        ? answer(0, [{ type: 5, data: "edge.qinghe.example." }, { type: 1, data: PUBLIC_IP }])
        : answer(0, [{ type: 28, data: "2606:4700::1" }]);
    });

    expect(await resolve("www.qinghe.example", new AbortController().signal)).toEqual([PUBLIC_IP, "2606:4700::1"]);
    expect(asked).toEqual([
      "https://cloudflare-dns.com/dns-query?name=www.qinghe.example&type=A",
      "https://cloudflare-dns.com/dns-query?name=www.qinghe.example&type=AAAA",
    ]);
  });

  it("查詢服務回錯就丟出來，不當成沒有位址", async () => {
    const resolve = createPublicDnsResolver(async () => new Response("壞了", { status: 500 }));

    await expect(resolve("www.qinghe.example", new AbortController().signal)).rejects.toThrow();
  });
});

const stream = (chunk: Uint8Array, count: number, onCancel: () => void, everyMs = 0): ReadableStream<Uint8Array> => {
  let sent = 0;
  return new ReadableStream<Uint8Array>({
    async pull(controller) {
      if (everyMs > 0) await new Promise((done) => setTimeout(done, everyMs));
      if (sent >= count) return controller.close();
      sent += 1;
      controller.enqueue(chunk);
    },
    cancel: onCancel,
  });
};

describe("太大、太慢就放棄", () => {
  const chunk = new TextEncoder().encode("禮盒".repeat(100));

  it("上游自己說超過上限：不讀", async () => {
    const site = fakeSite({ [HOME]: { body: "短", headers: { "content-length": "3000000" } } });

    expect(await site.reader.read(HOME)).toEqual({ ok: false, problem: "too_large" });
  });

  it("沒說大小、一直送：超過上限就切掉", async () => {
    let cancelled = false;
    const site = fakeSite({ [HOME]: { body: stream(chunk, 1000, () => (cancelled = true)) } }, { maxBytes: 4096 });

    expect(await site.reader.read(HOME)).toEqual({ ok: false, problem: "too_large" });
    expect(cancelled).toBe(true);
  });

  it("一直不回應：時間到就停", async () => {
    const site = fakeSite({ [HOME]: { hang: true } }, { timeoutMs: 30 });

    expect(await site.reader.read(HOME)).toEqual({ ok: false, problem: "slow" });
  });

  it("內容一點一點擠：總時間到就停", async () => {
    let cancelled = false;
    const site = fakeSite({ [HOME]: { body: stream(chunk, 1000, () => (cancelled = true), 10) } }, { timeoutMs: 60 });

    expect(await site.reader.read(HOME)).toEqual({ ok: false, problem: "slow" });
    expect(cancelled).toBe(true);
  });

  it("DNS 查不回來也算在時間內", async () => {
    const reader = createWebPageReader({ resolve: () => new Promise(() => {}), fetch: async () => new Response("x"), timeoutMs: 30 });

    expect(await reader.read(HOME)).toEqual({ ok: false, problem: "slow" });
  });

  it("呼叫端給的最後期限比較早就照它", async () => {
    const site = fakeSite({ [HOME]: { hang: true } });

    expect(await site.reader.read(HOME, { deadlineAt: Date.now() + 30 })).toEqual({ ok: false, problem: "slow" });
  });

  it.each(["<script>", "<!--", "<a href=\"", "<", "<title>", "&#"])("一百萬個「%s」的惡意頁面也很快讀完", async (piece) => {
    const site = fakeSite({ [HOME]: { body: piece.repeat(Math.floor(1_500_000 / piece.length)) } });
    const started = Date.now();

    await site.reader.read(HOME);

    expect(Date.now() - started).toBeLessThan(5_000);
  });
});

describe("讀不到時分得出是哪一種", () => {
  it.each([401, 403])("HTTP %i：要登入", async (status) => {
    const site = fakeSite({ [HOME]: { status, body: "<p>Forbidden</p>" } });

    expect(await site.reader.read(HOME)).toEqual({ ok: false, problem: "login" });
  });

  it.each(["/login?next=%2F", "/member/signin", "https://accounts.qinghe.example/auth"])("轉到登入頁 %s：要登入", async (to) => {
    const site = fakeSite({ [HOME]: redirect(to) });

    expect(await site.reader.read(HOME)).toEqual({ ok: false, problem: "login" });
  });

  it("只有帳號密碼欄的頁：要登入", async () => {
    const site = fakeSite({ [HOME]: html('<h1>經銷商專區</h1><form><input name="u"><input type="password" name="p"></form>') });

    expect(await site.reader.read(HOME)).toEqual({ ok: false, problem: "login" });
  });

  it.each([404, 500, 503])("HTTP %i：抓不到", async (status) => {
    const site = fakeSite({ [HOME]: { status, body: "<p>x</p>" } });

    expect(await site.reader.read(HOME)).toEqual({ ok: false, problem: "unreachable" });
  });

  it("一直轉址：三次就停", async () => {
    const site = fakeSite({
      [HOME]: redirect("/1"),
      "https://www.qinghe.example/1": redirect("/2"),
      "https://www.qinghe.example/2": redirect("/3"),
      "https://www.qinghe.example/3": redirect("/4"),
      "https://www.qinghe.example/4": html("到了"),
    });

    expect(await site.reader.read(HOME)).toEqual({ ok: false, problem: "unreachable" });
    expect(site.fetched).toHaveLength(4);
  });

  it("連不上、查不到網域：抓不到", async () => {
    const down = createWebPageReader({ resolve: async () => [PUBLIC_IP], fetch: async () => Promise.reject(new TypeError("network")) });
    const unknown = createWebPageReader({ resolve: async () => [], fetch: async () => new Response("x") });

    expect(await down.read(HOME)).toEqual({ ok: false, problem: "unreachable" });
    expect(await unknown.read(HOME)).toEqual({ ok: false, problem: "unreachable" });
  });

  it("靠腳本畫畫面、讀不到字：空的", async () => {
    const site = fakeSite({ [HOME]: html('<div id="root"></div><script>render()</script>') });

    expect(await site.reader.read(HOME)).toEqual({ ok: false, problem: "empty" });
  });

  it("內文是空的但有摘要說明：用摘要", async () => {
    const site = fakeSite({
      [HOME]: { body: '<html><head><meta name="description" content="晴禾食品，常溫禮盒與企業採購，出貨三個工作天。"></head><body></body></html>' },
    });

    expect((await pageOf(site)).text).toBe("晴禾食品，常溫禮盒與企業採購，出貨三個工作天。");
  });

  it.each(["application/pdf", "image/png", "application/octet-stream"])("%s 不是網頁", async (type) => {
    const site = fakeSite({ [HOME]: { body: "%PDF-1.7", type } });

    expect(await site.reader.read(HOME)).toEqual({ ok: false, problem: "not_page" });
  });

  it("相關頁轉到別的網站：不讀", async () => {
    const site = fakeSite({ [HOME]: redirect("https://other.example/"), "https://other.example/": html("別人的網站內容，跟這家公司沒有關係。") });

    expect(await site.reader.read(HOME, { within: "qinghe.example" })).toEqual({ ok: false, problem: "unreachable" });
    expect(site.fetched).toEqual([HOME]);
  });
});
