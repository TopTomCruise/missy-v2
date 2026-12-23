// 請求本文只在這裡讀與解析（票 #405）。
//
// 解析器的例外訊息帶著本文內容（V8 的 SyntaxError 帶片段，protobuf-es 帶整個值），
// 而 workerd 會把 Durable Object 丟出的例外連訊息印出來。所以兩件事：
// 解析失敗一律換成固定文字的 400；要送進 DO 的本文先在 Worker 驗過（`CheckedBody`）。
import { fromJson, type DescMessage, type JsonValue, type MessageShape } from "@bufbuild/protobuf";

import { ApiError } from "./errors";

const NOT_JSON = "請求本文不是合法 JSON";
const NOT_CONTRACT = "請求內容不符合契約";

declare const checkedFor: unique symbol;

/** 已經用 `Desc` 解開過一次的請求本文；DO 只收這個，不會在裡面解析失敗。 */
export type CheckedBody<Desc extends DescMessage> = string & { readonly [checkedFor]: Desc };

export interface BodyRules {
  /** 兩種失敗都回這一句；不給就分開說「不是合法 JSON」與「不符合契約」。 */
  readonly message?: string;
  /** 多了契約沒有的欄位就拒絕；預設放行（新版手機對舊版雲端）。 */
  readonly strict?: boolean;
}

export function parseJson(raw: string, message: string = NOT_JSON): JsonValue {
  try {
    return JSON.parse(raw) as JsonValue;
  } catch {
    throw ApiError.badRequest(message);
  }
}

export function parseMessage<Desc extends DescMessage>(schema: Desc, raw: string, rules: BodyRules = {}): MessageShape<Desc> {
  return decodeJson(schema, parseJson(raw, rules.message), rules);
}

export function decodeJson<Desc extends DescMessage>(schema: Desc, json: JsonValue, rules: BodyRules = {}): MessageShape<Desc> {
  try {
    return fromJson(schema, json, { ignoreUnknownFields: rules.strict !== true });
  } catch {
    throw ApiError.badRequest(rules.message ?? NOT_CONTRACT);
  }
}

/** 讀本文的唯一入口。 */
export function readText(request: { text(): Promise<string> }): Promise<string> {
  return request.text();
}

/** 本文要是一個 JSON 物件（沒有契約訊息的登入端點）。 */
export function parseObject(raw: string): Record<string, unknown> {
  const json = parseJson(raw);
  if (typeof json !== "object" || json === null || Array.isArray(json)) throw ApiError.badRequest(NOT_CONTRACT);
  return json;
}

/** 原封不動要送進 DO 的本文：先解一次，解得開才放行。 */
export function checkBody<Desc extends DescMessage>(schema: Desc, raw: string): CheckedBody<Desc> {
  if (raw.trim().length === 0) throw ApiError.badRequest("請求本文是空的");
  parseMessage(schema, raw);
  return raw as CheckedBody<Desc>;
}

export function openBody<Desc extends DescMessage>(schema: Desc, raw: CheckedBody<Desc>): MessageShape<Desc> {
  return parseMessage(schema, raw);
}
