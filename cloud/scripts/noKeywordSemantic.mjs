// 票 #499：自動檢查擋下新增的中文語意關鍵字正規表示式。
// 保留白名單：日期格式、電話遮蔽／代號、Email 與網址、數字核對、頁碼／講者／出處前綴格式。
// 既有尚未搬遷的非 #499 檔案以數量預算凍結（只准減、不准增）；#499 範圍與所有新檔案一律 0。

const CJK = /[\u4e00-\u9fff]/;

/**
 * 核對資料／格式的合法中文正規表示式白名單（不是猜意思）：
 * - 電話遮蔽與代號：〔電話\d+〕、〔號碼\d+〕、〔原號碼\d+〕、〔電話網址\d+〕、幣別與單位邊界
 * - 檔案頁首與講者／出處格式：^第\s\d+\s頁・、^講者\s*\d+$、^出處：...
 * - 日期／中文數字解析：[零〇一二兩三四五六七八九十百]+
 */
const WHITELIST_PATTERNS = [
  /^\/\^?〔(?:電話|號碼|原號碼|電話網址)(?:\(\?:電話\|號碼\))?/,
  /〔(?:\(\?:)?(?:電話|號碼|原號碼|電話網址)/,
  /^\(\?:\\\$|NT\|預算\|金額\|價格\?\)/,
  /^\^\[ ]\{0,2\}\(\?:元\|萬\|千\|塊\|%\)/,
  /^\^第\\s\\d\+\\s頁・/,
  /^\^講者\\s\*\\d\+\$/,
  /^\^出處：/,
  /\[\\p\{P\}\\p\{S\}日\]/,
  /\[零〇一二兩三四五六七八九十百\]\+/,
  /^\^?\[a-z0-9甲乙丙丁/,
  /^(?:\^)?\(\?:上午\|早上\|清晨\|凌晨\|中午\|下午\|傍晚\|晚上\|夜間\|半夜\)/,
  /^\/(?:上午|早上|清晨|凌晨|中午|下午|傍晚|晚上|夜間|半夜|下午|傍晚|晚上|夜間)(?:\|(?:上午|早上|清晨|凌晨|中午|下午|傍晚|晚上|夜間|半夜))*\/[gimsuy]*$/,
];

/** 語意關鍵字特徵：常見中文語意詞彙列舉（A|B）、疑問詞／語氣詞／否定完成詞。 */
const SEMANTIC_GRAMMAR = /嗎|哪(?:一|\(\?:一\))|已經|已\|了|完成|搞定|好了|是否|確定|確認|無法|沒辦法|不能|不支援|逾期|過期|未回|沒回|已讀不回|音訊全無|石沉大海|寄出|刪除|刪掉|移除|新增|改名|品牌\|聯絡人\|商機\|待辦/;
const CJK_ALTERNATION = /[\u4e00-\u9fff]{1,6}\|[\u4e00-\u9fff]{1,6}/;

/**
 * 尚未搬遷的既有檔案預算（非 #499 範圍，只准減不准增）：
 * - src/brandImport.ts：CSV 欄位表頭推斷（舊功能）
 * - src/briefPlan.ts：NAME_CLAIM 稱謂人名接地檢查（非語意意圖猜測）
 * - src/entityAutoFacts.ts：佔位名稱（「未命名／未知／待確認／待補」）
 * - src/mailbox.ts：#584 候選 1（自動回覆主旨與引用分隔線，本票明確不動）
 * - src/watches.ts：舊版追蹤文字尾巴檢查
 */
export const LEGACY_SEMANTIC_BUDGET = {
  "src/brandImport.ts": 1,
  "src/briefPlan.ts": 1,
  "src/entityAutoFacts.ts": 8,
  "src/mailbox.ts": 3,
  "src/watches.ts": 1,
};

function stripComments(source) {
  let out = "";
  let i = 0;
  while (i < source.length) {
    const ch = source[i];
    const next = source[i + 1];
    if (ch === "/" && next === "/") {
      while (i < source.length && source[i] !== "\n") i += 1;
      continue;
    }
    if (ch === "/" && next === "*") {
      i += 2;
      while (i < source.length && !(source[i] === "*" && source[i + 1] === "/")) i += 1;
      i += 2;
      continue;
    }
    if (ch === '"' || ch === "'" || ch === "`") {
      const quote = ch;
      out += ch;
      i += 1;
      while (i < source.length) {
        const c = source[i];
        out += c;
        if (c === "\\" && i + 1 < source.length) {
          out += source[i + 1];
          i += 2;
          continue;
        }
        if (c === quote) {
          i += 1;
          break;
        }
        i += 1;
      }
      continue;
    }
    out += ch;
    i += 1;
  }
  return out;
}

function isWhitelisted(expr) {
  const inner = expr.replace(/^\/|\/[gimsuy]*$/g, "").trim();
  if (WHITELIST_PATTERNS.some((pattern) => pattern.test(expr) || pattern.test(inner))) return true;
  // 電話遮蔽幣別前／後綴
  if (inner === "(?:\\$|NT|預算|金額|價格?)[ ]{0,2}$" || inner === "^[ ]{0,2}(?:元|萬|千|塊|%)") return true;
  // 日期／時間詞彙（上午／下午／晚上／中午…）與月日格式（本月 15 日／下月三號）
  if (/^(?:上午|早上|清晨|凌晨|中午|下午|傍晚|晚上|夜間|半夜)(?:\|(?:上午|早上|清晨|凌晨|中午|下午|傍晚|晚上|夜間|半夜))*$/.test(inner)) return true;
  if (expr.includes("上午|早上|清晨|凌晨|中午|下午|傍晚|晚上|夜間|半夜") && !SEMANTIC_GRAMMAR.test(expr)) return true;
  if (/月\\+s\*\(\?</.test(expr) && expr.includes("[日號]") && !SEMANTIC_GRAMMAR.test(expr)) return true;
  // 單純數字／中文數字解析（非語意判斷）
  if (/^\\d\+\|\[零〇一二兩三四五六七八九十百\]\+$/.test(inner)) return true;
  // 內部 placeholder 移除（「〇」等純標記替換不進這裡）
  return false;
}

function looksSemantic(expr) {
  if (!CJK.test(expr)) return false;
  if (isWhitelisted(expr)) return false;
  return SEMANTIC_GRAMMAR.test(expr) || CJK_ALTERNATION.test(expr);
}

/** 非正則字串語意比對的窄特徵（只抓高信度語意片語與詞彙清單，避免誤擋顯示格式與資料檢查）。 */
const NON_REGEX_SEMANTIC_PHRASE =
  /已經|已完成|搞定|好了|還沒確定|尚未確定|不確定|已補報價|沒回覆|未回覆|尚未回覆|已讀不回|音訊全無|石沉大海|沒辦法|不支援|要不要|是否確定|確定要|寄出|刪掉|逾期|過期/;

/** 掃描所有單行正規表示式字面值、`new RegExp(...)`（含多行陣列 `.join("|")`）與高信度非正則字串語意比對。 */
export function findSemanticKeywordPatterns(source) {
  const clean = stripComments(source);
  const hits = [];

  // 1. Regex literals `/.../`
  const literalRegex = /(?:(?<=[\s=(!,?:;+\[{&|])|^)\/(?![/*])(?:\\.|[^/\\\n])+\/[gimsuy]*/gm;
  for (const match of clean.matchAll(literalRegex)) {
    const expr = match[0];
    if (looksSemantic(expr)) hits.push(expr);
  }

  // 2. `new RegExp(...)` (including multiline `[...].join("|")` or template literals)
  const newRegExp = /new\s+RegExp\s*\(([\s\S]*?)\)\s*[;,\n)]/g;
  for (const match of clean.matchAll(newRegExp)) {
    const arg = match[1] ?? "";
    if (looksSemantic(arg)) hits.push(`new RegExp(${arg.replace(/\s+/g, " ").trim().slice(0, 80)})`);
  }

  // 3. Only flag string/template constants that actually use regex syntax AND are passed to `new RegExp(...)` (e.g. SELF_DID in old chatClaims.ts)
  const regexConst = /(?:const|let)\s+([A-Z_][A-Z0-9_]*)\s*=\s*(?:"(?:\\.|[^"\\])*"|`(?:\\.|[^`\\])*`)/g;
  const usedInRegExp = new Set([...clean.matchAll(/new\s+RegExp\s*\(([^)]*)\)/g)].flatMap((m) => [...(m[1] ?? "").matchAll(/[A-Z_][A-Z0-9_]*/g)].map((id) => id[0])));
  for (const match of clean.matchAll(regexConst)) {
    const name = match[1];
    const expr = match[0];
    if (!usedInRegExp.has(name) && !/(?:\(\?:|\(\?!|\(\?<!|\(\?=)/.test(expr)) continue;
    if (CJK_ALTERNATION.test(expr) && SEMANTIC_GRAMMAR.test(expr) && !isWhitelisted(expr)) {
      hits.push(expr.replace(/\s+/g, " ").trim().slice(0, 80));
    }
  }

  // 4. Non-regex direct string semantic checks: `.includes("已讀不回")`, `.startsWith("...")`, `.endsWith("...")`, `.indexOf("...")`
  const directStringCheck = /\.(?:includes|startsWith|endsWith|indexOf)\s*\(\s*(["'`])([^"'`\n]{2,20})\1/g;
  for (const match of clean.matchAll(directStringCheck)) {
    const term = match[2] ?? "";
    if (CJK.test(term) && !isWhitelisted(term) && NON_REGEX_SEMANTIC_PHRASE.test(term)) {
      hits.push(match[0].trim().slice(0, 80));
    }
  }

  // 5. Non-regex keyword array matching: `["已寄", "完成", "搞定"].some((w) => ...)`
  const keywordArrayCheck = /\[([^\[\]]{2,200})\]\s*\.\s*(?:some|every|find|includes)\s*\(/g;
  for (const match of clean.matchAll(keywordArrayCheck)) {
    const items = match[1] ?? "";
    const cjkItems = [...items.matchAll(/(["'`])([^"'`\n]*[\u4e00-\u9fff][^"'`\n]*)\1/g)].map((m) => m[2] ?? "");
    if (cjkItems.length < 2) continue;
    const joined = cjkItems.join("|");
    if (!isWhitelisted(joined) && (SEMANTIC_GRAMMAR.test(joined) || NON_REGEX_SEMANTIC_PHRASE.test(joined))) {
      hits.push(match[0].replace(/\s+/g, " ").trim().slice(0, 80));
    }
  }

  return hits;
}

export function semanticKeywordProblems(rel, source) {
  const hits = findSemanticKeywordPatterns(source);
  const budget = Object.hasOwn(LEGACY_SEMANTIC_BUDGET, rel) ? LEGACY_SEMANTIC_BUDGET[rel] : 0;
  if (hits.length <= budget) return [];
  const sample = hits.slice(0, 3).map((item) => item.slice(0, 60)).join("、");
  return [
    `${rel}: 偵測到 ${hits.length} 處中文語意關鍵字規則（上限 ${budget}）：${sample}。意思請改由模型明確欄位回傳（票 #499）`,
  ];
}
