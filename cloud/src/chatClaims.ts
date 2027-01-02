/**
 * 對話回話的過濾（票 #374、#419、#420、#499）：
 * 不再用詞彙／句型猜模型有沒有說「已做完」或「做不到」；
 * 改由模型明確回傳 `replyKind`，程式只看明確欄位與實際動作／查詢狀態。
 * 「已完成」等文案由手機依實際執行結果產生。
 */

export const CHAT_REPLY_KINDS = [
  "none",
  "chat",
  "fact",
  "question",
  "cannot",
  "note_todo",
  "capabilities",
  "list_brands",
  "completion",
] as const;

export type ChatReplyKind = (typeof CHAT_REPLY_KINDS)[number];

/** 模型給的 `replyKind` 是否為有效枚舉值；缺漏或怪格式回 undefined（預設不放行）。 */
export function readReplyKind(value: unknown): ChatReplyKind | undefined {
  return CHAT_REPLY_KINDS.find((kind) => kind === value);
}

/** 是否為「做不到」類的回覆。 */
export const isDecliningKind = (kind: ChatReplyKind | undefined): boolean =>
  kind === "cannot" || kind === "note_todo";

export interface ReplyFilterContext {
  /** 這一輪真的查過資料。 */
  readonly queried: boolean;
  /** 這一輪有實際要交給手機執行的寫入動作。 */
  readonly hasActions: boolean;
  /** 這一輪的動作裡真的有 `todo.add`。 */
  readonly notesTodo: boolean;
}

/**
 * 依模型明確標示的 `replyKind` 與本輪結構狀態決定 `reply` 要不要留。
 * - `completion`、`none`、缺漏或未知值（fail-closed）：一律不放行，交由手機依執行結果顯示。
 * - `note_todo`：只有本輪真的包含 `todo.add` 才保留。
 * - `fact`：只有本輪真的查過資料才保留。
 * - `cannot`、`question`：保留。
 * - `chat`、`capabilities`、`list_brands`：只有沒有待執行動作時才保留。
 */
export function keepModelReply(
  reply: string,
  replyKind: ChatReplyKind | undefined,
  ctx: ReplyFilterContext,
): string {
  if (reply === "" || replyKind === undefined) return "";
  switch (replyKind) {
    case "none":
    case "completion":
      return "";
    case "cannot":
    case "question":
      return reply;
    case "note_todo":
      return ctx.notesTodo ? reply : "";
    case "fact":
      return ctx.queried ? reply : "";
    case "capabilities":
    case "list_brands":
    case "chat":
      return ctx.hasActions ? "" : reply;
  }
}

export interface FollowedByOptions {
  /** 模型那一句是不是提問（由明確欄位決定，不用標點或「嗎」猜）。 */
  readonly spokenIsQuestion?: boolean;
  /** 程式要接在後面的那一句是不是提問。 */
  readonly addedIsQuestion?: boolean;
}

/**
 * 查到的答案或程式狀態接上手機要補的那句；
 * 兩邊都是提問時不留原句提問（整段只問一個）。
 */
export function followedBy(spoken: string, added: string, options: FollowedByOptions = {}): string {
  const facts = options.addedIsQuestion === true && options.spokenIsQuestion === true ? "" : spoken;
  const said = facts.replace(/[，,；;]$/, "");
  return `${said === "" || /[。！!？?]$/.test(said) ? said : `${said}。`}${added}`;
}
