/**
 * 票 #530：HTML → 標題、看得到的文字、連結。純函式。
 * 網頁是別人寫的：全程單向掃描（indexOf＋逐字），沒有會回溯的跨標籤正規式，再怪的頁面也是線性時間。
 */

export interface RawPage {
  readonly title: string;
  readonly text: string;
  readonly links: readonly { readonly href: string; readonly label: string }[];
  /** 有密碼欄：多半是登入頁。 */
  readonly asksPassword: boolean;
}

/** 裡面不是給人看的字。 */
const SKIPPED = new Set(["script", "style", "noscript", "template", "svg", "iframe", "select", "textarea", "title"]);
const BREAKS = new Set(["address", "article", "aside", "br", "dd", "div", "dt", "footer", "h1", "h2", "h3", "h4", "h5", "h6", "header", "hr", "li", "main", "nav", "ol", "p", "section", "table", "tr", "ul"]);
const MAX_TAG_CHARS = 4000;
const MAX_TITLE_CHARS = 200;
const MAX_LABEL_CHARS = 40;
const MAX_LINKS_SEEN = 500;

const ENTITIES: Readonly<Record<string, string>> = {
  amp: "&", lt: "<", gt: ">", quot: '"', apos: "'", nbsp: " ", copy: "©", reg: "®", trade: "™",
  ndash: "–", mdash: "—", hellip: "…", middot: "·", times: "×", deg: "°", plusmn: "±",
};

function decodeEntities(text: string): string {
  return text.replace(/&(#[xX]?[0-9a-fA-F]{1,7}|[a-zA-Z]{2,8});/g, (whole, body: string) => {
    if (!body.startsWith("#")) return ENTITIES[body.toLowerCase()] ?? whole;
    const code = /^#x/i.test(body) ? Number.parseInt(body.slice(2), 16) : Number.parseInt(body.slice(1), 10);
    return Number.isInteger(code) && code > 0 && code <= 0x10ffff ? String.fromCodePoint(code) : whole;
  });
}

const oneLine = (text: string): string => decodeEntities(text).replace(/\s+/g, " ").trim();

/** 標籤的 `>`；引號裡的不算。找不到回 -1。 */
function tagEnd(html: string, from: number): number {
  let quote = "";
  let afterEquals = false;
  for (let index = from + 1; index < html.length; index += 1) {
    const char = html[index]!;
    if (quote !== "") {
      if (char === quote) quote = "";
    } else if (char === ">") {
      return index;
    } else if (afterEquals && (char === '"' || char === "'")) {
      quote = char;
      afterEquals = false;
    } else if (char === "=") {
      afterEquals = true;
    } else if (char.trim() !== "") {
      afterEquals = false;
    }
  }
  return -1;
}

function attributes(tag: string): ReadonlyMap<string, string> {
  const found = new Map<string, string>();
  for (const match of tag.slice(0, MAX_TAG_CHARS).matchAll(/([^\s"'<>/=]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+)))?/g)) {
    const name = match[1]!.toLowerCase();
    if (!found.has(name)) found.set(name, decodeEntities(match[2] ?? match[3] ?? match[4] ?? ""));
  }
  return found;
}

export function readHtml(html: string): RawPage {
  // 只換 ASCII 大小寫：長度不變，位置才對得上原文。
  const lower = html.replace(/[A-Z]/g, (char) => char.toLowerCase());
  const parts: string[] = [];
  const links: { href: string; label: string }[] = [];
  let title = "";
  let description = "";
  let asksPassword = false;
  let link: { href: string; label: string } | null = null;

  const say = (text: string): void => {
    if (text === "") return;
    parts.push(text);
    if (link !== null && link.label.length < MAX_LABEL_CHARS * 4) link.label += text;
  };

  let at = 0;
  while (at < html.length) {
    const open = html.indexOf("<", at);
    if (open < 0) {
      say(html.slice(at));
      break;
    }
    say(html.slice(at, open));
    if (lower.startsWith("<!--", open)) {
      const close = html.indexOf("-->", open + 4);
      at = close < 0 ? html.length : close + 3;
      continue;
    }
    if (!/[a-z/!?]/.test(lower[open + 1] ?? "")) {
      say("<");
      at = open + 1;
      continue;
    }
    const end = tagEnd(html, open);
    if (end < 0) break;
    const tag = html.slice(open + 1, end);
    const named = /^(\/?)([a-zA-Z][a-zA-Z0-9-]*)/.exec(tag);
    at = end + 1;
    if (named === null) continue;
    const closing = named[1] === "/";
    const name = named[2]!.toLowerCase();
    if (BREAKS.has(name)) parts.push("\n");
    else if (name === "td" || name === "th") parts.push(" ");
    if (name === "a") {
      link = null;
      if (!closing && links.length < MAX_LINKS_SEEN) {
        const href = attributes(tag.slice(1)).get("href")?.trim() ?? "";
        if (href !== "") links.push((link = { href, label: "" }));
      }
      continue;
    }
    if (closing) continue;
    if (name === "meta") {
      const found = attributes(tag.slice(4));
      const key = (found.get("name") ?? found.get("property") ?? "").toLowerCase();
      if ((key === "description" || key === "og:description") && description === "") description = oneLine(found.get("content") ?? "");
      continue;
    }
    if (name === "input" && attributes(tag.slice(5)).get("type")?.toLowerCase() === "password") asksPassword = true;
    if (SKIPPED.has(name) && !tag.endsWith("/")) {
      const close = lower.indexOf(`</${name}`, at);
      if (name === "title" && title === "") title = oneLine(html.slice(at, close < 0 ? at : close)).slice(0, MAX_TITLE_CHARS);
      at = close < 0 ? html.length : close;
    }
  }

  const lines = decodeEntities(parts.join(""))
    .split("\n")
    .map((line) => line.replace(/\s+/g, " ").trim())
    .filter((line) => line !== "");
  // 只靠腳本畫畫面的網站，內文是空的，摘要說明是唯一讀得到的字。
  const text = lines.join("\n") || description;
  return {
    title,
    text,
    links: links.map((found) => ({ href: found.href, label: oneLine(found.label).slice(0, MAX_LABEL_CHARS) })),
    asksPassword,
  };
}
