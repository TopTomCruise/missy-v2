// 更新狀況建議 → 契約訊息（票 #222 起的各種類）與沒套用原因的對照。純函式，Durable Object 只負責呼叫。
import { create } from "@bufbuild/protobuf";

import {
  DealUpdateAddFactSchema,
  DealUpdateAddTodoSchema,
  DealUpdateAnswerPendingSchema,
  DealUpdateApplySkipReason,
  DealUpdateCloseTodoSchema,
  DealUpdateItemSchema,
  DealUpdateRenameBrandSchema,
  DealUpdateReplaceFactSchema,
  DealUpdateReviseLetterSchema,
  DealUpdateUpdateTodoSchema,
  type DealUpdateItem,
} from "../../contract/gen/ts/missy/v2/deal_update_pb.js";
import { closeItemMessage } from "./dealExpectedClose";
import { progressItemMessage } from "./dealProgress";
import type { DealUpdateApplySkipReason as SkipReason } from "./dealUpdateApply";
import type { DealUpdatePlanItem } from "./dealUpdateProtocol";

const SKIP_REASONS: Readonly<Record<SkipReason, DealUpdateApplySkipReason>> = {
  target_changed: DealUpdateApplySkipReason.TARGET_CHANGED,
  target_not_in_deal: DealUpdateApplySkipReason.TARGET_NOT_IN_DEAL,
  pending_already_answered: DealUpdateApplySkipReason.PENDING_ALREADY_ANSWERED,
  letter_unavailable: DealUpdateApplySkipReason.LETTER_UNAVAILABLE,
  brand_name_taken: DealUpdateApplySkipReason.BRAND_NAME_TAKEN,
  not_chosen: DealUpdateApplySkipReason.NOT_CHOSEN,
};

export function applySkipReason(reason: SkipReason | null): DealUpdateApplySkipReason {
  return reason === null ? DealUpdateApplySkipReason.UNSPECIFIED : SKIP_REASONS[reason];
}

export function dealUpdateItemMessage(item: DealUpdatePlanItem): DealUpdateItem {
  switch (item.kind) {
    case "add_fact":
      return create(DealUpdateItemSchema, {
        item: { case: "addFact", value: create(DealUpdateAddFactSchema, { text: item.text, quote: item.quote }) },
      });
    case "replace_fact":
      return create(DealUpdateItemSchema, {
        item: {
          case: "replaceFact",
          value: create(DealUpdateReplaceFactSchema, {
            factId: item.factId,
            text: item.text,
            quote: item.quote,
            baseRevision: BigInt(item.baseRevision),
          }),
        },
      });
    case "close_todo":
      return create(DealUpdateItemSchema, {
        item: {
          case: "closeTodo",
          value: create(DealUpdateCloseTodoSchema, {
            todoId: item.todoId,
            quote: item.quote,
            baseRevision: BigInt(item.baseRevision),
          }),
        },
      });
    case "add_todo":
      return create(DealUpdateItemSchema, {
        item: {
          case: "addTodo",
          value: create(DealUpdateAddTodoSchema, {
            text: item.text,
            dueDate: item.dueDate ?? "",
            quote: item.quote,
          }),
        },
      });
    case "answer_pending":
      return create(DealUpdateItemSchema, {
        item: {
          case: "answerPending",
          value: create(DealUpdateAnswerPendingSchema, {
            pendingId: item.pendingId,
            answer: item.answer,
            quote: item.quote,
          }),
        },
      });
    case "update_todo":
      return create(DealUpdateItemSchema, {
        item: {
          case: "updateTodo",
          value: create(DealUpdateUpdateTodoSchema, {
            todoId: item.todoId,
            text: item.text ?? "",
            dueDate: item.dueDate ?? "",
            quote: item.quote,
          }),
        },
      });
    case "revise_letter":
      return create(DealUpdateItemSchema, {
        item: {
          case: "reviseLetter",
          value: create(DealUpdateReviseLetterSchema, {
            letterId: item.letterId,
            reason: item.reason,
            subject: item.subject ?? "",
            body: item.body ?? "",
            quote: item.quote,
          }),
        },
      });
    case "rename_brand":
      return create(DealUpdateItemSchema, {
        item: {
          case: "renameBrand",
          value: create(DealUpdateRenameBrandSchema, {
            brandId: item.brandId,
            newName: item.newName,
            quote: item.quote,
          }),
        },
      });
    case "set_expected_close":
      return closeItemMessage(item);
    case "set_progress":
      return progressItemMessage(item);
    default: {
      const _exhaustive: never = item;
      throw new Error(`未知的更新建議種類：${String(_exhaustive)}`);
    }
  }
}
