import fc from "fast-check";
import { env, runInDurableObject } from "cloudflare:test";
import { beforeEach, describe, expect, it, vi } from "vitest";

import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { TranscriptionFailure } from "../../contract/gen/ts/missy/v2/transcription_pb.js";
import { Ephemeral } from "../src/ephemeral";
import { createFakeProviders, type Providers } from "../src/providers/index";
import { NO_CLEANUP, type SttClient } from "../src/providers/stt";
import { call, makeApp, pullTranscription, quotaDays, quotaUsage, resetGlobalUsage, runWorkspaceAlarm, tokenFor, uniqueWorkspace, type TestApp } from "./support";

/**
 * 票 #486：整場錄音的生命週期。前三次退修都是同一類問題——「其中一段失敗」被當成「整場結束」、
 * 期限靠每個入口自己記得檢查、上傳沒有逐段核對。這裡走真正的 HTTP → DO SQLite → 額度帳本。
 */

const RECORDING = "rec_lifecycle_20261228";
const PATH = `/v1/recordings/${RECORDING}`;
const AUDIO = new TextEncoder().encode("fake-audio:lifecycle");
/** 上游回報的實際長度；刻意和預留量不同，漏結算或重複結算都看得出來。 */
const POLLED_MS = 1_000;
const LEGACY_MS = 7_000;
const DRAFT_TOKENS = 15;

type Digest = "a" | "b";

interface Upstream {
  submitOk: boolean;
  poll: "pending" | "completed" | "failed";
  draftOk: boolean;
  submits: number;
  polls: number;
  transcribes: number;
  drafts: number;
}

function harness(): { readonly upstream: Upstream; readonly app: TestApp } {
  const upstream: Upstream = { submitOk: true, poll: "completed", draftOk: true, submits: 0, polls: 0, transcribes: 0, drafts: 0 };
  const base = createFakeProviders({ llm: { usage: { promptTokens: 10, completionTokens: 5, totalTokens: DRAFT_TOKENS } } });
  const line = (startMs: number, endMs: number) => ({ speakerLabel: "講者 1", startMs, endMs, text: "下週三再對一次" });
  const stt: SttClient = {
    async transcribe(input) {
      upstream.transcribes += 1;
      return { ok: true, text: Ephemeral.seal("下週三再對一次"), segments: Ephemeral.seal([line(input.startMs, input.endMs)]), audioMs: LEGACY_MS, cleanup: NO_CLEANUP };
    },
    async submit(input) {
      if (!upstream.submitOk) return { ok: false, failure: TranscriptionFailure.UPSTREAM_UNAVAILABLE, cleanup: NO_CLEANUP };
      upstream.submits += 1;
      return { ok: true, transcriptionId: `tx_${input.index}_${upstream.submits}`, fileId: `file_${input.index}_${upstream.submits}`, cleanup: NO_CLEANUP };
    },
    async poll(input) {
      upstream.polls += 1;
      if (upstream.poll === "pending") return { kind: "pending", audioMs: null };
      if (upstream.poll === "failed") {
        return { kind: "failed", failure: TranscriptionFailure.AUDIO_UNREADABLE, retryable: false, audioMs: POLLED_MS, cleanup: NO_CLEANUP };
      }
      return { kind: "completed", text: Ephemeral.seal("下週三再對一次"), segments: Ephemeral.seal([line(input.startMs, input.endMs)]), audioMs: POLLED_MS, cleanup: NO_CLEANUP };
    },
    async discard() {
      return NO_CLEANUP;
    },
  };
  const providers: Providers = {
    ...base,
    stt,
    llm: {
      ...base.llm,
      draft: async (input) => {
        upstream.drafts += 1;
        return upstream.draftOk ? base.llm.draft(input) : { ok: false, failure: SummarizeFailure.UPSTREAM_UNAVAILABLE };
      },
    },
  };
  return { upstream, app: makeApp({ providers }) };
}

