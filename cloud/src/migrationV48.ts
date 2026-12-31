import type { MigrationStep } from "./migrations";

/**
 * 票 #575：換名前後的整段與待換名的工作。放在 draft 上，草稿刪掉就一起清掉；
 * 不經契約送到手機、不進日誌。舊資料是空字串＝沒換過。
 */
export const V48: readonly MigrationStep[] = [
  { addColumn: ["draft", "name_fixes_json"], sql: "ALTER TABLE draft ADD COLUMN name_fixes_json TEXT NOT NULL DEFAULT ''" },
];
