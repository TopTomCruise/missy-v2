import { env, runInDurableObject } from "cloudflare:test";
import { describe, expect, it } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import { FIXED_DRAFT_PLAN, type DraftPlan, type PlanTodo } from "../src/providers/llm";
import {
  BRAND_QINGHE,
  call,
  createDeal,
  draftRequestJson,
  makeApp,
  tokenFor,
  uniqueWorkspace,
  type DealJson,
  type DealSnapshotJson,
  type DraftJson,
  type ReceiptJson,
  type TodoJson,
} from "./support";

/**
 * 票 #508：會後草稿一好，Missy 直接歸到商機並把待辦加入；每一項都能復原，全部也能一次復原。
 * 復原存在雲端，重新整理、重送、換手機都不會再做回去；使用者改過的一律留下。
 */

type App = ReturnType<typeof makeApp>;

const APPLIED = "RECEIPT_STATUS_APPLIED";
const CONFLICT = "RECEIPT_STATUS_CONFLICT";
const AUTO_APPLIED = "DRAFT_AUTO_ASSIGNMENT_STATE_APPLIED";
const AUTO_UNDONE = "DRAFT_AUTO_ASSIGNMENT_STATE_UNDONE";
const AUTO_SUPERSEDED = "DRAFT_AUTO_ASSIGNMENT_STATE_SUPERSEDED";
const TODO_APPLIED = "TODO_AUTO_STATE_APPLIED";
const TODO_MODIFIED = "TODO_AUTO_STATE_MODIFIED";
const TODO_UNDONE = "TODO_AUTO_STATE_UNDONE";
const TODO_KEPT = "TODO_AUTO_STATE_KEPT";
const TODO_ANSWERED = "TODO_AUTO_STATE_ANSWERED";

const todo = (text: string, dueDate = "2026-12-14"): PlanTodo => ({ text, dueDate });

function appWithPlan(plan: DraftPlan): App {
  return makeApp({ providers: createFakeProviders({ llm: { plan } }) });
}

function planFor(dealId: string | undefined, todos: readonly PlanTodo[] = FIXED_DRAFT_PLAN.todos): DraftPlan {
  return {
    ...FIXED_DRAFT_PLAN,
    ...(dealId === undefined ? {} : { dealId }),
    todos: [...todos],
  };
}

function withoutDeal(plan: DraftPlan): DraftPlan {
  const { dealId: _dealId, ...rest } = plan;
  return rest;
}

async function setup() {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  const fixture = makeApp();
  const dealA = await createDeal(fixture, token, workspace, "cm_auto_deal_a", "五店擴點");
  const dealB = await createDeal(fixture, token, workspace, "cm_auto_deal_b", "品牌官網改版");
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
  await runInDurableObject(stub, (_instance, state) => {
    state.storage.sql.exec("UPDATE brand SET display_name = '晴禾選品' WHERE brand_id = ?", BRAND_QINGHE);
  });
  return { workspace, token, dealA, dealB };
}

type Context = Awaited<ReturnType<typeof setup>>;

async function draft(
  context: Context,
  app: App,
  recordingId: string,
  options: { requestedDealId?: string; omitBrand?: boolean } = {},
): Promise<DraftJson> {
  const response = await call<DraftJson>(app, "POST", `/v1/recordings/${recordingId}/draft`, {
    token: context.token,
    json: draftRequestJson(
      "林經理：總部這邊就能簽，下週三再對欄位。",
      options.omitBrand === true ? undefined : BRAND_QINGHE,
      options.requestedDealId === undefined ? {} : { dealId: options.requestedDealId },
    ),
  });
  expect([200, 201]).toContain(response.status);
  return response.body;
}

async function readDraft(app: App, token: string, draftId: string): Promise<DraftJson> {
  const result = await call<DraftJson>(app, "GET", `/v1/drafts/${draftId}`, { token });
  expect(result.status).toBe(200);
  return result.body;
}

async function snapshot(app: App, token: string, dealId: string): Promise<DealSnapshotJson> {
  const result = await call<DealSnapshotJson>(app, "GET", `/v1/deals/${dealId}`, { token });
  expect(result.status).toBe(200);
  return result.body;
}

interface UndoResultJson {
  receipt: ReceiptJson;
  draft: DraftJson;
  keptTodoCount?: number;
}

async function undoAuto(
  app: App,
  context: Context,
  draftId: string,
  baseRevision: string,
  scope: "ASSIGNMENT" | "TODO" | "ALL",
  options: { todoId?: string; clientMutationId?: string } = {},
) {
  return call<UndoResultJson>(app, "POST", `/v1/drafts/${draftId}/auto-actions/undo`, {
    token: context.token,
    json: {
      mutation: {
        workspace_id: context.workspace,
        client_mutation_id: options.clientMutationId ?? `cm_undo_${scope.toLowerCase()}_${baseRevision}_${options.todoId ?? "all"}`,
        entity_id: draftId,
        base_revision: baseRevision,
      },
      scope: `DRAFT_AUTO_UNDO_SCOPE_${scope}`,
      ...(options.todoId === undefined ? {} : { todo_id: options.todoId }),
    },
  });
}

async function assignTodoDeal(
  app: App,
  context: Context,
  draftId: string,
  baseRevision: string,
  todoId: string,
  dealId: string,
  clientMutationId: string,
) {
  return call<{ receipt: ReceiptJson; draft: DraftJson }>(app, "POST", `/v1/drafts/${draftId}/auto-actions/assign`, {
    token: context.token,
    json: {
      mutation: {
        workspace_id: context.workspace,
        client_mutation_id: clientMutationId,
        entity_id: draftId,
        base_revision: baseRevision,
      },
      todo_id: todoId,
      deal_id: dealId,
    },
  });
}

async function todoAction(
  app: App,
  context: Context,
  todoId: string,
  body: Record<string, unknown>,
): Promise<void> {
  const current = await call<{ todos?: TodoJson[] }>(app, "GET", `/v1/deals/${context.dealA.dealId}`, { token: context.token });
  const target = current.body.todos?.find((item) => item.todoId === todoId);
  if (target === undefined) throw new Error(`找不到待辦 ${todoId}`);
  const result = await call<{ status?: string; receipt?: ReceiptJson }>(app, "POST", `/v1/todos/${todoId}/actions`, {
    token: context.token,
    json: {
      mutation: {
        workspace_id: context.workspace,
        client_mutation_id: `cm_todo_${todoId}_${String(body.kind)}_${target.revision}`,
        entity_id: todoId,
        base_revision: target.revision,
      },
      ...body,
    },
  });
  expect(result.status).toBe(200);
  expect(result.body.status ?? result.body.receipt?.status).toBe(APPLIED);
}

