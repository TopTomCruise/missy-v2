/**
 * 票 #577 第 4 點：還沒歸品牌的會議。意思由模型判斷（是不是、哪一家、先不用）；
 * 哪一場、哪一家是這個帳號的、問過沒有、能不能歸，由這裡決定。這裡只讀：歸屬由手機走草稿現有的那條路。
 */
import { DraftAssignmentStatus } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { queryHistory, type ChatHistoryEntry } from "./chatHistory";
import { textOf, type Row } from "./chatLookups";
import { HISTORY_KIND_LABELS } from "./chatPoints";
import type { ChatBrandRef, ChatContext, ChatPlannedAction } from "./chatProtocol";
import { bare } from "./chatText";
import type { ChatQueryTool, ChatToolSpec } from "./chatTools";
import type { SqlExecutor } from "./migrations";
import { maskPhones } from "./phoneMask";

/** 一次最多看幾場（新的在前）。 */
const MAX_MEETINGS = 5;
/** 另外多看的：最近問過他的那幾場。 */
const MAX_ASKED = 20;
const MAX_ENTRIES = 20;
const MAX_ENTRY_CHARS = 300;
const MAX_GIST_CHARS = 40;

export interface UnassignedMeeting {
  readonly draftId: string;
  readonly revision: number;
  readonly date: string;
  readonly entries: readonly ChatHistoryEntry[];
}

/** 手機記得問過的那一場（雲端不存）。 */
export interface ChatDraftAsked {
  readonly draftId: string;
  /** 問「是不是這一家」時是哪一家；問「是哪一家」時是空字串。 */
  readonly brandId: string;
  readonly waiting: boolean;
  readonly skipped: boolean;
}

export interface MeetingContext {
  /** 手機能照回答把一場會議歸到品牌。 */
  readonly acceptsDraftBrand?: boolean;
  /** 手機記得問過哪幾場。 */
  readonly draftAsks?: readonly ChatDraftAsked[];
}

/** 交給手機做的那一件：把這一場歸到這一家（手機走草稿改選品牌同一條路）。 */
export interface ChatDraftAssignPlanned {
  readonly action: "draft.assignBrand";
  readonly draftId: string;
  readonly baseRevision: number;
  readonly brand: ChatBrandRef;
}

const UNASSIGNED_DRAFTS = "SELECT draft_id, brand_id, revision FROM draft WHERE brand_assignment_status = ? AND deal_id IS NULL";

function unassignedMeeting(sql: SqlExecutor, row: Row): UnassignedMeeting | null {
  const draftId = textOf(row, "draft_id");
  // 未歸的草稿掛在自己的佔位品牌上：照那一家的紀錄讀，只留這一場的。
  const entries = queryHistory(sql, textOf(row, "brand_id")).filter((entry) => entry.draftId === draftId);
  if (entries.length === 0) return null;
  const date = entries.find((entry) => entry.kind === "meeting")?.date ?? entries[0]!.date;
  return { draftId, revision: Number(row["revision"]), date, entries: entries.slice(0, MAX_ENTRIES) };
}

/** 最新幾場，再加上 [asked]（問過他的那幾場）：舊的被新會議擠下去，他再問還是找得到。 */
export function queryUnassignedMeetings(sql: SqlExecutor, asked: readonly string[] = []): UnassignedMeeting[] {
  const rows = sql
    .exec(`${UNASSIGNED_DRAFTS} ORDER BY COALESCE(started_at, created_at) DESC, rowid DESC LIMIT ?`, DraftAssignmentStatus.UNASSIGNED, MAX_MEETINGS * 4)
    .toArray() as Row[];
  const found: UnassignedMeeting[] = [];
  for (const row of rows) {
    const meeting = unassignedMeeting(sql, row);
    if (meeting === null) continue;
    found.push(meeting);
    if (found.length === MAX_MEETINGS) break;
  }
  for (const draftId of asked) {
    if (found.some((meeting) => meeting.draftId === draftId)) continue;
    const [row] = sql.exec(`${UNASSIGNED_DRAFTS} AND draft_id = ?`, DraftAssignmentStatus.UNASSIGNED, draftId).toArray() as Row[];
    const meeting = row === undefined ? null : unassignedMeeting(sql, row);
    if (meeting !== null) found.push(meeting);
  }
  return found;
}

