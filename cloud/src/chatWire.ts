/**
 * 對話的線路格式（票 #374、#436）：雲端聽懂的結果換成契約訊息，手機帶來的卡片換回內部型別。
 */
import { create } from "@bufbuild/protobuf";
import { timestampFromDate } from "@bufbuild/protobuf/wkt";

import {
  ChatActionSchema,
  ChatCardKind,
  ChatFileOutcome,
  ChatFileUse,
  ChatSourceBasis,
  ChatSourceKind,
  ChatTodoAskAnswerKind,
  ChatTurnResponseSchema,
  type ChatAction,
  type ChatCardRef,
  type ChatTurnResponse,
} from "../../contract/gen/ts/missy/v2/chat_pb.js";
import { companyInfoCitationOf } from "./companyInfo";
import type { ChatHistoryEntry } from "./chatHistory";
import type { ChatAnswer } from "./chatLoop";
import { MAX_CHAT_MESSAGES, type ChatPlannedAction, type ShownCard } from "./chatProtocol";
import { MAX_CHAT_CARDS } from "./chatTools";
import { PROFILE_KEY_FIELDS } from "./userProfile";

const ANSWER_WIRE = {
  done: ChatTodoAskAnswerKind.DONE,
  notYet: ChatTodoAskAnswerKind.NOT_YET,
  skip: ChatTodoAskAnswerKind.SKIP,
} as const;

function chatAction(planned: ChatPlannedAction): ChatAction {
  const { action } = planned;
  switch (planned.action) {
    case "brand.create":
      return create(ChatActionSchema, {
        action,
        fields: { case: "brandCreate", value: { displayName: planned.displayName, createDuplicate: planned.createDuplicate } },
      });
    case "brand.rename":
      return create(ChatActionSchema, {
        action,
        fields: {
          case: "brandRename",
          value: { brandIds: [...planned.brandIds], displayName: planned.displayName, allowDuplicate: planned.allowDuplicate },
        },
      });
    case "recording.start":
      return create(ChatActionSchema, { action, fields: { case: "recordingStart", value: {} } });
    case "dealUpdate.submit":
      return create(ChatActionSchema, { action, fields: { case: "dealUpdateSubmit", value: { dealId: planned.dealId } } });
    case "profile.show":
      return create(ChatActionSchema, { action, fields: { case: "profileShow", value: { profile: planned.profile } } });
    case "profile.update": {
      const changes = planned.changes.map(({ key, previous, value }) => ({ field: PROFILE_KEY_FIELDS[key], previous, value }));
      return create(ChatActionSchema, { action, fields: { case: "profileUpdate", value: { changes, profile: planned.profile } } });
    }
    case "companyInfo.save": {
      const items = planned.items.map((item) => ({
        category: item.category,
        content: item.content,
        source: item.source,
        // 讀不清楚的（票 #527）：非 null 就是待確認。
        ...(item.reviewChoices == null ? {} : { needsReview: true, reviewChoices: item.reviewChoices }),
      }));
      return create(ChatActionSchema, { action, fields: { case: "companyInfoSave", value: { items } } });
    }
    case "companyInfo.update":
      return create(ChatActionSchema, {
        action,
        fields: {
          case: "companyInfoUpdate",
          value: {
            infoId: planned.infoId,
            baseRevision: BigInt(planned.baseRevision),
            category: planned.category,
            content: planned.content,
            previousCategory: planned.previousCategory,
            previousContent: planned.previousContent,
          },
        },
      });
    case "todo.add": {
      const { brand, text, dueDate, dealName, dealId, dealActionIndex, fileItem } = planned;
      return create(ChatActionSchema, {
        action,
        fields: {
          case: "todoAdd",
          value: {
            text,
            dueDate,
            dealName,
            dealId,
            ...(dealActionIndex === undefined ? {} : { dealActionIndex }),
            ...(fileItem === undefined ? {} : { fileItem }),
            brand:
              "brandId" in brand
                ? { case: "brandId", value: brand.brandId }
                : { case: "brandActionIndex", value: brand.brandActionIndex },
          },
        },
      });
    }
    case "todoAsk.answer":
      return create(ChatActionSchema, {
        action,
        fields: {
          case: "todoAskAnswer",
          value: { todoId: planned.todoId, kind: ANSWER_WIRE[planned.kind], dueDate: planned.dueDate, text: planned.text },
        },
      });
    case "draft.assignBrand": {
      const { draftId, baseRevision, brand } = planned;
      return create(ChatActionSchema, {
        action,
        fields: {
          case: "draftAssignBrand",
          value: {
            draftId,
            baseRevision: BigInt(baseRevision),
            brand:
              "brandId" in brand
                ? { case: "brandId", value: brand.brandId }
                : { case: "brandActionIndex", value: brand.brandActionIndex },
          },
        },
      });
    }
    case "todo.changeDue":
      return create(ChatActionSchema, {
        action,
        fields: {
          case: "todoChangeDue",
          value: {
            todoId: planned.todoId,
            text: planned.text,
            dueDate: planned.dueDate,
            previousDueDate: planned.previousDueDate,
            ...(planned.previousDueAt === "" ? {} : { previousDueAt: timestampFromDate(new Date(planned.previousDueAt)) }),
            baseRevision: BigInt(planned.baseRevision),
            dealId: planned.dealId,
            draftId: planned.draftId,
          },
        },
      });
    case "deal.create": {
      const { brand, shortName, allowDuplicate, separate } = planned;
      return create(ChatActionSchema, {
        action,
        fields: {
          case: "dealCreate",
          value: {
            shortName,
            allowDuplicate,
            separate,
            brand:
              "brandId" in brand
                ? { case: "brandId", value: brand.brandId }
                : { case: "brandActionIndex", value: brand.brandActionIndex },
          },
        },
      });
    }
    case "watch.create": {
      const { brand, dealId, dealName, kind, quietDays, targetDate, timeOfDay, contactLabel, reminderText, expiresOn, fallbackFromMail, movedToMorning } = planned;
      return create(ChatActionSchema, {
        action,
        fields: {
          case: "watchCreate",
          value: {
            dealId,
            dealName,
            kind,
            quietDays,
            targetDate,
            timeOfDay,
            contactLabel,
            reminderText,
            expiresOn,
            fallbackFromMail,
            movedToMorning,
            brand:
              "brandId" in brand
                ? { case: "brandId", value: brand.brandId }
                : { case: "brandActionIndex", value: brand.brandActionIndex },
          },
        },
      });
    }
    case "contact.create": {
      const { brand, name, email, phones, title, lineName, company, allowDuplicate } = planned;
      return create(ChatActionSchema, {
        action,
        fields: {
          case: "contactCreate",
          value: {
            name,
            email,
            phones: [...phones],
            title,
            lineName,
            company,
            allowDuplicate,
            brand:
              "brandId" in brand
                ? { case: "brandId", value: brand.brandId }
                : { case: "brandActionIndex", value: brand.brandActionIndex },
          },
        },
      });
    }
  }
}

