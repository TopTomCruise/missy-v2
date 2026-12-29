import type { MigrationStep } from "./migrations";

/** 票 #495：使用者的自我介紹。一個帳號一列，跟著這個帳號的 WorkspaceDO 存亡。 */
export const V41: readonly MigrationStep[] = [
  `CREATE TABLE IF NOT EXISTS user_profile (
     id INTEGER PRIMARY KEY CHECK (id = 1),
     company TEXT NOT NULL DEFAULT '',
     sells TEXT NOT NULL DEFAULT '',
     target TEXT NOT NULL DEFAULT '',
     other TEXT NOT NULL DEFAULT '',
     updated_at TEXT NOT NULL
   )`,
];
