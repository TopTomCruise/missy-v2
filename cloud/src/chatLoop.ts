/**
 * 票 #419：「查 → 看結果 → 再查或回答」的迴圈。整個雲端只有這個檔案引用 Pi
 * （@earendil-works/pi-agent-core 1.11.0，MIT，見 licenses/）。
 * 模型呼叫仍走 `LlmClient.chat`（正式是 providers/openkodo.ts：用量、重試、逾時、核對碼都在那裡）。
 */
import { runAgentLoop, type AgentTool, type StreamFn } from "@earendil-works/pi-agent-core";
import { createAssistantMessageEventStream, type AssistantMessage, type JsonObject, type Message, type Model } from "@earendil-works/pi-ai";

import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { followedBy } from "./chatClaims";
import { companyCitationFooter, companyInfoObjection, onlyCompanyInfo, pickCompanyCitations } from "./chatCompanyInfo";
import type { CompanyInfoRecord } from "./companyInfo";
import { answerFromWeb, webAskOf, type ChatWeb } from "./chatWeb";
import { answerFromFile, FILE_ASK_REPLY, FILE_SAVED_REPLY, fileAskOf, type ChatFileOutcomeKind, type ChatFileUse } from "./chatFile";
import { askObjection, isQuestion, MAX_CHAT_OPTIONS, offered, rawOptions, readQuestionKind, YES_NO_LABELS, type ChatAsk, type ChatQuestionKind, type RawOption } from "./chatOptions";
import { assignAction, meetingActions, meetingSession } from "./chatMeetings";
import { MAX_CHAT_POINTS, MAX_PROGRESS_POINTS, rawPoints, sourceLabel, sourcedPoints, type ChatAnswerPoint } from "./chatPoints";
import { chatSystemPrompt } from "./chatPrompt";
import {
  buildChatUserMessage,
  GONE_REPLY,
  MAX_CHAT_ACTIONS,
  materializeChatPlan,
  targetCodes,
  type ChatContext,
  type ChatPlan,
} from "./chatProtocol";
import {
  chatLookupSession,
  FINISH_TOOL,
  type ChatCardPick,
  type ChatHistoryBrand,
  type ChatLookups,
  type ChatLookupSession,
  type ChatPicks,
  type ChatToolSpec,
} from "./chatTools";
import type { TokenUsage } from "./draftProtocol";
import { mintTraceId, type TraceId, type WorkspaceId } from "./ids";
import { MASKED_PHONE } from "./phoneMask";
import type { ChatStepMessage, FileReaderClient, LlmClient, LlmFailure, LlmResult } from "./providers/llm";
import { toTaiwanTraditional } from "./providers/opencc";

/** 查詢最多幾輪；用完下一次只給收尾工具。 */
export const MAX_QUERY_ROUNDS = 3;
/** 模型一直不收尾（參數一直錯、只寫字）時的硬上限。 */
const MAX_TURNS = 6;
/** 整句話（含每一輪、每一次重試）共用的時限。 */
export const CHAT_DEADLINE_MS = 240_000;

const ROUNDS_USED_NOTE = "查詢次數用完了：現在只能呼叫 finish，照已經查到的回答，並說還缺什麼。";

/** 一個選項：查到的那一筆，或按鈕上的字。 */
/** `picks`＝按這顆文字鈕就是指那一筆，手機照著帶回 picked。 */
export type ChatOption = { readonly card: ChatCardPick } | { readonly label: string; readonly picks?: ChatCardPick };

export type ChatAnswer = Omit<ChatPlan, "ask" | "questionKind"> &
  ChatPicks & {
    readonly options: readonly ChatOption[];
    /** 查往來紀錄的重點（票 #421）；舊手機收不到，寫在 reply 裡。 */
    readonly points: readonly ChatAnswerPoint[];
    /** 回答產品問題附的公司資料出處（票 #463）；舊手機收不到，寫在 reply 裡。 */
    readonly companyCitations?: readonly CompanyInfoRecord[];
    /** 票 #527：這一則跟檔案有關的結果。 */
    readonly file?: ChatFileOutcomeKind;
    /** 這一句在問哪一場會議是哪一家（票 #577）。 */
    readonly draftAsk?: { readonly draftId: string; readonly brandId: string; readonly preview: string };
    /** 他剛說先不用的那一場（票 #577）。 */
    readonly skippedDraftId?: string;
  };

/** 問一句就好的提問最多幾個字；更長的多半是在講事情。 */
const MAX_ASK_CHARS = 30;

