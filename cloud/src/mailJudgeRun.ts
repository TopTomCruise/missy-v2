/**
 * 票 #433：背景讀信呼叫模型判斷一封信（走白名單 ZDR 的 OpenKodo，先扣配額再結算）。
 * 沒設金鑰、額度用完或上游失敗都回 ok: false，不記錄、不標已讀，等下一次重試。
 */
import { DIRECTORY_OBJECT_NAME } from "./directory-do";
import { estimateTextTokens } from "./draftProtocol";
import { DEFAULT_AUDIO_MINUTES_PER_DAY, DEFAULT_LLM_TOKENS_PER_DAY, positiveInt, type Env } from "./env";
import { mailGmail } from "./gmailStore";
import { mintTraceId, type WorkspaceId } from "./ids";
import { buildFollowUpUserMessage, buildMailJudgeUserMessage, FOLLOW_UP_JUDGE_SYSTEM, MAIL_JUDGE_MODEL_OPTIONS, MAIL_JUDGE_SYSTEM, materializeFollowUp, type FollowUpJudgeInput, type MailJudgeInput, type RawMailFollowUp } from "./mailJudgement";
import { taipeiDay } from "./chatLookups";
import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { isClosedStage } from "./dealExpectedClose";
import { applyMailFollowUp, followUpContextHashFor, followUpSourcesFor, loadFollowUp, loadFollowUpEvalState, markFollowUpEvaluated } from "./mailFollowUp";
import { checkMailFromSender, runMailRead, type DoorbellHint, type MailJudgeOutcome } from "./mailSync";
import { enforceGmailExpiry } from "./mailStore";
import type { SqlExecutor } from "./migrations";
import { createOpenkodoLlmClient } from "./providers/openkodo";
import { whitelistedSpecs, ZdrEndpoint } from "./providers/zdr";

export function createMailJudge(env: Env, workspaceId: WorkspaceId, signal?: AbortSignal): (input: MailJudgeInput, nowMs: number) => Promise<MailJudgeOutcome> {
  return async (input, nowMs) => {
    if (signal?.aborted) return { ok: false, failure: "unavailable" };
    const apiKey = env.OPENKODO_API_KEY ?? "";
    if (apiKey === "") return { ok: false, failure: "unavailable" };
    const spec = whitelistedSpecs().find((candidate) => candidate.kind === "llm");
    if (spec === undefined) return { ok: false, failure: "unavailable" };
    const llm = createOpenkodoLlmClient(ZdrEndpoint.approve(spec), {
      apiKey,
      ...MAIL_JUDGE_MODEL_OPTIONS,
    });
    const directory = env.DIRECTORY.get(env.DIRECTORY.idFromName(DIRECTORY_OBJECT_NAME));
    const reserved = estimateTextTokens(`${MAIL_JUDGE_SYSTEM}\n${buildMailJudgeUserMessage(input)}`);
    const spent = await directory.spend({
      audioMs: 0,
      tokens: reserved,
      audioLimitMs: positiveInt(env.AUDIO_MINUTES_PER_DAY, DEFAULT_AUDIO_MINUTES_PER_DAY) * 60_000,
      tokenLimit: positiveInt(env.LLM_TOKENS_PER_DAY, DEFAULT_LLM_TOKENS_PER_DAY),
      nowMs,
    });
    if (!spent.ok) return { ok: false, failure: "quota" };
    const result = await llm.judgeMail({ ...input, workspaceId, traceId: mintTraceId() });
    const used = result.usage?.totalTokens ?? null;
    if (used !== null) await directory.settle({ day: spent.day, audioMsDelta: 0, tokensDelta: used - reserved });
    if (!result.ok) return { ok: false, failure: "unavailable" };
    return { ok: true, value: result.value };
  };
}

export function createFollowUpJudge(env: Env, workspaceId: WorkspaceId, signal?: AbortSignal): (input: FollowUpJudgeInput, nowMs: number) => Promise<{ readonly ok: true; readonly value: RawMailFollowUp } | { readonly ok: false; readonly failure: "quota" | "unavailable" }> {
  return async (input, nowMs) => {
    if (signal?.aborted) return { ok: false, failure: "unavailable" };
    const apiKey = env.OPENKODO_API_KEY ?? "";
    if (apiKey === "") return { ok: false, failure: "unavailable" };
    const spec = whitelistedSpecs().find((candidate) => candidate.kind === "llm");
    if (spec === undefined) return { ok: false, failure: "unavailable" };
    const llm = createOpenkodoLlmClient(ZdrEndpoint.approve(spec), { apiKey, ...MAIL_JUDGE_MODEL_OPTIONS });
    const directory = env.DIRECTORY.get(env.DIRECTORY.idFromName(DIRECTORY_OBJECT_NAME));
    const reserved = estimateTextTokens(`${FOLLOW_UP_JUDGE_SYSTEM}\n${buildFollowUpUserMessage(input)}`);
    const spent = await directory.spend({
      audioMs: 0, tokens: reserved,
      audioLimitMs: positiveInt(env.AUDIO_MINUTES_PER_DAY, DEFAULT_AUDIO_MINUTES_PER_DAY) * 60_000,
      tokenLimit: positiveInt(env.LLM_TOKENS_PER_DAY, DEFAULT_LLM_TOKENS_PER_DAY),
      nowMs,
    });
    if (!spent.ok) return { ok: false, failure: "quota" };
    const result = await llm.judgeFollowUp({ ...input, workspaceId, traceId: mintTraceId() });
    const used = result.usage?.totalTokens ?? null;
    if (used !== null) await directory.settle({ day: spent.day, audioMsDelta: 0, tokensDelta: used - reserved });
    if (!result.ok) return { ok: false, failure: "unavailable" };
    return { ok: true, value: result.value };
  };
}