export type MeetingBrand = { readonly brandId: string } | { readonly newName: string };

export type MeetingDecision =
  | { readonly kind: "ask"; readonly draftId: string; readonly brandId: string; readonly question: string; readonly preview: string }
  | { readonly kind: "skip"; readonly draftId: string }
  | { readonly kind: "assign"; readonly meeting: UnassignedMeeting; readonly brand: MeetingBrand; readonly name: string };

const MEETING_PARAMETER = {
  type: "object",
  properties: {
    code: { type: "string", description: "哪一場（m1、m2…）" },
    decision: { type: "string", description: "ask（要問他是哪一家）或 skip（他說先不用或說不出來）" },
    brandCode: { type: "string", description: "ask 時是你猜最可能的那一家（brands 裡的代號）；猜不出或他剛說不是就空字串" },
  },
} as const;

/** 有一題在等回答時要先答的一格：和歸屬動作是兩次判斷，都說是才歸。 */
const MEETING_ANSWERED = {
  type: "boolean",
  description:
    "最先判斷這一格：他最後一句有沒有在回答你上一句問的那一場是哪一家（是、不是、某一家、先不用）。整句是在叫你做別的事或問別的事就是 false；開頭的「好」「好啊」只是接話，不算回答。",
} as const;

const PROMPT = `

還沒歸品牌的會議（使用者訊息有 unassignedMeetings 或 asking 時才適用）：
- unassignedMeetings 是還沒歸品牌的會議有幾場。他問某一家或上次會議談了什麼、答應了什麼、要做什麼、狀況如何，而紀錄裡沒有答案、或還沒歸的那一場可能就是他問的那一場，就呼叫 search_unassigned_meetings（可以和 read_history 同一次呼叫）。問的事跟那幾場無關就不用理它。
- 他指名某一家時，先用 read_history 查那一家：那一家已經有會議紀錄、而沒歸那一場裡的人、產品和事情跟那一家對不上，就只照那一家的紀錄回答，不要帶 meeting。
- 判斷某一場可能就是他在問的：finish 帶 meeting {"code": "m1", "decision": "ask", "brandCode": "b2"}。brandCode 是你照會議內容（人名、產品、前後文、打開著的品牌）猜最可能的那一家；猜不出就給空字串，並把可能的品牌代號照可能性放進 options。問句由程式寫：reply 給空字串、points 給空陣列。
- 還沒確認之前，不可以拿那一場的內容回答，也不可以說它是哪一家的。
- deferred 是 true 的那一場，他之前說過先不用：不要主動提。他這一句又問到那一場的事（或問上次會議而紀錄裡沒有答案）就不能回查不到：帶 meeting 的 ask、brandCode 給空字串，把可能的品牌代號照可能性放進 options。
- 他叫你把那一場歸到某一家、而上一句不是你在問：照樣用 meeting 的 ask 帶那一家，讓他按一下確認。
- 他這一句沒有在問會議的事（閒聊、附和、問待辦或商機數量），就不要主動提沒歸的那幾場。
- 使用者訊息有 asking（你上一句問的就是那一場；brandCode 是你問的那一家，沒有代表你問的是「哪一家」）：看他最後一句的意思，先填 meetingAnswered。
  - 是那一家，或他說了、按了（picked）某一家：actions 放 draft.assignBrand。
  - 說不是、沒說是哪一家：meeting 的 decision 給 ask、brandCode 給空字串，options 放其他可能的品牌代號。
  - 說先不用、晚點再說、不知道、想不起來是哪一家：meeting 的 decision 給 skip。
  - 在講別的事、問別的問題、叫你做別的事：不要帶 meeting、不要放 draft.assignBrand，照他這一句做。「好」「好喔」「對了」後面接著另一件事（例如「好，那幫我開始錄音」）只是接話，不是回答你的問題；要同一句清楚說出是那一家（例如「對，是他們，順便開始錄音」）才算回答。
- 放了 draft.assignBrand 的同一次就回答他原本問的問題：points 用那一場的代號（u1、u2…），要那一家以前的紀錄就先呼叫 read_history。reply 給空字串。`;

