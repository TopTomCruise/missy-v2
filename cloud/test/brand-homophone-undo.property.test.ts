import fc from "fast-check";
import { describe, expect, it } from "vitest";
import { env, runInDurableObject } from "cloudflare:test";

import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { createFakeProviders } from "../src/providers/index";
import { FIXED_DRAFT_PLAN, type DraftPlan } from "../src/providers/llm";
import {
  BRAND_QINGHE,
  call,
  createDeal,
  draftRequestJson,
  makeApp,
  resetGlobalUsage,
  tokenFor,
  uniqueWorkspace,
  type DealSnapshotJson,
  type DraftJson,
} from "./support";

/**
 * 票 #577：幾場歸到同一既有品牌與商機的會議，中間穿插手改，之後對其中一場按「全部復原」。
 * 人沒動過那一場的值就一定解除歸屬；動過就一定保留。
 * 參考模型只記「每一欄現在是誰給的、在問哪一場」，不看實作。
 */

const DATES = ["2030-03-01", "2030-03-02"] as const;
const CLOSE_DATES = ["2030-05-01", "2030-05-02"] as const;
const STAGES = [DealStage.PROSPECT, DealStage.PROPOSAL, DealStage.NEGOTIATION, DealStage.WON] as const;
type Stage = (typeof STAGES)[number];

interface Meeting {
  readonly stage?: Stage;
  readonly progress?: string;
  readonly close?: string;
}

type Step =
  | { readonly kind: "meet"; readonly meeting: Meeting }
  | { readonly kind: "stage"; readonly stage: Stage }
  | { readonly kind: "progress"; readonly date: string }
  | { readonly kind: "confirmProgress" }
  | { readonly kind: "close"; readonly date: string }
  | { readonly kind: "adoptClose" }
  | { readonly kind: "todo"; readonly pick: number };

const meetingArb: fc.Arbitrary<Meeting> = fc.record(
  {
    stage: fc.constantFrom(...STAGES),
    progress: fc.constantFrom(...DATES),
    close: fc.constantFrom(...CLOSE_DATES),
  },
  { requiredKeys: [] },
);

const stepArb: fc.Arbitrary<Step> = fc.oneof(
  { weight: 5, arbitrary: meetingArb.map((meeting): Step => ({ kind: "meet", meeting })) },
  { weight: 2, arbitrary: fc.constantFrom(...STAGES).map((stage): Step => ({ kind: "stage", stage })) },
  { weight: 2, arbitrary: fc.constantFrom(...DATES).map((date): Step => ({ kind: "progress", date })) },
  { weight: 1, arbitrary: fc.constant<Step>({ kind: "confirmProgress" }) },
  { weight: 2, arbitrary: fc.constantFrom(...CLOSE_DATES).map((date): Step => ({ kind: "close", date })) },
  { weight: 1, arbitrary: fc.constant<Step>({ kind: "adoptClose" }) },
  { weight: 1, arbitrary: fc.nat(3).map((pick): Step => ({ kind: "todo", pick })) },
);

/** 第一步固定是一場會議；之後任意穿插。 */
const scenarioArb = fc.record({
  first: meetingArb,
  rest: fc.array(stepArb, { maxLength: 5 }),
  target: fc.nat(5),
});

interface Model {
  meetings: (Meeting & { readonly closeSeen: boolean })[];
  touched: Set<number>;
  stage: { value: Stage; locked: boolean; owner: number | null; pending: number | null };
  progress: { value: string | null; locked: boolean; owner: number | null; pending: number | null };
  close: { human: string | null; owner: number | null; suggestion: number | null };
  /** 按過「改用」的那一場；依據只留在現在與上一版，之後又手改兩次就查不到了。 */
  adopted: { meeting: number; writesSince: number }[];
}

const emptyModel = (): Model => ({
  meetings: [],
  touched: new Set(),
  stage: { value: DealStage.PROSPECT, locked: false, owner: null, pending: null },
  progress: { value: null, locked: false, owner: null, pending: null },
  close: { human: null, owner: null, suggestion: null },
  adopted: [],
});