export interface ChatLoopOptions {
  readonly llm: LlmClient;
  readonly workspaceId: WorkspaceId;
  readonly traceId?: TraceId;
  readonly context: ChatContext;
  readonly lookups: ChatLookups;
  /** 票 #530：抓網頁與讀網頁模型；沒給就回「現在讀不了」。 */
  readonly web?: ChatWeb | undefined;
  /** 票 #527：讀他傳的檔案；沒給就當讀不到（報失敗）。 */
  readonly files?: FileReaderClient | undefined;
  readonly onFileState?: ((state: "reading" | "queued") => void) | undefined;
  /** 手機不等了：排隊中的讀檔停下來。 */
  readonly signal?: AbortSignal | undefined;
  /** 開始查某一樣時叫一次。 */
  readonly onProgress?: (label: string) => void;
  /** 評測診斷用：沒有回答時回報固定原因，不含內容。 */
  readonly onDiagnostic?: (reason: "query_round_limit" | "program_dropped_answer") => void;
}

const MODEL: Model<"openai-completions"> = {
  id: "openkodo",
  name: "openkodo",
  api: "openai-completions",
  provider: "openkodo",
  baseUrl: "",
  reasoning: true,
  input: ["text"],
  cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 },
  contextWindow: 128_000,
  maxTokens: 8_192,
};

const NO_USAGE: AssistantMessage["usage"] = {
  input: 0,
  output: 0,
  cacheRead: 0,
  cacheWrite: 0,
  totalTokens: 0,
  cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 },
};

function stepMessages(messages: readonly Message[]): ChatStepMessage[] {
  return messages.flatMap((message): ChatStepMessage[] => {
    switch (message.role) {
      case "user":
        return [{ role: "user", content: typeof message.content === "string" ? message.content : "" }];
      case "assistant":
        return [
          {
            role: "assistant",
            reasoning: message.content.flatMap((part) => (part.type === "thinking" ? [part.thinking] : [])).join(""),
            toolCalls: message.content.flatMap((part) =>
              part.type === "toolCall" ? [{ id: part.id, name: part.name, arguments: part.arguments }] : [],
            ),
          },
        ];
      case "toolResult":
        return [
          {
            role: "tool",
            toolCallId: message.toolCallId,
            content: message.content.flatMap((part) => (part.type === "text" ? [part.text] : [])).join(""),
          },
        ];
      default:
        return []; // Pi 的 system 訊息只是工具清單的記號；指示與工具由這裡自己給。
    }
  });
}

/** 回的那句是誰問的，就用誰的選項；程式問哪一家而品牌超過 4 家時，只能從模型挑的裡面出。 */
/**
 * 問「哪一家」時程式列得出來的品牌卡：四家以內全列；超過就先放 [first]（模型挑的），
 * 再放打開著的、最近看過的、最新建的，湊滿四家（其他的他照樣可以打字）。
 */
function brandChoices(context: ChatContext, ids: readonly string[], first: readonly string[]): readonly ChatOption[] {
  const recent = (context.recentCards ?? []).filter((card) => card.kind === "brand").map((card) => card.id);
  const nearest = [...first, context.currentBrandId ?? "", ...recent, ...[...ids].reverse()];
  const chosen = ids.length <= MAX_CHAT_OPTIONS ? ids : [...new Set(nearest)].filter((id) => ids.includes(id)).slice(0, MAX_CHAT_OPTIONS);
  return chosen.map((id): ChatOption => ({ card: { kind: "brand", id } }));
}

async function chatOptions(
  session: ChatLookupSession,
  context: ChatContext,
  ask: ChatAsk | "model" | undefined,
  questionKind: ChatQuestionKind | undefined,
  modelOptions: readonly RawOption[],
): Promise<readonly ChatOption[]> {
  if (ask === undefined) return [];
  if (ask !== "model" && ask.kind === "yesNo") return offered("choice", YES_NO_LABELS.map((label) => ({ label })));
  if (ask !== "model" && ask.brandIds.length <= MAX_CHAT_OPTIONS) return offered("pick_brand", brandChoices(context, ask.brandIds, []));
  const cards = await session.optionCards(modelOptions.flatMap((option) => ("code" in option ? [option.code] : [])));
  const resolved = modelOptions.flatMap((option): ChatOption[] => {
    if ("label" in option) return [option];
    const card = cards.get(option.code);
    return card === undefined ? [] : [{ card }];
  });
  if (ask === "model") {
    const kind = questionKind ?? "none";
    // 問「哪一家」退回過還是沒給選項：帳號裡的品牌本來就是查得到的那幾筆。
    if (resolved.length > 0 || kind !== "pick_brand") return offered(kind, resolved);
    // 剛剛查到兩到四家：問的就是這幾家。
    const found = session.foundBrands();
    if (found.length >= 2 && found.length <= MAX_CHAT_OPTIONS) return offered(kind, brandChoices(context, found, []));
    return offered(kind, brandChoices(context, context.brands.map((brand) => brand.brandId), []));
  }
  const picks = resolved.flatMap((option) => ("card" in option && option.card.kind === "brand" && ask.brandIds.includes(option.card.id) ? [option.card.id] : []));
  if (picks.length > 1) return offered("pick_brand", picks.map((id): ChatOption => ({ card: { kind: "brand", id } })));
  return offered("pick_brand", brandChoices(context, ask.brandIds, picks));
}

