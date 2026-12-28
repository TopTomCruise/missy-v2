import { describe, expect, it } from "vitest";

import type { Contact, CreateContact, DeleteContact, UpdateContact } from "../../contract/gen/ts/missy/v2/contact_pb.js";
import type { WorkspaceContext } from "../src/auth";
import type { ContactCandidate, ContactWriteInput } from "../src/contacts";
import { Ephemeral } from "../src/ephemeral";
import { BrandId, ClientMutationId, LetterId, WorkspaceId } from "../src/ids";
import { logRequest, type ChatTimingEvent, type DraftLogEvent, type MeetingTimingEvent, type ModelCallEvent, type UpstreamCleanupEvent, type UpstreamCleanupStuckEvent } from "../src/log";
import type { SttClient } from "../src/providers/stt";
import type { PushSignal } from "../src/providers/fcm";
import type { DraftIngest, SegmentIngest } from "../src/workspace-do";

type NoKey<T, K extends string> = K extends keyof T ? true : false;
type AssertFalse<T extends false> = T;

/**
 * 這些斷言在 `tsc` 就會紅，不是執行期測試；檔案裡放一行真的 `it()` 讓它被 vitest 執行。
 * 任何一條防線被繞過（例如在日誌型別加 `details?: unknown`、或讓正文欄位進 DO），
 * 這裡就會編譯失敗。
 */
type _DraftIngestHasNoTranscript = AssertFalse<NoKey<DraftIngest, "transcript" | "audio" | "text">>;
type _SegmentIngestHasNoAudio = AssertFalse<NoKey<SegmentIngest, "audio" | "transcript" | "text" | "segments">>;
type _LogHasNoDetailsBag = AssertFalse<NoKey<Parameters<typeof logRequest>[0], "details" | "transcript" | "letterBody" | "token" | "contact">>;
// 通話判斷日誌只能有結果類別，不能有機率、答案原文、音檔或金鑰。
type _LogHasNoCallJudgementLeak = AssertFalse<
  NoKey<Parameters<typeof logRequest>[0], "probabilities" | "answers" | "audio" | "apiKey" | "rawResponse">
>;
// 聯絡人契約、DO 寫入介面與模型候選型別：電話、LINE、公司、職稱、統編都不能進型別（職稱是契約欄位，不在此列）。
type _ContactHasNoLocalFields = AssertFalse<
  NoKey<Contact, "phone" | "companyPhone" | "phoneExtension" | "lineName" | "company" | "taxId">
>;
type _ContactChangesHaveNoLocalFields = AssertFalse<
  NoKey<UpdateContact | DeleteContact, "phone" | "companyPhone" | "phoneExtension" | "lineName" | "company" | "taxId">
>;
type _CreateContactHasNoLocalFields = AssertFalse<
  NoKey<CreateContact, "phone" | "companyPhone" | "phoneExtension" | "lineName" | "company" | "taxId">
>;
type _ContactWriteInputHasNoLocalFields = AssertFalse<
  NoKey<ContactWriteInput, "phone" | "companyPhone" | "phoneExtension" | "lineName" | "company" | "taxId">
>;
type _ContactCandidateHasNoLocalFields = AssertFalse<
  NoKey<ContactCandidate, "phone" | "companyPhone" | "phoneExtension" | "lineName" | "company" | "taxId">
>;
// 日誌也不能多帶聯絡人姓名、Email、職稱或電話。
type _LogHasNoContactPii = AssertFalse<
  NoKey<Parameters<typeof logRequest>[0], "name" | "email" | "title" | "phone" | "contactName" | "contactEmail">
>;
// 行程判斷日誌只能有筆數與結果類別，不能有標題、occurrence key 或例子。
type _LogEventJudgementsHasNoTitles = AssertFalse<
  NoKey<NonNullable<NonNullable<Parameters<typeof logRequest>[0]["eventJudgements"]>>, "titles" | "title" | "occurrenceKey" | "examples">
>;
// 草稿紀錄只有數字與固定代碼（票 #401）：內容、品牌、檔名與核對碼都沒有欄位可放。
type _DraftLogHasNoContent = AssertFalse<
  NoKey<DraftLogEvent, "transcript" | "draft" | "brandId" | "brandName" | "recordingId" | "fileName" | "ack" | "code" | "details">
>;
// 模型呼叫與整理量測只有固定代碼、時間與用量數字：內容、姓名、品牌、Email、電話與金鑰沒有欄位可放。
type _ModelCallHasNoContent = AssertFalse<
  NoKey<ModelCallEvent, "transcript" | "prompt" | "content" | "reply" | "brandId" | "brandName" | "name" | "email" | "phone" | "apiKey" | "details">
>;
type _ChatTimingHasNoContent = AssertFalse<
  NoKey<ChatTimingEvent, "text" | "reply" | "transcript" | "brandId" | "name" | "email" | "phone" | "apiKey" | "details">
