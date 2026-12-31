// 票 #509：原句到期後，回執裡存的自動項目副本也要一起清；重送回同一份結果但不能帶回原句。
import type { SqlExecutor } from "./migrations";
import { maybeText } from "./rows";

/** 把回執裡屬於這些草稿的 `quote` 欄位拿掉（草稿、推進建議、成交日依據、自動項目都走同一條）。 */
export function scrubReceiptQuotesForDrafts(sql: SqlExecutor, draftIds: ReadonlySet<string>): void {
  if (draftIds.size === 0) return;
  const rows = sql
    .exec(
      `SELECT client_mutation_id, receipt_json FROM receipt
        WHERE instr(receipt_json, '"quote"') > 0 OR instr(receipt_json, '"autoActions"') > 0`,
    )
    .toArray();
  for (const row of rows) {
    const json = maybeText(row, "receipt_json") ?? "{}";
    const result = JSON.parse(json) as unknown;
    let changed = false;
    const visit = (node: unknown): void => {
      if (Array.isArray(node)) {
        for (const item of node) visit(item);
        return;
      }
      if (node === null || typeof node !== "object") return;
      const record = node as Record<string, unknown>;
      const from = record.draftId ?? record.quoteDraftId;
      if (typeof from === "string" && draftIds.has(from) && typeof record.quote === "string") {
        delete record.quote;
        changed = true;
      }
      for (const value of Object.values(record)) visit(value);
    };
    visit(result);
    if (!changed) continue;
    sql.exec(
      "UPDATE receipt SET receipt_json = ? WHERE client_mutation_id = ?",
      JSON.stringify(result),
      maybeText(row, "client_mutation_id"),
    );
  }
}