async function assignDraft(app: App, context: Context, draftId: string, baseRevision: string, dealId: string, clientMutationId: string) {
  const result = await call<{ receipt: ReceiptJson }>(app, "POST", `/v1/drafts/${draftId}/assignments`, {
    token: context.token,
    json: {
      mutation: {
        workspace_id: context.workspace,
        client_mutation_id: clientMutationId,
        entity_id: draftId,
        base_revision: baseRevision,
      },
      target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL",
      deal_id: dealId,
    },
  });
  expect(result.status).toBe(200);
  return result.body;
}

describe("會後草稿自動歸案與加入待辦", () => {
  it("模型挑得出商機：直接歸進去、待辦直接加入，舊版欄位仍是建議與已加入", async () => {
    const context = await setup();
    const app = appWithPlan(planFor(context.dealA.dealId));

    const created = await draft(context, app, "rec_auto_direct");

    expect(created.dealId).toBe(context.dealA.dealId);
    expect(created.dealShortName).toBe("五店擴點");
    // 舊版 App 看到 SUGGESTED 才能繼續改選；新欄位告訴新版 Missy 已直接歸好。
    expect(created.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_SUGGESTED");
    expect(created.assignmentSource).toBe("DRAFT_ASSIGNMENT_SOURCE_MODEL");
    expect(created.autoAssignmentState).toBe(AUTO_APPLIED);
    expect(created.todos).toHaveLength(2);
    expect(created.todos.every((item) => item.state === "TODO_STATE_ADDED" && item.autoState === TODO_APPLIED && item.dealId === context.dealA.dealId)).toBe(true);
    // 舊版看到 ADDED 就不會再出現「加入待辦」，不會重複加。
    expect(created.todos.every((item) => item.revision === "1")).toBe(true);

    const inDeal = await snapshot(app, context.token, context.dealA.dealId);
    expect(inDeal.draftIds).toEqual([created.draftId]);
    expect(inDeal.todos.map((item) => item.todoId).sort()).toEqual(created.todos.map((item) => item.todoId).sort());
    expect(inDeal.todos.every((item) => item.state === "TODO_STATE_ADDED")).toBe(true);
  });

  it("使用者已經自己選好歸屬：以使用者為準，不改，也不標成 Missy 自動歸的", async () => {
    const context = await setup();
    const app = appWithPlan(planFor(context.dealA.dealId));

    const created = await draft(context, app, "rec_auto_human_first", { requestedDealId: context.dealB.dealId });

    expect(created.dealId).toBe(context.dealB.dealId);
    expect(created.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_CONFIRMED");
    expect(created.assignmentSource).toBe("DRAFT_ASSIGNMENT_SOURCE_HUMAN");
    expect(created.autoAssignmentState ?? "DRAFT_AUTO_ASSIGNMENT_STATE_UNSPECIFIED").toBe("DRAFT_AUTO_ASSIGNMENT_STATE_UNSPECIFIED");
    expect(created.todos.every((item) => item.state === "TODO_STATE_ADDED" && item.autoState === TODO_APPLIED && item.dealId === context.dealB.dealId)).toBe(true);
    expect((await snapshot(app, context.token, context.dealA.dealId)).todos ?? []).toEqual([]);
    expect((await snapshot(app, context.token, context.dealB.dealId)).todos).toHaveLength(2);
  });

  it("Missy 歸錯，使用者改選別的商機：Missy 加的待辦跟著走，使用者改過的內容不動", async () => {
    const context = await setup();
    const app = appWithPlan(planFor(context.dealA.dealId));
    const created = await draft(context, app, "rec_auto_wrong_deal");
    const first = created.todos[0]!;
    await todoAction(app, context, first.todoId, { kind: "TODO_ACTION_KIND_UPDATE_TEXT", text: "我改過的待辦內容" });

    const moved = await assignDraft(app, context, created.draftId, created.revision, context.dealB.dealId, "cm_auto_move_to_b");
    expect(moved.receipt.status).toBe(APPLIED);

    const stored = await readDraft(app, context.token, created.draftId);
    expect(stored.dealId).toBe(context.dealB.dealId);
    expect(stored.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_CONFIRMED");
    expect(stored.autoAssignmentState).toBe(AUTO_SUPERSEDED);
    expect(stored.todos.every((item) => item.dealId === context.dealB.dealId && item.state === "TODO_STATE_ADDED")).toBe(true);
    const changed = stored.todos.find((item) => item.todoId === first.todoId)!;
    expect(changed.text).toBe("我改過的待辦內容");
    expect(changed.autoState).toBe(TODO_MODIFIED);

    const oldDeal = await snapshot(app, context.token, context.dealA.dealId);
    expect(oldDeal.draftIds ?? []).toEqual([]);
    expect(oldDeal.todos ?? []).toEqual([]);
    const newDeal = await snapshot(app, context.token, context.dealB.dealId);
    expect(newDeal.todos).toHaveLength(2);
    expect(newDeal.todos.find((item) => item.todoId === first.todoId)?.text).toBe("我改過的待辦內容");
  });

  it("待辦已被改字、改期或完成，才按全部復原：使用者動過的留下，並說明留下幾件", async () => {
    const context = await setup();
    const todos = [todo("改字的待辦"), todo("改期的待辦"), todo("完成的待辦"), todo("沒動的待辦")];
    const app = appWithPlan(planFor(context.dealA.dealId, todos));
    const created = await draft(context, app, "rec_auto_undo_all_keep");
    const [edited, redated, completed, untouched] = created.todos as [TodoJson, TodoJson, TodoJson, TodoJson];
    await todoAction(app, context, edited.todoId, { kind: "TODO_ACTION_KIND_UPDATE_TEXT", text: "使用者改過的字" });
    await todoAction(app, context, redated.todoId, { kind: "TODO_ACTION_KIND_REPLY", reply_text: "2026-12-30", timezone: "Asia/Taipei" });
    await todoAction(app, context, completed.todoId, { kind: "TODO_ACTION_KIND_COMPLETE" });

    const result = await undoAuto(app, context, created.draftId, created.revision, "ALL", { clientMutationId: "cm_auto_undo_all_1" });

    expect(result.status).toBe(200);
    expect(result.body.receipt.status).toBe(APPLIED);
    expect(result.body.receipt.revision).toBe("2");
    expect(result.body.keptTodoCount).toBe(3);
    expect(result.body.draft.autoAssignmentState).toBe(AUTO_UNDONE);
    expect(result.body.draft.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_SUGGESTED");
    expect(result.body.draft.dealId).toBe(context.dealA.dealId);
    const byId = new Map(result.body.draft.todos.map((item) => [item.todoId, item]));
    expect(byId.get(untouched.todoId)).toMatchObject({ state: "TODO_STATE_SUGGESTED", autoState: TODO_UNDONE, revision: "2" });
    expect(byId.get(edited.todoId)).toMatchObject({ state: "TODO_STATE_ADDED", text: "使用者改過的字", autoState: TODO_KEPT, revision: "2" });
    expect(byId.get(redated.todoId)).toMatchObject({ state: "TODO_STATE_ADDED", autoState: TODO_KEPT, due: { dueDate: "2026-12-30" } });
    expect(byId.get(completed.todoId)).toMatchObject({ state: "TODO_STATE_DONE", autoState: TODO_KEPT });

    // 重新整理、再抓一次、重送同一場草稿都不會再做回去。
    const reread = await readDraft(app, context.token, created.draftId);
    expect(reread.autoAssignmentState).toBe(AUTO_UNDONE);
    expect(reread.todos.find((item) => item.todoId === untouched.todoId)?.state).toBe("TODO_STATE_SUGGESTED");
    const resend = await draft(context, app, "rec_auto_undo_all_keep");
    expect(resend.draftId).toBe(created.draftId);
    expect(resend.autoAssignmentState).toBe(AUTO_UNDONE);
    expect(resend.todos.find((item) => item.todoId === edited.todoId)?.text).toBe("使用者改過的字");
  });

  it("每一項都能單獨復原；換手機、重新整理、重送都不會再做回去", async () => {
    const context = await setup();
    const app = appWithPlan(planFor(context.dealA.dealId));
    const created = await draft(context, app, "rec_auto_undo_item");
    const [first, second] = created.todos as [TodoJson, TodoJson];

    const undoAssignment = await undoAuto(app, context, created.draftId, created.revision, "ASSIGNMENT", { clientMutationId: "cm_auto_undo_assign" });
    expect(undoAssignment.body.receipt.status).toBe(APPLIED);
    expect(undoAssignment.body.draft.autoAssignmentState).toBe(AUTO_UNDONE);
    expect(undoAssignment.body.draft.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_SUGGESTED");
    expect(undoAssignment.body.draft.todos.every((item) => item.state === "TODO_STATE_SUGGESTED" && item.autoState === TODO_UNDONE)).toBe(true);
    expect(undoAssignment.body.draft.todos.every((item) => item.dealId === context.dealA.dealId)).toBe(true);
    expect((await snapshot(app, context.token, context.dealA.dealId)).todos ?? []).toEqual([]);

    // 重送同一場草稿不會把復原過的再做回去。
    const recreated = await draft(context, app, "rec_auto_undo_item");
    expect(recreated.autoAssignmentState).toBe(AUTO_UNDONE);
    expect(recreated.todos.find((item) => item.todoId === first.todoId)?.state).toBe("TODO_STATE_SUGGESTED");

    // 換手機：另一台登入同一個帳號，讀到同一個復原狀態。
    const otherPhoneToken = await tokenFor(context.workspace, "device_second_phone");
    const onOtherPhone = await call<DraftJson>(app, "GET", `/v1/drafts/${created.draftId}`, { token: otherPhoneToken });
    expect(onOtherPhone.body.autoAssignmentState).toBe(AUTO_UNDONE);

    // 另一場：先逐項復原一件，再用另一台手機復原剩下那一件；兩件都不會留在商機頁。
    const secondDraft = await draft(context, app, "rec_auto_undo_todo_item");
    const [left, right] = secondDraft.todos as [TodoJson, TodoJson];
    const undoLeft = await undoAuto(app, context, secondDraft.draftId, secondDraft.revision, "TODO", {
      todoId: left.todoId,
      clientMutationId: "cm_auto_undo_todo_1",
    });
    expect(undoLeft.body.receipt.status).toBe(APPLIED);
    expect(undoLeft.body.draft.todos.find((item) => item.todoId === left.todoId)).toMatchObject({ state: "TODO_STATE_SUGGESTED", autoState: TODO_UNDONE, revision: "2" });
    expect(undoLeft.body.draft.todos.find((item) => item.todoId === left.todoId)?.dealId).toBe(context.dealA.dealId);
    expect(undoLeft.body.draft.todos.find((item) => item.todoId === right.todoId)).toMatchObject({ state: "TODO_STATE_ADDED", autoState: TODO_APPLIED });
    expect((await snapshot(app, context.token, context.dealA.dealId)).todos?.map((item) => item.todoId)).toEqual([right.todoId]);
    const undoRight = await call<UndoResultJson>(app, "POST", `/v1/drafts/${secondDraft.draftId}/auto-actions/undo`, {
      token: otherPhoneToken,
      json: {
        mutation: {
          workspace_id: context.workspace,
          client_mutation_id: "cm_auto_undo_todo_2",
          entity_id: secondDraft.draftId,
          base_revision: undoLeft.body.draft.revision,
        },
        scope: "DRAFT_AUTO_UNDO_SCOPE_TODO",
        todo_id: right.todoId,
      },
    });
    expect(undoRight.body.receipt.status).toBe(APPLIED);
    expect(undoRight.body.draft.todos.every((item) => item.state === "TODO_STATE_SUGGESTED" && item.autoState === TODO_UNDONE)).toBe(true);
    expect((await snapshot(app, context.token, context.dealA.dealId)).todos ?? []).toEqual([]);
  });

  it("只按歸屬復原：沒動過的 Missy 待辦從商機頁消失，使用者改過的留下並說明", async () => {
    const context = await setup();
    const app = appWithPlan(planFor(context.dealA.dealId));
    const created = await draft(context, app, "rec_auto_undo_assignment_page");
    const [edited, untouched] = created.todos as [TodoJson, TodoJson];
    await todoAction(app, context, edited.todoId, { kind: "TODO_ACTION_KIND_UPDATE_TEXT", text: "我改過的待辦" });

    const undone = await undoAuto(app, context, created.draftId, created.revision, "ASSIGNMENT", { clientMutationId: "cm_auto_undo_assign_keep" });
    expect(undone.status).toBe(200);
    expect(undone.body.receipt.status).toBe(APPLIED);
    expect(undone.body.keptTodoCount).toBe(1);
    expect(undone.body.draft.autoAssignmentState).toBe(AUTO_UNDONE);
    expect(undone.body.draft.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_SUGGESTED");
    expect(undone.body.draft.todos.find((item) => item.todoId === untouched.todoId)).toMatchObject({
      state: "TODO_STATE_SUGGESTED",
      autoState: TODO_UNDONE,
    });
    expect(undone.body.draft.todos.find((item) => item.todoId === untouched.todoId)?.dealId).toBe(context.dealA.dealId);
    expect(undone.body.draft.todos.find((item) => item.todoId === edited.todoId)).toMatchObject({
      state: "TODO_STATE_ADDED",
      autoState: TODO_KEPT,
      text: "我改過的待辦",
      dealId: context.dealA.dealId,
    });

    const inDeal = await snapshot(app, context.token, context.dealA.dealId);
    expect(inDeal.todos?.map((item) => item.todoId)).toEqual([edited.todoId]);
    expect(inDeal.todos?.[0]?.text).toBe("我改過的待辦");
  });

  it("分不出商機的待辦可以直接回答歸到選定商機並加入；可復原，重送回同一份結果", async () => {
    const context = await setup();
    const plan = planFor(context.dealA.dealId, [
      { ...todo("五店的待辦"), dealId: context.dealA.dealId },
      { ...todo("分不出來的待辦"), dealId: "" },
    ]);
    const app = appWithPlan(plan);
    const created = await draft(context, app, "rec_auto_answer_todo");
    const [autoTodo, unresolved] = created.todos as [TodoJson, TodoJson];
    expect(unresolved.state).toBe("TODO_STATE_SUGGESTED");
    expect(unresolved.dealId ?? "").toBe("");

    const answered = await assignTodoDeal(app, context, created.draftId, created.revision, unresolved.todoId, context.dealB.dealId, "cm_auto_answer_1");
    expect(answered.status).toBe(200);
    expect(answered.body.receipt.status).toBe(APPLIED);
    expect(answered.body.receipt.revision).toBe("2");
    expect(answered.body.draft.todos.find((item) => item.todoId === unresolved.todoId)).toMatchObject({
      state: "TODO_STATE_ADDED",
      autoState: TODO_ANSWERED,
      dealId: context.dealB.dealId,
      dealShortName: "品牌官網改版",
    });
    expect((await snapshot(app, context.token, context.dealA.dealId)).todos?.map((item) => item.todoId)).toEqual([autoTodo.todoId]);
    expect((await snapshot(app, context.token, context.dealB.dealId)).todos?.map((item) => item.todoId)).toEqual([unresolved.todoId]);

    const replay = await assignTodoDeal(app, context, created.draftId, created.revision, unresolved.todoId, context.dealB.dealId, "cm_auto_answer_1");
    expect(replay.body).toEqual(answered.body);
    expect((await snapshot(app, context.token, context.dealB.dealId)).todos?.map((item) => item.todoId)).toEqual([unresolved.todoId]);

    const stale = await assignTodoDeal(app, context, created.draftId, created.revision, unresolved.todoId, context.dealA.dealId, "cm_auto_answer_stale");
    expect(stale.body.receipt.status).toBe(CONFLICT);
    expect(stale.body.draft.todos.find((item) => item.todoId === unresolved.todoId)?.dealId).toBe(context.dealB.dealId);

    const undone = await undoAuto(app, context, created.draftId, answered.body.draft.revision, "TODO", {
      todoId: unresolved.todoId,
      clientMutationId: "cm_auto_answer_undo",
    });
    expect(undone.body.receipt.status).toBe(APPLIED);
    expect(undone.body.draft.todos.find((item) => item.todoId === unresolved.todoId)).toMatchObject({
      state: "TODO_STATE_SUGGESTED",
    });
    expect(undone.body.draft.todos.find((item) => item.todoId === unresolved.todoId)?.dealId ?? "").toBe("");
    expect(undone.body.draft.todos.find((item) => item.todoId === unresolved.todoId)?.autoState).toBe(TODO_UNDONE);
    expect((await snapshot(app, context.token, context.dealB.dealId)).todos ?? []).toEqual([]);

    // 復原後再重送舊的回答編號：回同一份舊結果，但雲端狀態不再被做回去。
    const replayOld = await assignTodoDeal(app, context, created.draftId, created.revision, unresolved.todoId, context.dealB.dealId, "cm_auto_answer_1");
    expect(replayOld.body).toEqual(answered.body);
    const afterReplay = await readDraft(app, context.token, created.draftId);
    expect(afterReplay.todos.find((item) => item.todoId === unresolved.todoId)?.state).toBe("TODO_STATE_SUGGESTED");
    expect((await snapshot(app, context.token, context.dealB.dealId)).todos ?? []).toEqual([]);
  });

  it("回答待辦商機：別的工作區碰不到，也不能歸到別的品牌的商機", async () => {
    const context = await setup();
    const plan = planFor(context.dealA.dealId, [{ ...todo("分不出來的待辦"), dealId: "" }]);
    const app = appWithPlan(plan);
    const created = await draft(context, app, "rec_auto_answer_guard");
    const unresolved = created.todos[0]!;

    const otherWorkspace = uniqueWorkspace("ws_other");
    const otherToken = await tokenFor(otherWorkspace);
    const foreign = await call<{ error?: { code: string } }>(app, "POST", `/v1/drafts/${created.draftId}/auto-actions/assign`, {
      token: otherToken,
      json: {
        mutation: { workspace_id: otherWorkspace, client_mutation_id: "cm_auto_answer_foreign", entity_id: created.draftId, base_revision: created.revision },
        todo_id: unresolved.todoId,
        deal_id: context.dealB.dealId,
      },
    });
    expect(foreign.status).toBe(404);
    const spoofed = await call<{ error?: { code: string } }>(app, "POST", `/v1/drafts/${created.draftId}/auto-actions/assign`, {
      token: otherToken,
      json: {
        mutation: { workspace_id: context.workspace, client_mutation_id: "cm_auto_answer_spoof", entity_id: created.draftId, base_revision: created.revision },
        todo_id: unresolved.todoId,
        deal_id: context.dealB.dealId,
      },
    });
    expect(spoofed.status).toBe(403);
    expect(spoofed.body.error?.code).toBe("workspace_mismatch");

    const fixture = makeApp();
    const otherBrandDeal = await createDeal(fixture, context.token, context.workspace, "cm_auto_answer_other_brand_deal", "別品牌商機", "brand_other");
    const wrongBrand = await assignTodoDeal(app, context, created.draftId, created.revision, unresolved.todoId, otherBrandDeal.dealId, "cm_auto_answer_other_brand");
    expect(wrongBrand.status).toBe(400);
    const missingDeal = await assignTodoDeal(app, context, created.draftId, created.revision, unresolved.todoId, "deal_missing", "cm_auto_answer_missing_deal");
    expect(missingDeal.status).toBe(404);
    const stored = await readDraft(app, context.token, created.draftId);
    expect(stored.todos[0]?.state).toBe("TODO_STATE_SUGGESTED");
    expect(stored.todos[0]?.dealId ?? "").toBe("");
  });

  it("使用者說過以後別推這類的待辦不加；之後選好商機也不補加", async () => {
    const context = await setup();
    const fixture = makeApp();
    // 在商機 A 留下一筆「以後別推這類」的已刪待辦。
    const added = await call<{ todo: TodoJson }>(fixture, "POST", `/v1/deals/${context.dealA.dealId}/todos`, {
      token: context.token,
      json: {
        mutation: {
          workspace_id: context.workspace,
          client_mutation_id: "cm_auto_dismiss_seed",
          entity_id: context.dealA.dealId,
          base_revision: "0",
        },
        text: "整理 POS 欄位對照表",
        due_date: "2026-12-14",
      },
    });
    expect(added.status).toBe(200);
    const removed = await call<ReceiptJson>(fixture, "POST", `/v1/todos/${added.body.todo.todoId}/actions`, {
      token: context.token,
      json: {
        mutation: {
          workspace_id: context.workspace,
          client_mutation_id: "cm_auto_dismiss_seed_remove",
          entity_id: added.body.todo.todoId,
          base_revision: "1",
        },
        kind: "TODO_ACTION_KIND_REMOVE",
        removal_reason: "SUPPRESSION_REASON_DONT_SUGGEST_THIS_KIND",
      },
    });
    expect(removed.status).toBe(200);

    const plan = planFor(context.dealA.dealId, [todo("整理 POS 欄位對照表"), todo("約下週三對齊匯入欄位")]);
    const app = appWithPlan(plan);
    const guessed = await draft(context, app, "rec_auto_dismissed_guess");
    const skipped = guessed.todos.find((item) => item.text === "整理 POS 欄位對照表")!;
    const addedOne = guessed.todos.find((item) => item.text === "約下週三對齊匯入欄位")!;
    expect(skipped.state).toBe("TODO_STATE_SUGGESTED");
    expect(skipped.autoState).toBe(TODO_UNDONE);
    expect(addedOne.state).toBe("TODO_STATE_ADDED");
    expect(addedOne.autoState).toBe(TODO_APPLIED);

    // 挑不出商機時待辦先留著；選好之後一起加入，但已說過別推的仍不加。
    const unassignedPlan = withoutDeal(plan);
    const unassignedApp = appWithPlan(unassignedPlan);
    const pending = await draft(context, unassignedApp, "rec_auto_dismissed_unassigned");
    expect(pending.dealId ?? "").toBe("");
    expect(pending.todos.every((item) => item.state === "TODO_STATE_SUGGESTED")).toBe(true);
    await assignDraft(app, context, pending.draftId, pending.revision, context.dealA.dealId, "cm_auto_assign_after_pick");
    const afterPick = await readDraft(app, context.token, pending.draftId);
    expect(afterPick.todos.find((item) => item.text === "整理 POS 欄位對照表")).toMatchObject({ state: "TODO_STATE_SUGGESTED", autoState: TODO_UNDONE });
    expect(afterPick.todos.find((item) => item.text === "約下週三對齊匯入欄位")).toMatchObject({ state: "TODO_STATE_ADDED", autoState: TODO_APPLIED });
  });

  it("挑不出商機就不猜：待辦先留著，選好之後一起加入", async () => {
    const context = await setup();
    const plan = planFor(undefined);
    const app = appWithPlan(plan);

    const pending = await draft(context, app, "rec_auto_pick_later");
    expect(pending.dealId ?? "").toBe("");
    expect(pending.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(pending.autoAssignmentState ?? "DRAFT_AUTO_ASSIGNMENT_STATE_UNSPECIFIED").toBe("DRAFT_AUTO_ASSIGNMENT_STATE_UNSPECIFIED");
    expect(pending.todos.every((item) => item.state === "TODO_STATE_SUGGESTED")).toBe(true);
    expect(pending.todos.every((item) => (item.autoState ?? "TODO_AUTO_STATE_UNSPECIFIED") === "TODO_AUTO_STATE_UNSPECIFIED")).toBe(true);

    await assignDraft(app, context, pending.draftId, pending.revision, context.dealB.dealId, "cm_auto_pick_later_assign");
    const assigned = await readDraft(app, context.token, pending.draftId);
    expect(assigned.dealId).toBe(context.dealB.dealId);
    expect(assigned.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_CONFIRMED");
    expect(assigned.todos.every((item) => item.state === "TODO_STATE_ADDED" && item.autoState === TODO_APPLIED && item.dealId === context.dealB.dealId)).toBe(true);
  });

  it("同一場重送、重跑、回應遺失只做一次；復原重送回同一份結果", async () => {
    const context = await setup();
    const app = appWithPlan(planFor(context.dealA.dealId));

    const first = await draft(context, app, "rec_auto_once");
    const second = await draft(context, app, "rec_auto_once");
    expect(second.draftId).toBe(first.draftId);
    expect(second.revision).toBe(first.revision);
    expect(second.todos.map((item) => item.todoId)).toEqual(first.todos.map((item) => item.todoId));
    expect(second.autoAssignmentState).toBe(AUTO_APPLIED);

    const undoBody = {
      mutation: {
        workspace_id: context.workspace,
        client_mutation_id: "cm_auto_once_undo",
        entity_id: first.draftId,
        base_revision: first.revision,
      },
      scope: "DRAFT_AUTO_UNDO_SCOPE_ALL",
    };
    const once = await call<UndoResultJson>(app, "POST", `/v1/drafts/${first.draftId}/auto-actions/undo`, { token: context.token, json: undoBody });
    const replay = await call<UndoResultJson>(app, "POST", `/v1/drafts/${first.draftId}/auto-actions/undo`, { token: context.token, json: undoBody });
    expect(once.body.receipt.status).toBe(APPLIED);
    expect(replay.body).toEqual(once.body);
    expect(replay.body.receipt.revision).toBe("2");

    // 已經全部復原，再用新的編號按一次也不會多改一版或再做回去。
    const again = await undoAuto(app, context, first.draftId, once.body.draft.revision, "ALL", { clientMutationId: "cm_auto_once_again" });
    expect(again.body.receipt.status).toBe(APPLIED);
    expect(again.body.receipt.revision).toBe("2");
    expect(again.body.keptTodoCount ?? 0).toBe(0);
    expect(again.body.draft.autoAssignmentState).toBe(AUTO_UNDONE);
    expect(again.body.draft.todos.every((item) => item.state === "TODO_STATE_SUGGESTED" && item.autoState === TODO_UNDONE)).toBe(true);
  });

  it("舊版 App 仍能改選、不重複加：確認或改選後以使用者為準", async () => {
    const context = await setup();
    const app = appWithPlan(planFor(context.dealA.dealId));

    const confirmOne = await draft(context, app, "rec_auto_old_confirm");
    const confirmed = await assignDraft(app, context, confirmOne.draftId, confirmOne.revision, context.dealA.dealId, "cm_auto_old_confirm");
    expect(confirmed.receipt.status).toBe(APPLIED);
    const afterConfirm = await readDraft(app, context.token, confirmOne.draftId);
    expect(afterConfirm.dealId).toBe(context.dealA.dealId);
    expect(afterConfirm.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_CONFIRMED");
    expect(afterConfirm.autoAssignmentState).toBe(AUTO_SUPERSEDED);
    expect(afterConfirm.todos).toHaveLength(2);
    expect(afterConfirm.todos.every((item) => item.state === "TODO_STATE_ADDED")).toBe(true);

    const moveOne = await draft(context, app, "rec_auto_old_move");
    await assignDraft(app, context, moveOne.draftId, moveOne.revision, context.dealB.dealId, "cm_auto_old_move");
    const afterMove = await readDraft(app, context.token, moveOne.draftId);
    expect(afterMove.dealId).toBe(context.dealB.dealId);
    expect(afterMove.autoAssignmentState).toBe(AUTO_SUPERSEDED);
    expect(afterMove.todos).toHaveLength(2);
    expect(afterMove.todos.every((item) => item.dealId === context.dealB.dealId && item.state === "TODO_STATE_ADDED")).toBe(true);
  });

  it("上線前已存在的舊草稿不自動補做，維持原樣", async () => {
    const context = await setup();
    // 舊草稿當時挑不出商機、待辦停在待決；上線後使用者才自己選商機。
    const app = appWithPlan(planFor(undefined));
    const created = await draft(context, app, "rec_auto_legacy");
    expect(created.dealId ?? "").toBe("");

    // 把資料改回上線前舊草稿的樣子：沒有任何自動記號、待辦仍是待決。
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(context.workspace));
    await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql;
      sql.exec("UPDATE draft SET auto_actions_enabled = 0, auto_assignment_state = 0 WHERE draft_id = ?", created.draftId);
      sql.exec("UPDATE todo SET state = 1, auto_state = 0 WHERE draft_id = ?", created.draftId);
    });
    const legacy = await readDraft(app, context.token, created.draftId);
    expect(legacy.autoAssignmentState ?? "DRAFT_AUTO_ASSIGNMENT_STATE_UNSPECIFIED").toBe("DRAFT_AUTO_ASSIGNMENT_STATE_UNSPECIFIED");
    expect(legacy.autoActionsEnabled ?? false).toBe(false);
    expect(legacy.todos.every((item) => item.state === "TODO_STATE_SUGGESTED" && (item.autoState ?? "TODO_AUTO_STATE_UNSPECIFIED") === "TODO_AUTO_STATE_UNSPECIFIED")).toBe(true);

    await assignDraft(app, context, created.draftId, legacy.revision, context.dealB.dealId, "cm_auto_legacy_assign");
    const after = await readDraft(app, context.token, created.draftId);
    expect(after.dealId).toBe(context.dealB.dealId);
    expect(after.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_CONFIRMED");
    expect(after.autoAssignmentState ?? "DRAFT_AUTO_ASSIGNMENT_STATE_UNSPECIFIED").toBe("DRAFT_AUTO_ASSIGNMENT_STATE_UNSPECIFIED");
    expect(after.todos.every((item) => item.state === "TODO_STATE_SUGGESTED" && (item.autoState ?? "TODO_AUTO_STATE_UNSPECIFIED") === "TODO_AUTO_STATE_UNSPECIFIED")).toBe(true);

    // 已經有系統猜測的舊草稿也一樣：不標成 Missy 自動歸的，也不自動加入待辦。
    const guessedApp = appWithPlan(planFor(context.dealA.dealId));
    const guessed = await draft(context, guessedApp, "rec_auto_legacy_guessed");
    await runInDurableObject(stub, (_instance, state) => {
      const sql = state.storage.sql;
      sql.exec("UPDATE draft SET auto_actions_enabled = 0, auto_assignment_state = 0 WHERE draft_id = ?", guessed.draftId);
      sql.exec("UPDATE todo SET state = 1, auto_state = 0 WHERE draft_id = ?", guessed.draftId);
    });
    const oldGuessed = await readDraft(app, context.token, guessed.draftId);
    expect(oldGuessed.autoAssignmentState ?? "DRAFT_AUTO_ASSIGNMENT_STATE_UNSPECIFIED").toBe("DRAFT_AUTO_ASSIGNMENT_STATE_UNSPECIFIED");
    expect(oldGuessed.todos.every((item) => item.state === "TODO_STATE_SUGGESTED")).toBe(true);
  });

  it("復原別人的工作區改不到，也看不到", async () => {
    const context = await setup();
    const app = appWithPlan(planFor(context.dealA.dealId));
    const created = await draft(context, app, "rec_auto_tenant");
    const otherWorkspace = uniqueWorkspace("ws_other");
    const otherToken = await tokenFor(otherWorkspace);

    const foreign = await call<{ error?: { code: string } }>(app, "POST", `/v1/drafts/${created.draftId}/auto-actions/undo`, {
      token: otherToken,
      json: {
        mutation: { workspace_id: otherWorkspace, client_mutation_id: "cm_auto_foreign", entity_id: created.draftId, base_revision: created.revision },
        scope: "DRAFT_AUTO_UNDO_SCOPE_ALL",
      },
    });
    expect(foreign.status).toBe(404);

    const spoofed = await call<{ error?: { code: string } }>(app, "POST", `/v1/drafts/${created.draftId}/auto-actions/undo`, {
      token: otherToken,
      json: {
        mutation: { workspace_id: context.workspace, client_mutation_id: "cm_auto_spoof", entity_id: created.draftId, base_revision: created.revision },
        scope: "DRAFT_AUTO_UNDO_SCOPE_ALL",
      },
    });
    expect(spoofed.status).toBe(403);
    expect(spoofed.body.error?.code).toBe("workspace_mismatch");

    const stored = await readDraft(app, context.token, created.draftId);
    expect(stored.autoAssignmentState).toBe(AUTO_APPLIED);
    expect(stored.todos.every((item) => item.state === "TODO_STATE_ADDED" && item.autoState === TODO_APPLIED)).toBe(true);
  });

  it("舊版版號對不上回 CONFLICT，不覆蓋別台較新的復原", async () => {
    const context = await setup();
    const app = appWithPlan(planFor(context.dealA.dealId));
    const created = await draft(context, app, "rec_auto_stale");
    const applied = await undoAuto(app, context, created.draftId, created.revision, "ASSIGNMENT", { clientMutationId: "cm_auto_stale_first" });
    expect(applied.body.receipt.status).toBe(APPLIED);

    const stale = await undoAuto(app, context, created.draftId, created.revision, "ASSIGNMENT", { clientMutationId: "cm_auto_stale_second" });
    expect(stale.body.receipt.status).toBe(CONFLICT);
    expect(stale.body.receipt.revision).toBe(applied.body.receipt.revision);
    expect(stale.body.draft.autoAssignmentState).toBe(AUTO_UNDONE);
  });

  it("一場同時談兩個商機：每件待辦歸到自己的商機、畫面看得出各歸到哪，分不出的留著直接問", async () => {
    const context = await setup();
    const plan = planFor(context.dealA.dealId, [
      { ...todo("整理五店欄位"), dealId: context.dealA.dealId },
      { ...todo("整理官網改版欄位"), dealId: context.dealB.dealId },
      { ...todo("約下週三對齊"), dealId: "" },
    ]);
    const app = appWithPlan(plan);

    const created = await draft(context, app, "rec_auto_two_deals");
    expect(created.dealId).toBe(context.dealA.dealId);
    const [first, second, unresolved] = created.todos as [TodoJson, TodoJson, TodoJson];
    expect(first).toMatchObject({ state: "TODO_STATE_ADDED", autoState: TODO_APPLIED, dealId: context.dealA.dealId, dealShortName: "五店擴點" });
    expect(second).toMatchObject({ state: "TODO_STATE_ADDED", autoState: TODO_APPLIED, dealId: context.dealB.dealId, dealShortName: "品牌官網改版" });
    expect(unresolved.state).toBe("TODO_STATE_SUGGESTED");
    expect(unresolved.autoState ?? "TODO_AUTO_STATE_UNSPECIFIED").toBe("TODO_AUTO_STATE_UNSPECIFIED");
    expect(unresolved.dealId ?? "").toBe("");
    expect(unresolved.dealShortName ?? "").toBe("");

    expect((await snapshot(app, context.token, context.dealA.dealId)).todos?.map((item) => item.todoId)).toEqual([first.todoId]);
    expect((await snapshot(app, context.token, context.dealB.dealId)).todos?.map((item) => item.todoId)).toEqual([second.todoId]);

    // 分不出商機的那件直接問：使用者手動加入時才掛到草稿目前的商機。
    const added = await call<{ receipt?: ReceiptJson }>(app, "POST", `/v1/todos/${unresolved.todoId}/actions`, {
      token: context.token,
      json: {
        mutation: {
          workspace_id: context.workspace,
          client_mutation_id: "cm_auto_two_deals_add_unresolved",
          entity_id: unresolved.todoId,
          base_revision: unresolved.revision,
        },
        kind: "TODO_ACTION_KIND_ADD",
      },
    });
    expect(added.status).toBe(200);
    expect((await snapshot(app, context.token, context.dealA.dealId)).todos?.map((item) => item.todoId).sort()).toEqual([first.todoId, unresolved.todoId].sort());
  });

  it("整場改選商機時，已經各自歸好的不要被一起搬走", async () => {
    const context = await setup();
    const fixture = makeApp();
    const dealC = await createDeal(fixture, context.token, context.workspace, "cm_auto_deal_c", "第三個商機");
    const app = appWithPlan(planFor(context.dealA.dealId, [
      { ...todo("跟著整場商機的待辦"), dealId: context.dealA.dealId },
      { ...todo("自己歸到官網改版的待辦"), dealId: context.dealB.dealId },
      { ...todo("分不出是哪個商機的待辦"), dealId: "" },
    ]));
    const created = await draft(context, app, "rec_auto_two_deals_move");
    const [following, own, unresolved] = created.todos as [TodoJson, TodoJson, TodoJson];

    const moved = await assignDraft(app, context, created.draftId, created.revision, dealC.dealId, "cm_auto_two_deals_move_to_c");
    expect(moved.receipt.status).toBe(APPLIED);

    const stored = await readDraft(app, context.token, created.draftId);
    expect(stored.dealId).toBe(dealC.dealId);
    expect(stored.todos.find((item) => item.todoId === following.todoId)).toMatchObject({ dealId: dealC.dealId, dealShortName: "第三個商機", state: "TODO_STATE_ADDED" });
    expect(stored.todos.find((item) => item.todoId === own.todoId)).toMatchObject({ dealId: context.dealB.dealId, dealShortName: "品牌官網改版", state: "TODO_STATE_ADDED" });
    expect(stored.todos.find((item) => item.todoId === unresolved.todoId)).toMatchObject({ state: "TODO_STATE_SUGGESTED" });
    expect(stored.todos.find((item) => item.todoId === unresolved.todoId)?.dealId ?? "").toBe("");

    expect((await snapshot(app, context.token, context.dealA.dealId)).todos ?? []).toEqual([]);
    expect((await snapshot(app, context.token, context.dealB.dealId)).todos?.map((item) => item.todoId)).toEqual([own.todoId]);
    expect((await snapshot(app, context.token, dealC.dealId)).todos?.map((item) => item.todoId)).toEqual([following.todoId]);
  });

  it("模型給了清單上沒有的商機 id：不採用、不猜，留成待決", async () => {
    const context = await setup();
    const app = appWithPlan(planFor(context.dealA.dealId, [
      { ...todo("模型自己編的商機"), dealId: "deal_made_up_by_model" },
    ]));
    const created = await draft(context, app, "rec_auto_invalid_deal");
    const only = created.todos[0]!;
    expect(only.state).toBe("TODO_STATE_SUGGESTED");
    expect(only.autoState ?? "TODO_AUTO_STATE_UNSPECIFIED").toBe("TODO_AUTO_STATE_UNSPECIFIED");
    expect(only.dealId ?? "").toBe("");
    expect((await snapshot(app, context.token, context.dealA.dealId)).todos ?? []).toEqual([]);
  });

  it("一場同品牌兩個既有商機：品牌歸到既有那家、整場商機留白，每件待辦各自歸到自己的商機", async () => {
    const context = await setup();
    const plan: DraftPlan = {
      ...FIXED_DRAFT_PLAN,
      brandId: BRAND_QINGHE,
      todos: [
        { ...todo("整理五店開店時程"), dealId: context.dealA.dealId },
        { ...todo("寄官網改版報價"), dealId: context.dealB.dealId },
        { ...todo("約下週三對齊"), dealId: "" },
      ],
    };
    const app = appWithPlan(plan);
    const created = await draft(context, app, "rec_auto_two_deals_known_brand", { omitBrand: true });
    expect(created.brandId).toBe(BRAND_QINGHE);
    expect(created.brandDisplayName).toBe("晴禾選品");
    expect(created.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_SUGGESTED");
    expect(created.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(created.dealId ?? "").toBe("");
    expect(created.autoAssignmentState ?? "DRAFT_AUTO_ASSIGNMENT_STATE_UNSPECIFIED").toBe("DRAFT_AUTO_ASSIGNMENT_STATE_UNSPECIFIED");
    const [first, second, unresolved] = created.todos as [TodoJson, TodoJson, TodoJson];
    expect(first).toMatchObject({ state: "TODO_STATE_ADDED", autoState: TODO_APPLIED, dealId: context.dealA.dealId, dealShortName: "五店擴點" });
    expect(second).toMatchObject({ state: "TODO_STATE_ADDED", autoState: TODO_APPLIED, dealId: context.dealB.dealId, dealShortName: "品牌官網改版" });
    expect(unresolved.state).toBe("TODO_STATE_SUGGESTED");
    expect(unresolved.autoState ?? "TODO_AUTO_STATE_UNSPECIFIED").toBe("TODO_AUTO_STATE_UNSPECIFIED");
    expect(unresolved.dealId ?? "").toBe("");
    expect(unresolved.dealShortName ?? "").toBe("");
    expect((await snapshot(app, context.token, context.dealA.dealId)).todos?.map((item) => item.todoId)).toEqual([first.todoId]);
    expect((await snapshot(app, context.token, context.dealB.dealId)).todos?.map((item) => item.todoId)).toEqual([second.todoId]);
  });

  it("只認得品牌、整場商機分不出來：照實留下品牌名，不當成新品牌", async () => {
    const context = await setup();
    const plan: DraftPlan = {
      ...FIXED_DRAFT_PLAN,
      brandId: BRAND_QINGHE,
      todos: [todo("整理門市需求")],
    };
    const app = appWithPlan(plan);
    const created = await draft(context, app, "rec_auto_brand_only", { omitBrand: true });
    expect(created.brandId).toBe(BRAND_QINGHE);
    expect(created.brandDisplayName).toBe("晴禾選品");
    expect(created.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_SUGGESTED");
    expect(created.assignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
    expect(created.dealId ?? "").toBe("");
    expect(created.todos[0]).toMatchObject({ state: "TODO_STATE_SUGGESTED", text: "整理門市需求" });
    expect(created.todos[0]?.dealId ?? "").toBe("");
  });

  it("單項復原遇到使用者改過的待辦回 CONFLICT，內容留著", async () => {
    const context = await setup();
    const app = appWithPlan(planFor(context.dealA.dealId));
    const created = await draft(context, app, "rec_auto_todo_touched");
    const target = created.todos[0]!;
    await todoAction(app, context, target.todoId, { kind: "TODO_ACTION_KIND_UPDATE_TEXT", text: "使用者改過" });

    const result = await undoAuto(app, context, created.draftId, created.revision, "TODO", { todoId: target.todoId, clientMutationId: "cm_auto_todo_touched_undo" });

    expect(result.body.receipt.status).toBe(CONFLICT);
    expect(result.body.draft.todos.find((item) => item.todoId === target.todoId)).toMatchObject({
      text: "使用者改過",
      state: "TODO_STATE_ADDED",
      autoState: TODO_MODIFIED,
    });
  });

  it("改答商機後仍能逐件復原", async () => {
    const c = await setup();
    const app = appWithPlan(planFor(c.dealA.dealId, [{ ...todo("寄報價"), dealId: "" }]));
    const d = await draft(c, app, "rec_answer_twice");
    const todoId = d.todos[0]!.todoId;
    let rev = d.revision;
    for (const deal of [c.dealA, c.dealB]) {
      const a = await assignTodoDeal(app, c, d.draftId, rev, todoId, deal.dealId, "cm_answer_" + rev);
      expect(a.body.receipt.status).toBe(APPLIED);
      const u = await undoAuto(app, c, d.draftId, a.body.draft.revision, "TODO", { todoId });
      expect(u.body.receipt.status).toBe(APPLIED);
      expect(u.body.draft.todos[0]?.dealId ?? "").toBe("");
      rev = u.body.draft.revision;
    }
  });

  it("復原整場甲的歸屬不撤銷獨立歸乙的待辦", async () => {
    const c = await setup();
    const app = appWithPlan(planFor(c.dealA.dealId, [
      { ...todo("五店需求"), dealId: c.dealA.dealId },
      { ...todo("官網需求"), dealId: c.dealB.dealId },
    ]));
    const d = await draft(c, app, "rec_undo_only_a");
    const u = await undoAuto(app, c, d.draftId, d.revision, "ASSIGNMENT");
    expect(u.body.receipt.status).toBe(APPLIED);
    expect((await snapshot(app, c.token, c.dealA.dealId)).todos ?? []).toEqual([]);
    expect((await snapshot(app, c.token, c.dealB.dealId)).todos?.map((t) => t.todoId) ?? []).toEqual([d.todos[1]!.todoId]);
  });

  it("逐件復原回答後再選整場商機不把它加回", async () => {
    const c = await setup();
    const app = appWithPlan(withoutDeal(planFor(undefined, [{ ...todo("寄報價"), dealId: "" }])));
    const d = await draft(c, app, "rec_undo_then_assign");
    const todoId = d.todos[0]!.todoId;
    const a = await assignTodoDeal(app, c, d.draftId, d.revision, todoId, c.dealB.dealId, "cm_answer_once");
    const u = await undoAuto(app, c, d.draftId, a.body.draft.revision, "TODO", { todoId });
    expect(u.body.receipt.status).toBe(APPLIED);
    const m = await assignDraft(app, c, d.draftId, u.body.draft.revision, c.dealA.dealId, "cm_select_whole");
    expect(m.receipt.status).toBe(APPLIED);
    expect((await readDraft(app, c.token, d.draftId)).todos[0]?.state).toBe("TODO_STATE_SUGGESTED");
  });

  it("使用者已指定乙，模型整場和唯一待辦都猜甲時仍以乙為準", async () => {
    const c = await setup();
    const app = appWithPlan(planFor(c.dealA.dealId, [{ ...todo("寄出本案報價"), dealId: c.dealA.dealId }]));
    const d = await draft(c, app, "rec_human_first_explicit", { requestedDealId: c.dealB.dealId });
    expect(d.dealId).toBe(c.dealB.dealId);
    expect(d.todos[0]?.dealId).toBe(c.dealB.dealId);
    expect((await snapshot(app, c.token, c.dealA.dealId)).todos ?? []).toEqual([]);
  });

});