function upload(app: TestApp, token: string, index: number, digest: Digest, kind: "async" | "legacy" = "async") {
  return call<{ segment: { state: string }; text?: string; details?: unknown }>(app, "PUT", `${PATH}/segments/${index}`, {
    token,
    raw: AUDIO,
    headers: {
      "x-local-digest": `sha256_${index}_${digest}`,
      "x-segment-start-ms": String(index * 600_000),
      "x-segment-end-ms": String(index * 600_000 + 600_000),
      ...(kind === "legacy"
        ? {}
        : {
            "x-recording-started-at": String(Date.parse("2026-12-11T06:00:00.000Z")),
            "x-timezone": "Asia/Taipei",
            "x-duration-ms": "1200000",
            "x-segment-count": "2",
            "x-brand-id": "brand_qinghe",
          }),
    },
  });
}

const confirm = (app: TestApp, token: string, draftId: string) =>
  call(app, "POST", `${PATH}/transcription/confirm`, { token, json: { draftId, segmentIndices: [] } });

const status = (app: TestApp, token: string) =>
  call<{ state: string; segmentsDone?: number; segments?: { index?: number; state: string }[] }>(app, "GET", `${PATH}/transcription`, { token });

const retryPull = (app: TestApp, token: string) =>
  call<{ state: string; transcripts?: unknown[] }>(app, "GET", `${PATH}/transcription/pull`, { token, headers: { "x-retry-transcription": "1" } });

const skipSegment = (app: TestApp, token: string, index: number) =>
  call<{ state?: string }>(app, "POST", `${PATH}/segments/${index}/skip`, { token });

/** 只把期限往前撥，不碰任何狀態欄位：等同時間真的走過 24 小時、清理 alarm 還沒跑。 */
async function passDeadline(workspace: string): Promise<void> {
  await runInDurableObject(env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace)), (_, state) => {
    const past = new Date(Date.now() - 1_000).toISOString();
    state.storage.sql.exec("UPDATE pending_transcript SET expires_at = ?", past);
    state.storage.sql.exec("UPDATE transcription_job SET expires_at = ? WHERE expires_at IS NOT NULL", past);
  });
}

async function session() {
  const workspace = uniqueWorkspace("ws_life");
  return { workspace, token: await tokenFor(workspace), ...harness() };
}

