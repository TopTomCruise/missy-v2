/**
 * 待錄行程判斷（票 #258）：雲端模型只看手機送來的今天行程標題與起訖時間，
 * 加上使用者最近自己改過的選擇當例子，回每場業務／不是／不確定。
 * 這裡是純規則與 prompt 組裝；模型呼叫沿用 Gemini Decision 2 client（同一個付費金鑰）。
 */
export const MAX_EVENT_JUDGEMENT_EVENTS = 30;
export const MAX_EVENT_JUDGEMENT_EXAMPLES = 20;

export type CalendarEventVerdict = "business" | "not_business" | "uncertain";

export interface CalendarEventJudgementInputEvent {
  readonly occurrenceKey: string;
  readonly title: string;
  readonly startMs: number;
  readonly endMs: number;
}

export interface CalendarEventJudgementInputExample {
  readonly title: string;
  readonly record: boolean;
}

export interface CalendarEventJudgementItemResult {
  readonly occurrenceKey: string;
  readonly verdict: CalendarEventVerdict;
}

export const EVENT_JUDGEMENT_BUSINESS_THRESHOLD = 0.65;
export const EVENT_JUDGEMENT_NOT_BUSINESS_THRESHOLD = 0.35;

/** 每一場一個 noul 是非題；key 只放事件順序，不放標題或個資。 */
export function eventQuestionKey(index: number): string {
  return `event_${index}`;
}

function asRecord(value: unknown): Record<string, unknown> | null {
  return typeof value === "object" && value !== null && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : null;
}

/**
 * 只要求分類，不要求理由。行程標題與時間是模型輸入；例子只有標題與錄或不錄。
 * 不包括與會者、地點、內文或行事曆名稱。
 */
export function buildEventJudgementPrompt(
  events: readonly CalendarEventJudgementInputEvent[],
  examples: readonly CalendarEventJudgementInputExample[],
): string {
  const lines: string[] = [
    "你是 Missy 的行事曆行程分類器。請只判斷每一場行程是不是需要自動錄音的業務會議，只回分類，不要理由。",
    "分類標準：與客戶、廠商或工作夥伴的拜訪、提案、報價、合約、專案、會議屬於業務；私人生活、家庭、醫療、運動、聚餐、娛樂屬於不是業務；資訊不足或無法判斷就是不確定。",
    "",
    "最近使用者的選擇例子（最新的在前，只有標題與錄或不錄）：",
  ];
  if (examples.length === 0) lines.push("（沒有例子）");
  for (const example of examples) lines.push(`- 「${example.title}」→ ${example.record ? "錄" : "不錄"}`);
  lines.push("", "今天要判斷的行程（只看標題與起訖毫秒）：");
  events.forEach((event, index) => {
    lines.push(
      `${index}. [${eventQuestionKey(index)}] 標題：「${event.title}」 開始：${event.startMs} 結束：${event.endMs}`,
    );
  });
  return lines.join("\n");
}

/** 每場一題 noul（是業務、該自動錄音的機率）；答案的型別與門檻由 decode 嚴格檢查。 */
export function buildEventJudgementQuestions(
  events: readonly CalendarEventJudgementInputEvent[],
): Record<string, unknown> {
  const questions: Record<string, unknown> = {};
  events.forEach((event, index) => {
    questions[eventQuestionKey(index)] = {
      type: "noul",
      instructions: `行程「${event.title}」（${event.startMs}–${event.endMs}）是不是需要自動錄音的業務會議？只判斷這一場，不要輸出說明。`,
      criteria: {
        true_description: "與客戶、廠商或工作夥伴的業務往來、拜訪、提案、報價、合約、專案會議。",
        false_description: "私人生活、家庭、醫療、運動、聚餐、娛樂或個人行程。",
      },
    };
  });
  return questions;
}

export function encodeEventJudgementBody(
  model: string,
  events: readonly CalendarEventJudgementInputEvent[],
  examples: readonly CalendarEventJudgementInputExample[],
): string {
  return JSON.stringify({
    model,
    input: [{ type: "text", text: buildEventJudgementPrompt(events, examples) }],
    questions: buildEventJudgementQuestions(events),
  });
}

/**
 * 模型答案必須每一場都有合法的 noul 機率（0～1 有限數字）；缺任何一題、壞值或格式不對都算
 * 模型回不合法內容（回 null，呼叫端轉成 502，不冒充不確定）。多出來的 key 直接忽略。
 */
export function decodeEventJudgementAnswers(
  events: readonly CalendarEventJudgementInputEvent[],
  answers: unknown,
): CalendarEventJudgementItemResult[] | null {
  const record = asRecord(answers);
  if (record === null) return null;
  const results: CalendarEventJudgementItemResult[] = [];
  for (let index = 0; index < events.length; index++) {
    const event = events[index];
    if (event === undefined) return null;
    const answer = asRecord(record[eventQuestionKey(index)]);
    if (answer === null || answer["type"] !== "noul") return null;
    const probability = answer["noul"];
    if (
      typeof probability !== "number" ||
      !Number.isFinite(probability) ||
      probability < 0 ||
      probability > 1
    ) {
      return null;
    }
    const verdict: CalendarEventVerdict =
      probability >= EVENT_JUDGEMENT_BUSINESS_THRESHOLD
        ? "business"
        : probability <= EVENT_JUDGEMENT_NOT_BUSINESS_THRESHOLD
          ? "not_business"
          : "uncertain";
    results.push({ occurrenceKey: event.occurrenceKey, verdict });
  }
  return results;
}

/** 配額預估：每場 128 tokens、每筆例子 32、固定題目 512；實際仍以上游 usage 結算。 */
export function estimateEventJudgementTokens(
  events: readonly CalendarEventJudgementInputEvent[],
  examples: readonly CalendarEventJudgementInputExample[],
): number {
  return Math.max(1, events.length * 128 + examples.length * 32 + 512);
}