/** 原信／紀錄／待辦變了才在既有鬧鐘檢查時重判；失敗或上下文又變了都不覆蓋已確認提醒。 */
async function runFollowUpEvaluations(
  env: Env,
  sql: SqlExecutor,
  transaction: <T>(work: () => T) => T,
  judge: (input: FollowUpJudgeInput, nowMs: number) => Promise<{ readonly ok: true; readonly value: RawMailFollowUp } | { readonly ok: false; readonly failure: "quota" | "unavailable" }>,
  nowMs: number,
): Promise<void> {
  const candidates = new Map<string, string>();
  for (const row of sql.exec("SELECT brand_id, deal_id FROM mail_followup WHERE action != 'clear' AND deal_id != ''").toArray() as { brand_id?: unknown; deal_id?: unknown }[]) {
    if (typeof row.brand_id === "string" && typeof row.deal_id === "string" && row.deal_id !== "") candidates.set(row.deal_id, row.brand_id);
  }
  for (const row of sql.exec(
    `SELECT DISTINCT deal.deal_id AS deal_id, deal.brand_id AS brand_id, deal.stage AS stage
       FROM deal
       JOIN mail_record ON mail_record.deal_id = deal.deal_id AND mail_record.brand_id = deal.brand_id
       JOIN mail_replied_sender ON mail_replied_sender.email = LOWER(TRIM(mail_record.sender_email))
        AND mail_record.received_ms >= mail_replied_sender.first_reply_ms`,
  ).toArray() as { deal_id?: unknown; brand_id?: unknown; stage?: unknown }[]) {
    if (typeof row.deal_id !== "string" || typeof row.brand_id !== "string" || row.deal_id === "") continue;
    if (isClosedStage(Number(row.stage) as DealStage)) continue;
    if (!candidates.has(row.deal_id)) candidates.set(row.deal_id, row.brand_id);
  }
  const today = taipeiDay.format(nowMs);
  for (const [dealId, brandId] of candidates) {
    const current = loadFollowUp(sql, dealId);
    const evaluatedHash = loadFollowUpEvalState(sql, dealId)?.contextHash ?? current?.contextHash ?? "";
    const hash = followUpContextHashFor(sql, brandId, dealId);
    if (hash === evaluatedHash) continue;
    const result = await judge({ today, brandId, dealId, sources: followUpSourcesFor(sql, brandId, dealId) }, nowMs);
    if (!result.ok) continue;
    transaction(() => {
      if (followUpContextHashFor(sql, brandId, dealId) !== hash) return;
      const followUp = materializeFollowUp(result.value);
      if (followUp === null) {
        markFollowUpEvaluated(sql, brandId, dealId, nowMs);
        return;
      }
      applyMailFollowUp(sql, { brandId, dealId, threadId: "", messageId: "", receivedMs: nowMs, followUp, nowMs });
    });
  }
}

/** DO alarm 呼叫：設 45 秒上限，太慢或失敗也不擋早報整理。 */
export async function runBudgetedMailRead(
  env: Env,
  workspaceId: WorkspaceId,
  sql: SqlExecutor,
  transaction: <T>(work: () => T) => T,
): Promise<void> {
  const nowMs = Date.now();
  transaction(() => enforceGmailExpiry(sql, workspaceId, nowMs));
  const mailBudget = new AbortController();
  const mailTimer = setTimeout(() => mailBudget.abort(), 45_000);
  try {
    await runMailRead(
      env,
      workspaceId,
      { sql, transaction, ...mailGmail(sql, workspaceId), judge: createMailJudge(env, workspaceId, mailBudget.signal), signal: mailBudget.signal },
      nowMs,
    );
    await runFollowUpEvaluations(env, sql, transaction, createFollowUpJudge(env, workspaceId, mailBudget.signal), nowMs);
  } finally {
    clearTimeout(mailTimer);
  }
}

/** 給門鈴（#453）的入口包裝。 */
export function runDoorbellMailCheck(
  env: Env,
  workspaceId: WorkspaceId,
  sql: SqlExecutor,
  transaction: <T>(work: () => T) => T,
  hint: DoorbellHint,
  nowMs: number,
): Promise<{ readonly checked: boolean; readonly read: number }> {
  return checkMailFromSender(env, workspaceId, { sql, transaction, ...mailGmail(sql, workspaceId), judge: createMailJudge(env, workspaceId) }, hint, nowMs);
}
