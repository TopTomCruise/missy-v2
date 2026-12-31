/**
 * 票 #498：POST /v1/onboarding/demo。
 * - 本文讀完才重驗 session（#69）。
 * - 不寫任何資料列、日誌不寫內容；模型壞掉回錯誤，手機改用通用示範或讓他重試。
 */
import { create, toJson } from "@bufbuild/protobuf";

import { OnboardingDemoRequestSchema, OnboardingDemoSchema, type OnboardingDemoRequest } from "../../contract/gen/ts/missy/v2/onboarding_pb.js";
import type { WorkspaceContext } from "./auth";
import { parseMessage, readText } from "./body";
import { DIRECTORY_OBJECT_NAME } from "./directory-do";
import { estimateTextTokens } from "./draftProtocol";
import { DEFAULT_AUDIO_MINUTES_PER_DAY, DEFAULT_LLM_TOKENS_PER_DAY, positiveInt, type Env } from "./env";
import { ApiError } from "./errors";
import { mintTraceId, type TraceId } from "./ids";
import { buildOnboardingDemoMessage, ONBOARDING_DEMO_SYSTEM } from "./onboarding";
import type { LlmClient } from "./providers/llm";
import { MAX_PROFILE_CHARS } from "./userProfile";
import type { WorkspaceDO } from "./workspace-do";

export async function handleOnboardingDemo(input: {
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

  let request: OnboardingDemoRequest;
  try {
    request = parseMessage(OnboardingDemoRequestSchema, rawBody);
  } catch {
    throw ApiError.badRequest("請求格式不正確");
  }
  if (request.company.length + request.sells.length + request.target.length > MAX_PROFILE_CHARS) {
    throw ApiError.badRequest("文字太長");
  }

  const llm = input.llm();
  if (llm.onboardingDemo === undefined) throw new ApiError("upstream_unavailable", "示範暫時做不出來");
  const [profile, info] = await Promise.all([input.stub.getProfile(input.ctx), input.stub.activeCompanyInfo(input.ctx, 20)]);
  // 剛填的可能還沒寫回雲端：以這次帶上來的為準，沒帶的用已存的。
  const source = {
    company: request.company.trim() || profile.company,
    sells: request.sells.trim() || profile.sells,
    target: request.target.trim() || profile.target,
    other: profile.other,
    companyInfo: info.map((item) => item.content),
  };

  const directory = input.env.DIRECTORY.get(input.env.DIRECTORY.idFromName(DIRECTORY_OBJECT_NAME));
  const reserved = estimateTextTokens(`${ONBOARDING_DEMO_SYSTEM}${buildOnboardingDemoMessage(source)}`);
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
    const result = await llm.onboardingDemo({ ...source, workspaceId: input.ctx.workspaceId, traceId: input.traceId ?? mintTraceId() });
    used = result.usage?.totalTokens ?? null;
    if (!result.ok) throw new ApiError("upstream_unavailable", "示範暫時做不出來");
    const response = create(OnboardingDemoSchema, { ...result.value, concerns: [...result.value.concerns] });
    return new Response(JSON.stringify(toJson(OnboardingDemoSchema, response)), {
      status: 200,
      headers: { "content-type": "application/json; charset=utf-8" },
    });
  } finally {
    await directory.settle({ day: spent.day, audioMsDelta: 0, tokensDelta: (used ?? 0) - reserved });
  }
}
