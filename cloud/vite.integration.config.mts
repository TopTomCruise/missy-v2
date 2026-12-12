import { cloudflare } from "@cloudflare/vite-plugin";
import { defineConfig } from "vite";

/**
 * Android JVM 跨端整合測試用的本機 Worker：同一份 `cloudflare.config.ts` 設定
 * （Durable Objects、遷移都一樣），只把 entrypoint 換成假 STT／LLM 的
 * `test/local-worker.ts`，並固定跑 8797（8787 是本機開發用）。
 *
 * 用法（在 cloud/ 下）：`npx vite --config vite.integration.config.mts`
 */
export default defineConfig({
  plugins: [
    cloudflare({
      config: (loaded) => ({
        ...loaded,
        worker: { ...loaded.worker, entrypoint: "test/local-worker.ts" },
      }),
    }),
  ],
  server: { port: 8797, strictPort: true },
});
