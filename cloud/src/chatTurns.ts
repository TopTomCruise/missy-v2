/** 對話歷史的形狀與上限（票 #374）。 */
export interface ChatTurn {
  readonly role: "user" | "missy";
  readonly text: string;
  /** 票 #527：Missy 這則話出自他傳的檔案。 */
  readonly fromFile?: boolean;
}

/** 一次帶幾則對話、每則幾個字；超過丟最舊的。手機用同一組數字（ChatLimits）。 */
export const MAX_CHAT_MESSAGES = 12;
export const MAX_CHAT_MESSAGE_CHARS = 2000;

export type ChatTurnsCheck =
  | { readonly ok: true; readonly turns: readonly ChatTurn[] }
  | { readonly ok: false; readonly reason: string };

/** 最後一則是使用者這次打的話：太長就擋下請他縮短；更早的只是背景，太長就截掉後面。 */
export function chatTurns(messages: readonly ChatTurn[]): ChatTurnsCheck {
  const last = messages.at(-1);
  if (last === undefined || last.role !== "user" || last.text.trim().length === 0) {
    return { ok: false, reason: "最後一則必須是你打的話" };
  }
  if ([...last.text].length > MAX_CHAT_MESSAGE_CHARS) {
    return { ok: false, reason: `一次最多 ${MAX_CHAT_MESSAGE_CHARS} 字，請縮短後再送` };
  }
  const turns = messages
    .slice(-MAX_CHAT_MESSAGES)
    .map((turn) => ({
      role: turn.role,
      text: [...turn.text].slice(0, MAX_CHAT_MESSAGE_CHARS).join(""),
      ...(turn.fromFile === true && turn.role === "missy" ? { fromFile: true } : {}),
    }));
  return { ok: true, turns };
}