>;
type _MeetingTimingHasNoContent = AssertFalse<
  NoKey<MeetingTimingEvent, "transcript" | "draft" | "brandId" | "brandName" | "recordingId" | "name" | "email" | "phone" | "apiKey" | "details">
>;
// 上游刪除事件只能有資源、次數、狀態碼；內容與金鑰在型別上就進不來。
type _CleanupEventHasNoContent = AssertFalse<NoKey<UpstreamCleanupEvent, "transcript" | "text" | "apiKey" | "terms">>;
// 卡住事件也不能帶外部 id、詞彙或內容：只留資源種類與次數。
type _StuckEventHasNoContent = AssertFalse<
  NoKey<UpstreamCleanupStuckEvent, "externalId" | "id" | "transcript" | "text" | "apiKey" | "terms">
>;
// STT 輸入只帶音訊（Ephemeral）與詞的提示，不接受逐字稿正文或金鑰。
type _SttInputHasNoTranscript = AssertFalse<
  NoKey<Parameters<SttClient["transcribe"]>[0], "transcript" | "text" | "apiKey">
>;
// 推播門鈴訊號只有事件類型與不透明編號；姓名、品牌、摘要、逐字稿在型別上就放不進來。
type _PushSignalHasNoContent = AssertFalse<
  NoKey<PushSignal, "name" | "brand" | "brandName" | "summary" | "transcript" | "text" | "title" | "body" | "phone">
>;
type _PushSignalKeys = keyof PushSignal extends "event" | "id" ? true : false;
type _AssertTrue<T extends true> = T;
type _PushSignalOnlyEventAndId = _AssertTrue<_PushSignalKeys>;

const sealed = Ephemeral.seal("完整逐字稿正文");
const baseLog = {
  evt: "request" as const,
  traceId: WorkspaceId.parse("ws_x") as never,
  workspaceId: WorkspaceId.parse("ws_x"),
  route: "draft_create" as const,
  method: "POST",
  path: "/v1/recordings/rec_x/draft",
  status: 201,
  latencyMs: 12,
  errorClass: "none" as const,
  audioMs: null,
  tokens: null,
};

function typeGuards(): void {
  // @ts-expect-error 逐字稿正文不能進日誌（型別上沒有這個欄位）
  logRequest({ ...baseLog, transcript: "客戶說預算在總部" });
  // @ts-expect-error 信件正文不能進日誌
  logRequest({ ...baseLog, letterBody: "林經理您好" });
  // @ts-expect-error session token 不能進日誌
  logRequest({ ...baseLog, token: "m1.abc.def" });
  // @ts-expect-error 聯絡人個資不能進日誌
  logRequest({ ...baseLog, contact: { email: "lin@qinghe.example" } });
  // @ts-expect-error 聯絡人姓名不能進日誌
  logRequest({ ...baseLog, name: "林玉芬" });
  // @ts-expect-error 聯絡人 Email 不能進日誌
  logRequest({ ...baseLog, email: "lin@qinghe.example" });
  // @ts-expect-error 沒有 details 逃生門
  logRequest({ ...baseLog, details: { anything: sealed } });
  // @ts-expect-error 裸字串不能冒充 workspace id
  const forged: WorkspaceContext = { workspaceId: "ws_raw", deviceId: null, traceId: baseLog.traceId };
  void forged;
  // @ts-expect-error 裸字串不能冒充實體 id
  const bareLetter: LetterId = "letter_qinghe_email";
  void bareLetter;
  // @ts-expect-error Ephemeral 不能當一般字串用
  const leaked: string = sealed;
  void leaked;
}

describe("型別防線", () => {
  it("typeGuards 只是型別檢查；執行期只驗證 Ephemeral 不能被序列化", () => {
    void typeGuards;
    expect(typeof sealed.use((value) => value)).toBe("string");
    expect(() => JSON.stringify(sealed)).toThrow(/Ephemeral/);
    expect(() => JSON.stringify({ nested: sealed })).toThrow(/Ephemeral/);
    // 結構化複製會丟掉私有欄位，正文過不了 DO 邊界。
    expect(JSON.stringify(structuredClone(sealed))).toBe("{}");
  });

  it("id 只能由 parse／trust 產生，格式不對就回 null", () => {
    expect(WorkspaceId.parse("ws_qinghe")).toBe("ws_qinghe");
    expect(WorkspaceId.parse("qinqhe")).toBeNull();
    expect(WorkspaceId.parse("ws_")).toBeNull();
    expect(LetterId.parse("letter_qinghe_email_en")).toBe("letter_qinghe_email_en");
    expect(BrandId.parse("brand_qinghe")).toBe("brand_qinghe");
    expect(ClientMutationId.parse("cm_20261211_0001")).toBe("cm_20261211_0001");
    expect(ClientMutationId.parse("cm 有空格")).toBeNull();
  });
});