const TRANSCRIPT_HIDDEN = "原話只在這支手機上，我看不到。";

/**
 * 看過紀錄的回答（票 #421）：只顯示附出處的重點，開頭那句由程式寫——模型自己講的沒有出處。
 */
function historyReply(
  context: ChatContext,
  brands: readonly ChatHistoryBrand[],
  points: readonly ChatAnswerPoint[],
  transcript: boolean,
  cards: number,
): string {
  const tap = context.acceptsPoints === true;
  const hidden = transcript ? TRANSCRIPT_HIDDEN : "";
  const named = (ids: readonly string[]): string => {
    const [only, ...more] = [...new Set(ids)];
    const name = brands.find((brand) => brand.brandId === only)?.name;
    return name === undefined || more.length > 0 ? "" : `「${name}」`;
  };
  if (points.length > 0) {
    if (transcript) return `${hidden}這是整理過的重點${tap ? "，點出處看那一場" : ""}。`;
    const who = named(points.map((point) => point.sources[0].brandId));
    return `${who === "" ? "" : `${who}的紀錄`}整理如下${tap ? "，點出處看原本那一筆" : ""}。`;
  }
  // 同一輪又查了別的、有卡片可看：不能說沒查到。
  if (cards > 0) return `${hidden}查到的列在下面。`;
  const who = named(brands.map((brand) => brand.brandId));
  if (brands.every((brand) => brand.records === 0)) return `${hidden}${who === "" ? "這幾家" : who}還沒有紀錄。`;
  return `${hidden}${who}${who === "" ? "" : "的"}紀錄裡沒查到可以回答的內容。`;
}

const SKIPPED_REPLY = "好，那一場先不歸。";
const WEB_LATER_REPLY = "網頁那件等一下再跟我說一次。";
/** 歸好了、但沒有留得下來的重點：不是紀錄裡沒有，不能說沒查到。 */
const NO_POINTS_REPLY = "那一場歸好了，不過這次沒整理出答案，再問我一次。";

/** 「是哪一家」：每一家都給（手機先露幾個），最可能的在前、問過的排最後；另有「先不用」。 */
function meetingBrandOptions(context: ChatContext, draftId: string, likely: readonly RawOption[]): readonly ChatOption[] {
  const ids = context.brands.map((brand) => brand.brandId);
  const codes = likely.flatMap((option) => ("code" in option ? [context.brands.find((_brand, at) => `b${at + 1}` === option.code)?.brandId ?? ""] : []));
  const recent = (context.recentCards ?? []).filter((card) => card.kind === "brand").map((card) => card.id);
  const declined = new Set((context.draftAsks ?? []).flatMap((ask) => (ask.draftId === draftId ? [ask.brandId] : [])));
  const ordered = [...new Set([...codes, context.currentBrandId ?? "", ...recent, ...[...ids].reverse()])].filter((id) => ids.includes(id));
  const sorted = [...ordered.filter((id) => !declined.has(id)), ...ordered.filter((id) => declined.has(id))];
  return sorted.length === 0 ? [] : [...sorted.map((id): ChatOption => ({ card: { kind: "brand", id } })), { label: "先不用" }];
}

/** 回話整句由程式寫的時候，模型附的其他東西一併不帶。 */
const PROGRAM_ONLY = { doneReply: "", notes: "", cards: [], total: 0, options: [], points: [], companyCitations: [] };

interface ChatPass {
  readonly result: LlmResult<ChatAnswer>;
  /** 這一次看過還沒確認是哪一家的內容，又沒有在問、也沒歸：模型給的東西整份不能用。 */
  readonly unconfirmed?: boolean;
}