const closed = (model: Model): boolean => model.stage.value === DealStage.WON;
const currentClose = (model: Model): string | null =>
  model.close.human ?? (model.close.owner === null ? null : (model.meetings[model.close.owner]?.close ?? null));

function modelMeet(model: Model, meeting: Meeting): void {
  const index = model.meetings.length;
  const closeSeen = meeting.close !== undefined && !closed(model);
  model.meetings.push({ ...meeting, closeSeen });
  if (closeSeen) {
    if (model.close.human === null) model.close.owner = index;
    else model.close.suggestion = meeting.close === model.close.human ? null : index;
  }
  if (meeting.progress !== undefined) {
    const progress = model.progress;
    if (progress.locked) progress.pending = meeting.progress === progress.value ? null : index;
    else Object.assign(progress, { value: meeting.progress, owner: index });
  }
  if (meeting.stage !== undefined) {
    const stage = model.stage;
    if (stage.locked) stage.pending = meeting.stage === stage.value ? null : index;
    else {
      // 成交只提問、不自動記。
      stage.pending = meeting.stage === DealStage.WON ? index : null;
      if (meeting.stage !== DealStage.WON) {
        if (meeting.stage > stage.value) Object.assign(stage, { value: meeting.stage, owner: index });
        else if (meeting.stage === stage.value && stage.owner !== null) stage.owner = index;
      }
    }
  }
}

/** 手改一欄：蓋掉正在生效的那場，或照它問的答案回答，那一場就算被人動過。 */
function modelEdit<T>(
  model: Model,
  field: { value: T; locked: boolean; owner: number | null; pending: number | null },
  value: T,
  asked: (meeting: Meeting) => unknown,
): void {
  if (field.value === value) return;
  if (field.owner !== null) model.touched.add(field.owner);
  else if (field.pending !== null && asked(model.meetings[field.pending]!) === value) model.touched.add(field.pending);
  Object.assign(field, { value, locked: true, owner: null, pending: null });
}

function modelCloseWrite(model: Model, date: string): void {
  if (model.close.owner !== null) model.touched.add(model.close.owner);
  for (const item of model.adopted) item.writesSince += 1;
  model.close = { human: date, owner: null, suggestion: null };
}

const sourceRef = (excerpt: string) => ({ startMs: 0, endMs: 1000, excerpt });

function planOf(dealId: string, index: number, meeting: Meeting): Partial<DraftPlan> {
  return {
    brandId: BRAND_QINGHE,
    dealId,
    todos: [{ text: `第${index}場的待辦`, dueDate: "2030-12-30" }],
    ...(meeting.stage === undefined ? {} : { stage: { stage: meeting.stage, sourceRef: sourceRef(`第${index}場談到階段`) } }),
    ...(meeting.progress === undefined
      ? {}
      : {
          progress: [
            {
              itemId: "signing_date",
              valueJson: JSON.stringify({ date: meeting.progress }),
              sourceRef: sourceRef(`第${index}場談到簽約日`),
            },
          ],
        }),
    ...(meeting.close === undefined
      ? {}
      : { expectedClose: { date: meeting.close, sourceRef: sourceRef(`第${index}場談到成交日`) } }),
  };
}

const APPLIED = "RECEIPT_STATUS_APPLIED";

