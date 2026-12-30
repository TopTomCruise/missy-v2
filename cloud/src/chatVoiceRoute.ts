/**
 * 票 #527：POST /v1/chat/voice。對話裡用說的：只轉成文字，之後跟打字走同一條路。
 * 音檔只在這次請求的記憶體裡（上游轉完立刻刪，刪不掉的記下來重試）；文字不寫資料庫、不進日誌。
 */
import { create, toJson } from "@bufbuild/protobuf";

import { ChatVoiceResultSchema } from "../../contract/gen/ts/missy/v2/chat_pb.js";
import { TranscriptionFailure } from "../../contract/gen/ts/missy/v2/transcription_pb.js";
import type { WorkspaceContext } from "./auth";
import { inspectWav } from "./callJudgement";
import { DIRECTORY_OBJECT_NAME } from "./directory-do";
import { DEFAULT_AUDIO_MINUTES_PER_DAY, DEFAULT_LLM_TOKENS_PER_DAY, positiveInt, type Env } from "./env";
import { Ephemeral } from "./ephemeral";
import { ApiError } from "./errors";
import type { TraceId } from "./ids";
import { isSilent } from "./profileAudio";
import type { Providers } from "./providers/index";
import type { WorkspaceDO } from "./workspace-do";

export const MAX_CHAT_VOICE_MS = 60_000;
const MAX_CHAT_VOICE_BYTES = 44 + (MAX_CHAT_VOICE_MS + 1000) * 32;

const TOO_LONG = "一次最多說 60 秒。";
const UNAVAILABLE = "現在聽不了，稍後再說一次，或直接打字。";

export async function handleChatVoice(input: {
  readonly env: Env;
  readonly ctx: WorkspaceContext;
  readonly traceId: TraceId;
  readonly stub: DurableObjectStub<WorkspaceDO>;
  readonly req: Request;
  readonly providers: () => Providers;
  readonly now: () => number;
}): Promise<Response> {
  const declared = Number.parseInt(input.req.headers.get("content-length") ?? "0", 10);
  if (declared > MAX_CHAT_VOICE_BYTES) throw ApiError.badRequest(TOO_LONG);
  let bytes: Uint8Array;
  try {
    bytes = new Uint8Array(await input.req.arrayBuffer());
  } catch {
    throw ApiError.badRequest("錄音上傳中斷");
  }
  if (bytes.byteLength > MAX_CHAT_VOICE_BYTES) throw ApiError.badRequest(TOO_LONG);
  // 本文收完才驗：上傳期間「登出所有裝置」可能已撤銷這個登入（#69）。
  await input.stub.assertSession(input.ctx);
  const wav = inspectWav(bytes);
  if (wav === null) throw ApiError.badRequest("音訊格式不正確（需要 WAV）");
  if (wav.durationMs > MAX_CHAT_VOICE_MS + 1000) throw ApiError.badRequest(TOO_LONG);
  if (isSilent(bytes)) return reply("");

  const stt = input.providers().stt;
  const brands = await input.stub.brandCandidates(input.ctx);
  const directory = input.env.DIRECTORY.get(input.env.DIRECTORY.idFromName(DIRECTORY_OBJECT_NAME));
  const audioMs = Math.ceil(wav.durationMs);
  const spent = await directory.spend({
    audioMs,
    tokens: 0,
    audioLimitMs: positiveInt(input.env.AUDIO_MINUTES_PER_DAY, DEFAULT_AUDIO_MINUTES_PER_DAY) * 60_000,
    tokenLimit: positiveInt(input.env.LLM_TOKENS_PER_DAY, DEFAULT_LLM_TOKENS_PER_DAY),
    nowMs: input.now(),
  });
  if (!spent.ok) throw ApiError.quota(spent.details);
  let listened = false;
  try {
    const result = await stt.transcribe({
      workspaceId: input.ctx.workspaceId,
      traceId: input.traceId,
      audio: Ephemeral.seal(bytes),
      index: 0,
      startMs: 0,
      endMs: audioMs,
      hints: brands.map((brand) => brand.displayName),
      cleanup: {
        track: (resource, externalId) => input.stub.trackPendingCleanup(input.ctx, resource, externalId),
        clear: (resource, externalId) => input.stub.clearPendingCleanup(input.ctx, resource, externalId),
      },
    });
    if (!result.ok) {
      if (result.failure === TranscriptionFailure.EMPTY_TRANSCRIPT) {
        listened = true;
        return reply("");
      }
      throw new ApiError("upstream_unavailable", UNAVAILABLE);
    }
    listened = true;
    return reply(result.text.use((text) => text).trim());
  } finally {
    // 沒聽成就不收分鐘數（同分段上傳失敗）。
    if (!listened) await directory.settle({ day: spent.day, audioMsDelta: -audioMs, tokensDelta: 0 });
  }
}

function reply(text: string): Response {
  const body = toJson(ChatVoiceResultSchema, create(ChatVoiceResultSchema, { text }));
  return new Response(JSON.stringify(body), { status: 200, headers: { "content-type": "application/json; charset=utf-8" } });
}