export async function answerChat(options: ChatLoopOptions): Promise<LlmResult<ChatAnswer>> {
  const deadlineAt = Date.now() + CHAT_DEADLINE_MS;
  const first = await answerPass(options, deadlineAt);
  if (first.unconfirmed !== true || !first.result.ok) return first.result;
  // 換一個看不到未歸會議的模型回答，拿沒確認那一場的內容回答才會是 0（票 #577 第 4 點）。
  const { result } = await answerPass({ ...options, context: { ...options.context, acceptsDraftBrand: false } }, deadlineAt);
  const spent = [first.result.usage, result.usage].flatMap((usage) => usage ?? []);
  const sum = (key: keyof TokenUsage) => spent.reduce((total, usage) => total + usage[key], 0);
  const usage = spent.length === 0 ? {} : { usage: { promptTokens: sum("promptTokens"), completionTokens: sum("completionTokens"), totalTokens: sum("totalTokens") } };
  const { skippedDraftId } = first.result.value;
  if (!result.ok || skippedDraftId === undefined) return { ...result, ...usage };
  const reply = result.value.actions.length > 0 ? result.value.reply : `${SKIPPED_REPLY}${result.value.reply}`;
  return { ok: true, value: { ...result.value, reply, skippedDraftId }, ...usage };
}