async function world() {
  await resetGlobalUsage();
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  const app = makeApp();
  const deal = await createDeal(app, token, workspace, "cm_prop_deal", "門市POS導入");
  await runInDurableObject(env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace)), (_instance, state) => {
    state.storage.sql.exec(
      "INSERT OR REPLACE INTO brand (brand_id, display_name, revision, created_at, updated_at, listed) VALUES (?, '晴禾選品', 1, '2026-12-01T00:00:00Z', '2026-12-01T00:00:00Z', 1)",
      BRAND_QINGHE,
    );
  });
  let counter = 0;
  const mutation = (entityId: string, baseRevision: string | number) => ({
    workspace_id: workspace,
    client_mutation_id: `cm_prop_${(counter += 1)}`,
    entity_id: entityId,
    base_revision: String(baseRevision),
  });
  const view = async () => (await call<DealSnapshotJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token })).body;
  const write = async (path: string, json: unknown) => {
    // 待辦動作直接回回執，其他端點把回執包在結果裡。
    const result = await call<{ status?: string; receipt?: { status: string } }>(app, "POST", path, { token, json });
    expect(result.body.receipt?.status ?? result.body.status, `${path} ${JSON.stringify(result.body)}`).toBe(APPLIED);
    return result.body;
  };
  return { workspace, token, app, deal, mutation, view, write };
}

type World = Awaited<ReturnType<typeof world>>;

const signingDate = (snapshot: DealSnapshotJson) =>
  snapshot.progress?.entries?.find((entry) => entry.itemId === "signing_date");

async function run(w: World, model: Model, drafts: DraftJson[], step: Step): Promise<void> {
  const base = `/v1/deals/${w.deal.dealId}`;
  if (step.kind === "meet") {
    const index = drafts.length;
    const app = makeApp({
      providers: createFakeProviders({ llm: { plan: { ...FIXED_DRAFT_PLAN, ...planOf(w.deal.dealId, index, step.meeting) } } }),
    });
    const created = await call<DraftJson>(app, "POST", `/v1/recordings/rec_prop_${index}/draft`, {
      token: w.token,
      json: draftRequestJson("青禾選品這次的進度", undefined, {
        startedAt: `2026-12-1${index + 1}T06:00:00.000Z`,
      }),
    });
    expect(created.body.dealId).toBe(w.deal.dealId);
    drafts.push(created.body);
    modelMeet(model, step.meeting);
    return;
  }
  if (step.kind === "stage") {
    const snapshot = await w.view();
    await w.write(`${base}/stage`, {
      mutation: w.mutation(w.deal.dealId, snapshot.deal.revision),
      stage: `DEAL_STAGE_${DealStage[step.stage]}`,
    });
    modelEdit(model, model.stage, step.stage, (meeting) => meeting.stage);
    return;
  }
  if (step.kind === "progress") {
    const entry = signingDate(await w.view());
    await w.write(`${base}/progress`, {
      mutation: w.mutation(w.deal.dealId, entry?.revision ?? 0),
      item_id: "signing_date",
      term: { date: step.date },
    });
    modelEdit(model, model.progress, step.date, (meeting) => meeting.progress);
    return;
  }
  if (step.kind === "confirmProgress") {
    const pending = model.progress.pending;
    if (pending === null) return;
    const entry = signingDate(await w.view());
    await w.write(`${base}/progress/candidates`, {
      mutation: w.mutation(w.deal.dealId, entry?.revision ?? 0),
      draft_id: drafts[pending]!.draftId,
      item_id: "signing_date",
      decision: "DEAL_PROGRESS_DECISION_CONFIRM",
    });
    model.touched.add(pending);
    Object.assign(model.progress, { value: model.meetings[pending]!.progress!, locked: true, owner: null, pending: null });
    return;
  }
  if (step.kind === "close") {
    // 已成交的商機畫面上沒有成交日可改；同一天又是手填的，端點不寫任何東西。
    if (closed(model) || step.date === model.close.human) return;
    const snapshot = await w.view();
    await w.write(`${base}/expected-close`, {
      mutation: w.mutation(w.deal.dealId, snapshot.expectedClose?.revision ?? 0),
      date: step.date,
    });
    modelCloseWrite(model, step.date);
    return;
  }
  if (step.kind === "adoptClose") {
    const suggestion = model.close.suggestion;
    if (suggestion === null || closed(model)) return;
    const snapshot = await w.view();
    await w.write(`${base}/expected-close/suggestion`, {
      mutation: w.mutation(w.deal.dealId, snapshot.expectedClose?.revision ?? 0),
      draft_id: drafts[suggestion]!.draftId,
      adopt: true,
    });
    for (const item of model.adopted) item.writesSince += 1;
    model.adopted.push({ meeting: suggestion, writesSince: 0 });
    model.close = { human: model.meetings[suggestion]!.close!, owner: null, suggestion: null };
    return;
  }
  const index = step.pick % drafts.length;
  const draft = (await call<DraftJson>(w.app, "GET", `/v1/drafts/${drafts[index]!.draftId}`, { token: w.token })).body;
  const todo = draft.todos[0]!;
  await w.write(`/v1/todos/${todo.todoId}/actions`, {
    mutation: w.mutation(todo.todoId, todo.revision),
    kind: "TODO_ACTION_KIND_UPDATE_TEXT",
    text: `我改過的第${index}場待辦 ${model.adopted.length}${todo.revision}`,
  });
  model.touched.add(index);
}

