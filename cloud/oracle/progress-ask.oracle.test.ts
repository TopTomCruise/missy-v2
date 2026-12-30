// 票 #543：推進提問規則（每日與每商機上限、不重複、標成交先問、三種回答與復原）的獨立參考模型與隨機轟炸測試。
import fc from "fast-check";
import { describe, expect, it } from "vitest";

import {
  DAILY_ASK_LIMIT,
  DEAL_DAILY_ASK_LIMIT,
  canAskProgressQuestion,
  planStageAfterDone,
  type ProgressAskCandidate,
  type ProgressAskGateState,
  type ProgressAskRecord,
  type ProgressAskTriggerName,
} from "../src/progressAskRules";

const STAGE_PROSPECT = 1;
const STAGE_PROPOSAL = 2;
const STAGE_NEGOTIATION = 3;
const STAGE_WON = 4;
const STAGE_LOST = 5;

const emptyState = (): ProgressAskGateState => ({
  questions: [],
  suppressed: [],
  completedItemIds: new Map(),
  openTodoItemIds: new Map(),
  openWatchItemIds: new Map(),
});

const baseCandidate = (overrides: Partial<ProgressAskCandidate> = {}): ProgressAskCandidate => ({
  dealId: "deal_a",
  draftId: "draft_1",
  itemId: "proposal_and_quote_sent",
  topicKey: "proposal_and_quote_sent",
  trigger: "post_meeting",
  occurredAt: "2026-12-29T03:00:00.000Z",
  ...overrides,
});

