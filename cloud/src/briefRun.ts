/**
 * 票 #431：鬧鐘到點時整理一次「今天先追」。WorkspaceDO 的 alarm 最後呼叫；
 * 任何失敗都只記代碼，不往外丟，免得拖累同一個鬧鐘的其他工作。
 */
import { buildBriefUserMessage, candidateBlock, type BriefCandidate } from "./briefPlan";
import { readProfile } from "./userProfile";
import { DIRECTORY_OBJECT_NAME } from "./directory-do";
import { estimateTextTokens } from "./draftProtocol";
import { DEFAULT_AUDIO_MINUTES_PER_DAY, DEFAULT_LLM_TOKENS_PER_DAY, positiveInt, type Env } from "./env";
import { mintTraceId, type WorkspaceId } from "./ids";
import { logMorningBrief, type MorningBriefEvent } from "./log";
import type { SqlExecutor } from "./migrations";
import { claimBriefRun, collectCandidates, storeBrief } from "./morningBrief";
import { createOpenkodoLlmClient } from "./providers/openkodo";
import { whitelistedSpecs, ZdrEndpoint } from "./providers/zdr";

export interface BriefStore {
  readonly sql: SqlExecutor;
  readonly transaction: <T>(work: () => T) => T;
}

export async function runMorningBrief(env: Env, workspaceId: WorkspaceId, store: BriefStore, nowMs: number): Promise<void> {
  const { sql, transaction } = store;
  const log = (outcome: MorningBriefEvent["outcome"], tokens: number | null = null): void =>
    logMorningBrief({ evt: "morning_brief", workspaceId, outcome, tokens });
  try {
    const today = transaction(() => claimBriefRun(sql, nowMs));
    if (today === null) return;
    const candidates = collectCandidates(sql, nowMs, workspaceId);
    if (candidates.length === 0) {
      transaction(() => storeBrief(sql, [], [], nowMs));
      log("no_candidates");
      return;
    }

    const spec = whitelistedSpecs().find((candidate) => candidate.kind === "llm");
    if (spec === undefined) throw new Error("ZDR 白名單缺少 llm endpoint");
    const llm = createOpenkodoLlmClient(ZdrEndpoint.approve(spec), { apiKey: env.OPENKODO_API_KEY ?? "" });
    const directory = env.DIRECTORY.get(env.DIRECTORY.idFromName(DIRECTORY_OBJECT_NAME));
    const profile = readProfile(sql);
    const reserved = estimateTextTokens(buildBriefUserMessage(today, candidates, profile));
    const spent = await directory.spend({
      audioMs: 0,
      tokens: reserved,
      audioLimitMs: positiveInt(env.AUDIO_MINUTES_PER_DAY, DEFAULT_AUDIO_MINUTES_PER_DAY) * 60_000,
      tokenLimit: positiveInt(env.LLM_TOKENS_PER_DAY, DEFAULT_LLM_TOKENS_PER_DAY),
      nowMs,
    });
    if (!spent.ok) {
      log("quota");
      return;
    }
    const result = await llm.morningBrief({ today, candidates, profile, workspaceId, traceId: mintTraceId() });
    const used = result.usage?.totalTokens ?? null;
    if (used !== null) await directory.settle({ day: spent.day, audioMsDelta: 0, tokensDelta: used - reserved });
    if (!result.ok) {
      log("model_failed", used);
      return;
    }
    // 模型在跑的時候資料可能變了（包括刪掉私人通話）：事實不一樣的商機整個不收。
    transaction(() => {
      const before = new Map<string, string>(candidates.map((candidate) => [candidate.dealId, candidateBlock(candidate)]));
      const unchanged: BriefCandidate[] = collectCandidates(sql, nowMs, workspaceId).filter(
        (candidate) => before.get(candidate.dealId) === candidateBlock(candidate),
      );
      storeBrief(sql, result.value, unchanged, nowMs);
    });
    log("stored", used);
  } catch {
    log("error");
  }
}
