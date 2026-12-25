// 給模型看的「以後別推這類」已刪待辦。帳號檢查在 WorkspaceDO。
import { SuppressionReason } from "../../contract/gen/ts/missy/v2/card_pb.js";
import { TodoState } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import type { BrandId } from "./ids";
import type { SqlExecutor } from "./migrations";
import { MAX_DISMISSED_TODOS, type PlanDismissedTodo } from "./providers/llm";

/** 這一案最近被刪、原因是「以後別推這類」的待辦或匯入建議（內容＋原因，最新在前，最多 10 筆）。 */
export function dismissedTodosByDeal(sql: SqlExecutor, brandId: BrandId | null): Map<string, PlanDismissedTodo[]> {
  const todoRows = sql
    .exec(
      `SELECT todo.deal_id AS deal_id, todo.text AS text, todo.removed_at AS removed_at, todo.rowid AS sort_id
         FROM todo JOIN deal ON deal.deal_id = todo.deal_id
        WHERE (?1 IS NULL OR deal.brand_id = ?1) AND todo.state = ?2 AND todo.removal_reason = ?3`,
      brandId,
      TodoState.DISMISSED,
      SuppressionReason.DONT_SUGGEST_THIS_KIND,
    )
    .toArray() as readonly Record<string, unknown>[];
  const oppRows = sql
    .exec(
      `SELECT r.deal_id AS deal_id, r.text AS text, r.removed_at AS removed_at, r.rowid AS sort_id
         FROM import_opportunity_removed r JOIN deal ON deal.deal_id = r.deal_id
        WHERE (?1 IS NULL OR deal.brand_id = ?1) AND r.removal_reason = ?2`,
      brandId,
      SuppressionReason.DONT_SUGGEST_THIS_KIND,
    )
    .toArray() as readonly Record<string, unknown>[];
  const rows = [...todoRows, ...oppRows].sort((a, b) => {
    const atA = a["removed_at"] == null ? "" : String(a["removed_at"]);
    const atB = b["removed_at"] == null ? "" : String(b["removed_at"]);
    if ((atA === "") !== (atB === "")) return atA === "" ? 1 : -1;
    if (atA !== atB) return atB.localeCompare(atA);
    return Number(b["sort_id"] ?? 0) - Number(a["sort_id"] ?? 0);
  });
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
