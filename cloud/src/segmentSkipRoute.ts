import type { WorkspaceContext } from "./auth";
import { ApiError } from "./errors";
import type { WorkspaceDO } from "./workspace-do";

/** 票 #503：略過某一背景轉錄段落的公開路由；狀態轉換與清理都交給 WorkspaceDO。 */
export async function skipSegmentJson(
  c: { req: { param(name: string): string | undefined } },
  ctx: WorkspaceContext,
  stub: DurableObjectStub<WorkspaceDO>,
): Promise<string> {
  const recordingId = c.req.param("recordingId");
  if (recordingId === undefined || recordingId.length === 0) throw ApiError.badRequest("缺少 recording_id");
  const index = Number.parseInt(c.req.param("index") ?? "", 10);
  if (!Number.isInteger(index) || index < 0 || index > 48) throw ApiError.badRequest("segment index 超出範圍");
  return stub.skipTranscriptionSegment(ctx, recordingId, index);
}
