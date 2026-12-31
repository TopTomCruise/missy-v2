/** 對話歷史的上限與檢查（票 #374）。 */
import type { ChatTurn } from "./chatTypes";

/** 一次帶幾則對話、每則幾個字；超過丟最舊的。手機用同一組數字（ChatLimits）。 */
export const MAX_CHAT_MESSAGES = 12;
export const MAX_CHAT_MESSAGE_CHARS = 2000;

/**
 * 讀檔回覆在歷史裡只留這一句（票 #527）：檔案裡的字不拿給任何模型，也不當可照抄的資料，
 * 所以檔案裡夾帶的指令碰不到動作；接著問就重讀一次。
 */
export const FILE_TURN_TEXT = "（讀他傳的檔案回的話）";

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
    .map((turn) =>
      turn.fromFile === true && turn.role === "missy"
        ? { role: turn.role, text: FILE_TURN_TEXT, fromFile: true }
        : { role: turn.role, text: [...turn.text].slice(0, MAX_CHAT_MESSAGE_CHARS).join("") },
    );
  return { ok: true, turns };
}
