/**
 * 票 #495：POST /v1/profile/audio 的處理器（放獨立檔案讓 app.ts 維持在行數預算內）。
 * 音檔只在這次請求的記憶體裡：不進日誌、不寫資料庫、不存回應。這裡只聽懂，寫入走 POST /v1/profile。
 */
import { create, toJson } from "@bufbuild/protobuf";

import { UserProfileAudioResultSchema } from "../../contract/gen/ts/missy/v2/profile_pb.js";
import type { WorkspaceContext } from "./auth";
import { inspectWav } from "./callJudgement";
import { DIRECTORY_OBJECT_NAME } from "./directory-do";
import { DEFAULT_AUDIO_MINUTES_PER_DAY, DEFAULT_LLM_TOKENS_PER_DAY, positiveInt, type Env } from "./env";
import { Ephemeral } from "./ephemeral";
import { ApiError } from "./errors";
import type { TraceId } from "./ids";
import {
  estimateProfileAudioTokens,
  isSilent,
  materializeHeard,
  MAX_PROFILE_AUDIO_BYTES,
  MAX_PROFILE_AUDIO_MS,
  NOTHING_HEARD,
  PROFILE_AUDIO_SCHEMA,
  PROFILE_AUDIO_SYSTEM,
  profileAudioContext,
  type HeardProfile,
} from "./profileAudio";
import type { Providers } from "./providers/index";
import { PROFILE_KEY_FIELDS, PROFILE_KEYS } from "./userProfile";
import type { WorkspaceDO } from "./workspace-do";

const TOO_LONG = "一次最多錄 3 分鐘。";
const UNAVAILABLE = "現在聽不了，錄音還在手機上，可以再送一次。";

export async function handleProfileAudio(input: {
  readonly env: Env;
  readonly ctx: WorkspaceContext;
  readonly traceId: TraceId;
  readonly stub: DurableObjectStub<WorkspaceDO>;
  readonly req: Request;
  readonly providers: () => Providers;
  readonly now: () => number;
}): Promise<Response> {
  const declared = Number.parseInt(input.req.headers.get("content-length") ?? "0", 10);
  if (declared > MAX_PROFILE_AUDIO_BYTES) throw ApiError.badRequest(TOO_LONG);
  const field = input.req.headers.get("x-profile-field");
  const answering = PROFILE_KEYS.find((key) => key === field);
  if (field !== null && answering === undefined) throw ApiError.badRequest("不認得的欄位");
  let bytes: Uint8Array;
  try {
    bytes = new Uint8Array(await input.req.arrayBuffer());
  } catch {
    throw ApiError.badRequest("錄音上傳中斷");
  }
  if (bytes.byteLength > MAX_PROFILE_AUDIO_BYTES) throw ApiError.badRequest(TOO_LONG);
  // 本文收完才驗：上傳期間「登出所有裝置」可能已撤銷這個登入（#69）。
  await input.stub.assertSession(input.ctx);
  const wav = inspectWav(bytes);
  if (wav === null) throw ApiError.badRequest("音訊格式不正確（需要 WAV）");
  if (wav.durationMs > MAX_PROFILE_AUDIO_MS + 1000) throw ApiError.badRequest(TOO_LONG);
  if (isSilent(bytes)) return reply(NOTHING_HEARD);

  const client = input.providers().profileAudio;
  if (client?.configured !== true) throw new ApiError("internal", "伺服器設定錯誤：GEMINI_API_KEY 未設定", { status: 500 });
  const [current, brands, contacts] = await Promise.all([
    input.stub.getProfile(input.ctx),
    input.stub.brandCandidates(input.ctx),
    input.stub.contactCandidates(input.ctx, null),
  ]);

  const directory = input.env.DIRECTORY.get(input.env.DIRECTORY.idFromName(DIRECTORY_OBJECT_NAME));
  const reserved = estimateProfileAudioTokens(wav.durationMs);
  const audioMs = Math.ceil(wav.durationMs);
  const spent = await directory.spend({
    audioMs,
    tokens: reserved,
    audioLimitMs: positiveInt(input.env.AUDIO_MINUTES_PER_DAY, DEFAULT_AUDIO_MINUTES_PER_DAY) * 60_000,
    tokenLimit: positiveInt(input.env.LLM_TOKENS_PER_DAY, DEFAULT_LLM_TOKENS_PER_DAY),
    nowMs: input.now(),
  });
  if (!spent.ok) throw ApiError.quota(spent.details);
  let used = 0;
  let listened = false;
  try {
    const result = await client.listen({
      workspaceId: input.ctx.workspaceId,
      traceId: input.traceId,
      system: PROFILE_AUDIO_SYSTEM,
      context: profileAudioContext(current, [...brands.map((brand) => brand.displayName), ...contacts.map((contact) => contact.name)], answering),
      schema: PROFILE_AUDIO_SCHEMA,
      audio: Ephemeral.seal(bytes),
    });
    used = result.usage?.totalTokens ?? (result.ok ? reserved : 0);
    if (!result.ok) {
      if (result.failure === "input_rejected") throw ApiError.badRequest("這段錄音送不進去，請重錄一次。");
      throw new ApiError("upstream_unavailable", UNAVAILABLE);
    }
    const heard = materializeHeard(result.value, current);
    if (heard === null) throw new ApiError("upstream_unavailable", UNAVAILABLE);
    listened = true;
    return reply(answering === undefined ? heard : { ...heard, changes: heard.changes.filter((change) => change.key === answering) });
  } finally {
    // 沒聽成就不收分鐘數（同分段上傳失敗）；token 照上游回報的結算。
    const audioMsDelta = listened ? 0 : -audioMs;
    if (used !== reserved || audioMsDelta !== 0) await directory.settle({ day: spent.day, audioMsDelta, tokensDelta: used - reserved });
  }
}

function reply(heard: HeardProfile): Response {
  const changes = heard.changes.map(({ key, previous, value }) => ({ field: PROFILE_KEY_FIELDS[key], previous, value }));
  const body = toJson(UserProfileAudioResultSchema, create(UserProfileAudioResultSchema, { heard: heard.heard, changes, question: heard.question }));
  return new Response(JSON.stringify(body), { status: 200, headers: { "content-type": "application/json; charset=utf-8" } });
}
