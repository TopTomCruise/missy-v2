import type { MigrationStep } from "./migrations";

/**
 * 票 #526：公司資料的待確認與「最近刪除」。
 * 資料庫版本 46：#543 用 44、#539 用 45，兩張先合併。
 * - `review_choices`：非 NULL＝待確認（JSON 選項，可以是空陣列）。
 * - `restore_state`：使用者刪除前的狀態；NULL＝不是使用者刪的（對話卡「復原」掉的），不列在最近刪除。
 */
export const V46: readonly MigrationStep[] = [
  { sql: `ALTER TABLE company_info ADD COLUMN review_choices TEXT`, addColumn: ["company_info", "review_choices"] },
  { sql: `ALTER TABLE company_info ADD COLUMN restore_state INTEGER`, addColumn: ["company_info", "restore_state"] },
];
