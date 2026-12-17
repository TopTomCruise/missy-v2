import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { fromJson, toJson, type JsonValue } from "@bufbuild/protobuf";

import { MutationInProgressResponseSchema, RewriteLetterRequestSchema } from "../gen/ts/missy/v2/http_pb.js";

/**
 * 票 #164 退修：409「還在處理」與改寫請求是新的線路格式，先有 schema 才有端點
 * （contract/AGENTS.md §1）。這裡拿 `contract/vectors/mutation-in-progress.json`
 * 這一黃金本文逐位元重放；雲端（Vitest）與手機（JUnit）讀同一份檔案斷言。
 */
const here = dirname(fileURLToPath(import.meta.url));
const golden = JSON.parse(readFileSync(join(here, "..", "..", "vectors", "mutation-in-progress.json"), "utf8")) as {
  body: JsonValue;
  rewriteRequest: JsonValue;
};

test("409 還在處理的黃金本文照契約逐位元重放", () => {
  const body = fromJson(MutationInProgressResponseSchema, golden.body);
  assert.equal(body.error?.code, "mutation_in_progress");
  assert.equal(body.error?.retryAfterMs, 1_000);
  assert.deepEqual(toJson(MutationInProgressResponseSchema, body), golden.body);
});

test("改寫請求的 clientMutationId 在契約裡；舊版手機沒有它也是同一份定義", () => {
  const request = fromJson(RewriteLetterRequestSchema, golden.rewriteRequest);
  assert.equal(request.clientMutationId, "cm_vector_rewrite");
  assert.deepEqual(toJson(RewriteLetterRequestSchema, request), golden.rewriteRequest);
  // 舊版手機（不帶 client_mutation_id）：空字串＝照舊不搶記號，沒有新增必填欄位。
  const legacy = fromJson(RewriteLetterRequestSchema, { field: "body", ask: "more_formal" });
  assert.equal(legacy.clientMutationId, "");
  assert.equal(legacy.paragraphIndex, 0);
});
