/** 對話這一層共用的資料形狀（從 chatProtocol.ts 搬出；那邊照舊匯出）。 */
import type { ChatRecordKind } from "./chatDirectory";
import type { ProfileContext } from "./chatProfile";
import type { CompanyInfoContext } from "./chatCompanyInfo";
import type { MeetingContext } from "./chatMeetings";
import type { ChatFileContext } from "./chatFile";

export interface ChatTurn {
  readonly role: "user" | "missy";
  readonly text: string;
  /** 票 #527：Missy 這則話出自他傳的檔案。 */
  readonly fromFile?: boolean;
}

export interface ChatContext extends ProfileContext, CompanyInfoContext, MeetingContext {
  readonly turns: readonly ChatTurn[];
  /** 這個帳號的品牌（雲端自己讀的）。 */
  readonly brands: readonly { readonly brandId: string; readonly displayName: string }[];
  /** 打開對話時所在的品牌；不是這個帳號的就當沒有。 */
  readonly currentBrandId?: string;
  /** 換算「下週三」用的現在時間；沒給就是呼叫當下。 */
  readonly now?: Date;
  /** 最近幾則訊息裡的卡片，照畫面由上到下（票 #420）。 */
  readonly recentCards?: readonly ShownCard[];
  /** 他按下的那個選項是哪一筆（票 #436）。 */
  readonly picked?: ShownCard;
  /** 手機畫得出重點和出處（票 #421）。 */
  readonly acceptsPoints?: boolean;
  /** 這個帳號是否已連 Gmail（票 #434：說「三天沒回」但未連 Gmail 時改盯沒有新往來並說明）。 */
  readonly gmailConnected?: boolean;
  /** Missy 正在拿出來問、還沒回答的待辦（票 #543）。 */
  readonly askedTodos?: readonly AskedTodo[];
  /** 手機能照打字回答它們。 */
  readonly acceptsTodoAnswers?: boolean;
  /** 票 #527：他這次附的檔案，或這段對話傳過的檔案。 */
  readonly file?: ChatFileContext;
}

export interface AskedTodo {
  readonly todoId: string;
  readonly why: string;
  /** 卡片上三顆鈕的字：完成、還沒、不用做。 */
  readonly buttons: readonly string[];
}

/** 給模型看的一件正在問的待辦。 */
export interface ChatAskedEntry {
  readonly code: string;
  readonly name: string;
  readonly brand?: string;
  readonly deal?: string;
  readonly due?: string;
  readonly why: string;
  readonly buttons: readonly string[];
}

export interface ShownCard {
  readonly kind: ChatRecordKind;
  readonly id: string;
  /** 1＝最近一次拿出的。 */
  readonly turnsAgo: number;
}

/** 給模型看的一張卡：刪掉的沒有名稱，代號解不回任何東西。 */
export interface ChatShownEntry {
  readonly message: number;
  readonly order: number;
  readonly kind: ChatRecordKind;
  readonly code?: string;
  readonly name?: string;
  readonly brand?: string;
  readonly deal?: string;
  readonly due?: string;
  readonly done?: boolean;
  readonly deleted?: boolean;
}

/** 代號指的那一筆。 */
export interface ChatTarget {
  readonly brandIds: readonly string[];
  /** 掛在哪個商機；沒有是空字串。 */
  readonly dealId: string;
  readonly dealName: string;
  readonly name: string;
  readonly todoId: string;
  readonly draftId: string;
  readonly dueDate: string;
  readonly dueAt: string;
  readonly revision: number;
  readonly done: boolean;
  readonly changed: boolean;
}

export interface ChatRecordText {
  readonly brandIds: readonly string[];
  readonly text: string;
}