describe("整場轉錄的生命週期（票 #486）", () => {
  beforeEach(resetGlobalUsage);

  it("其中一段送出失敗時，已受理的另一段照常轉完；補送後整場完成", async () => {
    const { workspace, token, upstream, app } = await session();
    expect((await upload(app, token, 0, "a")).status).toBe(202);
    upstream.submitOk = false;
    expect((await upload(app, token, 1, "a")).body.segment.state).toBe("SEGMENT_STATE_FAILED");
    upstream.submitOk = true;

    await runWorkspaceAlarm(workspace);
    expect((await status(app, token)).body.segmentsDone).toBe(1);
    expect((await upload(app, token, 1, "a")).status).toBe(202);
    await runWorkspaceAlarm(workspace);

    const pulled = await pullTranscription(app, token, RECORDING);
    expect(pulled.body.state).toBe("TRANSCRIPTION_JOB_STATE_WAITING_PULL");
    expect(pulled.body.transcripts).toHaveLength(2);
    expect((await quotaUsage()).audioMs).toBe(2 * POLLED_MS);
  });

  it.each(["async", "legacy"] as const)("失敗的段落不能換成另一份音檔（%s 上傳），扣額度前就擋下", async (kind) => {
    const { token, upstream, app } = await session();
    upstream.submitOk = false;
    await upload(app, token, 0, "a");
    upstream.submitOk = true;
    const before = await quotaUsage();

    expect((await upload(app, token, 0, "b", kind)).status).toBe(409);
    expect(await quotaUsage()).toEqual(before);
    expect(upstream.submits + upstream.transcribes).toBe(0);
    expect((await status(app, token)).body.state).toBe("TRANSCRIPTION_JOB_STATE_FAILED");
  });

  it("過了期限但清理還沒跑，確認回 409、狀態是 EXPIRED", async () => {
    const { workspace, token, app } = await session();
    await upload(app, token, 0, "a");
    await upload(app, token, 1, "a");
    await runWorkspaceAlarm(workspace);
    const { draftId } = (await pullTranscription(app, token, RECORDING)).body;
    await passDeadline(workspace);

    expect((await confirm(app, token, draftId ?? "")).status).toBe(409);
    expect((await status(app, token)).body.state).toBe("TRANSCRIPTION_JOB_STATE_EXPIRED");
  });

  it("失敗段補送時剛好沒額度：不能因此忘記原本的音檔，之後換一份音檔仍然擋下", async () => {
    const { token, upstream, app } = await session();
    upstream.submitOk = false;
    await upload(app, token, 0, "a");
    upstream.submitOk = true;
    const { DirectoryDO } = await import("../src/directory-do");
    const spy = vi.spyOn(DirectoryDO.prototype, "spend").mockResolvedValueOnce({
      ok: false,
      details: { kind: "audio_minutes", limit: 1, used: 1, resetsAt: "2026-12-29T00:00:00.000Z" },
    });
    try {
      expect((await upload(app, token, 0, "a")).status).toBe(429);
    } finally {
      spy.mockRestore();
    }
    expect((await status(app, token)).body.state).toBe("TRANSCRIPTION_JOB_STATE_FAILED");
    expect((await upload(app, token, 0, "b")).status).toBe(409);
    expect((await upload(app, token, 0, "a")).status).toBe(202);
  });
});

type Action =
  | { readonly kind: "upload"; readonly index: 0 | 1; readonly digest: Digest; readonly submitOk: boolean }
  | { readonly kind: "legacy"; readonly index: 0 | 1; readonly digest: Digest }
  | { readonly kind: "alarm"; readonly poll: Upstream["poll"]; readonly draftOk: boolean }
  | { readonly kind: "skip"; readonly index: 0 | 1 }
  | { readonly kind: "pull" | "retry" | "confirm" | "deadline" | "delete" };

const index = fc.constantFrom<0 | 1>(0, 1);
const actionArb: fc.Arbitrary<Action> = fc.oneof(
  { weight: 6, arbitrary: fc.record({ kind: fc.constant("upload" as const), index, digest: fc.constant<Digest>("a"), submitOk: fc.constantFrom(true, true, false) }) },
  { weight: 3, arbitrary: fc.record({ kind: fc.constant("upload" as const), index, digest: fc.constant<Digest>("b"), submitOk: fc.constant(true) }) },
  { weight: 1, arbitrary: fc.record({ kind: fc.constant("legacy" as const), index, digest: fc.constantFrom<Digest>("a", "a", "b") }) },
  {
    weight: 6,
    arbitrary: fc.record({
      kind: fc.constant("alarm" as const),
      poll: fc.constantFrom<Upstream["poll"]>("completed", "completed", "completed", "pending", "failed"),
      draftOk: fc.constantFrom(true, true, false),
    }),
  },
  { weight: 4, arbitrary: fc.record({ kind: fc.constantFrom("pull" as const, "retry" as const, "confirm" as const, "confirm" as const) }) },
  { weight: 3, arbitrary: fc.record({ kind: fc.constant("skip" as const), index }) },
  { weight: 1, arbitrary: fc.record({ kind: fc.constantFrom("deadline" as const, "deadline" as const, "delete" as const) }) },
);

