import type { MigrationStep } from "./migrations";

/**
 * 票 #543（Tom 定案）：Missy 要拿出來問的事收進待辦，只留一套。
 * 第一階段的三張提問表沒上過 staging（目前 36），直接拿掉。版號 46 是 #582（#526）的，這支排在它後面合併。
 */
export const V47: readonly MigrationStep[] = [
  { addColumn: ["todo", "ask_json"], sql: "ALTER TABLE todo ADD COLUMN ask_json TEXT" },
  { addColumn: ["todo", "ask_show"], sql: "ALTER TABLE todo ADD COLUMN ask_show INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["todo", "ask_surfaced_date"], sql: "ALTER TABLE todo ADD COLUMN ask_surfaced_date TEXT NOT NULL DEFAULT ''" },
  { addColumn: ["todo", "ask_undo_json"], sql: "ALTER TABLE todo ADD COLUMN ask_undo_json TEXT" },
  "DROP TABLE IF EXISTS progress_ask_undo",
  "DROP TABLE IF EXISTS progress_ask_suppression",
  "DROP TABLE IF EXISTS progress_ask",
];
