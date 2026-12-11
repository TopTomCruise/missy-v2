import type { DirectoryDO } from "./directory-do";
import type { WorkspaceDO } from "./workspace-do";

/**
 * 綁定與設定的唯一來源。`ENV` 只用來區分本機模擬與（未來）正式環境；
 * T1 只允許 `local`，其他值一律不啟用 dev 端點（Google 登入不受此限）。
 */
export interface Bindings {
  readonly WORKSPACE: DurableObjectNamespace<WorkspaceDO>;
  /** 全域每日用量計數（音訊分鐘與 LLM token），跨 workspace 累計。 */
  readonly DIRECTORY: DurableObjectNamespace<DirectoryDO>;
  readonly ENV: string;
  /** Missy 自己的 session token（HMAC）密鑰；Google 驗簽後用它發 token。 */
  readonly DEV_TOKEN_SECRET: string;
  /** Google OAuth client ID；ID token 的 `aud` 必須等於它。 */
  readonly GOOGLE_OAUTH_CLIENT_ID?: string;
  /** Soniox STT（stt-async-v6）；只從 `.dev.vars` 讀，不進版控。 */
  readonly SONIOX_API_KEY?: string;
  /** opendesign（OpenAI 相容）；只從 `.dev.vars` 讀，且接受 Tom 已接受的風險。 */
  readonly OPENDESIGN_API_KEY?: string;
  /** 整個服務每日音訊分鐘上限（不是每 workspace）；留空用預設值。 */
  readonly AUDIO_MINUTES_PER_DAY?: string;
  /** 整個服務每日 LLM token 上限（不是每 workspace）；留空用預設值。 */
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