/** 一半從「兩段都已轉完、草稿出來了」開始，否則隨機序列很少走得到拉回、確認與到期之後。 */
const DRAFTED_START: readonly Action[] = [
  { kind: "upload", index: 0, digest: "a", submitOk: true },
  { kind: "upload", index: 1, digest: "a", submitOk: true },
  { kind: "alarm", poll: "completed", draftOk: true },
];
const historyArb: fc.Arbitrary<readonly Action[]> = fc
  .tuple(fc.boolean(), fc.array(actionArb, { minLength: 4, maxLength: 14 }))
  .map(([drafted, actions]) => (drafted ? [...DRAFTED_START, ...actions] : actions));

interface ModelSegment {
  readonly digest: Digest;
  readonly stage: "flying" | "done" | "failed" | "skipped";
  readonly polls: number;
  /** 雲端手上有沒有這段的暫存正文；舊版同步上傳的正文只回給手機。 */
  readonly held: boolean;
}

/** 參考模型：只照票 #486 的契約寫，不 import 任何正式規則。 */
class Reference {
  readonly segments = new Map<number, ModelSegment>();
  audio = 0;
  tokens = 0;
  submits = 0;
  hasContext = false;
  drafted = false;
  confirmed = false;
  expired = false;
  deleted = false;
  jobFailure: "none" | "empty" | "draft" = "none";
  draftFailures = 0;
  clock: "unset" | "running" | "past" = "unset";
  polls = 0;
  transcribes = 0;
  drafts = 0;

  constructor(private readonly reservedMs: number) {}

  get closed(): boolean {
    return this.deleted || this.expired || this.confirmed || this.jobFailure !== "none";
  }

  get state(): string {
    if (this.expired) return "EXPIRED";
    if (this.jobFailure !== "none" || [...this.segments.values()].some((segment) => segment.stage === "failed")) return "FAILED";
    if (this.drafted) {
      if (!this.confirmed) return "WAITING_PULL";
      return [...this.segments.values()].some((segment) => segment.stage === "skipped") ? "PARTIAL" : "COMPLETED";
    }
    return "ACTIVE";
  }

  /** 回傳這個動作該看到的 HTTP 狀態；null 代表沒有 HTTP 回應。 */
  apply(action: Action): number | null {
    switch (action.kind) {
      case "upload":
        return this.upload(action.index, action.digest, action.submitOk);
      case "legacy":
        return this.legacy(action.index, action.digest);
      case "alarm":
        this.alarm(action.poll, action.draftOk);
        return null;
      case "skip":
        return this.skip(action.index);
      case "pull":
        return this.segments.size === 0 ? 404 : 200;
      case "retry":
        if (this.segments.size === 0) return 404;
        if (!this.deleted && !this.expired && this.jobFailure === "draft") {
          if (this.clock === "past") this.expired = true;
          else {
            this.jobFailure = "none";
            this.draftFailures = 0;
            this.draft(true);
          }
        }
        return 200;
      case "confirm":
        if (this.segments.size === 0) return 404;
        if (this.drafted && !this.expired) {
          this.confirmed = true;
          return 200;
        }
        return 409;
      case "deadline":
        if (this.clock === "running") this.clock = "past";
        if (this.clock === "past" && !this.closed) this.expired = true;
        return null;
      case "delete":
        if (this.segments.size === 0) return 404; // 沒看過的錄音刪不了，也不留記號
        this.deleted = true;
        return 200;
    }
  }

  private upload(at: number, digest: Digest, submitOk: boolean): number {
    const known = this.segments.get(at);
    if (known !== undefined && known.digest !== digest) return 409;
    if (known !== undefined && known.stage !== "failed") return 202;
    if (this.closed || this.drafted) return 409;
    this.hasContext = true;
    this.segments.set(at, { digest, stage: submitOk ? "flying" : "failed", polls: 0, held: false });
    if (submitOk) {
      this.submits += 1;
      this.audio += this.reservedMs;
    }
    return 202;
  }

