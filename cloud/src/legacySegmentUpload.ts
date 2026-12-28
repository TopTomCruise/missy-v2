import { TranscriptionFailure, SegmentState } from "../../contract/gen/ts/missy/v2/transcription_pb.js";
import type { WorkspaceContext } from "./auth";
import { Ephemeral } from "./ephemeral";
import type { TraceId } from "./ids";
import type { CleanupLedger, SpeakerSegment } from "./providers/stt";
import type { Providers } from "./providers/index";
import type { WorkspaceDO } from "./workspace-do";

function segmentsJson(segments: readonly SpeakerSegment[]): unknown[] {
  return segments.map((segment) => ({
    speakerLabel: segment.speakerLabel,
    startMs: String(segment.startMs),
    endMs: String(segment.endMs),
    text: segment.text,
  }));
}

function failureName(failure: TranscriptionFailure): string {
  return failure === TranscriptionFailure.AUDIO_UNREADABLE
    ? "TRANSCRIPTION_FAILURE_AUDIO_UNREADABLE"
    : "TRANSCRIPTION_FAILURE_UPSTREAM_UNAVAILABLE";
}

/**
 * 舊版同步分段上傳（票 #486 相容期）：沒有 x-recording-started-at 的舊 APK 照舊 200 等同步逐字稿，
 * 不建非同步工作、不寫暫存；新手機帶標頭才走 202 非同步流程。
 */
export async function legacySegmentUpload(input: {
  readonly ctx: WorkspaceContext;
  readonly stub: DurableObjectStub<WorkspaceDO>;
  readonly providers: Providers;
  readonly traceId: TraceId;
  readonly recordingId: string;
  readonly index: number;
  readonly startMs: number;
  readonly endMs: number;
  readonly digest: string;
  readonly hints: readonly string[];
  readonly bytes: Uint8Array;
  readonly reservedDay: string;
  readonly reservedMs: number;
  readonly nowMs: number;
  readonly settleAudioQuota: (day: string, reservedMs: number, actualMs: number | null) => Promise<void>;
}): Promise<{ readonly status: number; readonly body: unknown }> {
  const cleanup: CleanupLedger = {
    track: (resource, externalId) => input.stub.trackPendingCleanup(input.ctx, resource, externalId),
    clear: (resource, externalId) => input.stub.clearPendingCleanup(input.ctx, resource, externalId),
  };
  const result = await input.providers.stt.transcribe({
    workspaceId: input.ctx.workspaceId,
    traceId: input.traceId,
    audio: Ephemeral.seal(input.bytes),
    index: input.index,
    startMs: input.startMs,
    endMs: input.endMs,
    hints: input.hints,
    cleanup,
  });
  await input.settleAudioQuota(input.reservedDay, input.reservedMs, result.audioMs);
  if (!result.ok) {
    const segment = JSON.parse(
      await input.stub.ingestLegacySegment(input.ctx, {
        recordingId: input.recordingId,
        index: input.index,
        startMs: input.startMs,
        endMs: input.endMs,
        localDigest: input.digest,
        state: SegmentState.FAILED,
        failure: result.failure,
        transcribedAt: null,
      }),
    ) as Record<string, unknown>;
    if (segment["state"] === "SEGMENT_STATE_TRANSCRIBED") {
      segment["state"] = "SEGMENT_STATE_FAILED";
      segment["failure"] = failureName(result.failure);
    }
    return { status: 200, body: { segment, text: null, segments: [] } };
  }
  const segment = await input.stub.ingestLegacySegment(input.ctx, {
    recordingId: input.recordingId,
    index: input.index,
    startMs: input.startMs,
    endMs: input.endMs,
    localDigest: input.digest,
    state: SegmentState.TRANSCRIBED,
    failure: null,
    transcribedAt: new Date(input.nowMs).toISOString(),
  });
  return {
    status: 200,
    body: {
      segment: JSON.parse(segment),
      text: result.text.use((value) => value),
      segments: result.segments.use((items) => segmentsJson(items)),
    },
  };
}
