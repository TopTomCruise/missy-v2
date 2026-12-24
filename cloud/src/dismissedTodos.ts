// 給模型看的「以後別推這類」已刪待辦。帳號檢查在 WorkspaceDO。
import { SuppressionReason } from "../../contract/gen/ts/missy/v2/card_pb.js";
import { TodoState } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import type { BrandId } from "./ids";
import type { SqlExecutor } from "./migrations";
import { MAX_DISMISSED_TODOS, type PlanDismissedTodo } from "./providers/llm";

/** 這一案最近被刪、原因是「以後別推這類」的待辦（內容＋原因，最新在前，最多 10 筆）。 */
export function dismissedTodosByDeal(sql: SqlExecutor, brandId: BrandId | null): Map<string, PlanDismissedTodo[]> {
  const rows = sql
    .exec(
      `SELECT todo.deal_id AS deal_id, todo.text AS text
         FROM todo JOIN deal ON deal.deal_id = todo.deal_id
        WHERE (?1 IS NULL OR deal.brand_id = ?1) AND todo.state = ?2 AND todo.removal_reason = ?3
        ORDER BY CASE WHEN todo.removed_at IS NULL THEN 1 ELSE 0 END ASC,
                 todo.removed_at DESC, todo.rowid DESC`,
      brandId,
      TodoState.DISMISSED,
      SuppressionReason.DONT_SUGGEST_THIS_KIND,
    )
    .toArray() as readonly Record<string, unknown>[];
  const byDeal = new Map<string, PlanDismissedTodo[]>();
  for (const row of rows) {
    const dealId = String(row["deal_id"]);
    const list = byDeal.get(dealId) ?? [];
    const content = String(row["text"]).trim();
    if (list.length >= MAX_DISMISSED_TODOS || content.length === 0) continue;
    list.push({ text: content, reason: "dont_suggest_this_kind" });
    byDeal.set(dealId, list);
  }
  return byDeal;
}