  private legacy(at: number, digest: Digest): number {
    const known = this.segments.get(at);
    if (known !== undefined && (known.digest !== digest || known.stage === "flying" || known.stage === "skipped")) return 409;
    if (this.closed || this.drafted) return 409;
    this.segments.set(at, { digest, stage: "done", polls: 0, held: known?.held ?? false });
    this.transcribes += 1;
    this.audio += LEGACY_MS;
    return 200;
  }

  private skip(at: number): number {
    const known = this.segments.get(at);
    if (known === undefined) return 404;
    if (known.stage === "skipped") return 200;
    if (this.closed || this.drafted) return 409;
    if (known.stage === "flying") this.audio -= this.reservedMs;
    this.segments.set(at, { ...known, stage: "skipped", held: false });
    return 200;
  }

  private alarm(poll: Upstream["poll"], draftOk: boolean): void {
    if (this.closed) return;
    for (const [at, segment] of this.segments) {
      if (segment.stage !== "flying") continue;
      this.polls += 1;
      if (poll === "pending") {
        const polls = segment.polls + 1;
        this.segments.set(at, { ...segment, polls, stage: polls >= 5 ? "failed" : "flying" });
        continue;
      }
      this.audio += POLLED_MS - this.reservedMs;
      this.segments.set(at, { ...segment, stage: poll === "completed" ? "done" : "failed", held: poll === "completed" });
      if (poll === "completed" && this.clock === "unset") this.clock = "running";
    }
    this.draft(draftOk);
  }

  private draft(draftOk: boolean): void {
    const both = [this.segments.get(0), this.segments.get(1)];
    if (this.drafted || !this.hasContext || !both.every((segment) => segment?.stage === "done" || segment?.stage === "skipped")) return;
    if (!both.some((segment) => segment?.held)) {
      this.jobFailure = "empty";
      return;
    }
    this.drafts += 1;
    if (draftOk) {
      this.drafted = true;
      this.tokens += DRAFT_TOKENS;
      return;
    }
    this.draftFailures += 1;
    if (this.draftFailures >= 3) this.jobFailure = "draft";
  }
}

const DRAFT_ID = "draft_lifecycle_20261228";

async function usage(): Promise<{ audio: number; tokens: number }> {
  const days = await quotaDays();
  return { audio: days.reduce((sum, day) => sum + day.audioMs, 0), tokens: days.reduce((sum, day) => sum + day.tokens, 0) };
}

/** 每一步都拿真正的 HTTP 狀態、任務狀態、額度帳本和送上游次數，跟參考模型比。 */
async function replay(actions: readonly Action[], reservedMs: number, seen: Set<string>): Promise<void> {
  await resetGlobalUsage();
  const live = await session();
  try {
    await replayIn(live, actions, reservedMs, seen);
  } finally {
    // 草稿失敗會排 5 秒後的真實 alarm；不取消的話會在下一輪才響，把額度記到別人的帳上。
    await runInDurableObject(env.WORKSPACE.get(env.WORKSPACE.idFromName(live.workspace)), (_, state) => state.storage.deleteAlarm());
  }
}

