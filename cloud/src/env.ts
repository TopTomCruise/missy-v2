import type { WorkspaceDO } from "./workspace-do";

/**
 * 綁定與設定的唯一來源。`ENV` 只用來區分本機模擬與（未來）正式環境；
 * T1 只允許 `local`，其他值一律不啟用 dev 端點。
 */
export interface Bindings {
  readonly WORKSPACE: DurableObjectNamespace<WorkspaceDO>;
  readonly ENV: string;
  readonly DEV_TOKEN_SECRET: string;
  /** 每 Workspace 每日音訊分鐘上限；留空用預設值。 */
  readonly AUDIO_MINUTES_PER_DAY?: string;
  /** 每 Workspace 每日 LLM token 上限；留空用預設值。 */
  readonly LLM_TOKENS_PER_DAY?: string;
}

declare global {
  // 讓 `cloudflare:test` / `cloudflare:workers` 的 `Cloudflare.Env` 與 wrangler 綁定一致。
  namespace Cloudflare {
    interface Env extends Bindings {}
  }
}

export type Env = Bindings;

export const DEFAULT_AUDIO_MINUTES_PER_DAY = 240;
export const DEFAULT_LLM_TOKENS_PER_DAY = 400_000;

export function positiveInt(raw: string | undefined, fallback: number): number {
  if (raw === undefined) return fallback;
  const value = Number.parseInt(raw, 10);
  return Number.isFinite(value) && value > 0 ? value : fallback;
}
