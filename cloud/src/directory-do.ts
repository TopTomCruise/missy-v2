import { DurableObject } from "cloudflare:workers";

import type { Env } from "./env";
import { ApiError, type QuotaDetails } from "./errors";

/**
 * 全域每日用量計數（不是每 workspace）。放在單一 DO 的理由：
 * 全域上限需要「讀—判斷—寫回」序列化，DO 的 SQLite 交易天生提供這件事；
 * 用 D1 要多一套遷移與交易語義，T1 只有一張計數表，不值得。
 * 這裡只放控制面的數字，沒有任何客戶內容，所以不違反「業務實體只落 WorkspaceDO」。
 */
export interface QuotaSpend {
  readonly audioMs: number;
  readonly tokens: number;
  readonly audioLimitMs: number;
  readonly tokenLimit: number;
  readonly nowMs: number;
}

export type QuotaResult = { readonly ok: true } | { readonly ok: false; readonly details: QuotaDetails };

export interface QuotaSettle {
  /** 實際用量 − 預留量；可為負（退還多扣的分鐘）。 */
  readonly audioMsDelta: number;
  readonly nowMs: number;
}

/** 固定名字：全域只有這一個 counter，不需要列舉或探索。 */
export const DIRECTORY_OBJECT_NAME = "directory";

interface QuotaRow {
  readonly audio_ms: number;
  readonly tokens: number;
}

export class DirectoryDO extends DurableObject<Env> {
  constructor(state: DurableObjectState, env: Env) {
    super(state, env);
    // 只有一張表；沒有 ALTER 需求，`IF NOT EXISTS` 就是它的版本化。
    state.blockConcurrencyWhile(async () => {
      state.storage.sql.exec(
        `CREATE TABLE IF NOT EXISTS quota_day (
           day TEXT PRIMARY KEY,
           audio_ms INTEGER NOT NULL,
           tokens INTEGER NOT NULL
         )`,
      );
    });
  }

  /** 扣當日全域配額；任何一項超過就整筆不扣，回傳現有 429 信封的 details。 */
  async spend(input: QuotaSpend): Promise<QuotaResult> {
    if (input.audioMs < 0 || input.tokens < 0) throw ApiError.badRequest("配額不可為負");
    const now = new Date(input.nowMs);
    const day = now.toISOString().slice(0, 10);
    const resetsAt = new Date(Date.UTC(now.getUTCFullYear(), now.getUTCMonth(), now.getUTCDate() + 1)).toISOString();
    return this.ctx.storage.transactionSync(() => {
      const row = this.ctx.storage.sql.exec("SELECT audio_ms, tokens FROM quota_day WHERE day = ?", day).toArray()[0] as
        | QuotaRow
        | undefined;
      const usedAudio = row?.audio_ms ?? 0;
      const usedTokens = row?.tokens ?? 0;
      if (usedAudio + input.audioMs > input.audioLimitMs) {
        return { ok: false, details: { kind: "audio_minutes", limit: input.audioLimitMs, used: usedAudio, resetsAt } };
      }
      if (usedTokens + input.tokens > input.tokenLimit) {
        return { ok: false, details: { kind: "llm_tokens", limit: input.tokenLimit, used: usedTokens, resetsAt } };
      }
      this.ctx.storage.sql.exec(
        `INSERT INTO quota_day (day, audio_ms, tokens) VALUES (?, ?, ?)
         ON CONFLICT (day) DO UPDATE SET audio_ms = excluded.audio_ms, tokens = excluded.tokens`,
        day,
        usedAudio + input.audioMs,
        usedTokens + input.tokens,
      );
      return { ok: true };
    });
  }

  /**
   * 以實際音訊長度結算：只調整音訊，不重新擋一次（轉寫已完成，不能事後丟掉）。
   * 下限夾在 0，避免偽造的負數洗掉別人的用量。
   */
  async settle(input: QuotaSettle): Promise<void> {
    const day = new Date(input.nowMs).toISOString().slice(0, 10);
    this.ctx.storage.transactionSync(() => {
      const row = this.ctx.storage.sql.exec("SELECT audio_ms, tokens FROM quota_day WHERE day = ?", day).toArray()[0] as
        | QuotaRow
        | undefined;
      const usedAudio = row?.audio_ms ?? 0;
      const usedTokens = row?.tokens ?? 0;
      this.ctx.storage.sql.exec(
        `INSERT INTO quota_day (day, audio_ms, tokens) VALUES (?, ?, ?)
         ON CONFLICT (day) DO UPDATE SET audio_ms = excluded.audio_ms, tokens = excluded.tokens`,
        day,
        Math.max(0, usedAudio + Math.trunc(input.audioMsDelta)),
        usedTokens,
      );
    });
  }
}
