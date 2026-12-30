// 票 #509：復原端點回傳的自動項目與商機現況（讓手機一次換掉草稿頁與商機頁的快照）。
import type { Deal } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import type { UndoResultExtras } from "./draftAutoActions";
import { draftAutoActions } from "./dealAutoActions";
import { expectedCloseMessage, presentClose } from "./dealExpectedClose";
import { dealProgress } from "./dealProgress";
import { DealId } from "./ids";
import type { SqlExecutor } from "./migrations";
import { maybeText } from "./rows";

export function autoUndoExtras(
  sql: SqlExecutor,
  draftId: string,
  keptCount: number,
  dealMessage: (dealId: DealId) => Deal | null,
  detachedDealId = "",
): UndoResultExtras {
  const draftRow = sql.exec("SELECT deal_id FROM draft WHERE draft_id = ?", draftId).toArray()[0];
  const currentDealId = draftRow === undefined ? "" : (maybeText(draftRow, "deal_id") ?? "");
  const dealId = DealId.parse(currentDealId.length > 0 ? currentDealId : detachedDealId);
  const deal = dealId === null ? null : dealMessage(dealId);
  return {
    ...(deal === null ? {} : { deal }),
    ...(dealId === null
      ? {}
      : { progress: dealProgress(sql, dealId), expectedClose: expectedCloseMessage(presentClose(sql, dealId)) }),
    autoActions: draftAutoActions(sql, draftId),
    keptCount,
  };
}

