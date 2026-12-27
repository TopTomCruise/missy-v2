import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { afterEach, describe, expect, it, vi } from "vitest";

import { Ephemeral } from "../src/ephemeral";
import { TraceId, WorkspaceId } from "../src/ids";
import {
  CALL_JUDGEMENT_DEFAULT_ATTEMPTS,
  CALL_JUDGEMENT_RETRY_DELAY_MS,
  CALL_JUDGEMENT_TIMEOUT_MS,
  createGeminiCallJudgementClient,
} from "../src/providers/callJudgement";
import { whitelistedSpecs, ZdrEndpoint } from "../src/providers/zdr";

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..", "..");

function androidCallJudgementDeadlineMs(): number {
  const source = readFileSync(
    resolve(ROOT, "android/app/src/main/kotlin/com/toptomcruise/missy/v2/data/net/ApiClient.kt"),
    "utf8",
  );
  const match = /const val JUDGEMENT_DEADLINE_MS = ([0-9_]+)L/.exec(source);
  if (match?.[1] === undefined) throw new Error("ApiClient.kt 缺少 JUDGEMENT_DEADLINE_MS");
  return Number(match[1].replaceAll("_", ""));
}

function judgementEndpoint(): ZdrEndpoint {
  const spec = whitelistedSpecs().find((candidate) => candidate.kind === "call_judgement");
  if (spec === undefined) throw new Error("ZDR 白名單缺少通話判斷");
  return ZdrEndpoint.approve(spec);
}

afterEach(() => {
  vi.useRealTimers();
});

describe("通話判斷跨端總期限（票 #483 退修）", () => {
  it("手機期限涵蓋雲端所有嘗試、重試等待與傳輸，第一次逾時第二次成功仍收得到略過", async () => {
    const mobileDeadlineMs = androidCallJudgementDeadlineMs();
    const cloudWorstCaseMs =
      CALL_JUDGEMENT_TIMEOUT_MS * CALL_JUDGEMENT_DEFAULT_ATTEMPTS +
      CALL_JUDGEMENT_RETRY_DELAY_MS * ((CALL_JUDGEMENT_DEFAULT_ATTEMPTS * (CALL_JUDGEMENT_DEFAULT_ATTEMPTS - 1)) / 2);
    expect(mobileDeadlineMs, "手機期限要涵蓋雲端重試最壞情況，並留傳輸時間").toBeGreaterThanOrEqual(
      cloudWorstCaseMs + 10_000,
    );

    let calls = 0;
    const fetchImpl: typeof fetch = async (_input, init) => {
      calls += 1;
      if (calls === 1) {
        return await new Promise<Response>((_resolve, reject) => {
          const signal = init?.signal;
          const abort = (): void => reject(new DOMException("aborted", "AbortError"));
          if (signal?.aborted) abort();
          else signal?.addEventListener("abort", abort, { once: true });
        });
      }
      return new Response(
        JSON.stringify({
          answers: {
            call_verdict: { type: "choice", choice: "skip" },
            basis: { type: "choice", choice: "daily_booking" },
          },
          usage: { total_input_tokens: 10, total_tokens: 10, total_output_tokens: 0 },
        }),
        { status: 200, headers: { "content-type": "application/json" } },
      );
    };
    const client = createGeminiCallJudgementClient(judgementEndpoint(), { apiKey: "fake-key", fetch: fetchImpl });
    const workspaceId = WorkspaceId.parse("ws_qinghe");
    if (workspaceId === null) throw new Error("測試 workspace id 不合法");

    vi.useFakeTimers();
    let result: Awaited<ReturnType<typeof client.judge>> | undefined;
    const done = client
      .judge({
        workspaceId,
        traceId: TraceId.trust("trace_call_judgement_deadline"),
        audio: Ephemeral.seal(new Uint8Array([0, 1, 2, 3])),
      })
      .then((value) => {
        result = value;
        return value;
      });

    let elapsedMs = 0;
    while (elapsedMs < mobileDeadlineMs + 1_000 && result === undefined) {
      await vi.advanceTimersByTimeAsync(250);
      elapsedMs += 250;
    }
    expect(result, "手機期限內要收到第二次嘗試的結果").toBeDefined();
    expect(elapsedMs, "第一次 60 秒逾時＋250ms 退避＋第二次成功").toBeLessThanOrEqual(mobileDeadlineMs);
    expect(calls).toBe(2);
    await done;
    expect(result?.ok).toBe(true);
    if (result?.ok) expect(result.value).toBe("personal");
  });
});
