import { fromJson, type JsonValue } from "@bufbuild/protobuf";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import baselineRaw from "../../contract/vectors/cross-platform-baseline.json?raw";
import { MorningBriefSchema } from "../../contract/gen/ts/missy/v2/brief_pb.js";
import { BrandAssignmentResultSchema } from "../../contract/gen/ts/missy/v2/brand_pb.js";
import { ChatTodoChangeDueSchema } from "../../contract/gen/ts/missy/v2/chat_pb.js";
import { ReceiptSchema, ReceiptStatus } from "../../contract/gen/ts/missy/v2/mutation_pb.js";
import { TodoActionSchema, TodoCardSchema } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import { FIXED_DRAFT_PLAN } from "../src/providers/llm";
import { createFakeProviders } from "../src/providers/index";
import { at, overnight, setup, stubModel } from "./morning-brief-support";
import {
  call,
  createDeal,
  createDraft,
  makeApp,
  tokenFor,
  uniqueWorkspace,
  type BrandAssignmentResultJson,
  type BrandJson,
  type DealSnapshotJson,
  type DraftJson,
  type ReceiptJson,
} from "./support";

interface BaselineCase {
  readonly id: string;
  readonly journey: "brief_todo" | "meeting_reassign" | "todo_reschedule";
  readonly category: string;
  readonly input: Record<string, unknown>;
  readonly expect: Record<string, unknown>;
}

interface BaselineVector {
  readonly ticket: number;
  readonly platforms: Record<string, { readonly status: string; readonly test: string | null }>;
  readonly cases: readonly BaselineCase[];
}

const baseline = JSON.parse(baselineRaw) as BaselineVector;

function caseOf(id: string): BaselineCase {
  const found = baseline.cases.find((item) => item.id === id);
  if (found === undefined) throw new Error(`找不到基準案例：${id}`);
  return found;
}

function localDateInZone(isoInstant: string, timeZone: string): string {
  const parts = new Intl.DateTimeFormat("en-CA", {
    timeZone,
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
  }).formatToParts(new Date(isoInstant));
  const value = (type: string): string => parts.find((part) => part.type === type)?.value ?? "";
  return `${value("year")}-${value("month")}-${value("day")}`;
}

interface PolicyHandlers {
  readonly isReceiptSuccess: (status: ReceiptStatus) => boolean;
  readonly resolveDueDate: (isoInstant: string, timeZone: string) => string;
  readonly acceptStaleWrite: boolean;
}

/** 對單一契約基準案例群組檢查關鍵語意，失敗時精準指出哪個 case.id 與哪個欄位不一致。 */
function verifyPolicy(handlers: PolicyHandlers): string[] {
  const mismatches: string[] = [];

  for (const entry of baseline.cases) {
    if (entry.category === "unknown_status") {
      const raw = (entry.input["receipt_unspecified"] ??
        (entry.input["result_unspecified"] as Record<string, unknown> | undefined)?.["receipt"]) as JsonValue;
      const receipt = fromJson(ReceiptSchema, raw);
      const got = handlers.isReceiptSuccess(receipt.status);
      const want = entry.expect["treat_as_success"];
      if (got !== want) mismatches.push(`${entry.id}: treat_as_success expected=${String(want)} got=${String(got)}`);
    }

    if (entry.id === "reschedule-timezone-due-at") {
      const todo = fromJson(TodoCardSchema, entry.input["todo"] as JsonValue);
      const dueAt = todo.due?.dueAt;
      const iso = dueAt === undefined ? "" : new Date(Number(dueAt.seconds) * 1000 + Math.floor(dueAt.nanos / 1e6)).toISOString();
      const tz = String(entry.input["timezone"]);
      const got = handlers.resolveDueDate(iso, tz);
      const want = String(entry.expect["local_date_taipei"]);
      if (got !== want) mismatches.push(`${entry.id}: local_date_taipei expected=${want} got=${got}`);
    }

    if (entry.category === "late_response") {
      const got = handlers.acceptStaleWrite ? "RECEIPT_STATUS_APPLIED" : "RECEIPT_STATUS_CONFLICT";
      const want = String(entry.expect["receipt_status"]);
      if (got !== want) mismatches.push(`${entry.id}: receipt_status expected=${want} got=${got}`);
    }
  }

  return mismatches;
}

function strictIsReceiptSuccess(status: ReceiptStatus): boolean {
  return status === ReceiptStatus.APPLIED;
}