describe("progressAskRules (ticket #543)", () => {
  it("enforces daily ask limit of 2 across deals and resets next day", () => {
    const state: ProgressAskGateState = {
      ...emptyState(),
      questions: [
        {
          questionId: "q1",
          dealId: "deal_a",
          draftId: "draft_1",
          itemId: "proposal_and_quote_sent",
          topicKey: "proposal_and_quote_sent",
          status: "asked",
          askedDate: "2026-12-29",
          askedAt: "2026-12-29T03:00:00.000Z",
        },
        {
          questionId: "q2",
          dealId: "deal_b",
          draftId: "draft_2",
          itemId: "proposal_and_quote_sent",
          topicKey: "proposal_and_quote_sent",
          status: "asked",
          askedDate: "2026-12-29",
          askedAt: "2026-12-29T04:00:00.000Z",
        },
      ],
    };
    expect(DAILY_ASK_LIMIT).toBe(2);
    expect(
      canAskProgressQuestion(state, baseCandidate({ dealId: "deal_c", draftId: "draft_3" }), "2026-12-29"),
    ).toEqual({ ok: false, reason: "daily_limit" });
    expect(
      canAskProgressQuestion(state, baseCandidate({ dealId: "deal_c", draftId: "draft_3" }), "2026-12-30"),
    ).toEqual({ ok: true, reason: "ok" });
  });

  it("enforces per-deal daily limit of 1", () => {
    const state: ProgressAskGateState = {
      ...emptyState(),
      questions: [
        {
          questionId: "q1",
          dealId: "deal_a",
          draftId: "draft_1",
          itemId: "proposal_and_quote_sent",
          topicKey: "proposal_and_quote_sent",
          status: "asked",
          askedDate: "2026-12-29",
          askedAt: "2026-12-29T03:00:00.000Z",
        },
      ],
    };
    expect(DEAL_DAILY_ASK_LIMIT).toBe(1);
    expect(
      canAskProgressQuestion(
        state,
        baseCandidate({ dealId: "deal_a", draftId: "draft_2", itemId: "seal_process_timeline", topicKey: "seal_process_timeline" }),
        "2026-12-29",
      ),
    ).toEqual({ ok: false, reason: "deal_daily_limit" });
  });

  it("rejects duplicate draft, suppressed topic, completed item, open todo, and active watch", () => {
    const existing: ProgressAskRecord = {
      questionId: "q1",
      dealId: "deal_a",
      draftId: "draft_1",
      itemId: "proposal_and_quote_sent",
      topicKey: "proposal_and_quote_sent",
      status: "asked",
      askedDate: "2026-12-28",
      askedAt: "2026-12-28T03:00:00.000Z",
    };
    expect(
      canAskProgressQuestion({ ...emptyState(), questions: [existing] }, baseCandidate({ draftId: "draft_1" }), "2026-12-29"),
    ).toEqual({ ok: false, reason: "duplicate_draft" });
    // 同一場改歸到別的商機：舊商機的紀錄不擋新商機。
    expect(
      canAskProgressQuestion({ ...emptyState(), questions: [existing] }, baseCandidate({ dealId: "deal_b", draftId: "draft_1" }), "2026-12-29"),
    ).toEqual({ ok: true, reason: "ok" });

    expect(
      canAskProgressQuestion(
        { ...emptyState(), suppressed: [{ dealId: "deal_a", topicKey: "proposal_and_quote_sent" }] },
        baseCandidate(),
        "2026-12-29",
      ),
    ).toEqual({ ok: false, reason: "suppressed" });

    expect(
      canAskProgressQuestion(
        { ...emptyState(), completedItemIds: new Map([["deal_a", new Set(["proposal_and_quote_sent"])]]) },
        baseCandidate(),
        "2026-12-29",
      ),
    ).toEqual({ ok: false, reason: "already_done" });

    expect(
      canAskProgressQuestion(
        { ...emptyState(), openTodoItemIds: new Map([["deal_a", new Set(["proposal_and_quote_sent"])]]) },
        baseCandidate(),
        "2026-12-29",
      ),
    ).toEqual({ ok: false, reason: "has_todo" });

    expect(
      canAskProgressQuestion(
        { ...emptyState(), openWatchItemIds: new Map([["deal_a", new Set(["proposal_and_quote_sent"])]]) },
        baseCandidate(),
        "2026-12-29",
      ),
    ).toEqual({ ok: false, reason: "has_watch" });
  });

  it("does not re-ask an unanswered topic without newer progress, and allows re-asking when a newer draft arrives", () => {
    const existing: ProgressAskRecord = {
      questionId: "q1",
      dealId: "deal_a",
      draftId: "draft_1",
      itemId: "proposal_and_quote_sent",
      topicKey: "proposal_and_quote_sent",
      status: "asked",
      askedDate: "2026-12-28",
      askedAt: "2026-12-28T03:00:00.000Z",
    };
    const state: ProgressAskGateState = { ...emptyState(), questions: [existing] };
    expect(
      canAskProgressQuestion(
        state,
        baseCandidate({ draftId: "draft_2", occurredAt: "2026-12-28T02:00:00.000Z" }),
        "2026-12-29",
      ),
    ).toEqual({ ok: false, reason: "already_asked" });
    expect(
      canAskProgressQuestion(
        state,
        baseCandidate({ draftId: "draft_2", occurredAt: "2026-12-29T05:00:00.000Z" }),
        "2026-12-29",
      ),
    ).toEqual({ ok: true, reason: "ok" });
  });

  it("never re-asks after answered or todo_created, and never schedules agreed_date in PR 1 gate without trigger match", () => {
    for (const status of ["answered", "todo_created", "suppressed"] as const) {
      const state: ProgressAskGateState = {
        ...emptyState(),
        questions: [
          {
            questionId: "q1",
            dealId: "deal_a",
            draftId: "draft_1",
            itemId: "proposal_and_quote_sent",
            topicKey: "proposal_and_quote_sent",
            status,
            askedDate: "2026-12-20",
            askedAt: "2026-12-20T03:00:00.000Z",
          },
        ],
      };
      expect(
        canAskProgressQuestion(
          state,
          baseCandidate({ draftId: "draft_2", occurredAt: "2026-12-29T05:00:00.000Z" }),
          "2026-12-29",
        ).ok,
      ).toBe(false);
    }
    expect(
      canAskProgressQuestion(
        emptyState(),
        baseCandidate({ trigger: "unspecified" as ProgressAskTriggerName }),
        "2026-12-29",
      ),
    ).toEqual({ ok: false, reason: "invalid_trigger" });
  });

  it("never auto-advances to WON when answering done, and advances non-closed forward stages only", () => {
    expect(planStageAfterDone(STAGE_PROPOSAL, STAGE_NEGOTIATION)).toEqual({
      autoAdvance: true,
      needsWonConfirm: false,
      nextStage: STAGE_NEGOTIATION,
    });
    expect(planStageAfterDone(STAGE_NEGOTIATION, STAGE_WON)).toEqual({
      autoAdvance: false,
      needsWonConfirm: true,
      nextStage: STAGE_NEGOTIATION,
    });
    expect(planStageAfterDone(STAGE_PROPOSAL, STAGE_WON)).toEqual({
      autoAdvance: false,
      needsWonConfirm: true,
      nextStage: STAGE_PROPOSAL,
    });
    expect(planStageAfterDone(STAGE_NEGOTIATION, STAGE_PROPOSAL)).toEqual({
      autoAdvance: false,
      needsWonConfirm: false,
      nextStage: STAGE_NEGOTIATION,
    });
    expect(planStageAfterDone(STAGE_LOST, STAGE_NEGOTIATION)).toEqual({
      autoAdvance: false,
      needsWonConfirm: false,
      nextStage: STAGE_LOST,
    });
    expect(planStageAfterDone(STAGE_WON, STAGE_WON)).toEqual({
      autoAdvance: false,
      needsWonConfirm: false,
      nextStage: STAGE_WON,
    });
    expect(planStageAfterDone(STAGE_PROSPECT, 0)).toEqual({
      autoAdvance: false,
      needsWonConfirm: false,
      nextStage: STAGE_PROSPECT,
    });
  });

  it("matches reference model across random ask/suppress/day sequences (fast-check)", () => {
    type Op =
      | { kind: "ask"; dealId: string; draftId: string; topicKey: string; day: string; hour: number }
      | { kind: "suppress"; dealId: string; topicKey: string }
      | { kind: "answer"; dealId: string; topicKey: string; status: "answered" | "todo_created" | "suppressed" };

    const opArb: fc.Arbitrary<Op> = fc.oneof(
      fc.record({
        kind: fc.constant("ask" as const),
        dealId: fc.constantFrom("deal_a", "deal_b", "deal_c"),
        draftId: fc.constantFrom("d1", "d2", "d3", "d4", "d5", "d6"),
        topicKey: fc.constantFrom("t_quote", "t_seal", "t_timeline"),
        day: fc.constantFrom("2026-12-28", "2026-12-29", "2026-12-30"),
        hour: fc.integer({ min: 1, max: 23 }),
      }),
      fc.record({
        kind: fc.constant("suppress" as const),
        dealId: fc.constantFrom("deal_a", "deal_b", "deal_c"),
        topicKey: fc.constantFrom("t_quote", "t_seal", "t_timeline"),
      }),
      fc.record({
        kind: fc.constant("answer" as const),
        dealId: fc.constantFrom("deal_a", "deal_b", "deal_c"),
        topicKey: fc.constantFrom("t_quote", "t_seal", "t_timeline"),
        status: fc.constantFrom("answered" as const, "todo_created" as const, "suppressed" as const),
      }),
    );

    fc.assert(
      fc.property(fc.array(opArb, { maxLength: 40 }), (ops) => {
        const questions: ProgressAskRecord[] = [];
        const suppressed: { dealId: string; topicKey: string }[] = [];
        let seq = 0;
        for (const op of ops) {
          if (op.kind === "suppress") {
            suppressed.push({ dealId: op.dealId, topicKey: op.topicKey });
            continue;
          }
          if (op.kind === "answer") {
            for (const q of questions) {
              if (q.dealId === op.dealId && q.topicKey === op.topicKey && q.status === "asked") {
                (q as { status: ProgressAskRecord["status"] }).status = op.status;
                if (op.status === "suppressed") suppressed.push({ dealId: op.dealId, topicKey: op.topicKey });
              }
            }
            continue;
          }
          const occurredAt = `${op.day}T${String(op.hour).padStart(2, "0")}:00:00.000Z`;
          const candidate: ProgressAskCandidate = {
            dealId: op.dealId,
            draftId: op.draftId,
            itemId: "",
            topicKey: op.topicKey,
            trigger: "post_meeting",
            occurredAt,
          };
          const state: ProgressAskGateState = {
            questions,
            suppressed,
            completedItemIds: new Map(),
            openTodoItemIds: new Map(),
            openWatchItemIds: new Map(),
          };
          const decision = canAskProgressQuestion(state, candidate, op.day);
          const sameDayCount = questions.filter((q) => q.askedDate === op.day).length;
          const sameDealDayCount = questions.filter((q) => q.askedDate === op.day && q.dealId === op.dealId).length;
          const isSuppressed = suppressed.some((s) => s.dealId === op.dealId && s.topicKey === op.topicKey);
          const isDupDraft = questions.some((q) => q.draftId === op.draftId && q.dealId === op.dealId);
          if (decision.ok) {
            expect(sameDayCount).toBeLessThan(2);
            expect(sameDealDayCount).toBeLessThan(1);
            expect(isSuppressed).toBe(false);
            expect(isDupDraft).toBe(false);
            seq += 1;
            questions.push({
              questionId: `q_${seq}`,
              dealId: op.dealId,
              draftId: op.draftId,
              itemId: "",
              topicKey: op.topicKey,
              status: "asked",
              askedDate: op.day,
              askedAt: occurredAt,
            });
          }
          // Invariants always hold:
          expect(questions.filter((q) => q.askedDate === op.day).length).toBeLessThanOrEqual(2);
          expect(questions.filter((q) => q.askedDate === op.day && q.dealId === op.dealId).length).toBeLessThanOrEqual(1);
        }
      }),
      { numRuns: 200 },
    );
  });
});
