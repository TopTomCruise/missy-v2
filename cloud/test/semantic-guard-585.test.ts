import { runInDurableObject } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { groundedText, materializeBrief, type BriefCandidate, type BriefPick } from "../src/briefPlan";
import { followedBy, keepModelReply, readReplyKind, type ChatReplyKind } from "../src/chatClaims";
import { askObjection, offered, rawOptions, readQuestionKind, type ChatQuestionKind } from "../src/chatOptions";
import { materializeChatPlan, type ChatContext } from "../src/chatProtocol";
import { dueWithinTable } from "../src/chatTodos";
import { decideDealUpdateApply, type DecideDealUpdateApplyInput } from "../src/dealUpdateApply";
import { parseDueText } from "../src/draftProtocol";
import {
  applyMailFollowUp,
  briefFollowUp,
  loadFollowUp,
  loadFollowUpEvalState,
  validateFollowUpSources,
} from "../src/mailFollowUp";
import {
  cleanMailSummary,
  isLegalDate,
  materializeFollowUp,
  readFollowUpDecision,
  type FollowUpDecision,
  type MailFollowUp,
  type RawMailFollowUp,
} from "../src/mailJudgement";
import { materializeMeetingPrep, type MeetingPrepContext } from "../src/meetingPrepPlan";
import type { SqlExecutor } from "../src/migrations";
import { maskPhones } from "../src/phoneMask";
import { mailSetup } from "./mail-support";
import { at } from "./morning-brief-support";
import { call, createDeal, makeApp, tokenFor, uniqueWorkspace } from "./support";

/**
 * 票 #585：語意決定與展示文案解耦護欄。
 * - 固定決定與資料，換同義文案／語言／標點，執行結果不變；固定文案改決定，結果跟決定走。
 * - 刻意植入關鍵字、問號或信心硬門檻變異時，不變性斷言必紅。
 * - 合法資料檢查（日期換算、格式、遮蔽、權限、來源核對）全過。
 * - 缺欄、過期、跨帳號、跨品牌、重送、寫入失敗不誤寫或報成功；單筆失敗不妨礙獨立操作。
 */

beforeEach(() => {
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(at("2030-03-10T10:00:00"));
});

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

const SOURCE_MAIL = { kind: "mail" as const, id: "mail_1", revision: 0 };

const WORDING_VARIANTS = [
  "週三補寄報價單",
  "可能週三？還沒確定，再看看",
  "已補報價嗎？",
  "搞定！已經寄出囉？",
  "Maybe Wednesday? Not sure yet.",
  "Quote already sent?!",
  "水曜日に再送予定？未確定です。",
  "週三，確認！！（暫定）",
] as const;

const BRIEF_DEAL = {
  dealId: "deal_alpha",
  brandId: "brand_alpha",
  brandName: "晴禾選品",
  dealName: "門市 POS",
  stage: "報價",
  lastContact: "2030-03-09",
};

const BRIEF_CANDIDATE: BriefCandidate = {
  ...BRIEF_DEAL,
  quietDays: 1,
  expectedClose: "",
  closePassedDays: 0,
  todos: [],
  records: ["2030-03-09 備註：已提供初步方案"],
  dontSuggest: [],
  removed: [],
  carried: "",
  sentNoReplyDays: null,
};

function baseApplyInput(overrides: Partial<DecideDealUpdateApplyInput> = {}): DecideDealUpdateApplyInput {
  return {
    suggestionId: "sug_585",
    dealId: "deal_a",
    brandId: "brand_a",
    status: "pending",
    expiresAt: "2030-03-17T00:00:00.000Z",
    items: [],
    facts: [],
    todos: [
      { todoId: "todo_1", dealId: "deal_a", revision: 2, finished: false },
      { todoId: "todo_2", dealId: "deal_a", revision: 1, finished: false },
    ],
    pendings: [],
    storedResults: null,
    nowMs: Date.parse("2030-03-10T10:00:00.000Z"),
    nextFactId: (index) => `fact_${index}`,
    nextTodoId: (index) => `todo_new_${index}`,
    ...overrides,
  };
}

