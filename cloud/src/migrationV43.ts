import type { MigrationStep } from "./migrations";

/**
 * 票 #541：會後／通話草稿的模型對方聯絡人建議（姓名／稱呼、把握程度、候選選項）。
 * 只存模型聽出的稱呼與選項，絕不存電話號碼或原始 LINE 名稱。
 * （編號接在 #559 的 41 與 #543 的 42 之後。）
 */
export const V43: readonly MigrationStep[] = [
  `CREATE TABLE IF NOT EXISTS draft_suggested_counterpart (
     draft_id TEXT PRIMARY KEY,
     payload_json TEXT NOT NULL
   )`,
];
