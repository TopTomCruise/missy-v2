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
  /**
   * Web client 的 client secret：只用在「授權碼換 refresh token」與「refresh token 換 access token」。
   * 未設定就回 500（fail closed），不會退回任何較弱的流程。
   */
  readonly GOOGLE_OAUTH_CLIENT_SECRET?: string;
  /**
   * Gmail 憑證的加密金鑰（AES-GCM，HKDF 以 workspace id 加鹽）。
   * 未設定或太短就拒絕連接、讀取 Gmail（fail closed）；權杖不以明文落地。
   */
  readonly GMAIL_TOKEN_ENCRYPTION_KEY?: string;
  /**
   * 允許登入的 Google 信箱，逗號分隔（去空白、不分大小寫）。
   * 未設定或空白＝名單為空，所有 Google 登入一律 403（fail closed）。
   */
  readonly ALLOWED_GOOGLE_EMAILS?: string;
  /** Soniox STT（stt-async-v6）；只從 `.dev.vars` 讀，不進版控。 */
  readonly SONIOX_API_KEY?: string;
  /** DeepSeek 供應商：`commandcode`（預設）或 `openkodo`。設定錯會明確報錯，不會默默改用另一家。 */
  readonly LLM_PROVIDER?: string;
  /** OpenKodo（OpenAI 相容、deepseek-v4.1-flash-1214，0 天留存）；只從 `.dev.vars` 讀。 */
  readonly OPENKODO_API_KEY?: string;
  /** Command Code（OpenAI 相容、deepseek/deepseek-v4.1-flash，必帶 x-cmd-zdr: 1）；只從 `.dev.vars` 讀。 */
  readonly COMMANDCODE_API_KEY?: string;
  /** Firebase Cloud Messaging 服務帳號 JSON（只送無內容門鈴）；未設定就停用推播。 */
  readonly FCM_SERVICE_ACCOUNT_JSON?: string;
  /**
   * Gemini Decision 2 付費層金鑰（通話判斷直接聽音檔）；只從 `.dev.vars` 讀。
   * 未設定只讓通話判斷端點回「未設定」，其他功能照常。
   */
  readonly GEMINI_API_KEY?: string;
  /** 整個服務每日音訊分鐘上限（不是每 workspace）；留空用預設值。 */
  readonly AUDIO_MINUTES_PER_DAY?: string;
  /** 整個服務每日 LLM token 上限（不是每 workspace）；留空用預設值。 */
  readonly LLM_TOKENS_PER_DAY?: string;
}

declare global {
  // 讓 `cloudflare:test` / `cloudflare:workers` 的 `Cloudflare.Env` 與 Worker 綁定一致。
  namespace Cloudflare {
    interface Env extends Bindings {}
  }
}

export type Env = Bindings;

/**
 * Worker 必需在 `cloudflare.config.ts` 宣告的設定名稱：cf 只把宣告過的 binding 帶進 Worker，
 * 少宣告一個，本機與 staging 都會靜默拿不到值（`.dev.vars` 填了也一樣）。
 * 型別把清單與 `Bindings` 綁死：新增非 optional 的設定卻沒列進來，`MissingRequiredBindingNames`
 * 就不再是 `never`，下面那行會編不過。
 */
export const REQUIRED_BINDING_NAMES = [
  "ENV",
  "DEV_TOKEN_SECRET",
  "GOOGLE_OAUTH_CLIENT_ID",
  "GOOGLE_OAUTH_CLIENT_SECRET",
  "GMAIL_TOKEN_ENCRYPTION_KEY",
  "SONIOX_API_KEY",
  "LLM_PROVIDER",
  "OPENKODO_API_KEY",
  "COMMANDCODE_API_KEY",
  "FCM_SERVICE_ACCOUNT_JSON",
  "GEMINI_API_KEY",
  "WORKSPACE",
  "DIRECTORY",
] as const satisfies readonly (keyof Bindings)[];

type OptionalKeys<T> = { [K in keyof T]-?: undefined extends T[K] ? K : never }[keyof T];
type MissingRequiredBindingNames = Exclude<
  Exclude<keyof Bindings, OptionalKeys<Bindings>>,
  (typeof REQUIRED_BINDING_NAMES)[number]
>;
type MustBeNever<T extends never> = T;

/** 只是型別斷言：漏列必要設定時，這行就會因為 `MissingRequiredBindingNames` 不是 `never` 而噴錯。 */
export type RequiredBindingNamesCoverage = MustBeNever<MissingRequiredBindingNames>;

export const DEFAULT_AUDIO_MINUTES_PER_DAY = 240;
export const DEFAULT_LLM_TOKENS_PER_DAY = 400_000;

export function positiveInt(raw: string | undefined, fallback: number): number {
  if (raw === undefined) return fallback;
  const value = Number.parseInt(raw, 10);
  return Number.isFinite(value) && value > 0 ? value : fallback;
}
