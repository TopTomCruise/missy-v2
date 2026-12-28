import type { MigrationStep } from "./migrations";

/** 票 #511：會後整理量測。只記最後一段音檔上傳完成的時間（毫秒），不含任何內容。 */
export const V37: readonly MigrationStep[] = [
  {
    addColumn: ["transcription_job", "audio_uploaded_at_ms"],
    sql: "ALTER TABLE transcription_job ADD COLUMN audio_uploaded_at_ms INTEGER NOT NULL DEFAULT 0",
  },
];