function followUpOutcome(
  fn: (raw: RawMailFollowUp) => MailFollowUp | null,
  raw: RawMailFollowUp,
): { readonly kind: string; readonly dueDate: string } {
  const result = fn(raw);
  return { kind: result?.decision ?? "dropped", dueDate: result?.dueDate ?? "" };
}

function assertFollowUpInvariance(fn: (raw: RawMailFollowUp) => MailFollowUp | null): void {
  // 1. 固定決定（act + 2030-03-13）與來源，換任何文案／語言／標點／confidence，結果種類與日期不變。
  for (const wording of WORDING_VARIANTS) {
    const raw = {
      decision: "act" as const,
      dueDate: "2030-03-13",
      nextStep: wording,
      basis: wording,
      sources: [SOURCE_MAIL],
      confidence: 0.15,
    } as RawMailFollowUp;
    expect(followUpOutcome(fn, raw), `act wording=${wording}`).toEqual({
      kind: "act",
      dueDate: "2030-03-13",
    });
  }

  // 2. 固定同一句文案，只換模型決定，結果必須跟著決定走。
  const fixedText = "可能週三？還沒確定，已補報價嗎？";
  const cases: readonly { readonly decision: FollowUpDecision; readonly expectedKind: string; readonly expectedDue: string }[] = [
    { decision: "wait", expectedKind: "wait", expectedDue: "2030-03-13" },
    { decision: "act", expectedKind: "act", expectedDue: "2030-03-13" },
    { decision: "clear", expectedKind: "clear", expectedDue: "" },
    { decision: "keep", expectedKind: "keep", expectedDue: "" },
    { decision: "uncertain", expectedKind: "uncertain", expectedDue: "" },
    { decision: "none", expectedKind: "none", expectedDue: "" },
  ];
  for (const item of cases) {
    const raw = {
      decision: item.decision,
      dueDate: "2030-03-13",
      nextStep: fixedText,
      basis: fixedText,
      sources: [SOURCE_MAIL],
      confidence: 0.99,
    } as RawMailFollowUp;
    expect(followUpOutcome(fn, raw), `decision=${item.decision}`).toEqual({
      kind: item.expectedKind,
      dueDate: item.expectedDue,
    });
  }
}

