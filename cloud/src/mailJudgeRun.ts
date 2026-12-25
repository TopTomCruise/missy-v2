/**
 * 票 #433：背景讀信呼叫模型判斷一封信（走白名單 ZDR 的 OpenKodo，先扣配額再結算）。
 * 沒設金鑰、額度用完或上游失敗都回 ok: false，不記錄、不標已讀，等下一次重試。
 */
import { DIRECTORY_OBJECT_NAME } from "./directory-do";
import { estimateTextTokens } from "./draftProtocol";
import { DEFAULT_AUDIO_MINUTES_PER_DAY, DEFAULT_LLM_TOKENS_PER_DAY, positiveInt, type Env } from "./env";
import { mailGmail } from "./gmailStore";
import type { WorkspaceId } from "./ids";
import { buildMailJudgeUserMessage, MAIL_JUDGE_MODEL_OPTIONS, MAIL_JUDGE_SYSTEM, type MailJudgeInput } from "./mailJudgement";
import { checkMailFromSender, runMailRead, type DoorbellHint, type MailJudgeOutcome } from "./mailSync";
import { enforceGmailExpiry } from "./mailStore";
import type { SqlExecutor } from "./migrations";
import { createOpenkodoLlmClient } from "./providers/openkodo";
import { whitelistedSpecs, ZdrEndpoint } from "./providers/zdr";

export function createMailJudge(env: Env, signal?: AbortSignal): (input: MailJudgeInput, nowMs: number) => Promise<MailJudgeOutcome> {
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
    const result = await llm.judgeMail(input);
    const used = result.usage?.totalTokens ?? null;
    if (used !== null) await directory.settle({ day: spent.day, audioMsDelta: 0, tokensDelta: used - reserved });
    if (!result.ok) return { ok: false, failure: "unavailable" };
    return { ok: true, value: result.value };
  };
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
      { sql, transaction, ...mailGmail(sql, workspaceId), judge: createMailJudge(env, mailBudget.signal), signal: mailBudget.signal },
      nowMs,
    );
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
  return checkMailFromSender(env, workspaceId, { sql, transaction, ...mailGmail(sql, workspaceId), judge: createMailJudge(env) }, hint, nowMs);
}
