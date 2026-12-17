/**
 * 雲端路由的日誌標記檢查（票 #150）。純字串處理、沒有 node: 匯入，
 * 測試（`cloud/test/route-log-markers.test.ts`）才能直接把原始碼餵進來，
 * 不必在 workerd 裡開子行程跑 lint。
 *
 * 舊版是從路由宣告往後讀固定字元數（900）找 `c.set("route", ...)`：短 handler 會借到下一個
 * handler 的標記，稽核 25 條非 `/healthz` 路由時有 14 條拿掉標記仍然放行。現在只認
 * `registerRoute(app, { method, path, name }, handler)`：每個呼叫的引數範圍自己掃出來，
 * 標記（options 的 `name`）只能屬於那一條路由。
 */

const CALL = /\bregisterRoute\s*\(/g;
const DIRECT_REGISTRATION = /\bapp\s*\.\s*(get|post|put|delete)\s*\(/g;
const ROUTE_METHODS = new Set(["GET", "POST", "PUT", "DELETE"]);
/** `registerRoute(app, { method, path, name }, handler)` 的第二個引數只認這三個欄位。 */
const OPTION_KEYS = new Set(["method", "path", "name"]);
/** 哨兵值：沒有命中任何路由時用，不算一條路由。 */
const UNMATCHED = "unmatched";

export function parseRouteNames(logSource) {
  const union = /export type RouteName\s*=([\s\S]*?);/.exec(logSource);
  if (!union) return [];
  return [...union[1].matchAll(/"([^"]+)"/g)].map((match) => match[1]);
}

function skipString(source, index) {
  const quote = source[index];
  let cursor = index + 1;
  while (cursor < source.length) {
    if (source[cursor] === "\\") {
      cursor += 2;
      continue;
    }
    if (source[cursor] === quote) return cursor;
    cursor += 1;
  }
  return source.length;
}

/** 跳過字串與註解才找括號，handler 裡的 `)` 不會提早收工。 */
function matchingBracket(source, openIndex) {
  const open = source[openIndex];
  const close = open === "(" ? ")" : open === "{" ? "}" : "]";
  let depth = 0;
  for (let cursor = openIndex; cursor < source.length; cursor += 1) {
    const char = source[cursor];
    if (char === '"' || char === "'" || char === "`") {
      cursor = skipString(source, cursor);
      continue;
    }
    if (char === "/" && source[cursor + 1] === "/") {
      cursor = source.indexOf("\n", cursor);
      if (cursor < 0) return -1;
      continue;
    }
    if (char === "/" && source[cursor + 1] === "*") {
      cursor = source.indexOf("*/", cursor + 2);
      if (cursor < 0) return -1;
      cursor += 1;
      continue;
    }
    if (char === open) depth += 1;
    else if (char === close) {
      depth -= 1;
      if (depth === 0) return cursor;
    }
  }
  return -1;
}

/** 呼叫自己的引數範圍：逗號只在最外層才算分隔，handler 裡的逗號不算。 */
function splitArguments(source, openIndex, closeIndex) {
  const args = [];
  let start = openIndex + 1;
  let depth = 0;
  for (let cursor = openIndex + 1; cursor < closeIndex; cursor += 1) {
    const char = source[cursor];
    if (char === '"' || char === "'" || char === "`") {
      cursor = skipString(source, cursor);
      continue;
    }
    if (char === "/" && source[cursor + 1] === "/") {
      cursor = source.indexOf("\n", cursor);
      if (cursor < 0) break;
      continue;
    }
    if (char === "/" && source[cursor + 1] === "*") {
      cursor = source.indexOf("*/", cursor + 2);
      if (cursor < 0) break;
      cursor += 1;
      continue;
    }
    if (char === "(" || char === "[" || char === "{") depth += 1;
    else if (char === ")" || char === "]" || char === "}") depth -= 1;
    else if (char === "," && depth === 0) {
      args.push({ start, end: cursor });
      start = cursor + 1;
    }
  }
  args.push({ start, end: closeIndex });
  return args;
}

/**
 * 把註解與字串的內容換成空白（長度不變，索引照舊）：文件註解裡寫 `registerRoute()` 或
 * `app.get(...)` 只是說明，不該被當成一次註冊。字串裡的 `/` 也不會被誤認成註解。
 */
function maskCommentsAndStrings(source) {
  const masked = source.split("");
  const blank = (from, to) => {
    for (let cursor = from; cursor <= to && cursor < masked.length; cursor += 1) {
      if (masked[cursor] !== "\n") masked[cursor] = " ";
    }
  };
  for (let cursor = 0; cursor < source.length; cursor += 1) {
    const char = source[cursor];
    if (char === "/" && source[cursor + 1] === "/") {
      const end = source.indexOf("\n", cursor);
      const stop = end < 0 ? source.length - 1 : end - 1;
      blank(cursor, stop);
      cursor = stop;
      continue;
    }
    if (char === "/" && source[cursor + 1] === "*") {
      const end = source.indexOf("*/", cursor + 2);
      const stop = end < 0 ? source.length - 1 : end + 1;
      blank(cursor, stop);
      cursor = stop;
      continue;
    }
    if (char === '"' || char === "'" || char === "`") {
      const end = skipString(source, cursor);
      blank(cursor, end);
      cursor = end;
    }
  }
  return masked.join("");
}

/** 整段就是一個字串字面值才算數：`"x"` 可以，`name` 或 `"a" + "b"` 不行。 */
function stringLiteral(text) {
  const trimmed = text.trim();
  const match = /^"([^"\\]*)"$/.exec(trimmed);
  return match ? match[1] : null;
}

