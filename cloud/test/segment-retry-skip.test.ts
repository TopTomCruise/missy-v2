import { beforeEach, describe, expect, it } from "vitest";

import { TranscriptionFailure } from "../../contract/gen/ts/missy/v2/transcription_pb.js";
import { Ephemeral } from "../src/ephemeral";
import { createFakeProviders, type Providers } from "../src/providers/index";
import { NO_CLEANUP, type SttClient, type SttPollInput } from "../src/providers/stt";
import {
  call,
  makeApp,
  pullTranscription,
  quotaUsage,
  resetGlobalUsage,
  runWorkspaceAlarm,
  tokenFor,
  uniqueWorkspace,
} from "./support";

const POLLED_MS = 1_000;
const DRAFT_TOKENS = 15;

async function makeHarness(recordingId: string, segmentCount: number) {
  const calls = {
    submits: [] as number[],
    polls: [] as number[],
    transcribes: [] as number[],
    discards: [] as number[],
    drafts: 0,
  };
  const controls: { onSubmit: (() => Promise<void>) | null; onDraft: (() => Promise<void>) | null; failPollOnce: number | null; onPoll: ((input: SttPollInput) => Promise<void> | void) | null } = {
    onSubmit: null, onDraft: null,
    failPollOnce: null,
    onPoll: null,
  };
  const line = (index: number) => ({
    speakerLabel: "講者 1",
    startMs: index * 600_000,
    endMs: index * 600_000 + 600_000,
    text: `第 ${index + 1} 段原話`,
  });
  const base = createFakeProviders({ llm: { usage: { promptTokens: 10, completionTokens: 5, totalTokens: DRAFT_TOKENS } } });
  const stt: SttClient = {
    async transcribe(input) {
      calls.transcribes.push(input.index);
      return {
        ok: true,
        text: Ephemeral.seal(line(input.index).text),
        segments: Ephemeral.seal([line(input.index)]),
        audioMs: POLLED_MS,
        cleanup: NO_CLEANUP,
      };
    },
    async submit(input) {
      calls.submits.push(input.index);
      await controls.onSubmit?.();
      return { ok: true, transcriptionId: `tx_${input.index}_${calls.submits.length}`, fileId: `file_${input.index}_${calls.submits.length}`, cleanup: NO_CLEANUP };
    },
    async poll(input) {
      calls.polls.push(input.index);
      if (controls.onPoll !== null) await controls.onPoll(input);
      if (controls.failPollOnce === input.index) {
        controls.failPollOnce = null;
        return { kind: "failed", failure: TranscriptionFailure.AUDIO_UNREADABLE, retryable: false, audioMs: POLLED_MS, cleanup: NO_CLEANUP };
      }
      return {
        kind: "completed",
        text: Ephemeral.seal(line(input.index).text),
        segments: Ephemeral.seal([line(input.index)]),
        audioMs: POLLED_MS,
        cleanup: NO_CLEANUP,
      };
    },
    async discard(input) {
      calls.discards.push(input.index);
      return NO_CLEANUP;
    },
  };
  const providers: Providers = {
    ...base,
    stt,
    llm: {
      ...base.llm,
      draft: async (input) => {
        calls.drafts += 1;
        await controls.onDraft?.();
        return base.llm.draft(input);
      },
    },
  };
  const workspace = uniqueWorkspace("ws_503");
  const app = makeApp({ providers });
  const token = await tokenFor(workspace);
  const path = `/v1/recordings/${recordingId}`;
  const headerFor = (index: number) => ({
    "x-local-digest": `sha256_503_${index}`,
    "x-segment-start-ms": String(index * 600_000),
    "x-segment-end-ms": String(index * 600_000 + 600_000),
    "x-recording-started-at": String(Date.parse("2026-12-11T06:00:00.000Z")),
    "x-timezone": "Asia/Taipei",
    "x-duration-ms": String(segmentCount * 600_000),
    "x-segment-count": String(segmentCount),
    "x-brand-id": "brand_qinghe",
  });
  const upload = (index: number) =>
    call<{ segment: { state: string; attempts: number } }>(app, "PUT", `${path}/segments/${index}`, {
      token,
      raw: new TextEncoder().encode(`fake-audio-${recordingId}-${index}`),
      headers: headerFor(index),
    });
  const skip = (index: number, asToken: string = token) =>
    call<{ state: string; draftId?: string; segments?: { index: number; state: string }[] }>(
      app,
      "POST",
      `${path}/segments/${index}/skip`,
      { token: asToken },
    );
  const job = () =>
    call<{ state: string; draftId?: string; failure?: string; segments?: { index: number; state: string; failure?: string }[] }>(
      app,
      "GET",
      `${path}/transcription`,
      { token },
    );
  return { workspace, app, token, upload, skip, job, calls, controls };
}