/** 拿掉那一場之後，商機上該剩下什麼：手改的照舊，其餘照剩下的會議。 */
function without(model: Model, target: number) {
  const others = model.meetings.filter((_meeting, index) => index !== target);
  const stage = model.stage.locked
    ? model.stage.value
    : Math.max(DealStage.PROSPECT, ...others.map((m) => (m.stage === undefined || m.stage === DealStage.WON ? 0 : m.stage)));
  const progress = model.progress.locked
    ? model.progress.value
    : (others.filter((m) => m.progress !== undefined).at(-1)?.progress ?? null);
  const close = model.close.human ?? others.filter((m) => m.closeSeen).at(-1)?.close ?? null;
  return { stage: `DEAL_STAGE_${DealStage[stage]}`, progress: progress ?? "", close: close ?? "" };
}

describe("票 #577 屬性：全部復原只被人動過的內容擋住", () => {
  it("沒有人改過就一定解除歸屬、後一場的值留著；改過就一定保留", async () => {
    const outcomes = { kept: 0, detached: 0 };
    await fc.assert(
      fc.asyncProperty(scenarioArb, async ({ first, rest, target: pick }) => {
        const w = await world();
        const model = emptyModel();
        const drafts: DraftJson[] = [];
        for (const step of [{ kind: "meet", meeting: first } as const, ...rest]) await run(w, model, drafts, step);

        const target = pick % drafts.length;
        const draftId = drafts[target]!.draftId;
        const latest = (await call<DraftJson>(w.app, "GET", `/v1/drafts/${draftId}`, { token: w.token })).body;
        const undone = (await w.write(`/v1/drafts/${draftId}/auto-actions/undo`, {
          mutation: w.mutation(draftId, latest.revision),
          scope: "DRAFT_AUTO_UNDO_SCOPE_ALL",
        })) as unknown as { draft: DraftJson };

        const human = model.touched.has(target) || model.adopted.some((a) => a.meeting === target && a.writesSince <= 1);
        const after = await w.view();
        if (human) {
          outcomes.kept += 1;
          expect(undone.draft.brandId).toBe(BRAND_QINGHE);
          expect(undone.draft.dealId).toBe(w.deal.dealId);
          return;
        }
        outcomes.detached += 1;
        expect(undone.draft.brandAssignmentStatus).toBe("DRAFT_ASSIGNMENT_STATUS_UNASSIGNED");
        expect(undone.draft.dealId ?? "").toBe("");
        expect(after.draftIds ?? []).toEqual(drafts.filter((_d, index) => index !== target).map((d) => d.draftId));
        expect({
          stage: after.deal.stage,
          progress: signingDate(after)?.value?.date ?? "",
          close: after.expectedClose?.date ?? "",
        }).toEqual(without(model, target));
      }),
      { seed: 577, numRuns: 120, endOnFailure: false },
    );
    // 兩邊都要走得夠多次，屬性才算有驗到。
    expect(outcomes.kept).toBeGreaterThan(20);
    expect(outcomes.detached).toBeGreaterThan(20);
  }, 300_000);
});
