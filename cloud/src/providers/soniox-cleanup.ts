import { upstreamFetch } from "./http";
import type { ZdrEndpoint } from "./zdr";

/**
 * Soniox 刪除 client：取回逐字稿後立刻刪轉寫與檔案，刪不掉時由 WorkspaceDO 的 alarm 接手重試。
 * 這個檔案刻意不碰 `Ephemeral`／逐字稿型別，讓 Durable Object 也能 import（DO 不得處理正文）。
 */
export type CleanupState = "deleted" | "failed" | "skipped";
export type CleanupResource = "transcription" | "file";

export interface CleanupOutcome {
  readonly state: CleanupState;
  /** 這個資源這次花了幾次 DELETE（每次 alarm 內自己重試）。 */
  readonly attempts: number;
  readonly status: number | null;
}

export interface SonioxCleanupClient {
  deleteTranscription(id: string): Promise<CleanupOutcome>;
  deleteFile(id: string): Promise<CleanupOutcome>;
}

export interface SonioxCleanupOptions {
  /** 來自 `.dev.vars`；只放進 Authorization 標頭。 */
  readonly apiKey: string;
  /** 測試注入固定回應的假伺服器。 */
  readonly fetch?: typeof fetch;
  readonly timeoutMs?: number;
  readonly retryDelayMs?: number;
  readonly attempts?: number;
}

function sleep(ms: number): Promise<void> {
  return ms <= 0 ? Promise.resolve() : new Promise((resolve) => setTimeout(resolve, ms));
}

export function createSonioxCleanupClient(endpoint: ZdrEndpoint, options: SonioxCleanupOptions): SonioxCleanupClient {
  if (endpoint.kind !== "stt") throw new Error("Soniox cleanup 只能用 kind=stt 的 ZDR endpoint 建構");
  if (options.apiKey.length === 0) throw new Error("Soniox client 缺少 SONIOX_API_KEY");
  const fetchImpl = options.fetch ?? fetch;
  const base = endpoint.endpoint.replace(/\/$/, "");
  const headers: Record<string, string> = { authorization: `Bearer ${options.apiKey}` };
  const timeoutMs = options.timeoutMs ?? 30_000;
  const retryDelayMs = options.retryDelayMs ?? 250;
  const attempts = Math.max(1, Math.min(3, options.attempts ?? 3));

  /** 404 視為已刪（重試前可能已成功）；逾時也照重試，因為 DELETE 沒有副作用。 */
  async function remove(path: string): Promise<CleanupOutcome> {
    let status: number | null = null;
    for (let attempt = 1; attempt <= attempts; attempt++) {
      const outcome = await upstreamFetch(
        fetchImpl,
        `${base}${path}`,
        { method: "DELETE", headers },
        { timeoutMs, attempts: 1, retryDelayMs: 0 },
      );
      if (outcome.ok) {
        status = outcome.response.status;
        if (outcome.response.ok || outcome.response.status === 404) {
          return { state: "deleted", attempts: attempt, status };
        }
      } else {
        status = null;
      }
      if (attempt < attempts) await sleep(retryDelayMs * attempt);
    }
    return { state: "failed", attempts, status };
  }

  return {
    deleteTranscription: (id) => remove(`/v1/transcriptions/${encodeURIComponent(id)}`),
    deleteFile: (id) => remove(`/v1/files/${encodeURIComponent(id)}`),
  };
}