describe("背景轉錄失敗後的手機重試與略過（票 #503）", () => {
  beforeEach(resetGlobalUsage);

  it("三段中一段失敗：重試只補傳那一段、沿用同一份音檔，三段齊全後才整理", async () => {
    const { workspace, app, token, upload, job, calls, controls } = await makeHarness("rec_retry_503", 3);
    for (const index of [0, 1, 2]) expect((await upload(index)).status).toBe(202);
    controls.failPollOnce = 1;
    await runWorkspaceAlarm(workspace);

    const failed = await job();
    expect(failed.body.state).toBe("TRANSCRIPTION_JOB_STATE_FAILED");
    expect(failed.body.segments?.map((segment) => [segment.index ?? 0, segment.state])).toEqual([
      [0, "SEGMENT_STATE_TRANSCRIBED"],
      [1, "SEGMENT_STATE_FAILED"],
      [2, "SEGMENT_STATE_TRANSCRIBED"],
    ]);
    expect(calls.drafts).toBe(0);
    expect((await quotaUsage()).audioMs).toBe(3 * POLLED_MS);

    // 失敗段補送：只送第 1 段，其他段不重送；同 digest 連按第二次也不再送上游或扣額度。
    expect((await upload(1)).status).toBe(202);
    expect(calls.submits).toEqual([0, 1, 2, 1]);
    const afterRetrySubmit = await quotaUsage();
    expect(afterRetrySubmit.audioMs).toBeGreaterThan(3 * POLLED_MS);
    expect((await upload(1)).status).toBe(202);
    expect(calls.submits).toEqual([0, 1, 2, 1]);
    expect(await quotaUsage()).toEqual(afterRetrySubmit);

    await runWorkspaceAlarm(workspace);
    expect(calls.polls).toEqual([0, 1, 2, 1]);
    expect(calls.drafts).toBe(1);
    // 只有被重試的那一段多了一次上游成功計費；其他兩段仍各一次，重複按重試也沒有再扣。
    expect((await quotaUsage()).audioMs).toBe(4 * POLLED_MS);

    const done = await job();
    expect(done.body.state).toBe("TRANSCRIPTION_JOB_STATE_WAITING_PULL");
    const pulled = await pullTranscription(app, token, "rec_retry_503");
    expect(pulled.body.state).toBe("TRANSCRIPTION_JOB_STATE_WAITING_PULL");
    expect(pulled.body.transcripts.map((item) => item.index)).toEqual([0, 1, 2]);
    const confirmed = await call(app, "POST", "/v1/recordings/rec_retry_503/transcription/confirm", {
      token,
      json: { draftId: pulled.body.draftId ?? "", segmentIndices: [0, 1, 2] },
    });
    expect(confirmed.status).toBe(200);
    expect((await job()).body.state).toBe("TRANSCRIPTION_JOB_STATE_COMPLETED");
  });

  it("同樣情況按略過：草稿用其餘段落、缺段範圍正確、確認後是部分完成；略過可重送冪等", async () => {
    const { workspace, app, token, upload, skip, job, calls, controls } = await makeHarness("rec_skip_503", 3);
    for (const index of [0, 1, 2]) expect((await upload(index)).status).toBe(202);
    controls.failPollOnce = 1;
    await runWorkspaceAlarm(workspace);
    expect((await job()).body.state).toBe("TRANSCRIPTION_JOB_STATE_FAILED");

    const skipped = await skip(1);
    expect(skipped.status).toBe(200);
    expect(skipped.body.segments?.map((segment) => [segment.index ?? 0, segment.state])).toEqual([
      [0, "SEGMENT_STATE_TRANSCRIBED"],
      [1, "SEGMENT_STATE_SKIPPED"],
      [2, "SEGMENT_STATE_TRANSCRIBED"],
    ]);
    // 重送同一個略過請求：不再送模型、不改狀態。
    expect((await skip(1)).status).toBe(200);
    expect(calls.drafts).toBe(0);

    await runWorkspaceAlarm(workspace);
    expect(calls.drafts).toBe(1);
    const waiting = await job();
    expect(waiting.body.state).toBe("TRANSCRIPTION_JOB_STATE_WAITING_PULL");
    const pulled = await pullTranscription(app, token, "rec_skip_503");
    expect(pulled.body.draftId).toBeTruthy();
    expect(pulled.body.transcripts.map((item) => item.index)).toEqual([0, 2]);
    const draft = await call<{ transcript?: { coverage: string; missingRanges: { startMs: string; endMs: string }[] } }>(
      app,
      "GET",
      `/v1/drafts/${pulled.body.draftId}`,
      { token },
    );
    expect(draft.body.transcript?.coverage).toBe("TRANSCRIPT_COVERAGE_PARTIAL");
    expect(draft.body.transcript?.missingRanges).toEqual([{ startMs: "600000", endMs: "1200000" }]);

    const confirmed = await call(app, "POST", "/v1/recordings/rec_skip_503/transcription/confirm", {
      token,
      json: { draftId: pulled.body.draftId ?? "", segmentIndices: [0, 2] },
    });
    expect(confirmed.status).toBe(200);
    const final = await job();
    expect(final.body.state).toBe("TRANSCRIPTION_JOB_STATE_PARTIAL");
    expect(final.body.segments?.find((segment) => segment.index === 1)?.state).toBe("SEGMENT_STATE_SKIPPED");
    // 其他租戶不能略過這場；已確認後再略過被擋下。
    const intruder = await tokenFor(uniqueWorkspace("ws_503_intruder"));
    expect((await skip(0, intruder)).status).toBe(404);
    expect((await skip(0)).status).toBe(409);
  });

  it("略過後晚到的轉錄結果不能改回來，也不會寫進暫存逐字稿", async () => {
    const { workspace, app, token, upload, skip, job, calls, controls } = await makeHarness("rec_late_503", 2);
    for (const index of [0, 1]) expect((await upload(index)).status).toBe(202);
    controls.onPoll = async (input) => {
      if (input.index !== 1) return;
      const result = await skip(1);
      expect(result.status).toBe(200);
    };
    await runWorkspaceAlarm(workspace);

    const state = await job();
    expect(state.body.segments?.map((segment) => [segment.index ?? 0, segment.state])).toEqual([
      [0, "SEGMENT_STATE_TRANSCRIBED"],
      [1, "SEGMENT_STATE_SKIPPED"],
    ]);
    // 略過時排的草稿工作在下一輪 alarm 接手；晚到的結果在它之前已被丟掉，不能混進草稿。
    await runWorkspaceAlarm(workspace);
    expect(calls.drafts).toBe(1);
    const pulled = await pullTranscription(app, token, "rec_late_503");
    expect(pulled.body.transcripts.map((item) => item.index)).toEqual([0]);
    expect(pulled.body.draftId).toBeTruthy();
    const draft = await call<{ transcript?: { coverage: string; missingRanges: { startMs: string; endMs: string }[] } }>(
      app,
      "GET",
      `/v1/drafts/${pulled.body.draftId}`,
      { token },
    );
    expect(draft.body.transcript?.coverage).toBe("TRANSCRIPT_COVERAGE_PARTIAL");
    expect(draft.body.transcript?.missingRanges).toEqual([{ startMs: "600000", endMs: "1200000" }]);
  });

  it("全部段落都略過：明確停在沒有內容、不送模型，沒轉完的預留額度退還", async () => {
    const { workspace, upload, skip, job, calls } = await makeHarness("rec_all_skip_503", 2);
    for (const index of [0, 1]) expect((await upload(index)).status).toBe(202);
    expect((await quotaUsage()).audioMs).toBeGreaterThan(0);
    expect((await skip(0)).status).toBe(200);
    expect((await skip(1)).status).toBe(200);
    expect((await quotaUsage()).audioMs).toBe(0);

    await runWorkspaceAlarm(workspace);
    expect(calls.drafts).toBe(0);
    const state = await job();
    expect(state.body.state).toBe("TRANSCRIPTION_JOB_STATE_FAILED");
    expect(state.body.failure).toBe("TRANSCRIPTION_FAILURE_EMPTY_TRANSCRIPT");
    expect(state.body.draftId).toBeUndefined();
  });
});
it("重試提交途中略過要退回預留", async () => {
  await resetGlobalUsage();
  const { workspace, upload, job, controls, skip } = await makeHarness("rec_mid_submit", 1);
  await upload(0);
  controls.failPollOnce = 0;
  await runWorkspaceAlarm(workspace);
  expect((await job()).body.segments?.[0]?.state).toBe("SEGMENT_STATE_FAILED");
  const before = await quotaUsage();
  controls.onSubmit = async () => { expect((await skip(0)).status).toBe(200); };
  await upload(0);
  await runWorkspaceAlarm(workspace);
  expect((await job()).body.segments?.[0]?.state).toBe("SEGMENT_STATE_SKIPPED");
  expect(await quotaUsage()).toEqual(before);
});

it("整理期間受理略過後草稿不可標成完整", async () => {
  await resetGlobalUsage();
  const { workspace, upload, job, controls, skip, app, token } = await makeHarness("rec_mid_draft", 2);
  await upload(0);
  await upload(1);
  controls.failPollOnce = 1;
  await runWorkspaceAlarm(workspace);
  await upload(1);
  let accepted = false;
  controls.onDraft = async () => { accepted = (await skip(1)).status === 200; };
  await runWorkspaceAlarm(workspace);
  controls.onDraft = null;
  await runWorkspaceAlarm(workspace);
  const result = await job();
  expect(result.body.draftId).toBeTruthy();
  const draft = await call<{ transcript: { coverage: string } }>(
    app, "GET", `/v1/drafts/${result.body.draftId}`, { token },
  );
  expect(draft.body.transcript.coverage).toBe(accepted ? "TRANSCRIPT_COVERAGE_PARTIAL" : "TRANSCRIPT_COVERAGE_FULL");
});
