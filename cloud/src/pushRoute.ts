import { create, toJson } from "@bufbuild/protobuf";

import {
  RegisterPushDeviceRequestSchema,
  RegisterPushDeviceResponseSchema,
} from "../../contract/gen/ts/missy/v2/push_pb.js";
import type { WorkspaceContext } from "./auth";
import { parseMessage, readText } from "./body";
import { ApiError } from "./errors";
import { isValidPushToken } from "./pushStore";

interface PushStub {
  registerPushDevice(ctx: WorkspaceContext, token: string): Promise<void>;
  revokePushDevice(ctx: WorkspaceContext): Promise<void>;
}

/** PUT /v1/push/devices：登記或輪替這台裝置的 FCM 權杖；先驗本文再呼叫 DO（DO 會再驗世代）。 */
export async function registerPushDeviceRoute(
  c: { readonly req: { text(): Promise<string> } },
  stub: PushStub,
  ctx: WorkspaceContext,
): Promise<Response> {
  const request = parseMessage(RegisterPushDeviceRequestSchema, await readText(c.req), { strict: true });
  if (!isValidPushToken(request.token)) throw ApiError.badRequest("推播權杖格式不正確");
  await stub.registerPushDevice(ctx, request.token);
  const response = create(RegisterPushDeviceResponseSchema, {
    device: { workspaceId: ctx.workspaceId, deviceId: ctx.deviceId ?? "" },
  });
  return new Response(JSON.stringify(toJson(RegisterPushDeviceResponseSchema, response)), {
    status: 200,
    headers: { "content-type": "application/json; charset=utf-8" },
  });
}

/** DELETE /v1/push/devices：登出／換帳號時立刻註銷這個 workspace 在這台裝置的權杖。 */
export async function revokePushDeviceRoute(stub: PushStub, ctx: WorkspaceContext): Promise<Response> {
  await stub.revokePushDevice(ctx);
  return new Response(null, { status: 204 });
}
