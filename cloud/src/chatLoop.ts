/**
 * 票 #419：「查 → 看結果 → 再查或回答」的迴圈。整個雲端只有這個檔案引用 Pi
 * （@earendil-works/pi-agent-core 1.11.0，MIT，見 licenses/）。
 * 模型呼叫仍走 `LlmClient.chat`（正式是 providers/openkodo.ts：用量、重試、逾時、核對碼都在那裡）。
 */
import { runAgentLoop, type AgentTool, type StreamFn } from "@earendil-works/pi-agent-core";
import { createAssistantMessageEventStream, type AssistantMessage, type JsonObject, type Message, type Model } from "@earendil-works/pi-ai";

import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { chatSystemPrompt } from "./chatPrompt";
import { buildChatUserMessage, materializeChatPlan, targetCodes, type ChatContext, type ChatPlan } from "./chatProtocol";
import { chatLookupSession, FINISH_TOOL, type ChatLookups, type ChatPicks, type ChatToolSpec } from "./chatTools";
import type { TokenUsage } from "./draftProtocol";
import type { WorkspaceId } from "./ids";
import { MASKED_PHONE } from "./phoneMask";
import type { ChatStepMessage, LlmClient, LlmFailure, LlmResult } from "./providers/llm";

/** 查詢最多幾輪；用完下一次只給收尾工具。 */
export const MAX_QUERY_ROUNDS = 3;
/** 模型一直不收尾（參數一直錯、只寫字）時的硬上限。 */
const MAX_TURNS = 6;
/** 整句話（含每一輪、每一次重試）共用的時限。 */
export const CHAT_DEADLINE_MS = 240_000;

const ROUNDS_USED_NOTE = "查詢次數用完了：現在只能呼叫 finish，照已經查到的回答，並說還缺什麼。";

export type ChatAnswer = ChatPlan & ChatPicks;

export interface ChatLoopOptions {
  readonly llm: LlmClient;
  readonly workspaceId: WorkspaceId;
  readonly context: ChatContext;
  readonly lookups: ChatLookups;
  /** 開始查某一樣時叫一次。 */
  readonly onProgress?: (label: string) => void;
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

export async function answerChat(options: ChatLoopOptions): Promise<LlmResult<ChatAnswer>> {
  const { llm, workspaceId, context } = options;
  const session = chatLookupSession(context, options.lookups);
  const system = chatSystemPrompt();
  const deadlineAt = Date.now() + CHAT_DEADLINE_MS;
  const spent = { promptTokens: 0, completionTokens: 0, totalTokens: 0 };
  let reported = false;
  let failure: LlmFailure | null = null;
  let thrown: unknown;
  let rounds = 0;
  let turns = 0;
  let answer: Record<string, unknown> | null = null;
  const shown = await session.shown(context.recentCards ?? []);

  const isQuery = (name: string): boolean => session.tools.some((tool) => tool.spec.name === name);
  const usage = (): { readonly usage?: TokenUsage } => (reported ? { usage: { ...spent } } : {});

  const toolResult = (value: unknown) => ({ content: [{ type: "text" as const, text: JSON.stringify(value) }], details: {} });
  const queryTools: AgentTool[] = session.tools.map((tool) => ({
    ...tool.spec,
    label: tool.spec.name,
    async execute(_id, args) {
      options.onProgress?.(tool.progress);
      return toolResult(await tool.run(args as Record<string, unknown>));
    },
  }));
  const finishTool: AgentTool = {
    ...FINISH_TOOL,
    label: FINISH_TOOL.name,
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
      const tools: ChatToolSpec[] = exhausted ? [FINISH_TOOL] : [...session.tools.map((tool) => tool.spec), FINISH_TOOL];
      const messages = stepMessages(llmContext.messages);
      const last = messages.at(-1);
      if (exhausted && last?.role === "tool") messages[messages.length - 1] = { ...last, content: `${last.content}\n${ROUNDS_USED_NOTE}` };
      const step = await llm.chat({ workspaceId, context, system, messages, tools, deadlineAt });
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
    [{ role: "user", content: buildChatUserMessage(context, shown), timestamp: Date.now() }],
    { messages: [], tools: [...queryTools, finishTool] },
    {
      model: MODEL,
      convertToLlm: (messages) =>
        messages.filter((message): message is Message => ["system", "user", "assistant", "toolResult"].includes(message.role)),
      beforeToolCall: async ({ assistantMessage, toolCall }) => {
        // 上限由程式擋：沒給查詢工具，模型硬叫也不執行。
        if (isQuery(toolCall.name) && rounds > MAX_QUERY_ROUNDS) return { block: true, reason: ROUNDS_USED_NOTE };
        // 收尾要看過結果才算數：跟查詢同一輪送來的那一份不收。
        return toolCall.name === FINISH_TOOL.name && assistantMessage.content.filter((part) => part.type === "toolCall").length > 1
          ? { block: true, reason: "finish 要單獨呼叫：先看查詢結果，再回答。" }
          : undefined;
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
  const final = answer as Record<string, unknown> | null;
  if (final === null) return { ok: false, failure: failure ?? SummarizeFailure.UPSTREAM_UNAVAILABLE, ...usage() };
  const picks = session.pick(final["cards"]);
  const targets = await session.targets(targetCodes(final));
  const plan = materializeChatPlan(final, context, {
    queried: session.queried(),
    cards: picks.cards.length,
    records: session.records(),
    targets,
  });
  if (plan === null) return { ok: false, failure: SummarizeFailure.UPSTREAM_UNAVAILABLE, ...usage() };
  const readable = (words: string): string => words.replaceAll(MASKED_PHONE, "電話");
  const value = { ...plan, reply: readable(plan.reply), doneReply: readable(plan.doneReply), notes: readable(plan.notes), ...picks };
  return { ok: true, value, ...usage() };
}
