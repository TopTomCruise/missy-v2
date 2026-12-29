import type { SqlExecutor } from "./migrations";
import { num } from "./rows";

/** 跨階段／推進事實表的單一遞增序號：分辨使用者改之前或之後才到的會議，不用猜時間戳。 */
export function nextFactSeq(sql: SqlExecutor): number {
  const row = sql
    .exec(
      `SELECT MAX(n) AS n FROM (
         SELECT COALESCE(MAX(seq), 0) AS n FROM deal_stage_human_change
         UNION ALL SELECT COALESCE(MAX(fact_seq), 0) AS n FROM draft_stage_candidate
         UNION ALL SELECT COALESCE(MAX(seq), 0) AS n FROM deal_progress_human
         UNION ALL SELECT COALESCE(MAX(fact_seq), 0) AS n FROM draft_progress_candidate
       )`,
    )
    .one();
  return num(row, "n") + 1;
}