const ASSIGN = "draft.assignBrand";

const actionsOf = (final: Readonly<Record<string, unknown>>): readonly unknown[] => (Array.isArray(final["actions"]) ? final["actions"] : []);
const isAssign = (item: unknown): boolean => typeof item === "object" && item !== null && (item as Record<string, unknown>)["action"] === ASSIGN;

function assignFields(final: Readonly<Record<string, unknown>>): Record<string, unknown> | null {
  const item = actionsOf(final).find(isAssign) as Record<string, unknown> | undefined;
  const fields = item?.["fields"];
  return typeof fields === "object" && fields !== null ? (fields as Record<string, unknown>) : null;
}

/**
 * 交給一般動作整理的那一份：歸屬由這裡決定，先拿掉；他講的是還沒建過的客戶就照現有的新增品牌規則走
 * （名字要是他打的、同名會先問）。
 */
export function meetingActions(final: Record<string, unknown>, decision: MeetingDecision | null): Record<string, unknown> {
  const rest = actionsOf(final).filter((item) => !isAssign(item));
  const name = decision?.kind === "assign" && "newName" in decision.brand ? decision.brand.newName : undefined;
  return { ...final, actions: name === undefined ? rest : [{ action: "brand.create", fields: { displayName: name } }, ...rest] };
}

/** 排好的動作後面接上歸屬；新客戶沒建得成（名字不是他打的）就不歸。 */
export function assignAction(decision: MeetingDecision | null, actions: readonly ChatPlannedAction[]): ChatDraftAssignPlanned | null {
  if (decision?.kind !== "assign") return null;
  const { meeting, brand } = decision;
  const base = { action: ASSIGN, draftId: meeting.draftId, baseRevision: meeting.revision } as const;
  if ("brandId" in brand) return { ...base, brand: { brandId: brand.brandId } };
  const index = actions.findIndex((action) => action.action === "brand.create" && bare(action.displayName) === bare(brand.newName));
  return index < 0 ? null : { ...base, brand: { brandActionIndex: index } };
}

export interface MeetingSession {
  readonly tools: readonly ChatQueryTool[];
  /** 接在系統指示後面；沒有未歸會議時是空字串。 */
  readonly prompt: string;
  /** 使用者訊息多的欄位。 */
  readonly message: Readonly<Record<string, unknown>>;
  /** 模型漏給收尾欄位時補的值：漏了「有沒有在回答」就當沒有。 */
  readonly defaults: Readonly<Record<string, unknown>>;
  finish(spec: ChatToolSpec): ChatToolSpec;
  /**
   * 模型的收尾哪些算數：`meeting`（問、先不用）與 draft.assignBrand 動作（歸屬）。
   * [pickedBrandId]＝他按的那一家。收尾前重讀：別處剛歸掉、刪掉的就不算了。
   */
  decide(final: Readonly<Record<string, unknown>>, pickedBrandId: string | undefined): Promise<MeetingDecision | null>;
  /** 模型這一次看過未歸會議的內容。 */
  exposed(): boolean;
  /** 這一場的出處代號換回紀錄，掛在他確認的那一家；沒確認的一筆都不給。 */
  sources(decision: MeetingDecision | null): ReadonlyMap<string, ChatHistoryEntry>;
  /** 查得到、但不是他確認的那一場的代號。 */
  otherCodes(decision: MeetingDecision | null): readonly string[];
}