/**
 * `{ method: "GET", path: "/v1/brands", name: "brand_list" }` 的欄位。
 * 回傳 key → { value（字串字面值的內容，不是字面值就是 null）, start, end }，位置是原始碼的絕對索引。
 */
function parseOptions(source, openIndex, closeIndex) {
  const options = new Map();
  // 引數前面可能有空白與換行，`{` 不一定剛好在 start。
  let braceIndex = openIndex;
  while (braceIndex < closeIndex && source[braceIndex] !== "{") {
    if (!/\s/.test(source[braceIndex])) return options;
    braceIndex += 1;
  }
  if (source[braceIndex] !== "{") return options;
  const objectEnd = matchingBracket(source, braceIndex);
  if (objectEnd < 0) return options;
  for (const property of splitArguments(source, braceIndex, objectEnd)) {
    const text = source.slice(property.start, property.end);
    const match = /^\s*([A-Za-z_$][\w$]*)\s*:\s*([\s\S]*?)\s*$/.exec(text);
    if (!match) continue;
    options.set(match[1], { value: stringLiteral(match[2]), start: property.start, end: property.end });
  }
  return options;
}

function lineOf(source, index) {
  return source.slice(0, index).split("\n").length;
}

export function checkRouteLogMarkers({ appSource, logSource }) {
  const declared = new Set(parseRouteNames(logSource));
  const routes = [];
  const problems = [];
  const seen = new Map();
  const masked = maskCommentsAndStrings(appSource);

  for (const call of masked.matchAll(CALL)) {
    // 函式宣告不是註冊：`function registerRoute<P extends string>(...)`。
    if (/\bfunction\s*$/.test(masked.slice(0, call.index))) continue;
    const openIndex = call.index + call[0].length - 1;
    const closeIndex = matchingBracket(appSource, openIndex);
    const line = lineOf(appSource, call.index);
    if (closeIndex < 0) {
      problems.push(`src/app.ts:${line}: registerRoute(...) 的括號沒有收好，無法確認這條路由的標記`);
      continue;
    }

    const args = splitArguments(appSource, openIndex, closeIndex).map((arg) => ({
      ...arg,
      text: appSource.slice(arg.start, arg.end),
    }));
    const labelOf = (method, path) => `「${method ?? "?"} ${path ?? "?"}」`;
    if (args.length !== 3) {
      problems.push(
        `src/app.ts:${line}: registerRoute(...) 要是三個引數（app、{ 方法、路徑、名稱 }、handler），現在有 ${args.length} 個`,
      );
      continue;
    }
    if (args[0].text.trim() !== "app") {
      problems.push(`src/app.ts:${line}: registerRoute(...) 註冊的對象不是這個 app`);
      continue;
    }
    const options = parseOptions(appSource, args[1].start, args[1].end);
    const method = options.get("method")?.value ?? null;
    const path = options.get("path")?.value ?? null;
    const label = labelOf(method, path);
    const unknownKeys = [...options.keys()].filter((key) => !OPTION_KEYS.has(key));
    if (unknownKeys.length > 0) {
      problems.push(`src/app.ts:${line}: ${label} 的 registerRoute(...) 有不認得的欄位 ${unknownKeys.join("、")}`);
    }
    if (method === null || !ROUTE_METHODS.has(method)) {
      problems.push(`src/app.ts:${line}: ${label} 的方法不是 GET／POST／PUT／DELETE`);
      continue;
    }
    if (path === null || !path.startsWith("/")) {
      problems.push(`src/app.ts:${line}: ${label} 的路徑不是以 "/" 開頭的字串字面值`);
      continue;
    }
    const name = options.get("name")?.value ?? null;
    if (name === null) {
      // 這一條就是「拿掉標記」的反例：名稱不在自己的註冊裡，日誌會退化成 unmatched。
      problems.push(
        `src/app.ts:${line}: ${label} 沒有自己的日誌標記（registerRoute 的 name 要是 RouteName 字串字面值）`,
      );
      continue;
    }
    if (!declared.has(name)) {
      problems.push(`src/app.ts:${line}: ${label} 的日誌名稱 ${name} 不在 log.ts 的 RouteName 裡`);
    }
    const previous = seen.get(name);
    if (previous !== undefined) {
      problems.push(`src/app.ts:${line}: ${label} 與第 ${previous} 行共用日誌名稱 ${name}，兩條路由會記成同一條`);
    } else {
      seen.set(name, line);
    }
    const nameOption = options.get("name");
    routes.push({
      method,
      path,
      name,
      line,
      // 從 name 前面那個逗號刪到字面值結束：就是「這條路由漏了標記」的樣子。
      markerStart: appSource[nameOption.start - 1] === "," ? nameOption.start - 1 : nameOption.start,
      markerEnd: nameOption.end,
    });
  }

  for (const match of masked.matchAll(DIRECT_REGISTRATION)) {
    const line = lineOf(appSource, match.index);
    const method = match[1].toUpperCase();
    // 路徑抓得到就一併報，沒有的話至少說出方法（字串內容在 mask 裡是空白，得讀原始碼）。
    const literal = /^\s*"([^"]*)"/.exec(appSource.slice(match.index + match[0].length));
    const label = literal ? `「${method} ${literal[1]}」` : `「${method}」`;
    problems.push(
      `src/app.ts:${line}: ${label}沒有走 registerRoute(...) 註冊；直接 app.${match[1]}(...) 會漏掉日誌標記（票 #150）`,
    );
  }

  for (const name of declared) {
    if (name === UNMATCHED) continue;
    if (!seen.has(name)) problems.push(`src/log.ts: RouteName ${name} 沒有任何路由在用（一一對應被破壞）`);
  }

  return { routes, problems };
}
