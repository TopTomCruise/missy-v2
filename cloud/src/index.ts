import { createApp } from "./app";
import type { Env } from "./env";
import type { ExecutionContext } from "@cloudflare/workers-types";

export { WorkspaceDO } from "./workspace-do";

const app = createApp();

/**
 * Worker 入口：只做 Hono 派工，不含業務邏輯；所有狀態都在 `WorkspaceDO`。
 * T1 沒有 queue／cron／外部 webhook，所以不需要其他 handler。
 */
export default {
  fetch(request: Request, env: Env, ctx: ExecutionContext): Response | Promise<Response> {
    return app.fetch(request, env, ctx);
  },
};