const NONE: MeetingSession = {
  tools: [],
  prompt: "",
  message: {},
  finish: (spec) => spec,
  defaults: {},
  decide: async () => null,
  exposed: () => false,
  sources: () => new Map(),
  otherCodes: () => [],
};

const spokenDate = (date: string): string => {
  const [, month, day] = date.split("-").map(Number);
  return month === undefined || day === undefined ? "" : `${month}月${day}日`;
};

/** 讓他認得出是哪一場的那幾個字。還沒確認是哪一家，只給畫面看：不寫進手機會當歷史帶回的問句。 */
function gist(meeting: UnassignedMeeting): string {
  const entry = meeting.entries.find((candidate) => candidate.kind === "meeting") ?? meeting.entries[0]!;
  const line = [...(entry.text.split("\n")[0] ?? "").replace(/[「」]/g, "").replace(/[。．.]+$/, "")];
  return line.length > MAX_GIST_CHARS ? `${line.slice(0, MAX_GIST_CHARS).join("")}…` : line.join("");
}

export async function meetingSession(
  context: ChatContext,
  query: ((asked: readonly string[]) => Promise<readonly UnassignedMeeting[]>) | undefined,
): Promise<MeetingSession> {
  if (context.acceptsDraftBrand !== true || query === undefined) return NONE;
  const asked = context.draftAsks ?? [];
  const load = () => query([...new Set(asked.map((ask) => ask.draftId))].slice(-MAX_ASKED));
  const meetings = await load();
  if (meetings.length === 0) return NONE;

  const codeOfBrand = (brandId: string): string => {
    const index = context.brands.findIndex((brand) => brand.brandId === brandId);
    return index < 0 ? "" : `b${index + 1}`;
  };
  const entries = new Map<string, { readonly draftId: string; readonly entry: ChatHistoryEntry }>();
  const shown = meetings.map((meeting, index) => {
    const code = `m${index + 1}`;
    const not = asked.flatMap((ask) => (ask.draftId === meeting.draftId && !ask.waiting ? (codeOfBrand(ask.brandId) || []) : []));
    const deferred = asked.some((ask) => ask.draftId === meeting.draftId && ask.skipped);
    return {
      code,
      ...(meeting.date === "" ? {} : { date: meeting.date }),
      ...(deferred ? { deferred } : {}),
      ...(not.length === 0 ? {} : { askedBefore: not }),
      entries: meeting.entries.map((entry) => {
        const key = `u${entries.size + 1}`;
        entries.set(key, { draftId: meeting.draftId, entry });
        return { code: key, kind: HISTORY_KIND_LABELS[entry.kind], text: [...maskPhones(entry.text)].slice(0, MAX_ENTRY_CHARS).join("") };
      }),
    };
  });
  const waiting = asked.find((ask) => ask.waiting);
  const waitingAt = meetings.findIndex((meeting) => meeting.draftId === waiting?.draftId);
  const asking = waitingAt < 0 ? undefined : { ...shown[waitingAt]!, ...(codeOfBrand(waiting!.brandId) === "" ? {} : { brandCode: codeOfBrand(waiting!.brandId) }) };

  const tool: ChatQueryTool = {
    spec: {
      name: "search_unassigned_meetings",
      description:
        "看還沒歸品牌的會議（最新 5 場，新的在前；另加問過他的那幾場）：代號 m1…、date 日期、entries 這一場整理出的重點、待辦和待查（代號 u1…）。沒有逐字稿原話。",
      parameters: { type: "object", properties: {} },
    },
    progress: "正在查還沒歸品牌的會議",
    run: async () => {
      searched = true;
      return { meetings: shown };
    },
  };
  let searched = false;

  return {
    tools: [tool],
    prompt: PROMPT,
    message: { unassignedMeetings: meetings.length, ...(asking === undefined ? {} : { asking }) },
    defaults: asking === undefined ? {} : { meetingAnswered: false },
    finish(spec) {
      const answered = asking === undefined ? {} : { meetingAnswered: MEETING_ANSWERED };
      const required = [...Object.keys(answered), ...((spec.parameters["required"] as readonly string[] | undefined) ?? [])];
      const properties = { ...answered, ...(spec.parameters["properties"] as object), meeting: MEETING_PARAMETER };
      return { ...spec, parameters: { ...spec.parameters, properties, required } };
    },
    async decide(final, pickedBrandId) {
      const assign = assignFields(final);
      const raw = assign === null ? final["meeting"] : { ...assign, code: assign["meeting"], decision: "assign" };
      if (typeof raw !== "object" || raw === null) return null;
      const { code, decision, brandCode, newBrandName } = raw as Record<string, unknown>;
      const index = meetings.findIndex((_meeting, at) => `m${at + 1}` === code);
      const seen = meetings[index];
      if (seen === undefined) return null;
      const meeting = (await load()).find((candidate) => candidate.draftId === seen.draftId);
      if (meeting === undefined) return null;
      const history = asked.filter((ask) => ask.draftId === meeting.draftId);
      const answering = history.some((ask) => ask.waiting);
      if (decision === "skip") return { kind: "skip", draftId: meeting.draftId };
      if (decision !== "ask" && decision !== "assign") return null;

      const named = typeof newBrandName === "string" ? newBrandName.trim() : "";
      const byCode = context.brands.find((_brand, at) => `b${at + 1}` === brandCode);
      // 他按了哪一家就是哪一家。
      const picked = context.brands.find((brand) => brand.brandId === pickedBrandId);
      const sameName = named === "" ? [] : context.brands.filter((brand) => bare(brand.displayName) === bare(named));
      const known = picked ?? byCode ?? (sameName.length === 1 ? sameName[0] : undefined);
      // 模型自己說他這句沒在回答：那個歸屬動作不算數（他按了某一家除外）。
      if (decision === "assign" && answering && picked === undefined && final["meetingAnswered"] !== true) return null;
      // 沒問過就不歸：模型自己猜的只能拿來問。
      if (decision === "assign" && answering) {
        if (known !== undefined) return { kind: "assign", meeting, brand: { brandId: known.brandId }, name: known.displayName };
        if (named !== "" && sameName.length === 0) return { kind: "assign", meeting, brand: { newName: named }, name: named };
      }
      // 同一場問過同一家、或他說過先不用，就不再猜是哪一家，改讓他挑。
      const guess = known !== undefined && !history.some((ask) => ask.skipped || ask.brandId === known.brandId) ? known : undefined;
      const when = spokenDate(meeting.date);
      const opening = `有一場${when === "" ? "" : `${when}的`}會議還沒歸品牌。`;
      const question =
        guess !== undefined
          ? `${opening}可能是「${guess.displayName}」嗎？`
          : `${opening}是哪一家的？${context.brands.length === 0 ? "打名字給我就好。" : ""}`;
      return { kind: "ask", draftId: meeting.draftId, brandId: guess?.brandId ?? "", question, preview: maskPhones(gist(meeting)) };
    },
    // 正在等回答的那一場是直接寫在使用者訊息裡給它看的。
    exposed: () => searched || asking !== undefined,
    sources(decision) {
      if (decision?.kind !== "assign") return new Map();
      const brandId = "brandId" in decision.brand ? decision.brand.brandId : "";
      return new Map(
        [...entries].flatMap(([key, { draftId, entry }]) =>
          draftId === decision.meeting.draftId ? [[key, { ...entry, brandId }] as const] : [],
        ),
      );
    },
    otherCodes(decision) {
      if (decision?.kind !== "assign") return [];
      return [...entries].flatMap(([key, { draftId }]) => (draftId === decision.meeting.draftId ? [] : [key]));
    },
  };
}