const CHAT_CARD_KINDS = {
  todo: ChatCardKind.TODO,
  brand: ChatCardKind.BRAND,
  deal: ChatCardKind.DEAL,
  contact: ChatCardKind.CONTACT,
  watch: ChatCardKind.WATCH,
} as const;

const cardRef = ({ kind, ...card }: ChatAnswer["cards"][number]) => ({ kind: CHAT_CARD_KINDS[kind], ...card });

/** 手機帶來的卡片只當「指哪一筆」：查不查得到由帳號自己的資料決定。 */
export function shownCards(cards: readonly ChatCardRef[]): ShownCard[] {
  return cards.slice(0, MAX_CHAT_MESSAGES * MAX_CHAT_CARDS).flatMap((card) => shownCard(card) ?? []);
}

export function shownCard(card: ChatCardRef): ShownCard | null {
  const kinds = Object.entries(CHAT_CARD_KINDS) as [ShownCard["kind"], ChatCardKind][];
  const kind = kinds.find(([, value]) => value === card.kind)?.[0];
  return kind === undefined || card.id === "" ? null : { kind, id: card.id, turnsAgo: card.turnsAgo };
}

const CHAT_SOURCE_KINDS = {
  meeting: ChatSourceKind.MEETING,
  note: ChatSourceKind.NOTE,
  update: ChatSourceKind.UPDATE,
  fact: ChatSourceKind.FACT,
  pending: ChatSourceKind.PENDING,
  meddic: ChatSourceKind.MEDDIC,
  todo: ChatSourceKind.TODO,
  deal: ChatSourceKind.DEAL,
} as const;

const CHAT_SOURCE_BASES = {
  plain: ChatSourceBasis.UNSPECIFIED,
  confirmed: ChatSourceBasis.USER_CONFIRMED,
  estimate: ChatSourceBasis.MISSY_ESTIMATE,
  unconfirmed: ChatSourceBasis.UNCONFIRMED,
  hope: ChatSourceBasis.CUSTOMER_HOPE,
} as const;

const chatSource = ({ kind, basis, text: _text, dealName: _dealName, facetLabel: _facetLabel, ...source }: ChatHistoryEntry) => ({
  kind: CHAT_SOURCE_KINDS[kind],
  basis: CHAT_SOURCE_BASES[basis],
  ...source,
});

const FILE_USES = { answer: ChatFileUse.ANSWER, save: ChatFileUse.SAVE } as const;

function fileReply(file: NonNullable<ChatAnswer["file"]>) {
  switch (file.outcome) {
    case "needed":
      return { outcome: ChatFileOutcome.NEEDED, ...(file.use === undefined ? {} : { use: FILE_USES[file.use] }) };
    case "ask":
      return { outcome: ChatFileOutcome.ASK };
    case "read":
      return {
        outcome: ChatFileOutcome.READ,
        use: FILE_USES[file.use],
        points: file.points.map((point) => ({ ...point })),
        unclear: file.unclear.map((entry) => ({ ...entry })),
        ...(file.reply === undefined ? {} : { reply: file.reply }),
        ...(file.hasAnswer === undefined ? {} : { hasAnswer: true }),
        ...(file.unreadPages === undefined ? {} : { unreadPages: [...file.unreadPages] }),
      };
  }
}

export function chatResponse(requestId: string, answer: ChatAnswer): ChatTurnResponse {
  return create(ChatTurnResponseSchema, {
    requestId,
    reply: answer.reply,
    doneReply: answer.doneReply,
    notes: answer.notes,
    actions: answer.actions.map(chatAction),
    cards: answer.cards.map(cardRef),
    total: answer.total,
    ...(answer.draftAsk === undefined ? {} : { draftAsk: answer.draftAsk }),
    skippedDraftId: answer.skippedDraftId ?? "",
    points: answer.points.map((point) => ({ text: point.text, sources: point.sources.map(chatSource) })),
    companyCitations: (answer.companyCitations ?? []).map(companyInfoCitationOf),
    options: answer.options.map((option) => ({
      choice: "label" in option ? { case: "label" as const, value: option.label } : { case: "card" as const, value: cardRef(option.card) },
      ...("label" in option && option.picks !== undefined ? { picks: cardRef(option.picks) } : {}),
    })),
    ...(answer.file === undefined ? {} : { file: fileReply(answer.file) }),
  });
}