describe("票 #585：行為不變性（承諾改期為第一例＋#499 既有入口）", () => {
  it("承諾改期 materializeFollowUp：換文案不變，改決定就跟著走", () => {
    assertFollowUpInvariance((raw) => {
      const parsed = readFollowUpDecision(raw);
      return materializeFollowUp(parsed);
    });
  });

  it("更新建議 decideDealUpdateApply：update_todo 改期與 close_todo 結案不看 quote/text 關鍵字", () => {
    for (const wording of WORDING_VARIANTS) {
      const rescheduled = decideDealUpdateApply(
        baseApplyInput({
          items: [{ kind: "update_todo", todoId: "todo_1", dueDate: "2030-03-18", quote: wording, baseRevision: 2 }],
        }),
      );
      expect(rescheduled.kind).toBe("apply");
      if (rescheduled.kind === "apply") {
        expect(rescheduled.changes).toEqual([
          expect.objectContaining({ kind: "update_todo", todoId: "todo_1", dueDate: "2030-03-18", revision: 3 }),
        ]);
      }
    }

    const fixedQuote = "已補報價嗎？可能下週再看。";
    const asUpdate = decideDealUpdateApply(
      baseApplyInput({
        items: [{ kind: "update_todo", todoId: "todo_1", dueDate: "2030-03-18", quote: fixedQuote, baseRevision: 2 }],
      }),
    );
    const asClose = decideDealUpdateApply(
      baseApplyInput({
        items: [{ kind: "close_todo", todoId: "todo_1", quote: fixedQuote, baseRevision: 2 }],
      }),
    );
    expect(asUpdate.kind === "apply" ? asUpdate.changes.map((c) => c.kind) : []).toEqual(["update_todo"]);
    expect(asClose.kind === "apply" ? asClose.changes.map((c) => c.kind) : []).toEqual(["close_todo"]);
  });

  it("對話改期 todo.changeDue 與 #499 replyKind／questionKind：結果只跟明確決定走", () => {
    const context: ChatContext = {
      now: new Date("2030-03-10T02:00:00Z"),
      brands: [{ brandId: "brand_1", displayName: "晴禾" }],
      currentBrandId: "brand_1",
      turns: [{ role: "user", text: "把補報價改到 2030-03-13" }],
    };
    const targets = new Map([
      [
        "t1",
        {
          todoId: "todo_1",
          name: "補報價",
          done: false,
          changed: false,
          dueDate: "2030-03-11",
          dueAt: "",
          revision: 1,
          dealId: "deal_1",
          draftId: "",
          brandIds: ["brand_1"],
          dealName: "門市方案",
        },
      ],
    ]);

    for (const wording of WORDING_VARIANTS) {
      const plan = materializeChatPlan(
        {
          actions: [{ action: "todo.changeDue", fields: { target: "t1", dueWords: "2030-03-13", dueDate: "2030-03-13" } }],
          reply: wording,
          replyKind: "completion",
          questionKind: "none",
        },
        context,
        { queried: false, cards: 0, targets },
      );
      expect(plan?.actions).toEqual([
        expect.objectContaining({ action: "todo.changeDue", todoId: "todo_1", dueDate: "2030-03-13" }),
      ]);
      expect(plan?.reply).toBe("");
      expect(plan?.doneReply).toBe("");
    }

    // 固定同一句文案，換 replyKind 與 questionKind，結果必須跟著明確欄位走。
    const fixedLine = "搞定？要不要現在寄出？";
    const ctxNoAction = { queried: false, hasActions: false, notesTodo: false };
    expect(keepModelReply(fixedLine, readReplyKind("cannot"), ctxNoAction)).toBe(fixedLine);
    expect(keepModelReply(fixedLine, readReplyKind("completion"), ctxNoAction)).toBe("");
    expect(keepModelReply(fixedLine, readReplyKind("none"), ctxNoAction)).toBe("");

    const lookup = { known: (code: string) => code === "b1" || code === "b2", codeNamed: () => null };
    const kinds: readonly [ChatQuestionKind, number][] = [
      ["choice", 2],
      ["pick_brand", 2],
      ["confirm_side_effect", 0],
      ["open", 0],
      ["none", 0],
    ];
    for (const [kind, expectedCount] of kinds) {
      const opts = offered(readQuestionKind(kind), rawOptions(["甲案", "乙案"], lookup, kind));
      expect(opts.length, `questionKind=${kind}`).toBe(expectedCount);
    }
    expect(askObjection({ questionKind: "choice", actions: [], options: [] }, { ...lookup, looked: () => false })).toBeNull();
    expect(askObjection({ questionKind: "pick_brand", actions: [], options: [] }, { ...lookup, looked: () => false })).not.toBeNull();

    // followedBy 只看明確 boolean，不猜問號。
    expect(followedBy("這句沒有問號", "請問是哪家？", { spokenIsQuestion: true, addedIsQuestion: true })).toBe("請問是哪家？");
    expect(followedBy("這句有問號？", "請問是哪家？", { spokenIsQuestion: false, addedIsQuestion: true })).toBe("這句有問號？請問是哪家？");
  });

  it("早報 briefPlan 與會前準備 meetingPrepPlan：只看 counterpartNoReply 明確欄位", () => {
    const neutralReason = "已提供初步方案";
    const allow = (pick: Partial<BriefPick>) =>
      materializeBrief(
        [{ dealId: BRIEF_DEAL.dealId, reason: neutralReason, nextStep: "明天確認", todoId: "", ...pick }],
        [BRIEF_CANDIDATE],
      )[0];

    expect(allow({ counterpartNoReply: false, nextStepCounterpartNoReply: false })?.reason).toBe(neutralReason);
    expect(allow({ counterpartNoReply: true, nextStepCounterpartNoReply: false })?.reason).not.toBe(neutralReason);
    expect(allow({ nextStepCounterpartNoReply: false })?.reason).not.toBe(neutralReason);

    // 即使文字裡帶「沒回覆」「已讀不回」，只要模型明確標 false 且無其他接地錯誤，程式不得用關鍵字改判。
    const fixedClaim = "對方尚未確認方案，我方未回覆報價";
    expect(groundedText(fixedClaim, BRIEF_CANDIDATE.records.join("\n"), 40, { counterpartNoReply: false, allowNoReply: false })).toBe(true);
    expect(groundedText(fixedClaim, BRIEF_CANDIDATE.records.join("\n"), 40, { counterpartNoReply: true, allowNoReply: false })).toBe(false);

    const prepCtx: MeetingPrepContext = {
      today: "2030-03-10",
      title: "晴禾門市 POS",
      confirmedDeal: BRIEF_DEAL,
      openDeals: [BRIEF_DEAL],
      records: [{ date: "2030-03-09", kind: "note", text: "已提供初步方案", draftId: "" }],
      questions: [],
      hasHistory: true,
    };
    const asAllowed = materializeMeetingPrep(prepCtx, {
      suggestedDeals: [],
      lastTalked: neutralReason,
      lastTalkedCounterpartNoReply: false,
      questionOrder: [],
    });
    const asBlocked = materializeMeetingPrep(prepCtx, {
      suggestedDeals: [],
      lastTalked: neutralReason,
      lastTalkedCounterpartNoReply: true,
      questionOrder: [],
    });
    expect(asAllowed.lastTalked?.estimated).toBe(true);
    expect(asBlocked.lastTalked?.estimated).toBe(false);
  });
});

