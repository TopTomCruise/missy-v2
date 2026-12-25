/**
 * 票 #435：POST /v1/meeting-prep 的路由處理器。
 * 放在獨立檔案讓 app.ts 維持在行數預算內。
 * - 只接受 MeetingPrepRequest 的已知欄位（strict: true）：地點、參加者、備註帶進來直接 400。
 * - 讀完本文才重驗 session（#69）。
 * - 絕不寫入資料庫；模型失敗或超時就退回確定性事實（lastTalked.estimated = false，不亂配對）。
 */
import { create, toJson } from "@bufbuild/protobuf";
import {
  MeetingPrepRequestSchema,
  MeetingPrepResponseSchema,
  type MeetingPrepRequest,
} from "../../contract/gen/ts/missy/v2/meeting_prep_pb.js";
import type { WorkspaceContext } from "./auth";
import { parseJson, parseMessage, readText } from "./body";
import { DIRECTORY_OBJECT_NAME } from "./directory-do";
import { estimateTextTokens } from "./draftProtocol";
import { DEFAULT_AUDIO_MINUTES_PER_DAY, DEFAULT_LLM_TOKENS_PER_DAY, positiveInt, type Env } from "./env";
import { ApiError } from "./errors";
import {
  MAX_MEETING_PREP_TITLE_CHARS,
  buildMeetingPrepUserMessage,
  materializeMeetingPrep,
  type MeetingPrepContext,
  type RawMeetingPrepOutput,
} from "./meetingPrepPlan";
import type { Providers } from "./providers/index";
import type { WorkspaceDO } from "./workspace-do";

export interface MeetingPrepRouteDeps {
  readonly providers?: Providers;
  readonly providersFor: (env: Env) => Providers;
  readonly now: () => number;
}

export async function handleMeetingPrep(input: {
  readonly env: Env;
  readonly ctx: WorkspaceContext;
  readonly stub: DurableObjectStub<WorkspaceDO>;
  readonly req: Request;
  readonly deps: MeetingPrepRouteDeps;
}): Promise<Response> {
  let rawBody: string;
  try {
    rawBody = await readText(input.req);
  } catch {
    throw ApiError.badRequest("會前準備請求讀取中斷");
  }
  await input.stub.assertSession(input.ctx);

  let request: MeetingPrepRequest;
  try {
    request = parseMessage(MeetingPrepRequestSchema, rawBody, { strict: true });
  } catch {
    throw ApiError.badRequest("會前準備請求格式不正確");
  }
  const title = request.title.trim();
  if (title.length === 0 || [...title].length > MAX_MEETING_PREP_TITLE_CHARS) {
    throw ApiError.badRequest("行程標題必須是 1–200 字");
  }
  const confirmedDealId = request.confirmedDealId.trim();
  const today = request.today.trim();
  if (today !== "" && !/^\d{4}-\d{2}-\d{2}$/.test(today)) {
    throw ApiError.badRequest("today 格式必須是 YYYY-MM-DD");
  }

  const nowMs = input.deps.now();
  const rawContext = await input.stub.meetingPrepContext(input.ctx, { title, confirmedDealId, today }, nowMs);
  const context = parseJson(rawContext, "會前準備資料解析失敗") as MeetingPrepContext;

  // 若已經沒有候選（未確認又無商機，或已確認但既沒紀錄也沒問項），不浪費模型配額。
  const needsModel =
    (context.confirmedDeal === null && context.openDeals.length > 0) ||
    (context.confirmedDeal !== null && (context.records.length > 0 || context.questions.length > 1));

  let output: RawMeetingPrepOutput | null = null;
  if (needsModel) {
    const providers = input.deps.providers ?? input.deps.providersFor(input.env);
    const llm = providers.llm;
    if (llm.meetingPrep !== undefined) {
      const directory = input.env.DIRECTORY.get(input.env.DIRECTORY.idFromName(DIRECTORY_OBJECT_NAME));
      const reserved = estimateTextTokens(buildMeetingPrepUserMessage(context));
      const spent = await directory.spend({
        audioMs: 0,
        tokens: reserved,
        audioLimitMs: positiveInt(input.env.AUDIO_MINUTES_PER_DAY, DEFAULT_AUDIO_MINUTES_PER_DAY) * 60_000,
        tokenLimit: positiveInt(input.env.LLM_TOKENS_PER_DAY, DEFAULT_LLM_TOKENS_PER_DAY),
        nowMs,
      });
      if (!spent.ok) throw new ApiError("quota_exceeded", "今天的整理次數用完了", { status: 429 });
      let used: number | null = null;
      try {
        const result = await llm.meetingPrep(context);
        used = result.usage?.totalTokens ?? null;
        if (result.ok) output = result.value;
      } finally {
        if (used !== null) {
          await directory.settle({ day: spent.day, audioMsDelta: 0, tokensDelta: used - reserved });
        } else {
          await directory.settle({ day: spent.day, audioMsDelta: 0, tokensDelta: -reserved });
        }
      }
    }
  }

  const materialized = materializeMeetingPrep(context, output);
  const proto = create(MeetingPrepResponseSchema, {
    occurrenceKey: request.occurrenceKey,
    dealId: materialized.dealId,
    brandId: materialized.brandId,
    brandName: materialized.brandName,
    dealName: materialized.dealName,
    suggestedDeals: materialized.suggestedDeals.map((deal) => ({
      dealId: deal.dealId,
      brandId: deal.brandId,
      brandName: deal.brandName,
      dealName: deal.dealName,
      reason: deal.reason,
    })),
    ...(materialized.lastTalked === null
      ? {}
      : {
          lastTalked: {
            text: materialized.lastTalked.text,
            estimated: materialized.lastTalked.estimated,
            date: materialized.lastTalked.date,
            draftId: materialized.lastTalked.draftId,
          },
        }),
    questions: materialized.questions.map((q) => ({
      id: q.id,
      kind: q.kind,
      category: q.category,
      text: q.text,
      reason: q.reason,
      sourceLabel: q.sourceLabel,
      draftId: q.draftId,
    })),
    hasHistory: materialized.hasHistory,
  });
  return new Response(JSON.stringify(toJson(MeetingPrepResponseSchema, proto)), {
    status: 200,
    headers: { "content-type": "application/json; charset=utf-8" },
  });
}
