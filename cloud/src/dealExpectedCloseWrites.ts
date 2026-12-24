// 預期成交日的三種寫入（票 #412）：填／清除、復原、改用／略過。版本對得上才改，改動與回執同一個交易。
import type { MutationRef } from "../../contract/gen/ts/missy/v2/mutation_pb.js";
import {
  changeExpectedClose,
  decideExpectedCloseSuggestion,
  expectedCloseResultJson,
  isCloseDate,
  setExpectedCloseByHand,
  undoExpectedClose,
  type PresentClose,
} from "./dealExpectedClose";
import { ApiError } from "./errors";
import { DealId } from "./ids";
import type { SqlExecutor } from "./migrations";

export type CloseOperation = "deal_close_set" | "deal_close_undo" | "deal_close_decide";

/** Durable Object 提供的回執與交易；這裡不碰它的私有狀態。 */
export interface CloseWriteHost {
  readonly sql: SqlExecutor;
  replay(operation: CloseOperation, mutation: MutationRef): string | null;
  save(operation: CloseOperation, mutation: MutationRef, json: string): string;
  receipt(mutation: MutationRef, applied: boolean, revision: number): string;
  dealExists(dealId: DealId): boolean;
  transaction(run: () => string): string;
}

export type CloseEdit =
  | { readonly kind: "set"; readonly date: string }
  | { readonly kind: "undo" }
  | { readonly kind: "decide"; readonly draftId: string; readonly adopt: boolean };

const OPERATIONS: Readonly<Record<CloseEdit["kind"], CloseOperation>> = {
  set: "deal_close_set",
  undo: "deal_close_undo",
  decide: "deal_close_decide",
};

function apply(sql: SqlExecutor, dealId: DealId, current: PresentClose, edit: CloseEdit): boolean {
  switch (edit.kind) {
    case "set":
      return setExpectedCloseByHand(sql, dealId, current, edit.date === "" ? null : edit.date);
    case "undo":
      return undoExpectedClose(sql, dealId, current);
    case "decide":
      return decideExpectedCloseSuggestion(sql, dealId, current, edit.draftId, edit.adopt);
  }
}

export function writeExpectedClose(host: CloseWriteHost, dealIdRaw: string, mutation: MutationRef, edit: CloseEdit): string {
  if (edit.kind === "set" && edit.date !== "" && !isCloseDate(edit.date)) {
    throw ApiError.badRequest("date 要是 YYYY-MM-DD 或空字串");
  }
  const dealId = DealId.parse(dealIdRaw);
  if (!dealId) throw ApiError.badRequest("deal_id 格式不正確");
  if (mutation.entityId !== dealId) throw ApiError.badRequest("mutation.entity_id 必須等於 deal_id");
  const operation = OPERATIONS[edit.kind];
  const replayed = host.replay(operation, mutation);
  if (replayed !== null) return replayed;
  if (!host.dealExists(dealId)) throw ApiError.notFound("找不到這個商機");
  return host.transaction(() => {
    const { applied, close } = changeExpectedClose(host.sql, dealId, mutation.baseRevision, (current) =>
      apply(host.sql, dealId, current, edit),
    );
    return host.save(operation, mutation, expectedCloseResultJson(host.receipt(mutation, applied, close.revision), close));
  });
}
