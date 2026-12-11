import { createApp } from "./app";
import type { Env } from "./env";
import type { ExecutionContext } from "@cloudflare/workers-types";

export { WorkspaceDO } from "./workspace-do";
export { DirectoryDO } from "./directory-do";

const app = createApp();

/**
 * Worker 入口：只做 Hono 派工，不含業務邏輯；租戶狀態在 `WorkspaceDO`，
 * 全域每日用量在 `DirectoryDO`。T1 沒有 queue／cron／外部 webhook。
 */
export default {
  fetch(request: Request, env: Env, ctx: ExecutionContext): Response | Promise<Response> {
    return app.fetch(request, env, ctx);
  },
};
