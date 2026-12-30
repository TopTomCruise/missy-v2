/**
 * 票 #578：POST /v1/terms/judge。
 * - 本文讀完才重驗 session（#69）。
 * - 不寫任何資料列、日誌不寫文字；模型壞掉就回錯誤，手機這次不記、不重試。
 */
import { create, toJson } from "@bufbuild/protobuf";
import {
  JudgeTermsRequestSchema,
  JudgeTermsResponseSchema,
  type JudgeTermsRequest,
} from "../../contract/gen/ts/missy/v2/terminology_pb.js";
import type { WorkspaceContext } from "./auth";
import { parseMessage, readText } from "./body";
import { DIRECTORY_OBJECT_NAME } from "./directory-do";
import { Ephemeral } from "./ephemeral";
import { estimateTextTokens } from "./draftProtocol";
import { DEFAULT_AUDIO_MINUTES_PER_DAY, DEFAULT_LLM_TOKENS_PER_DAY, positiveInt, type Env } from "./env";
import { ApiError } from "./errors";
import { mintTraceId, type TraceId } from "./ids";
import type { LlmClient } from "./providers/llm";
import {
  MAX_TERM_EDIT_CHARS,
  MAX_TERM_TRANSCRIPT_CHARS,
  TERM_JUDGE_SYSTEM,
  buildTermJudgeUserMessage,
  knownTermEditKind,
  verifyTerms,
} from "./termJudge";
import type { WorkspaceDO } from "./workspace-do";

export async function handleTermJudge(input: {
  readonly env: Env;
  readonly ctx: WorkspaceContext;
  readonly traceId: TraceId | undefined;
  readonly stub: DurableObjectStub<WorkspaceDO>;
  readonly req: Request;
  readonly llm: () => LlmClient;
  readonly now: () => number;
}): Promise<Response> {
  let rawBody: string;
  try {
    rawBody = await readText(input.req);
  } catch {
    throw ApiError.badRequest("請求讀取中斷");
  }
  await input.stub.assertSession(input.ctx);

  let request: JudgeTermsRequest;
  try {
    request = parseMessage(JudgeTermsRequestSchema, rawBody);
  } catch {
    throw ApiError.badRequest("請求格式不正確");
  }
  const { kind, before, after, transcript } = request;
  if (!knownTermEditKind(kind)) throw ApiError.badRequest("不認得的修改位置");
  if (before.trim() === "" || after.trim() === "") throw ApiError.badRequest("改前改後都要有文字");
  if (before.length > MAX_TERM_EDIT_CHARS || after.length > MAX_TERM_EDIT_CHARS || transcript.length > MAX_TERM_TRANSCRIPT_CHARS) {
    throw ApiError.badRequest("文字太長");
  }

  const llm = input.llm();
  if (llm.judgeTerms === undefined) throw new ApiError("upstream_unavailable", "判斷服務暫時不可用");
  const edit = { kind, before, after, transcript: Ephemeral.seal(transcript) };

  const directory = input.env.DIRECTORY.get(input.env.DIRECTORY.idFromName(DIRECTORY_OBJECT_NAME));
  const reserved = estimateTextTokens(`${TERM_JUDGE_SYSTEM}${buildTermJudgeUserMessage(edit)}`);
  const spent = await directory.spend({
    audioMs: 0,
    tokens: reserved,
    audioLimitMs: positiveInt(input.env.AUDIO_MINUTES_PER_DAY, DEFAULT_AUDIO_MINUTES_PER_DAY) * 60_000,
    tokenLimit: positiveInt(input.env.LLM_TOKENS_PER_DAY, DEFAULT_LLM_TOKENS_PER_DAY),
    nowMs: input.now(),
  });
  if (!spent.ok) throw ApiError.quota(spent.details);
  let used: number | null = null;
  try {
    const result = await llm.judgeTerms({ ...edit, workspaceId: input.ctx.workspaceId, traceId: input.traceId ?? mintTraceId() });
    used = result.usage?.totalTokens ?? null;
    if (!result.ok) throw new ApiError("upstream_unavailable", "判斷服務暫時不可用");
    const response = create(JudgeTermsResponseSchema, { terms: verifyTerms(result.value, edit) });
    return new Response(JSON.stringify(toJson(JudgeTermsResponseSchema, response)), {
      status: 200,
      headers: { "content-type": "application/json; charset=utf-8" },
    });
  } finally {
    await directory.settle({ day: spent.day, audioMsDelta: 0, tokensDelta: (used ?? 0) - reserved });
  }
}