describe("票 #585：反例變異（植入關鍵字／問號／信心硬門檻必紅）與合法資料檢查全過", () => {
  it("刻意植入關鍵字、問號或信心硬門檻翻轉決定時，不變性斷言必定失敗", () => {
    const keywordMutant = (raw: RawMailFollowUp): MailFollowUp | null => {
      if (raw.nextStep.includes("可能") || raw.nextStep.includes("還沒確定")) {
        return materializeFollowUp({ ...raw, decision: "uncertain" });
      }
      return materializeFollowUp(raw);
    };
    const questionMarkMutant = (raw: RawMailFollowUp): MailFollowUp | null => {
      if (/[?？]/.test(raw.nextStep)) {
        return materializeFollowUp({ ...raw, decision: "keep" });
      }
      return materializeFollowUp(raw);
    };
    const confidenceMutant = (raw: RawMailFollowUp): MailFollowUp | null => {
      const confidence = (raw as unknown as { confidence?: number }).confidence;
      if (typeof confidence === "number" && confidence < 0.8) return null;
      return materializeFollowUp(raw);
    };

    expect(() => assertFollowUpInvariance(keywordMutant)).toThrow();
    expect(() => assertFollowUpInvariance(questionMarkMutant)).toThrow();
    expect(() => assertFollowUpInvariance(confidenceMutant)).toThrow();
  });

  it("合法資料檢查（日期換算、格式、遮蔽、代碼）全過，非法資料仍擋下", () => {
    expect(isLegalDate("2030-03-13")).toBe(true);
    expect(isLegalDate("2030-02-30")).toBe(false);
    expect(isLegalDate("下週三")).toBe(false);

    expect(parseDueText("2030-03-13", "Asia/Taipei")).toEqual({ dueDate: "2030-03-13" });
    expect(parseDueText("2030-03-13T14:30", "Asia/Taipei")?.dueAt).toBe("2030-03-13T06:30:00.000Z");
    expect(parseDueText("not-a-date", "Asia/Taipei")).toBeNull();

    expect(dueWithinTable("2030-03-13", new Date("2030-03-10T02:00:00Z"))).toBe("2030-03-13");
    expect(dueWithinTable("2099-01-01", new Date("2030-03-10T02:00:00Z"))).toBe("");

    // 電話遮蔽、網址／信箱清理與記錄代碼格式白名單仍正常運作
    expect(maskPhones("聯絡電話 0912-345-678，預算 50000 元")).toBe("聯絡電話 〔電話〕，預算 50000 元");
    expect(cleanMailSummary("詳見 https://example.test 與 a@b.example 確認時程")).toBe("詳見 與 確認時程");
    const lookup = { known: (code: string) => code === "b1" || code === "d2", codeNamed: () => null };
    expect(rawOptions(["b1", "d2", "b99"], lookup, "pick_brand")).toEqual([{ code: "b1" }, { code: "d2" }]);
    expect(readReplyKind("invalid_value" as ChatReplyKind)).toBeUndefined();
    expect(readQuestionKind("invalid_value")).toBe("none");
  });
});

