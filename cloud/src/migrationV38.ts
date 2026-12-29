import type { MigrationStep } from "./migrations";

/** 票 #508：會後草稿自動歸案與加入待辦的紀錄與復原狀態；舊草稿預設 0，不補做。 */
export const V38: readonly MigrationStep[] = [
  { addColumn: ["draft", "auto_actions_enabled"], sql: "ALTER TABLE draft ADD COLUMN auto_actions_enabled INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["draft", "auto_assignment_state"], sql: "ALTER TABLE draft ADD COLUMN auto_assignment_state INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["todo", "auto_state"], sql: "ALTER TABLE todo ADD COLUMN auto_state INTEGER NOT NULL DEFAULT 0" },
  { addColumn: ["todo", "deal_follows_draft"], sql: "ALTER TABLE todo ADD COLUMN deal_follows_draft INTEGER NOT NULL DEFAULT 1" },
  { addColumn: ["todo", "auto_base_revision"], sql: "ALTER TABLE todo ADD COLUMN auto_base_revision INTEGER NOT NULL DEFAULT 1" },
];
