// 票 #509：商機階段紀錄投影（原本在 WorkspaceDO 裡，搬到這裡讓行數預算留給新行為）。
import { create } from "@bufbuild/protobuf";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";

import { DealStageChangeSchema, type DealStageChange } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import type { DealId } from "./ids";
import type { SqlExecutor } from "./migrations";
import { num, text } from "./rows";

/** 階段紀錄，舊到新。 */
export function dealStageHistoryMessages(sql: SqlExecutor, dealId: DealId): DealStageChange[] {
  return sql
    .exec("SELECT from_stage, to_stage, changed_at, actor FROM deal_stage_change WHERE deal_id = ? ORDER BY rowid", dealId)
    .toArray()
    .map((row) =>
      create(DealStageChangeSchema, {
        fromStage: num(row, "from_stage"),
        toStage: num(row, "to_stage"),
        changedAt: timestampFromDate(new Date(text(row, "changed_at"))),
        actor: num(row, "actor"),
      }),
    );
}