describe("票 #585：異常護欄（缺欄、過期、跨帳號、跨品牌、重送、寫入失敗、單筆失敗隔離）", () => {
  it("缺欄與怪格式一律 fail-closed，不誤寫或放行", () => {
    expect(readFollowUpDecision(null)).toBeNull();
    expect(readFollowUpDecision({ decision: "act" })).toEqual({
      decision: "act",
      dueDate: "",
      nextStep: "",
      basis: "",
      sources: [],
    });
    expect(materializeFollowUp(readFollowUpDecision({ decision: "act" }))).toBeNull();
    expect(materializeFollowUp({ decision: "act", dueDate: "2030-03-13", nextStep: "", basis: "有依據", sources: [SOURCE_MAIL] })).toBeNull();
    expect(materializeFollowUp({ decision: "act", dueDate: "2030-03-13", nextStep: "補報價", basis: "", sources: [SOURCE_MAIL] })).toBeNull();
    expect(materializeFollowUp({ decision: "act", dueDate: "2030-02-30", nextStep: "補報價", basis: "有依據", sources: [SOURCE_MAIL] })).toBeNull();
    expect(materializeFollowUp({ decision: "act", dueDate: "2030-03-13", nextStep: "補報價", basis: "有依據", sources: [] })).toBeNull();

    // 缺 counterpartNoReply 時 fail-closed
    expect(groundedText("已提供初步方案", "2030-03-09 備註：已提供初步方案", 40, {})).toBe(false);
    // 缺 replyKind 時 fail-closed
    expect(keepModelReply("已幫你改好", undefined, { queried: false, hasActions: false, notesTodo: false })).toBe("");
  });

  it("更新建議過期、重送與單筆失敗隔離：不誤寫或報成功，獨立可完成操作仍成功", () => {
    const expired = decideDealUpdateApply(
      baseApplyInput({
        expiresAt: "2030-03-10T09:59:59.000Z",
        items: [{ kind: "update_todo", todoId: "todo_1", dueDate: "2030-03-18", quote: "改到 3/18", baseRevision: 2 }],
      }),
    );
    expect(expired).toEqual({ kind: "expired" });

    const resent = decideDealUpdateApply(
      baseApplyInput({
        status: "applied",
        storedResults: [{ index: 0, applied: true, reason: null, previousFact: null }],
        items: [{ kind: "update_todo", todoId: "todo_1", dueDate: "2030-03-18", quote: "改到 3/18", baseRevision: 2 }],
      }),
    );
    expect(resent).toEqual({
      kind: "already_applied",
      results: [{ index: 0, applied: true, reason: null, previousFact: null }],
    });

    // 第一筆版本過期、第二筆非法日期、第三筆不在這一案、第四筆獨立合法改期、第五筆獨立合法新增
    const mixed = decideDealUpdateApply(
      baseApplyInput({
        items: [
          { kind: "update_todo", todoId: "todo_1", dueDate: "2030-03-18", quote: "改期 1", baseRevision: 99 },
          { kind: "update_todo", todoId: "todo_2", dueDate: "2030-02-30", quote: "怪日期", baseRevision: 1 },
          { kind: "close_todo", todoId: "todo_other_deal", quote: "別案待辦", baseRevision: 1 },
          { kind: "update_todo", todoId: "todo_2", dueDate: "2030-03-19", quote: "改期 2", baseRevision: 1 },
          { kind: "add_todo", text: "寄新版報價", quote: "寄新版報價", dueDate: "2030-03-20" },
        ],
      }),
    );
    expect(mixed.kind).toBe("apply");
    if (mixed.kind === "apply") {
      expect(mixed.results.map((r) => [r.index, r.applied, r.reason])).toEqual([
        [0, false, "target_changed"],
        [1, false, "target_changed"],
        [2, false, "target_not_in_deal"],
        [3, true, null],
        [4, true, null],
      ]);
      expect(mixed.changes.map((c) => c.kind)).toEqual(["update_todo", "add_todo"]);
    }
  });

  it("跨帳號隔離：別帳號讀取或建立資源拿不到本帳號商機", async () => {
    const app = makeApp();
    const wsA = uniqueWorkspace("ws_585_a");
    const wsB = uniqueWorkspace("ws_585_b");
    const tokenA = await tokenFor(wsA);
    const tokenB = await tokenFor(wsB);
    const dealA = await createDeal(app, tokenA, wsA, "cm_585_a", "會員方案");
    const readByB = await call(app, "GET", `/v1/deals/${dealA.dealId}`, { token: tokenB });
    expect(readByB.status).toBe(404);
  });

  it("applyMailFollowUp：seen=false、過期亂序事件、跨品牌 dealId、寫入失敗都不誤寫或報成功，重送冪等", async () => {
    const context = await mailSetup();
    const dealA = await context.deal("晴禾選品", "會員系統");
    const brandB = await context.brand("雲杉戶外");
    const noteAdded = await call(context.app, "POST", `/v1/deals/${dealA.dealId}/notes`, {
      token: context.token,
      json: { mutation: context.mutation(dealA.dealId), text: "答應 3/13 補報價", occurred_on: "2030-03-10" },
    });
    expect(noteAdded.status).toBe(200);

    const outcome = await runInDurableObject(context.stub, (_instance, state) => {
      const sql = state.storage.sql as unknown as SqlExecutor;
      const noteRow = sql.exec("SELECT note_id, revision FROM deal_note WHERE deal_id = ?", dealA.dealId).toArray()[0] as {
        note_id: string;
        revision: number;
      };
      const source = { kind: "note" as const, id: noteRow.note_id, revision: noteRow.revision };

      // 1. seen=false：不寫狀態也不標已評估
      const skippedUnseen = applyMailFollowUp(sql, {
        brandId: dealA.brandId,
        dealId: dealA.dealId,
        threadId: "th_1",
        messageId: "m_unseen",
        receivedMs: at("2030-03-10T10:00:00"),
        followUp: { decision: "act", dueDate: "2030-03-13", nextStep: "補報價", basis: "約定", sources: [source] },
        nowMs: at("2030-03-10T10:00:00"),
        seen: false,
      });
      const afterUnseen = loadFollowUp(sql, dealA.dealId);
      const evalAfterUnseen = loadFollowUpEvalState(sql, dealA.dealId);

      // 2. 跨品牌：brandB + dealA + dealA 的 note 來源必須擋下
      const crossBrandValid = validateFollowUpSources(sql, brandB, dealA.dealId, [source]);
      const skippedCrossBrand = applyMailFollowUp(sql, {
        brandId: brandB,
        dealId: dealA.dealId,
        threadId: "th_x",
        messageId: "m_cross",
        receivedMs: at("2030-03-10T10:00:00"),
        followUp: { decision: "act", dueDate: "2030-03-13", nextStep: "誤寫", basis: "跨品牌", sources: [source] },
        nowMs: at("2030-03-10T10:00:00"),
      });
      const afterCrossBrand = loadFollowUp(sql, dealA.dealId);

      // 3. 合法寫入 + 重送同一事件：冪等收斂且回 true
      const freshMs = at("2030-03-10T12:00:00");
      const firstWrite = applyMailFollowUp(sql, {
        brandId: dealA.brandId,
        dealId: dealA.dealId,
        threadId: "th_1",
        messageId: "m_new",
        receivedMs: freshMs,
        followUp: { decision: "act", dueDate: "2030-03-15", nextStep: "週五補報價", basis: "確認改期", sources: [source] },
        nowMs: freshMs,
      });
      const resendWrite = applyMailFollowUp(sql, {
        brandId: dealA.brandId,
        dealId: dealA.dealId,
        threadId: "th_1",
        messageId: "m_new",
        receivedMs: freshMs,
        followUp: { decision: "act", dueDate: "2030-03-15", nextStep: "週五補報價", basis: "確認改期", sources: [source] },
        nowMs: freshMs,
      });
      const evalAfterFresh = loadFollowUpEvalState(sql, dealA.dealId)?.contextHash ?? "";

      // 4. 亂序舊信（update 與 clear）：不能覆蓋新提醒，且不能回 true 假報成功
      const staleMs = at("2030-03-10T09:00:00");
      const staleUpdate = applyMailFollowUp(sql, {
        brandId: dealA.brandId,
        dealId: dealA.dealId,
        threadId: "th_1",
        messageId: "m_old",
        receivedMs: staleMs,
        followUp: { decision: "wait", dueDate: "2030-03-11", nextStep: "舊提醒", basis: "舊信", sources: [source] },
        nowMs: staleMs + 1000,
      });
      const staleClear = applyMailFollowUp(sql, {
        brandId: dealA.brandId,
        dealId: dealA.dealId,
        threadId: "th_1",
        messageId: "m_old_clear",
        receivedMs: staleMs,
        followUp: { decision: "clear", dueDate: "", nextStep: "", basis: "", sources: [source] },
        nowMs: staleMs + 2000,
      });
      const afterStale = briefFollowUp(sql, dealA.brandId, dealA.dealId, "2030-03-10");

      // 5. 寫入失敗：交易拋錯時回滾，不殘留半寫狀態也不報成功
      let threw = false;
      const failingSql: SqlExecutor = {
        exec(query, ...bindings) {
          if (query.trimStart().startsWith("INSERT INTO mail_followup")) {
            throw new Error("simulated disk write failure");
          }
          return sql.exec(query, ...bindings);
        },
      };
      try {
        state.storage.transactionSync(() => {
          applyMailFollowUp(failingSql, {
            brandId: dealA.brandId,
            dealId: dealA.dealId,
            threadId: "th_1",
            messageId: "m_fail",
            receivedMs: at("2030-03-10T15:00:00"),
            followUp: { decision: "wait", dueDate: "2030-03-20", nextStep: "寫入失敗", basis: "測試", sources: [source] },
            nowMs: at("2030-03-10T15:00:00"),
          });
        });
      } catch {
        threw = true;
      }
      const afterFail = briefFollowUp(sql, dealA.brandId, dealA.dealId, "2030-03-10");

      return {
        skippedUnseen,
        afterUnseen,
        evalAfterUnseen,
        crossBrandValid,
        skippedCrossBrand,
        afterCrossBrand,
        firstWrite,
        resendWrite,
        evalAfterFresh,
        staleUpdate,
        staleClear,
        afterStale,
        threw,
        afterFail,
      };
    });

    expect(outcome.skippedUnseen).toBe(false);
    expect(outcome.afterUnseen).toBeNull();
    expect(outcome.evalAfterUnseen).toBeNull();

    expect(outcome.crossBrandValid).toBe(false);
    expect(outcome.skippedCrossBrand).toBe(false);
    expect(outcome.afterCrossBrand).toBeNull();

    expect(outcome.firstWrite).toBe(true);
    expect(outcome.resendWrite).toBe(true);
    expect(outcome.evalAfterFresh).not.toBe("");

    expect(outcome.staleUpdate).toBe(false);
    expect(outcome.staleClear).toBe(false);
    expect(outcome.afterStale).toMatchObject({ action: "act", dueDate: "2030-03-15", nextStep: "週五補報價" });

    expect(outcome.threw).toBe(true);
    expect(outcome.afterFail).toMatchObject({ action: "act", dueDate: "2030-03-15", nextStep: "週五補報價" });
  });
});