async function replayIn(live: Awaited<ReturnType<typeof session>>, actions: readonly Action[], reservedMs: number, seen: Set<string>): Promise<void> {
  const { workspace, token, upstream, app } = live;
  const model = new Reference(reservedMs);

  const perform = async (action: Action): Promise<number | null> => {
    switch (action.kind) {
      case "upload":
        upstream.submitOk = action.submitOk;
        return (await upload(app, token, action.index, action.digest)).status;
      case "legacy":
        return (await upload(app, token, action.index, action.digest, "legacy")).status;
      case "alarm":
        upstream.poll = action.poll;
        upstream.draftOk = action.draftOk;
        await runWorkspaceAlarm(workspace);
        return null;
      case "skip":
        return (await skipSegment(app, token, action.index)).status;
      case "pull":
      case "retry":
        upstream.draftOk = true;
        return (await retryPull(app, token)).status;
      case "confirm":
        return (await confirm(app, token, DRAFT_ID)).status;
      case "deadline":
        await passDeadline(workspace);
        return null;
      case "delete":
        return (
          await call(app, "POST", `${PATH}/private-deletion`, {
            token,
            json: { mutation: { workspaceId: workspace, entityId: RECORDING, clientMutationId: `privdel_${seen.size}_${Math.random().toString(36).slice(2)}`, baseRevision: "0" } },
          })
        ).status;
    }
  };

  for (const [step, action] of actions.entries()) {
    const wasDeleted = model.deleted;
    const expected = model.apply(action);
    let pulled: Awaited<ReturnType<typeof pullTranscription>> | null = null;
    let actual: number | null;
    if (action.kind === "pull") {
      pulled = await pullTranscription(app, token, RECORDING);
      actual = pulled.status;
    } else {
      actual = await perform(action);
    }
    const at = `第 ${step + 1} 步 ${JSON.stringify(action)}`;
    // 私人刪除會連任務列一起拿掉（回 404），刪除後只要求：不再送上游、不再扣額度、不吐正文。
    if (!wasDeleted) expect(actual, at).toBe(expected);
    expect(
      {
        ...(await usage()),
        submits: upstream.submits,
        polls: upstream.polls,
        transcribes: upstream.transcribes,
        drafts: upstream.drafts,
      },
      at,
    ).toEqual({
      audio: model.audio,
      tokens: model.tokens,
      submits: model.submits,
      polls: model.polls,
      transcribes: model.transcribes,
      drafts: model.drafts,
    });

    if (model.segments.size === 0) continue;
    if (model.deleted) continue;
    // 只讀 GET 狀態：不先呼叫 pull 把到期寫進資料庫，才擋得住「確認」漏檢到期。
    const current = await status(app, token);
    seen.add(model.state);
    expect(current.body.state, at).toBe(`TRANSCRIPTION_JOB_STATE_${model.state}`);
    const expectedSegments = [...model.segments.entries()]
      .sort(([left], [right]) => left - right)
      .map(([index, segment]) => [
        index,
        segment.stage === "flying"
          ? "SEGMENT_STATE_UPLOADED"
          : segment.stage === "done"
            ? "SEGMENT_STATE_TRANSCRIBED"
            : segment.stage === "failed"
              ? "SEGMENT_STATE_FAILED"
              : "SEGMENT_STATE_SKIPPED",
      ]);
    expect(
      (current.body.segments ?? []).map((segment) => [segment.index ?? 0, segment.state]),
      at,
    ).toEqual(expectedSegments);
    if (pulled !== null) {
      if (model.closed) expect(pulled.body.transcripts, at).toHaveLength(0);
      expect(pulled.body.state, at).toBe(`TRANSCRIPTION_JOB_STATE_${model.state}`);
      if (model.state === "WAITING_PULL") {
        expect(pulled.body.transcripts, at).toHaveLength([...model.segments.values()].filter((segment) => segment.held).length);
      }
    }
  }
}

describe("任意順序的上傳、輪詢、拉回、略過、確認、到期與刪除（票 #486／#503）", () => {
  it("狀態、額度與送上游次數每一步都符合契約", async () => {
    await resetGlobalUsage();
    const probe = await session();
    await upload(probe.app, probe.token, 0, "a");
    const reservedMs = (await usage()).audio;
    expect(reservedMs).toBeGreaterThan(0);

    const seen = new Set<string>();
    await fc.assert(
      fc.asyncProperty(historyArb, (actions) => replay(actions, reservedMs, seen)),
      {
        numRuns: 25,
        seed: 486,
        examples: [[[...DRAFTED_START, { kind: "deadline" }, { kind: "confirm" }]]],
      },
    );
    // 產生器真的走到每一種狀態，不是只在開頭打轉。
    expect([...seen].sort()).toEqual(["ACTIVE", "COMPLETED", "EXPIRED", "FAILED", "PARTIAL", "WAITING_PULL"]);
  }, 120_000);
});