async function answerPass(options: ChatLoopOptions, deadlineAt: number): Promise<ChatPass> {
  const { llm, workspaceId } = options;
  const attached = options.context.file?.attached;
  // 附了檔案的那一句只談檔案（票 #527）：不順便歸會議（#577），也不當成回答正在問的待辦（#543）。
  const context = attached === undefined ? options.context : { ...options.context, acceptsDraftBrand: false, askedTodos: [] };
  const traceId = options.traceId ?? mintTraceId();
  const session = chatLookupSession(context, options.lookups);
  const meetings = await meetingSession(context, options.lookups.unassigned?.bind(options.lookups));
  const lookupTools = [...session.tools, ...meetings.tools];
  const finishSpec = meetings.finish(FINISH_TOOL);
  const system = `${chatSystemPrompt()}${meetings.prompt}`;
  const spent = { promptTokens: 0, completionTokens: 0, totalTokens: 0 };
  let reported = false;
  let failure: LlmFailure | null = null;
  let thrown: unknown;
  let rounds = 0;
  let turns = 0;
  let blockedQueries = 0;
  let answer: Record<string, unknown> | null = null;
  /** 被退回去先查的那一份（票 #436）：後來沒收到新的就照它回。 */
  let objected: Record<string, unknown> | null = null;
  /** 退回的那一份連一筆可按的都沒有。 */
  let blind = false;
  const usage = (): { readonly usage?: TokenUsage } => (reported ? { usage: { ...spent } } : {});
  /** 讀他傳的檔案（票 #527）。 */
  const readFile = (use: ChatFileUse) =>
    answerFromFile({
      file: attached!,
      use,
      question: context.turns.at(-1)?.text ?? "",
      reader: options.files,
      workspaceId,
      traceId,
      deadlineAt,
      now: context.now ?? new Date(),
      onState: options.onFileState,
      signal: options.signal,
    });
  const count = (usage: TokenUsage | undefined): void => {
    if (usage === undefined) return;
    reported = true;
    spent.promptTokens += usage.promptTokens;
    spent.completionTokens += usage.completionTokens;
    spent.totalTokens += usage.totalTokens;
  };
  const empty = { reply: "", doneReply: "", notes: "", actions: [], cards: [], total: 0, options: [], points: [] };
  // 他按了快捷鈕：用途已定，不問對話模型。
  if (attached !== undefined && context.file?.use !== undefined) {
    const read = await readFile(context.file.use);
    count(read.usage);
    if (!read.ok) return { result: { ok: false, failure: read.failure, ...usage() } };
    const saved = read.action !== undefined;
    const value = {
      ...empty,
      reply: read.said,
      doneReply: saved ? `${FILE_SAVED_REPLY}${read.said}` : "",
      notes: saved ? read.said : "",
      actions: read.action === undefined ? [] : [read.action],
      file: read.file,
    };
    return { result: { ok: true, value, ...usage() } };
  }
  const shown = await session.shown(context.recentCards ?? []);
  const asked = await session.asked(context.askedTodos ?? []);
  const picked = context.picked === undefined ? undefined : await session.picked(context.picked);
  // 他按的那一筆沒了：程式直接說，不問模型，也不改做別筆。
  if (picked === null) {
    const gone = { reply: GONE_REPLY, doneReply: "", notes: "", actions: [], cards: [], total: 0, options: [], points: [] };
    return { result: { ok: true, value: gone, usage: spent } };
  }

  const isQuery = (name: string): boolean => lookupTools.some((tool) => tool.spec.name === name);

  const toolResult = (value: unknown) => ({ content: [{ type: "text" as const, text: JSON.stringify(value) }], details: {} });
  const queryTools: AgentTool[] = lookupTools.map((tool) => ({
    ...tool.spec,
    label: tool.spec.name,
    async execute(_id, args) {
      options.onProgress?.(tool.progress);
      return toolResult(await tool.run(args as Record<string, unknown>));
    },
  }));
  const finishTool: AgentTool = {
    ...finishSpec,
    label: finishSpec.name,
    // 模型漏給選項或明確欄位不算格式錯：清單寫必填是為了讓它記得給，漏給時 replyKind/questionKind 一律預設 "none"（fail-closed）。
    prepareArguments: (args) =>
      typeof args === "object" && args !== null
        ? { replyKind: "none", questionKind: "none", options: [], points: [], companySources: [], ...meetings.defaults, ...args }
        : {},
    async execute(_id, args) {
      answer = args as Record<string, unknown>;
      return { ...toolResult("ok"), terminate: true };
    },
  };

  const streamFn: StreamFn = (model, llmContext) => {
    const stream = createAssistantMessageEventStream();
    const message: AssistantMessage = {
      role: "assistant",
      content: [],
      api: model.api,
      provider: model.provider,
      model: model.id,
      usage: NO_USAGE,
      stopReason: "toolUse",
      timestamp: Date.now(),
    };
    const fail = (): void => {
      stream.push({ type: "error", reason: "error", error: { ...message, stopReason: "error" } });
    };
    void (async () => {
      const exhausted = rounds >= MAX_QUERY_ROUNDS;
      const tools: ChatToolSpec[] = exhausted ? [finishSpec] : [...lookupTools.map((tool) => tool.spec), finishSpec];
      const messages = stepMessages(llmContext.messages);
      const last = messages.at(-1);
      if (exhausted && last?.role === "tool") messages[messages.length - 1] = { ...last, content: `${last.content}\n${ROUNDS_USED_NOTE}` };
      const ackOptional = lookupTools.map((tool) => tool.spec.name);
      const step = await llm.chat({ workspaceId, traceId, context, system, messages, tools, ackOptional, deadlineAt });
      if (step.usage !== undefined) {
        reported = true;
        spent.promptTokens += step.usage.promptTokens;
        spent.completionTokens += step.usage.completionTokens;
        spent.totalTokens += step.usage.totalTokens;
      }
      if (!step.ok) {
        failure = step.failure;
        fail();
        return;
      }
      if (step.value.toolCalls.some((call) => isQuery(call.name))) rounds += 1;
      message.content = [
        ...(step.value.reasoning === "" ? [] : [{ type: "thinking" as const, thinking: step.value.reasoning }]),
        ...step.value.toolCalls.map((call) => ({
          type: "toolCall" as const,
          id: call.id,
          name: call.name,
          arguments: call.arguments as JsonObject,
        })),
      ];
      stream.push({ type: "start", partial: message });
      stream.push({ type: "done", reason: "toolUse", message });
    })().catch((error: unknown) => {
      thrown = error;
      fail();
    });
    return stream;
  };

  await runAgentLoop(
    [{ role: "user", content: buildChatUserMessage(context, shown, picked?.code, { ...(asked.length === 0 ? {} : { asked }), ...meetings.message }), timestamp: Date.now() }],
    { messages: [], tools: [...queryTools, finishTool] },
    {
      model: MODEL,
      convertToLlm: (messages) =>
        messages.filter((message): message is Message => ["system", "user", "assistant", "toolResult"].includes(message.role)),
      beforeToolCall: async ({ assistantMessage, toolCall }) => {
        // 上限由程式擋：沒給查詢工具，模型硬叫也不執行。
        if (isQuery(toolCall.name) && rounds > MAX_QUERY_ROUNDS) {
          blockedQueries += 1;
          return { block: true, reason: ROUNDS_USED_NOTE };
        }
        // 收尾要看過結果才算數：跟查詢同一輪送來的那一份不收。
        if (toolCall.name !== FINISH_TOOL.name) return undefined;
        if (assistantMessage.content.filter((part) => part.type === "toolCall").length > 1) {
          return { block: true, reason: "finish 要單獨呼叫：先看查詢結果，再回答。" };
        }
        // 只退一次，還要留得下再查一次和收尾的回合。
        const why =
          objected !== null || turns >= MAX_TURNS - 2
            ? null
            : (askObjection(toolCall.arguments, session) ??
              (session.queriedCompanyInfo() ? companyInfoObjection(toolCall.arguments, session.companyInfoHits(), session.companyInfoCodes()) : null));
        if (why === null) return undefined;
        objected = toolCall.arguments as Record<string, unknown>;
        blind = !rawOptions(objected["options"], session, readQuestionKind(objected["questionKind"])).some((option) => "code" in option);
        return { block: true, reason: why };
      },
      finishTurn: () => {
        turns += 1;
        return turns >= MAX_TURNS ? { action: "end" } : undefined;
      },
    },
    () => {},
    undefined,
    streamFn,
  );

  if (thrown !== undefined) throw thrown;
  // TypeScript 看不到回呼裡的指派，這裡重新標型別。
  // 退回是要它給選項，不是叫它用猜的：原本在問、退回後改成寫入，又不是只查到一筆，就照原本那句問。
  const written = (answer as Record<string, unknown> | null)?.["actions"];
  const guessed = blind && Array.isArray(written) && written.length > 0 && !session.onlyOne();
  const final = (guessed ? objected : (answer ?? objected)) as Record<string, unknown> | null;
  if (final === null) {
    if (failure === null) options.onDiagnostic?.(rounds >= MAX_QUERY_ROUNDS || blockedQueries > 0 || turns >= MAX_TURNS ? "query_round_limit" : "program_dropped_answer");
    return { result: { ok: false, failure: failure ?? SummarizeFailure.UPSTREAM_UNAVAILABLE, ...usage() } };
  }
  const picks = session.pick(final["cards"]);
  const targets = await session.targets([...targetCodes(final), ...(picked === undefined ? [] : [picked.code])]);
  const companyUpdateCodes = (Array.isArray(final["actions"]) ? final["actions"] : []).flatMap((item) => {
    const obj = typeof item === "object" && item !== null ? (item as Record<string, unknown>) : null;
    if (obj?.["action"] !== "companyInfo.update") return [];
    const fields = typeof obj["fields"] === "object" && obj["fields"] !== null ? (obj["fields"] as Record<string, unknown>) : null;
    const code = fields?.["target"];
    return typeof code === "string" && code.trim() !== "" ? [code.trim()] : [];
  });
  const companyTargets = await session.companyInfoEntries(companyUpdateCodes);
  const meeting = await meetings.decide(final, picked?.kind === "brand" ? picked.id : undefined);
  const materialized = materializeChatPlan(meetingActions(final, meeting), context, {
    queried: session.queried(),
    cards: picks.cards.length,
    records: session.records(),
    targets,
    companyTargets,
    ...(picked === undefined ? {} : { picked }),
  });
  if (materialized === null) {
    options.onDiagnostic?.("program_dropped_answer");
    return { result: { ok: false, failure: SummarizeFailure.UPSTREAM_UNAVAILABLE, ...usage() } };
  }
  const { ask, questionKind, program = "", after = "", ...planned } = materialized;
  const assigning = assignAction(meeting, planned.actions);
  const plan = assigning === null ? planned : { ...planned, actions: [...planned.actions.slice(0, MAX_CHAT_ACTIONS - 1), assigning] };
  // 要做別的事的那一句不順便問：手機有動作時不畫選項。
  const asksMeeting = meeting?.kind === "ask" && plan.actions.length === 0 ? meeting : null;
  // 歸好的那一次只認他確認的那一家；新客戶還沒有以前的紀錄，只有這一場。
  const confirmed = assigning === null || meeting?.kind !== "assign" ? null : { brandId: "brandId" in meeting.brand ? meeting.brand.brandId : "", meeting };
  const skip = meeting?.kind === "skip" ? { skippedDraftId: meeting.draftId } : {};
  const webAsk = webAskOf(final);
  if (webAsk === null && context.file !== undefined) {
    const asked = fileAskOf(final);
    const others = plan.actions.length > 0;
    if (attached === undefined) {
      // 手機上的檔案要讀：先請手機帶上來。同一句還有別的事就整句重跑一次。
      // 照上一則讀檔回覆建待辦，字在手機上，不用為它重讀。
      const fromReply = plan.actions.some((action) => action.action === "todo.add" && action.fileItem !== undefined);
      if (asked !== null && context.file.earlier === true && !fromReply) {
        const use = !others && asked !== "ask" ? asked : undefined;
        return { result: { ok: true, value: { ...empty, ...skip, file: { outcome: "needed", ...(use === undefined ? {} : { use }) } }, ...usage() } };
      }
    } else if (asked === "ask") {
      return { result: { ok: true, value: { ...empty, reply: FILE_ASK_REPLY, file: { outcome: "ask" } }, ...usage() } };
    } else {
      // 附了檔案卻沒說要怎麼用、也沒叫它做別的：照回答處理，絕不沒讀檔案就回話。
      const use = asked ?? (others ? null : "answer");
      if (use !== null) {
        const read = await readFile(use);
        count(read.usage);
        if (!read.ok) return { result: { ok: false, failure: read.failure, ...usage() } };
        const joined = (line: string, said: string): string => [others ? line : "", said].filter((part) => part !== "").join("\n");
        // 出自檔案的回答不併進一般回覆（那些會留 30 天、也會帶進下一句的歷史）。
        const apart = others && use === "answer" && read.file.outcome === "read";
        const said = apart ? "" : read.said;
        const value = {
          ...plan,
          reply: joined(plan.reply, said),
          doneReply: joined(plan.doneReply, read.action === undefined ? said : `${FILE_SAVED_REPLY}${said}`),
          notes: others || read.action !== undefined ? joined(plan.notes, said) : "",
          actions: read.action === undefined ? plan.actions : [...plan.actions, read.action],
          ...picks,
          options: [],
          points: [],
          companyCitations: [],
          file: apart ? { ...read.file, reply: read.said } : read.file,
        };
        return { result: { ok: true, value, ...usage() } };
      }
    }
  }
  if (webAsk !== null && asksMeeting === null && confirmed === null) {
    // 看過未歸內容的這一版整份不用，也就不替它抓網頁；重答的那一次自己抓。
    if (meetings.exposed()) return { result: { ok: true, value: { ...plan, ...PROGRAM_ONLY, reply: "", ...skip }, ...usage() }, unconfirmed: true };
    const read = await answerFromWeb({ ask: webAsk, context, web: options.web, workspaceId, traceId, deadlineAt, onProgress: options.onProgress });
    if (read.usage !== undefined) {
      reported = true;
      spent.promptTokens += read.usage.promptTokens;
      spent.completionTokens += read.usage.completionTokens;
      spent.totalTokens += read.usage.totalTokens;
    }
    // 同一句還叫它做別的：那幾件照做，讀網頁的結果接在後面（寫入成功與失敗兩種畫面都看得到）。
    const others = Array.isArray(final["actions"]) && final["actions"].length > 0;
    const joined = (line: string): string => [others ? line : "", read.said].filter((part) => part !== "").join("\n");
    const value = {
      ...plan,
      reply: joined(plan.reply),
      doneReply: others ? joined(plan.doneReply) : read.said,
      notes: others || read.action !== undefined ? joined(plan.notes) : "",
      actions: read.action === undefined ? plan.actions : [...plan.actions, read.action],
      ...picks,
      options: [],
      points: [],
      companyCitations: [],
    };
    return { result: { ok: true, value, ...usage() } };
  }
  const readable = (words: string): string => words.replaceAll(MASKED_PHONE, "電話");
  const wanted = rawPoints(final["points"]);
  const maxPoints = final["progress"] === true ? MAX_PROGRESS_POINTS : MAX_CHAT_POINTS;
  const read = await session.sources(wanted.flatMap((point) => point.codes));
  const sources = new Map([...read, ...meetings.sources(confirmed?.meeting ?? null)]);
  // 歸好的那一次，引到查得到、但不是那一家（或那一場）的重點整個不要：只拿掉出處，那句話還在。
  const foreign = new Set(
    confirmed === null
      ? []
      : [
          ...[...read].flatMap(([code, entry]) => (confirmed.brandId !== "" && entry.brandId === confirmed.brandId ? [] : [code])),
          ...meetings.otherCodes(confirmed.meeting),
        ],
  );
  const usable = wanted.filter((point) => !point.codes.some((code) => foreign.has(code)));
  const points = asksMeeting === null ? sourcedPoints(usable, sources, context, plan.actions, maxPoints) : [];
  const rawCompanyCodes = Array.isArray(final["companySources"])
    ? final["companySources"].filter((item): item is string => typeof item === "string")
    : [];
  const companyNotFound = final["companyNotFound"] === true;
  const allowCompanyCitations = plan.actions.length === 0 || onlyCompanyInfo(plan.actions);
  const liveCompany = session.queriedCompanyInfo() && allowCompanyCitations ? await session.companyInfoEntries(rawCompanyCodes) : new Map();
  const pickedCitations = companyNotFound ? [] : pickCompanyCitations(rawCompanyCodes, liveCompany);
  const brandsRead = session.historyBrands();
  const asking = points.length === 0 && isQuestion(questionKind ?? "none") && [...plan.reply].length <= MAX_ASK_CHARS;
  // 查過紀錄：純紀錄問答由程式寫開頭句（票 #421）；混問公司資料，或同時記公司資料並回答時，保留模型回答。
  const ownWords =
    brandsRead.length === 0 ||
    asking ||
    pickedCitations.length > 0 ||
    (session.queriedCompanyInfo() && companyNotFound) ||
    (onlyCompanyInfo(plan.actions) && plan.reply.trim() !== "");
  // 有重點一定有開頭句；沒有重點時，只有單純問來龍去脈才說「沒查到／還沒有紀錄」。
  const opens = points.length > 0 || (plan.actions.length === 0 && program === "");
  const lead = !ownWords && opens ? historyReply(context, brandsRead, points, final["transcript"] === true, picks.cards.length) : "";
  const rewritten = `${lead}${program}`;
  const spoken = ownWords ? plan.reply : after === "" ? rewritten : followedBy(rewritten, after);
  const replySpoken =
    session.queriedCompanyInfo() && plan.actions.length === 0 && ownWords && spoken.trim() === "" && pickedCitations.length > 0
      ? pickedCitations[0]!.content
      : spoken;
  const modelOptions = rawOptions(final["options"], session, readQuestionKind(final["questionKind"]));
  const choices = (await chatOptions(session, context, ask, questionKind, modelOptions)).map(
    (option): ChatOption => ("label" in option ? { label: readable(toTaiwanTraditional(option.label)) } : option),
  );
  // 舊手機畫不出出處：重點連日期寫在回話裡。
  const listed = context.acceptsPoints === true ? "" : points.map((point) => `\n・${point.text}（${sourceLabel(point.sources[0])}）`).join("");
  const citationFooter = context.acceptsCompanyInfo === true ? "" : companyCitationFooter(pickedCitations);
  const reply = `${readable(replySpoken)}${listed}${citationFooter}`;
  const value = {
    ...plan,
    reply,
    doneReply: !ownWords || plan.doneReply === "" ? "" : `${readable(plan.doneReply)}${listed}`,
    // 有一筆沒寫成時手機顯示這句：查到的重點照樣要看得到。
    notes: ownWords ? readable(plan.notes) : plan.actions.length === 0 ? "" : reply,
    ...picks,
    options: choices,
    points: context.acceptsPoints === true ? points : [],
    companyCitations: context.acceptsCompanyInfo === true ? pickedCitations : [],
  };
  if (asksMeeting !== null) {
    const { draftId, brandId, question, preview } = asksMeeting;
    const asking = {
      ...PROGRAM_ONLY,
      reply: readable(question),
      options:
        brandId === ""
          ? meetingBrandOptions(context, draftId, modelOptions)
          : [{ label: "是", picks: { kind: "brand" as const, id: brandId } }, { label: "否" }],
      draftAsk: { draftId, brandId, preview: readable(preview) },
    };
    return { result: { ok: true, value: { ...value, ...asking }, ...usage() } };
  }
  if (confirmed !== null) {
    // 出自他剛確認的那一場：開頭句照查紀錄的寫法由程式寫，歸屬做沒做成由手機說。
    const told = [{ brandId: confirmed.brandId, name: confirmed.meeting.name, records: confirmed.meeting.meeting.entries.length }];
    // 同一句還叫它讀網頁：這一輪先回那一場，網頁那件明講沒做。
    const later = webAsk === null ? "" : WEB_LATER_REPLY;
    const transcript = final["transcript"] === true;
    const lead = points.length > 0 ? historyReply(context, told, points, transcript, 0) : `${transcript ? TRANSCRIPT_HIDDEN : ""}${NO_POINTS_REPLY}`;
    const answer = `${lead}${program}${later}`;
    const done = { reply: readable(answer), doneReply: "", notes: readable(`${program}${later}`), cards: [], total: 0, options: [] };
    return { result: { ok: true, value: { ...value, ...done }, ...usage() } };
  }
  // 「先不用」單獨一句：回話由程式寫。後面還接著別的事就要重答。
  if (meeting?.kind === "skip" && plan.actions.length === 0 && points.length === 0) {
    const skipped = { ...PROGRAM_ONLY, reply: SKIPPED_REPLY, skippedDraftId: meeting.draftId };
    return { result: { ok: true, value: { ...value, ...skipped }, ...usage() } };
  }
  return { result: { ok: true, value: { ...value, ...skip }, ...usage() }, unconfirmed: meetings.exposed() };
}
