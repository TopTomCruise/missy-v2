import { create, toJson } from "@bufbuild/protobuf";

import {
  RegisterPushDeviceRequestSchema,
  RegisterPushDeviceResponseSchema,
  RevokePushDeviceRequestSchema,
} from "../../contract/gen/ts/missy/v2/push_pb.js";
import { bearerToken, contextFrom, type WorkspaceContext, verifyExpiredSessionToken } from "./auth";
import { parseMessage, readText } from "./body";
import { ApiError } from "./errors";
import type { WorkspaceId } from "./ids";
import { hashPushSecret, isValidPushToken, parsePushRevokeToken } from "./pushStore";

interface PushStub {
  registerPushDevice(ctx: WorkspaceContext, token: string, sessionTokenHash: string): Promise<string>;
  revokePushDevice(ctx: WorkspaceContext, sessionTokenHash: string): Promise<void>;
  revokePushDeviceByCredential(revokeToken: string): Promise<boolean>;
}

function sessionTokenHashOf(authorization: string | undefined): Promise<string> {
  const token = bearerToken(authorization ?? null);
  if (token === null) throw ApiError.unauthorized("缺少 Bearer session token");
  return hashPushSecret(token);
}

/** PUT /v1/push/devices：登記或輪替這台裝置的 FCM 權杖，回傳本次登記的撤銷憑證。 */
export async function registerPushDeviceRoute(
  c: { readonly req: { text(): Promise<string> } },
  stub: PushStub,
  ctx: WorkspaceContext,
  authorization: string | undefined,
): Promise<Response> {
  const request = parseMessage(RegisterPushDeviceRequestSchema, await readText(c.req), { strict: true });
  if (!isValidPushToken(request.token)) throw ApiError.badRequest("推播權杖格式不正確");
  const revokeToken = await stub.registerPushDevice(ctx, request.token, await sessionTokenHashOf(authorization));
  const response = create(RegisterPushDeviceResponseSchema, {
    device: { workspaceId: ctx.workspaceId, deviceId: ctx.deviceId ?? "" },
    revokeToken,
  });
  return new Response(JSON.stringify(toJson(RegisterPushDeviceResponseSchema, response)), {
    status: 200,
    headers: { "content-type": "application/json; charset=utf-8" },
  });
}

/** DELETE /v1/push/devices：登出／換帳號時註銷簽發這個 session token 的那次登記。 */
export async function revokePushDeviceRoute(stub: PushStub, ctx: WorkspaceContext, authorization: string | undefined): Promise<Response> {
  await stub.revokePushDevice(ctx, await sessionTokenHashOf(authorization));
  return new Response(null, { status: 204 });
}

/** POST /v1/push/devices/revoke：用登記時拿到的能力憑證撤銷，不需要 session（過期登入也能註銷）。 */
export async function revokePushDeviceByCredentialRoute(
  c: { readonly req: { text(): Promise<string> } },
  stubFor: (workspaceId: WorkspaceId) => Promise<PushStub> | PushStub,
): Promise<Response> {
  const request = parseMessage(RevokePushDeviceRequestSchema, await readText(c.req), { strict: true });
  const parsed = parsePushRevokeToken(request.revokeToken);
  if (parsed !== null) await (await stubFor(parsed.workspaceId)).revokePushDeviceByCredential(request.revokeToken);
  return new Response(null, { status: 204 });
}

/** 過期 session 打 DELETE /v1/push/devices：仍回 401，但先替這台舊裝置撤銷它自己的推播登記。 */
export async function revokeExpiredPushSession(input: {
  readonly secret: string;
  readonly authorization: string | undefined;
  readonly nowSeconds: number;
  readonly stubFor: (workspaceId: WorkspaceId) => PushStub;
}): Promise<void> {
  const token = bearerToken(input.authorization ?? null);
  if (token === null) return;
  const expired = await verifyExpiredSessionToken(input.secret, token, input.nowSeconds).catch(() => null);
  if (expired === null || expired.deviceId === null) return;
  const ctx = contextFrom(expired);
  await input.stubFor(expired.workspaceId).revokePushDevice(ctx, await hashPushSecret(token)).catch(() => undefined);
}
