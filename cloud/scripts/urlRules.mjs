// 網址會進紀錄（票 #401）：Workers Logs 替每一行紀錄附上請求方法、網址與路徑。
// staging 用設定去掉網址參數，路徑照留。所以雲端不從網址參數讀資料（資料走本文或標頭），
// 路徑參數只准是編號。

const READS = [
  /\.req(?:\.raw)?\.(?:query|queries)\s*\(/,
  /\.searchParams\b/,
  /\bvalid(?:ator)?\s*\(\s*["']query["']/,
  /\.req(?:\.raw)?\.url\b/,
];

// 唯一放行的寫法：只取路徑。
const PATHNAME_ONLY = /new URL\(c\.req\.url\)\.pathname\b/g;

export function urlProblems(rel, source) {
  const rest = source.replace(PATHNAME_ONLY, "pathname");
  if (!READS.some((pattern) => pattern.test(rest))) return [];
  return [`${rel}: 從網址讀資料；網址會進紀錄，請改走本文或標頭（只取路徑用 new URL(c.req.url).pathname）`];
}

/** 每個名字都是一種編號（`index` 是分段序號）。新增前先確認它的產生方式不含名稱與文字。 */
const ID_PARAMS = new Set([
  "recordingId",
  "index",
  "draftId",
  "brandId",
  "contactId",
  "dealId",
  "letterId",
  "pendingId",
  "todoId",
  "brandFactId",
  "itemId",
  "suggestionId",
  "noteId",
  "mailId",
  "watchId",
  "opportunityId",
  "questionId",
]);

export function pathParamProblems(paths) {
  return paths.flatMap((path) =>
    path
      .split("/")
      .filter((part) => part.includes("*") || (part.startsWith(":") && !ID_PARAMS.has(part.slice(1))))
      .map((part) => `src/app.ts: 路由 ${path} 的 ${part} 不是已知的編號參數；路徑會進紀錄，名稱與文字請走本文`),
  );
}