function withMutation(
  raw: Record<string, unknown>,
  workspace: string,
  entityId: string,
  clientMutationId?: string,
  baseRevision?: string,
): Record<string, unknown> {
  const clone = structuredClone(raw);
  const mutation = clone["mutation"] as Record<string, unknown>;
  mutation["workspace_id"] = workspace;
  mutation["entity_id"] = entityId;
  if (clientMutationId !== undefined) mutation["client_mutation_id"] = clientMutationId;
  if (baseRevision !== undefined) mutation["base_revision"] = baseRevision;
  return clone;
}

describe("雙平台契約基準（#644）在雲端重播", () => {
  it("基準檔版本、平台清單與 iOS 未驗證標記正確", () => {
    expect(baseline.ticket).toBe(644);
    expect(baseline.platforms["cloud"]?.status).toBe("verified");
    expect(baseline.platforms["android"]?.status).toBe("verified");
    expect(baseline.platforms["ios"]?.status).toBe("unverified");
    expect(baseline.platforms["ios"]?.test).toBeNull();
  });

  it("待辦先追：舊版忽略新欄位、缺欄位不硬塞日期、未知列舉被嚴格解析擋下", () => {
    const legacyCase = caseOf("brief-legacy-additive-fields");
    const brief = fromJson(MorningBriefSchema, legacyCase.input["brief"] as JsonValue, { ignoreUnknownFields: true });
    expect(brief.day).toBe(legacyCase.expect["day"]);
    expect(brief.items).toHaveLength(Number(legacyCase.expect["item_count"]));
    expect(brief.items[0]?.itemId).toBe(legacyCase.expect["item_id"]);

    const missingCase = caseOf("brief-missing-optional-fields");
    const minimalTodo = fromJson(TodoCardSchema, missingCase.input["todo"] as JsonValue);
    expect(minimalTodo.reminderTitle).toBe("");
    expect(minimalTodo.due).toBeUndefined();

    const unknownCase = caseOf("brief-unknown-status");
    const unspecified = fromJson(ReceiptSchema, unknownCase.input["receipt_unspecified"] as JsonValue);
    expect(strictIsReceiptSuccess(unspecified.status)).toBe(unknownCase.expect["treat_as_success"]);
    expect(() => fromJson(ReceiptSchema, unknownCase.input["receipt_future_enum"] as JsonValue)).toThrow(/enum/);
    const compatFuture = fromJson(ReceiptSchema, unknownCase.input["receipt_future_enum"] as JsonValue, {
      ignoreUnknownFields: true,
    });
    expect(compatFuture.status).toBe(ReceiptStatus.UNSPECIFIED);
    expect(strictIsReceiptSuccess(compatFuture.status)).toBe(false);
  });

  describe("待辦先追（#625 基準）實跑雲端 API", () => {
    beforeEach(() => {
      vi.useFakeTimers({ toFake: ["Date"] });
      vi.setSystemTime(at("2030-03-09T12:00:00"));
    });

    afterEach(() => {
      vi.useRealTimers();
      vi.unstubAllGlobals();
    });

    it("有 todo 拒走 brief REMOVE、左滑不改期限且冪等、無 todo 用 brief-add 去重、移除後稍後不復活、晚到衝突", async () => {
      const ctx = await setup();
      const withTodoDeal = await ctx.deal("晴禾選品", "五店擴點");
      const todoId = await ctx.todo(withTodoDeal.dealId, "寄案例給林經理", "2026-12-18");
      const noTodoDeal = await ctx.deal("山霧設計", "品牌官網");
      await ctx.note(noTodoDeal.dealId, "寄出介紹", "2030-03-04");

      stubModel(() => [
        { dealId: withTodoDeal.dealId, reason: "逾期 2 天", nextStep: "寄案例給林經理", todoId },
        { dealId: noTodoDeal.dealId, reason: "6 天沒有新往來", nextStep: "打電話問報價看得如何" },
      ]);
      await overnight(ctx);

      const brief = await ctx.brief();
      const withTodoItem = brief.items?.find((item) => item.todo?.todoId === todoId);
      const noTodoItem = brief.items?.find((item) => item.dealId === noTodoDeal.dealId);
      expect(withTodoItem).toBeDefined();
      expect(noTodoItem).toBeDefined();
      if (!withTodoItem || !noTodoItem) throw new Error("早報缺少合成案例項目");

      // brief-open-with-todo：有 todo 的早報卡拒絕 brief REMOVE
      const openCase = caseOf("brief-open-with-todo");
      const removeWithTodo = await ctx.act(withTodoItem.itemId, "REMOVE");
      expect(removeWithTodo.status).toBe(openCase.expect["http_status"]);
      expect(removeWithTodo.body.error?.code).toBe(openCase.expect["error_code"]);

      // brief-snooze-keeps-due：左滑稍後不改待辦期限，重送冪等
      const snoozeCase = caseOf("brief-snooze-keeps-due");
      const snooze1 = await ctx.act(withTodoItem.itemId, "SNOOZE", {}, "cm_brief_snooze_1");
      const snooze2 = await ctx.act(withTodoItem.itemId, "SNOOZE", {}, "cm_brief_snooze_1");
      expect(snooze1.body.status).toBe(snoozeCase.expect["receipt_status"]);
      expect(snooze2.body).toEqual(snooze1.body);
      const afterSnoozeBrief = await ctx.brief();
      expect(afterSnoozeBrief.snoozedTodoIds).toContain(todoId);
      const dealAfterSnooze = await call<DealSnapshotJson>(ctx.app, "GET", `/v1/deals/${withTodoDeal.dealId}`, { token: ctx.token });
      expect(dealAfterSnooze.body.todos.find((t) => t.todoId === todoId)?.due?.dueDate).toBe(snoozeCase.expect["keeps_due_date"]);

      // brief-duplicate-add-idempotent：固定 brief-add:<item_id> 建待辦只會有一筆
      const dupAddCase = caseOf("brief-duplicate-add-idempotent");
      const dupKey = `brief-add:${noTodoItem.itemId}`;
      const createInput = dupAddCase.input["create_request"] as Record<string, unknown>;
      const firstCreate = await call<{ receipt: ReceiptJson; todo: { todoId: string; due?: { dueDate?: string; dueAt?: string } } }>(
        ctx.app,
        "POST",
        `/v1/deals/${noTodoDeal.dealId}/todos`,
        { token: ctx.token, json: withMutation(createInput, ctx.workspace, noTodoDeal.dealId, dupKey, "0") },
      );
      const secondCreate = await call<{ receipt: ReceiptJson; todo: { todoId: string } }>(
        ctx.app,
        "POST",
        `/v1/deals/${noTodoDeal.dealId}/todos`,
        { token: ctx.token, json: withMutation(createInput, ctx.workspace, noTodoDeal.dealId, dupKey, "0") },
      );
      expect(firstCreate.body.receipt.status).toBe(dupAddCase.expect["receipt_status"]);
      expect(secondCreate.body.todo.todoId).toBe(firstCreate.body.todo.todoId);
      expect(firstCreate.body.todo.due?.dueDate).toBe(dupAddCase.expect["due_date"]);
      expect(firstCreate.body.todo.due?.dueAt).toBeUndefined();
      const noTodoSnapshot = await call<DealSnapshotJson>(ctx.app, "GET", `/v1/deals/${noTodoDeal.dealId}`, { token: ctx.token });
      expect(noTodoSnapshot.body.todos).toHaveLength(Number(dupAddCase.expect["created_count"]));

      // brief-remove-no-todo-then-snooze：移除後再稍後不復活
      const removeCase = caseOf("brief-remove-no-todo-then-snooze");
      const removed = await ctx.act(noTodoItem.itemId, "REMOVE");
      expect(removed.body.status).toBe(removeCase.expect["remove_status"]);
      const lateSnooze = await ctx.act(noTodoItem.itemId, "SNOOZE");
      expect(lateSnooze.body.status).toBe("RECEIPT_STATUS_CONFLICT");
      expect((await ctx.brief()).items?.some((item) => item.itemId === noTodoItem.itemId) ?? false).toBe(false);

      // brief-late-response-conflict：待辦被他處完成後，舊版本稍後拿到 CONFLICT 且維持 DONE
      const lateCase = caseOf("brief-late-response-conflict");
      const completed = await ctx.todoAction(todoId, "TODO_ACTION_KIND_COMPLETE");
      expect(completed.status).toBe(200);
      const stale = await call<ReceiptJson>(ctx.app, "POST", `/v1/todos/${todoId}/actions`, {
        token: ctx.token,
        json: withMutation(lateCase.input["stale_action"] as Record<string, unknown>, ctx.workspace, todoId, "cm_brief_todo_stale", "1"),
      });
      expect(stale.body.status).toBe(lateCase.expect["receipt_status"]);
      expect(stale.body.conflicts[0]?.field).toBe(lateCase.expect["conflict_field"]);
      const finalDeal = await call<DealSnapshotJson>(ctx.app, "GET", `/v1/deals/${withTodoDeal.dealId}`, { token: ctx.token });
      expect(finalDeal.body.todos.find((t) => t.todoId === todoId)?.state).toBe(lateCase.expect["preserves_server_state"]);
    });
  });

  it("會議改歸（#588 基準）：搬移、重放、晚到衝突、反向復原、跨租戶拒絕、缺欄位與未知狀態", async () => {
    const workspace = uniqueWorkspace("ws_base_reassign");
    const token = await tokenFor(workspace);
    const otherWorkspace = uniqueWorkspace("ws_base_other");
    const otherToken = await tokenFor(otherWorkspace);
    const setupApp = makeApp();

    const brandFrom = (
      await call<BrandJson>(setupApp, "POST", "/v1/brands", {
        token,
        json: { request_id: "req_base_from", display_name: "晴禾選品" },
      })
    ).body;
    const brandTo = (
      await call<BrandJson>(setupApp, "POST", "/v1/brands", {
        token,
        json: { request_id: "req_base_to", display_name: "山霧設計" },
      })
    ).body;
    const otherBrand = (
      await call<BrandJson>(setupApp, "POST", "/v1/brands", {
        token: otherToken,
        json: { request_id: "req_base_other", display_name: "他租戶品牌" },
      })
    ).body;
    const dealFrom = await createDeal(setupApp, token, workspace, "cm_base_deal_from", "五店擴點", brandFrom.brandId);

    const app = makeApp({
      providers: createFakeProviders({ llm: { plan: { ...FIXED_DRAFT_PLAN, dealId: dealFrom.dealId } } }),
    });
    const draft = await createDraft(app, token, "rec_base_reassign", brandFrom.brandId);
    expect(draft.todos.length).toBeGreaterThan(0);

    // reassign-brand-moves-items & reassign-brand-missing-optional
    const moveCase = caseOf("reassign-brand-moves-items");
    const movePayload = {
      ...withMutation(moveCase.input["assign"] as Record<string, unknown>, workspace, draft.draftId),
      brand_id: brandTo.brandId,
    };
    const moved = await call<BrandAssignmentResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/brand-assignments`, {
      token,
      json: movePayload,
    });
    expect(moved.status).toBe(200);
    expect(moved.body.receipt.status).toBe(moveCase.expect["receipt_status"]);
    expect(moved.body.receipt.revision).toBe(moveCase.expect["revision"]);
    expect(moved.body.previousBrandId).toBe(brandFrom.brandId);
    expect(moved.body.previousDealId).toBe(dealFrom.dealId);

    const movedDraft = (await call<DraftJson>(app, "GET", `/v1/drafts/${draft.draftId}`, { token })).body;
    expect(movedDraft.dealId ?? "").toBe("");
    const emptiedDeal = (await call<DealSnapshotJson>(app, "GET", `/v1/deals/${dealFrom.dealId}`, { token })).body;
    expect(emptiedDeal.draftIds ?? []).toEqual([]);
    expect(emptiedDeal.todos ?? []).toEqual([]);

    // reassign-brand-duplicate-replay
    const replayCase = caseOf("reassign-brand-duplicate-replay");
    const replayed = await call<BrandAssignmentResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/brand-assignments`, {
      token,
      json: movePayload,
    });
    expect(replayed.body.receipt.status).toBe(replayCase.expect["receipt_status"]);
    expect(replayed.body.receipt.revision).toBe(replayCase.expect["revision"]);
    expect(replayed.body).toEqual(moved.body);

    // reassign-brand-late-conflict
    const lateCase = caseOf("reassign-brand-late-conflict");
    const stale = await call<BrandAssignmentResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/brand-assignments`, {
      token,
      json: {
        ...withMutation(lateCase.input["stale"] as Record<string, unknown>, workspace, draft.draftId),
        brand_id: brandFrom.brandId,
      },
    });
    expect(stale.body.receipt.status).toBe(lateCase.expect["receipt_status"]);
    expect(stale.body.receipt.revision).toBe(lateCase.expect["server_revision"]);
    expect(stale.body.receipt.conflicts[0]?.field).toBe(lateCase.expect["conflict_field"]);

    // reassign-brand-other-tenant-rejected
    const otherCase = caseOf("reassign-brand-other-tenant-rejected");
    const crossTenant = await call(app, "POST", `/v1/drafts/${draft.draftId}/brand-assignments`, {
      token,
      json: {
        ...withMutation(otherCase.input["assign"] as Record<string, unknown>, workspace, draft.draftId, "cm_reassign_other_tenant", "2"),
        brand_id: otherBrand.brandId,
      },
    });
    expect(otherCase.expect["http_status_one_of"] as number[]).toContain(crossTenant.status);

    // reassign-brand-cross-deal-and-undo
    const undoCase = caseOf("reassign-brand-cross-deal-and-undo");
    const undone = await call<BrandAssignmentResultJson>(app, "POST", `/v1/drafts/${draft.draftId}/brand-assignments`, {
      token,
      json: {
        ...withMutation(undoCase.input["undo"] as Record<string, unknown>, workspace, draft.draftId),
        brand_id: moved.body.previousBrandId,
        restore_deal_id: moved.body.previousDealId,
      },
    });
    expect(undone.body.receipt.status).toBe(undoCase.expect["receipt_status"]);
    expect(undone.body.receipt.revision).toBe(undoCase.expect["revision"]);
    const restoredDeal = (await call<DealSnapshotJson>(app, "GET", `/v1/deals/${dealFrom.dealId}`, { token })).body;
    expect(restoredDeal.draftIds).toEqual([draft.draftId]);
    expect(restoredDeal.todos).toHaveLength(draft.todos.length);

    // reassign-brand-legacy-additive & reassign-brand-unknown-status
    const legacyCase = caseOf("reassign-brand-legacy-additive");
    const legacyParsed = fromJson(BrandAssignmentResultSchema, legacyCase.input["result"] as JsonValue, {
      ignoreUnknownFields: true,
    });
    expect(legacyParsed.previousBrandId).toBe(legacyCase.expect["previous_brand_id"]);
    expect(legacyParsed.previousDealId).toBe(legacyCase.expect["previous_deal_id"]);

    const unknownCase = caseOf("reassign-brand-unknown-status");
    const unknownParsed = fromJson(BrandAssignmentResultSchema, unknownCase.input["result_unspecified"] as JsonValue);
    expect(strictIsReceiptSuccess(unknownParsed.receipt?.status ?? ReceiptStatus.UNSPECIFIED)).toBe(false);
    expect(() => fromJson(BrandAssignmentResultSchema, unknownCase.input["result_future_enum"] as JsonValue)).toThrow(/enum/);
    const compatFuture = fromJson(BrandAssignmentResultSchema, unknownCase.input["result_future_enum"] as JsonValue, {
      ignoreUnknownFields: true,
    });
    expect(compatFuture.receipt?.status).toBe(ReceiptStatus.UNSPECIFIED);
    expect(strictIsReceiptSuccess(compatFuture.receipt?.status ?? ReceiptStatus.UNSPECIFIED)).toBe(false);
  });

  it("待辦改期（#521 對照基準）：純日期、時區換算、重放、衝突、無效組合、清除復原、已完成拒絕", async () => {
    const workspace = uniqueWorkspace("ws_base_reschedule");
    const token = await tokenFor(workspace);
    const app = makeApp();
    const deal = await createDeal(app, token, workspace, "cm_base_reschedule_deal", "五店擴點");
    const created = await call<{ todo: { todoId: string; revision: string } }>(app, "POST", `/v1/deals/${deal.dealId}/todos`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_base_seed_todo", entity_id: deal.dealId, base_revision: "0" },
        text: "寄出報價單",
        due_date: "",
      },
    });
    const todoId = created.body.todo.todoId;

    // reschedule-invalid-combos-rejected
    const invalidCase = caseOf("reschedule-invalid-combos-rejected");
    for (const key of ["both_date_and_at", "clear_with_date", "invalid_calendar_date"]) {
      const bad = await call<{ error?: { code: string } }>(app, "POST", `/v1/todos/${todoId}/actions`, {
        token,
        json: withMutation(invalidCase.input[key] as Record<string, unknown>, workspace, todoId),
      });
      expect(bad.status, key).toBe(invalidCase.expect["http_status"]);
      expect(bad.body.error?.code, key).toBe(invalidCase.expect["error_code"]);
    }

    // reschedule-date-only
    const dateCase = caseOf("reschedule-date-only");
    const datePayload = withMutation(dateCase.input["action"] as Record<string, unknown>, workspace, todoId);
    const first = await call<ReceiptJson>(app, "POST", `/v1/todos/${todoId}/actions`, { token, json: datePayload });
    expect(first.body.status).toBe(dateCase.expect["receipt_status"]);
    expect(first.body.revision).toBe(dateCase.expect["revision"]);

    // reschedule-duplicate-replay
    const replayCase = caseOf("reschedule-duplicate-replay");
    const replay = await call<ReceiptJson>(app, "POST", `/v1/todos/${todoId}/actions`, { token, json: datePayload });
    expect(replay.body).toEqual(first.body);
    expect(replay.body.revision).toBe(replayCase.expect["revision"]);

    const afterDate = (await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token })).body.todos.find(
      (t) => t.todoId === todoId,
    );
    expect(afterDate?.due?.state).toBe(dateCase.expect["due_state"]);
    expect(afterDate?.due?.dueDate).toBe(dateCase.expect["due_date"]);
    expect(afterDate?.due?.dueAt).toBeUndefined();
    expect(afterDate?.due?.source).toBe(dateCase.expect["due_source"]);

    // reschedule-late-conflict
    const lateCase = caseOf("reschedule-late-conflict");
    const late = await call<ReceiptJson>(app, "POST", `/v1/todos/${todoId}/actions`, {
      token,
      json: withMutation(lateCase.input["stale_action"] as Record<string, unknown>, workspace, todoId),
    });
    expect(late.body.status).toBe(lateCase.expect["receipt_status"]);
    expect(late.body.conflicts[0]?.field).toBe(lateCase.expect["conflict_field"]);
    const stillDate = (await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token })).body.todos.find(
      (t) => t.todoId === todoId,
    );
    expect(stillDate?.due?.dueDate).toBe(lateCase.expect["preserves_due_date"]);

    // reschedule-clear-due-undo
    const clearCase = caseOf("reschedule-clear-due-undo");
    const cleared = await call<ReceiptJson>(app, "POST", `/v1/todos/${todoId}/actions`, {
      token,
      json: withMutation(clearCase.input["undo_action"] as Record<string, unknown>, workspace, todoId),
    });
    expect(cleared.body.status).toBe(clearCase.expect["receipt_status"]);
    expect(cleared.body.revision).toBe(clearCase.expect["revision"]);
    const afterClear = (await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token })).body.todos.find(
      (t) => t.todoId === todoId,
    );
    expect(afterClear?.due?.state).toBe(clearCase.expect["due_state"]);
    expect(afterClear?.due?.dueDate ?? "").toBe("");
    expect(afterClear?.due?.dueAt).toBeUndefined();

    // reschedule-missing-optional
    const missingCase = caseOf("reschedule-missing-optional");
    const minimalRes = await call<ReceiptJson>(app, "POST", `/v1/todos/${todoId}/actions`, {
      token,
      json: withMutation(missingCase.input["action"] as Record<string, unknown>, workspace, todoId, "cm_reschedule_minimal_action", "3"),
    });
    expect(minimalRes.body.status).toBe(missingCase.expect["receipt_status"]);
    const afterMinimal = (await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token })).body.todos.find(
      (t) => t.todoId === todoId,
    );
    expect(afterMinimal?.due?.dueDate).toBe(missingCase.expect["due_date"]);
    expect(afterMinimal?.due?.dueAt).toBeUndefined();

    // reschedule-done-todo-rejected
    const doneCase = caseOf("reschedule-done-todo-rejected");
    const completed = await call<ReceiptJson>(app, "POST", `/v1/todos/${todoId}/actions`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_base_done", entity_id: todoId, base_revision: "4" },
        kind: "TODO_ACTION_KIND_COMPLETE",
      },
    });
    expect(completed.body.status).toBe("RECEIPT_STATUS_APPLIED");
    const onDone = await call<ReceiptJson>(app, "POST", `/v1/todos/${todoId}/actions`, {
      token,
      json: withMutation(doneCase.input["action"] as Record<string, unknown>, workspace, todoId, "cm_reschedule_done_todo", "5"),
    });
    expect(onDone.body.status).toBe(doneCase.expect["receipt_status"]);
    const afterDone = (await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token })).body.todos.find(
      (t) => t.todoId === todoId,
    );
    expect(afterDone?.state).toBe(doneCase.expect["preserves_state"]);

    // reschedule-timezone-due-at
    const tzCase = caseOf("reschedule-timezone-due-at");
    const tzTodo = fromJson(TodoCardSchema, tzCase.input["todo"] as JsonValue);
    const dueAt = tzTodo.due?.dueAt;
    expect(dueAt).toBeDefined();
    const iso = new Date(Number(dueAt!.seconds) * 1000 + Math.floor(dueAt!.nanos / 1e6)).toISOString();
    expect(localDateInZone(iso, String(tzCase.input["timezone"]))).toBe(tzCase.expect["local_date_taipei"]);
    expect(localDateInZone(iso, "UTC")).toBe(tzCase.expect["local_date_utc"]);

    // reschedule-legacy-additive & reschedule-unknown-status
    const legacyCase = caseOf("reschedule-legacy-additive");
    const changeDue = fromJson(ChatTodoChangeDueSchema, legacyCase.input["change_due"] as JsonValue, {
      ignoreUnknownFields: true,
    });
    expect(changeDue.todoId).toBe(legacyCase.expect["todo_id"]);
    expect(changeDue.dueDate).toBe(legacyCase.expect["due_date"]);
    expect(changeDue.previousDueDate).toBe(legacyCase.expect["previous_due_date"]);
    expect(changeDue.baseRevision).toBe(BigInt(String(legacyCase.expect["base_revision"])));

    const unknownCase = caseOf("reschedule-unknown-status");
    const unknownParsed = fromJson(ReceiptSchema, unknownCase.input["receipt_unspecified"] as JsonValue);
    expect(strictIsReceiptSuccess(unknownParsed.status)).toBe(false);
    expect(() => fromJson(ReceiptSchema, unknownCase.input["receipt_future_enum"] as JsonValue)).toThrow(/enum/);
    const compatFuture = fromJson(ReceiptSchema, unknownCase.input["receipt_future_enum"] as JsonValue, {
      ignoreUnknownFields: true,
    });
    expect(compatFuture.status).toBe(ReceiptStatus.UNSPECIFIED);
    expect(strictIsReceiptSuccess(compatFuture.status)).toBe(false);
    fromJson(TodoActionSchema, datePayload as JsonValue);
  });

  it("反例測試（先紅後綠）：刻意把未知狀態當成功、錯用 UTC 日期或接受過時寫入，都能精準指出哪幾筆不一致", () => {
    // 基準實作：零不一致
    expect(
      verifyPolicy({
        isReceiptSuccess: strictIsReceiptSuccess,
        resolveDueDate: localDateInZone,
        acceptStaleWrite: false,
      }),
    ).toEqual([]);

    // 反例 1：把 RECEIPT_STATUS_UNSPECIFIED 當成功（模擬 ChatBrandMove.kt:82 / OnlineActions.kt:365 缺口）
    const unknownAsSuccess = verifyPolicy({
      isReceiptSuccess: (status) => status !== ReceiptStatus.CONFLICT,
      resolveDueDate: localDateInZone,
      acceptStaleWrite: false,
    });
    expect(unknownAsSuccess.map((line) => line.split(":")[0])).toEqual([
      "brief-unknown-status",
      "reassign-brand-unknown-status",
      "reschedule-unknown-status",
    ]);

    // 反例 2：錯把 UTC 時刻直接切片成日期（2026-12-21T23:30:00Z → 2026-12-21 而非台北 2026-12-22）
    const wrongUtcDate = verifyPolicy({
      isReceiptSuccess: strictIsReceiptSuccess,
      resolveDueDate: (iso) => iso.slice(0, 10),
      acceptStaleWrite: false,
    });
    expect(wrongUtcDate).toEqual([
      "reschedule-timezone-due-at: local_date_taipei expected=2026-12-22 got=2026-12-21",
    ]);

    // 反例 3：晚到過時版本直接覆蓋
    const overwriteStale = verifyPolicy({
      isReceiptSuccess: strictIsReceiptSuccess,
      resolveDueDate: localDateInZone,
      acceptStaleWrite: true,
    });
    expect(overwriteStale.map((line) => line.split(":")[0])).toEqual([
      "brief-late-response-conflict",
      "reassign-brand-late-conflict",
      "reschedule-late-conflict",
    ]);
  });
});
