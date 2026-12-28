import type { WorkspaceContext } from "./auth";
import type { TraceId } from "./ids";
import type { Providers } from "./providers/index";
import type { CleanupLedger, SttSubmitResult } from "./providers/stt";
import type { WorkspaceDO } from "./workspace-do";

/**
 * 票 #503：上游 submit 回來後的收尾。提交途中若佔位已被略過／逾時清掉，
 * 剛建好的上游資源要立刻丟掉、該筆預留恰好退回一次，不能留成一筆沒人結算的額度。
 */
export async function finishSegmentSubmission(input: {
  readonly stub: DurableObjectStub<WorkspaceDO>;
  readonly ctx: WorkspaceContext;
  readonly providers: Providers;
  readonly traceId: TraceId;
  readonly recordingId: string;
  readonly index: number;
  readonly startMs: number;
  readonly endMs: number;
  readonly submitted: SttSubmitResult;
  readonly reservedDay: string;
  readonly reservedMs: number;
  readonly cleanup: CleanupLedger;
  readonly settleAudioQuota: (day: string, reservedMs: number, actualMs: number | null) => Promise<void>;
}): Promise<{ readonly status: number; readonly body: unknown }> {
  if (!input.submitted.ok) {
    const result = await input.stub.completeSegmentSubmission(input.ctx, {
      recordingId: input.recordingId,
      index: input.index,
      outcome: { ok: false, failure: input.submitted.failure },
    });
    await input.settleAudioQuota(input.reservedDay, input.reservedMs, 0);
    return { status: 202, body: { segment: JSON.parse(result.json), text: "", segments: [] } };
  }
  const result = await input.stub.completeSegmentSubmission(input.ctx, {
    recordingId: input.recordingId,
    index: input.index,
    outcome: {
      ok: true,
      transcriptionId: input.submitted.transcriptionId,
      fileId: input.submitted.fileId,
      quotaDay: input.reservedDay,
      reservedMs: input.reservedMs,
    },
  });
  if (!result.accepted) {
    await input.providers.stt.discard({
      workspaceId: input.ctx.workspaceId,
      traceId: input.traceId,
      transcriptionId: input.submitted.transcriptionId,
      fileId: input.submitted.fileId,
      index: input.index,
      startMs: input.startMs,
      endMs: input.endMs,
      cleanup: input.cleanup,
    });
    await input.settleAudioQuota(input.reservedDay, input.reservedMs, 0);
  }
  return { status: 202, body: { segment: JSON.parse(result.json), text: "", segments: [] } };
}
