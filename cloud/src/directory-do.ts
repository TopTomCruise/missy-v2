import { DurableObject } from "cloudflare:workers";

import type { Env } from "./env";
import { ApiError, type QuotaDetails } from "./errors";
import type { WorkspaceId } from "./ids";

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

/** 成功時回傳收據日桶；呼叫端結算時必須帶回同一個 day，不能重取當下日期。 */
export type QuotaResult = { readonly ok: true; readonly day: string } | { readonly ok: false; readonly details: QuotaDetails };

export interface QuotaSettle {
  /** 預留當時的日桶（`spend` 回傳的 receipt.day），退款／補扣都記回這一天。 */
  readonly day: string;
  /** 實際用量 − 預留量；可為負（退還多扣的分鐘）。 */
  readonly audioMsDelta: number;
  /** 實際 token − 預留 token；可為負；省略等於只結算音訊。 */
  readonly tokensDelta?: number;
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
      // 票 #487：FCM 權杖目前屬於哪個 workspace；換帳號／離線登出後同一個權杖只認最新登記的帳號。
      state.storage.sql.exec(
        `CREATE TABLE IF NOT EXISTS push_token_owner (
           token TEXT PRIMARY KEY,
           workspace_id TEXT NOT NULL,
           device_id TEXT NOT NULL,
           updated_at TEXT NOT NULL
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
      return { ok: true, day };
    });
  }

  /** 登記／輪替權杖擁有者：同一個權杖換到別的 workspace 時直接改綁，舊帳號之後就推不到。 */
  async claimPushToken(input: { readonly token: string; readonly workspaceId: WorkspaceId; readonly deviceId: string; readonly nowIso: string }): Promise<void> {
    this.ctx.storage.sql.exec(
      `INSERT INTO push_token_owner (token, workspace_id, device_id, updated_at) VALUES (?, ?, ?, ?)
       ON CONFLICT (token) DO UPDATE SET workspace_id = excluded.workspace_id, device_id = excluded.device_id, updated_at = excluded.updated_at`,
      input.token,
      input.workspaceId,
      input.deviceId,
      input.nowIso,
    );
  }

  async releasePushDevice(input: { readonly workspaceId: WorkspaceId; readonly deviceId: string }): Promise<void> {
    this.ctx.storage.sql.exec("DELETE FROM push_token_owner WHERE workspace_id = ? AND device_id = ?", input.workspaceId, input.deviceId);
  }

  /** 只清這個 workspace 目前仍持有的權杖；已改綁別的帳號的不動。 */
  async releasePushTokens(input: { readonly workspaceId: WorkspaceId; readonly tokens: readonly string[] }): Promise<void> {
    for (const token of input.tokens) {
      this.ctx.storage.sql.exec("DELETE FROM push_token_owner WHERE workspace_id = ? AND token = ?", input.workspaceId, token);
    }
  }

  async releaseWorkspacePushTokens(workspaceId: WorkspaceId): Promise<void> {
    this.ctx.storage.sql.exec("DELETE FROM push_token_owner WHERE workspace_id = ?", workspaceId);
  }

  /** 回傳這批權杖中目前真的屬於這個 workspace 的那些（其他帳號已接手的不推）。 */
  async ownedPushTokens(input: { readonly workspaceId: WorkspaceId; readonly tokens: readonly string[] }): Promise<string[]> {
    const owned: string[] = [];
    for (const token of input.tokens) {
      const row = this.ctx.storage.sql.exec("SELECT workspace_id FROM push_token_owner WHERE token = ?", token).toArray()[0] as
        | { readonly workspace_id: string }
        | undefined;
      if (row?.workspace_id === input.workspaceId) owned.push(token);
    }
    return owned;
  }

  /**
   * 以實際音訊長度結算：只調整音訊，不重新擋一次（轉寫已完成，不能事後丟掉）。
   * 下限夾在 0，避免偽造的負數洗掉別人的用量。
   *
   * 音訊配額是軟上限：外呼前只有客戶端宣告與位元組上界，真實長度要等 Soniox 回報，
   * 所以單次請求可能超過上限，超出量最多一個分段（10 分鐘）。T1 單人自用、成本由
   * 全域每日上限兜底，外呼前解析音訊長度屬過度設計；這裡只結算，不再事後擋。
   */
  async settle(input: QuotaSettle): Promise<void> {
    if (!/^\d{4}-\d{2}-\d{2}$/.test(input.day)) throw ApiError.badRequest("配額日格式不正確");
    const day = input.day;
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
        Math.max(0, usedTokens + Math.trunc(input.tokensDelta ?? 0)),
      );
    });
  }
}
