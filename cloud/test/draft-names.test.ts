/**
 * 票 #575：信稿、LINE、摘要與待辦用聯絡人的正確名字。
 * 測試走正式 HTTP 路由與 DO alarm；模型是假的，回「聽到的字」加一份換名清單。
 */
import { env, runDurableObjectAlarm, runInDurableObject } from "cloudflare:test";
import { beforeEach, describe, expect, it, vi } from "vitest";

import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { createFakeProviders, setProviderOverride, type FakeProviderOptions } from "../src/providers/index";
import type { DraftPlan, NameContactsRequest } from "../src/providers/llm";
import { FIXED_DRAFT_PLAN } from "../src/providers/llm";
import { createOpenkodoLlmClient } from "../src/providers/openkodo";
import { ZdrEndpoint, whitelistedSpecs } from "../src/providers/zdr";
import { echoed, fakeUpstream, TEST_CODE } from "./fake-upstream";
import {
  addContact,
  BRAND_OTHER,
  BRAND_QINGHE,
  call,
  draftRequestJson,
  makeApp,
  resetGlobalUsage,
  seedFixtureBrand,
  tokenFor,
  uniqueWorkspace,
  type DraftJson,
} from "./support";

type App = ReturnType<typeof makeApp>;

/** 模型聽到的是「陳宜君」，聯絡人上寫的是「陳怡君」。 */
function heardPlan(contactId: string): DraftPlan {
  return {
    ...FIXED_DRAFT_PLAN,
    summary: {
      conclusion: "陳宜君經理要三款禮盒。",
      points: [{ text: "宜君會跟老闆報告", sourceRef: { startMs: 0, endMs: 1000, excerpt: "陳宜君經理，我們確認一下。" } }],
    },
    todos: [{ text: "寄報價給陳宜君", reminderTitle: "寄報價", sourceRef: { startMs: 0, endMs: 1000, excerpt: "陳宜君經理，我們確認一下。" } }],
    letters: [
      { channel: "email", subject: "給宜君的報價", to: [{ name: "陳宜君", email: "" }], paragraphs: [{ text: "宜君您好，" }, { text: "報價週五寄給您。" }] },
      { channel: "line", subject: "", to: [], paragraphs: [{ text: "宜君，週五寄報價給您。" }] },
    ],
    nameFixes: [
      { heard: "陳宜君", correct: "陳怡君", contactId },
      { heard: "宜君", correct: "怡君", contactId },
    ],
  };
}

interface LetterJson {
  readonly channel: string;
  readonly letterId: string;
  readonly subject?: string;
  readonly revision: string;
  readonly to?: { name?: string; email?: string }[];
  readonly paragraphs: { text: string }[];
}

interface NamedDraft extends DraftJson {
  readonly namesPending?: boolean;
  readonly brandId: string;
}

const lettersOf = (draft: DraftJson): LetterJson[] => draft.letters as unknown as LetterJson[];
const emailOf = (draft: DraftJson): LetterJson => lettersOf(draft).find((letter) => letter.channel === "LETTER_CHANNEL_EMAIL") as LetterJson;
const lineOf = (draft: DraftJson): LetterJson => lettersOf(draft).find((letter) => letter.channel === "LETTER_CHANNEL_LINE") as LetterJson;

/** 這份草稿給人看的字（出處原話另外驗）。 */
function shownTexts(draft: DraftJson): string[] {
  const summary = draft.summary as unknown as { conclusion: string; points: { text: string }[] };
  return [
    summary.conclusion,
    ...summary.points.map((point) => point.text),
    ...(draft.todos as unknown as { text: string }[]).map((todo) => todo.text),
    ...lettersOf(draft).flatMap((letter) => [
      letter.subject ?? "",
      ...letter.paragraphs.map((paragraph) => paragraph.text),
      ...(letter.to ?? []).map((recipient) => recipient.name ?? ""),
    ]),
  ];
}

const HEARD_TEXTS = [
  "陳宜君經理要三款禮盒。",
  "宜君會跟老闆報告",
  "寄報價給陳宜君",
  "給宜君的報價",
  "宜君您好，",
  "報價週五寄給您。",
  "陳宜君",
  "",
  "宜君，週五寄報價給您。",
];
const NAMED_TEXTS = [
  "陳怡君經理要三款禮盒。",
  "怡君會跟老闆報告",
  "寄報價給陳怡君",
  "給怡君的報價",
  "怡君您好，",
  "報價週五寄給您。",
  "陳怡君",
  "",
  "怡君，週五寄報價給您。",
];

/** 同一份假供應商給 HTTP 路由與 DO alarm 用。 */
function appFor(workspace: string, llm: NonNullable<FakeProviderOptions["llm"]>): App {
  const providers = createFakeProviders({ llm });
  setProviderOverride(workspace, providers);
  return makeApp({ providers });
}

async function draftFor(app: App, token: string, recordingId: string, brandId?: string): Promise<NamedDraft> {
  const result = await call<NamedDraft>(app, "POST", `/v1/recordings/${recordingId}/draft`, {
    token,
    json: draftRequestJson(undefined, brandId),
  });
  expect(result.status).toBe(201);
  return result.body;
}

async function read(app: App, token: string, draftId: string): Promise<NamedDraft> {
  const result = await call<NamedDraft>(app, "GET", `/v1/drafts/${draftId}`, { token });
  expect(result.status).toBe(200);
  return result.body;
}

beforeEach(resetGlobalUsage);

describe("建草稿時就認得品牌（票 #575）", () => {
  it("信稿、LINE、摘要、待辦換成聯絡人的名字；出處原話不改", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    let contactId = "";
    const app = appFor(workspace, { draft: () => heardPlan(contactId) });
    contactId = await addContact(app, token, workspace, { name: "陳怡君", title: "經理", email: "yichun@qinghe.example" });

    const draft = await draftFor(app, token, "rec_names_known", BRAND_QINGHE);

    expect(shownTexts(draft)).toEqual(NAMED_TEXTS);
    expect(draft.namesPending ?? false).toBe(false);
    const summary = draft.summary as unknown as { points: { sourceRef: { excerpt: string } }[] };
    expect(summary.points[0]?.sourceRef.excerpt).toBe("陳宜君經理，我們確認一下。");
  });
});

// ── 之後才歸品牌 ──────────────────────────────────────────────

const sleep = (ms: number): Promise<void> => new Promise((resolve) => setTimeout(resolve, ms));

async function until(ready: () => boolean | Promise<boolean>): Promise<void> {
  for (let tries = 0; tries < 500; tries += 1) {
    if (await ready()) return;
    await sleep(10);
  }
  throw new Error("等不到");
}

/** 會後整理時還不知道品牌：模型照聽到的寫，沒有清單可換。 */
function unassignedPlan(): DraftPlan {
  const { nameFixes: _none, ...plan } = heardPlan("");
  return plan;
}

interface Naming {
  readonly workspace: string;
  readonly token: string;
  readonly app: App;
  /** 模型被問過的每一次。 */
  readonly asked: NameContactsRequest[];
  /** 放行第幾次（從 0 起）模型呼叫；沒放行的停在原地。 */
  readonly release: (call?: number) => void;
}

/** 假模型停住直到放行，測試才看得到「歸屬已完成、名字還沒換」。 */
async function naming(reply: (request: NameContactsRequest) => unknown, plan: () => DraftPlan = unassignedPlan): Promise<Naming> {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  const asked: NameContactsRequest[] = [];
  const open = new Set<number>();
  const app = appFor(workspace, {
    draft: plan,
    nameContacts: async (request) => {
      const call = asked.push(request) - 1;
      await until(() => open.has(call));
      return reply(request);
    },
  });
  return { workspace, token, app, asked, release: (call = 0) => void open.add(call) };
}

const sameFixes = (request: NameContactsRequest): unknown => {
  const contactId = request.contacts[0]?.contactId ?? "";
  return { nameFixes: [{ heard: "陳宜君", correct: "陳怡君", contactId }, { heard: "宜君", correct: "怡君", contactId }] };
};

/** 夾具品牌叫「未命名品牌」會被當成佔位；改個名字才是使用者看得到的品牌。 */
async function namedBrand(workspace: string, brandId: string, displayName: string): Promise<void> {
  await seedFixtureBrand(workspace, brandId);
  await sqlOf(workspace, (sql) => {
    sql.exec("UPDATE brand SET display_name = ?, listed = 1 WHERE brand_id = ?", displayName, brandId);
  });
}

async function addYichun(test: Naming, brandId = BRAND_QINGHE): Promise<string> {
  await namedBrand(test.workspace, brandId, "晴禾選品");
  return addContact(test.app, test.token, test.workspace, { name: "陳怡君", title: "經理", brandIds: [brandId] });
}

let assignment = 0;

async function assign(test: Naming, draftId: string, brandId: string, mutationId?: string, baseRevision?: string) {
  assignment += 1;
  const revision = baseRevision ?? String((await read(test.app, test.token, draftId)).revision);
  const result = await call<{ receipt?: { status?: string } }>(test.app, "POST", `/v1/drafts/${draftId}/brand-assignments`, {
    token: test.token,
    json: {
      mutation: {
        workspace_id: test.workspace,
        client_mutation_id: mutationId ?? `cm_name_assign_${assignment}`,
        entity_id: draftId,
        base_revision: revision,
      },
      target: "BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND",
      brand_id: brandId,
      display_name: "",
    },
  });
  expect(result.body.receipt?.status).toBe("RECEIPT_STATUS_APPLIED");
}

const stubOf = (workspace: string) => env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));

/** DO 的 alarm 可能已經自己醒了；沒有就叫它。不等它跑完（模型停著）。 */
async function wake(test: Naming, calls = 1): Promise<void> {
  const running = runDurableObjectAlarm(stubOf(test.workspace));
  void running.catch(() => undefined);
  await until(() => test.asked.length >= calls);
}

async function settled(test: Naming, draftId: string): Promise<NamedDraft> {
  await until(async () => (await read(test.app, test.token, draftId)).namesPending !== true);
  return read(test.app, test.token, draftId);
}

const sqlOf = <T>(workspace: string, work: (sql: SqlStorage) => T): Promise<T> =>
  runInDurableObject(stubOf(workspace), (_instance, state) => work(state.storage.sql));

const journalOf = (workspace: string, draftId: string): Promise<string> =>
  sqlOf(workspace, (sql) => String(sql.exec("SELECT name_fixes_json FROM draft WHERE draft_id = ?", draftId).one()["name_fixes_json"]));

async function editBody(test: Naming, letter: LetterJson, textValue: string): Promise<void> {
  const result = await call<{ status?: string }>(test.app, "POST", `/v1/letters/${letter.letterId}/edits`, {
    token: test.token,
    json: {
      mutation: {
        workspace_id: test.workspace,
        client_mutation_id: `cm_name_edit_${letter.letterId}_${letter.revision}`,
        entity_id: letter.letterId,
        base_revision: letter.revision,
      },
      field: "LETTER_FIELD_BODY",
      text: textValue,
    },
  });
  expect(result.body.status).toBe("RECEIPT_STATUS_APPLIED");
}

async function editTodo(test: Naming, draft: NamedDraft, textValue: string): Promise<void> {
  const todo = (draft.todos as unknown as { todoId: string; revision: string }[])[0]!;
  const result = await call<{ status?: string }>(test.app, "POST", `/v1/todos/${todo.todoId}/actions`, {
    token: test.token,
    json: {
      mutation: {
        workspace_id: test.workspace,
        client_mutation_id: `cm_name_todo_${todo.todoId}`,
        entity_id: todo.todoId,
        base_revision: todo.revision,
      },
      kind: "TODO_ACTION_KIND_UPDATE_TEXT",
      text: textValue,
    },
  });
  expect(result.status).toBe(200);
}

const todoText = (draft: DraftJson): string => (draft.todos as unknown as { text: string }[])[0]?.text ?? "";
const bodyOf = (letter: LetterJson): string[] => letter.paragraphs.map((paragraph) => paragraph.text);

describe("之後才歸品牌（票 #575）", () => {
  it("歸屬先完成，名字隨後換好；同一次歸屬重送不再打模型", async () => {
    const test = await naming(sameFixes);
    await addYichun(test);
    const before = await draftFor(test.app, test.token, "rec_names_later");
    expect(shownTexts(before)).toEqual(HEARD_TEXTS);

    await assign(test, before.draftId, BRAND_QINGHE, "cm_name_once", "1");
    await wake(test);
    const during = await read(test.app, test.token, before.draftId);
    expect(during.brandId).toBe(BRAND_QINGHE);
    expect(during.namesPending).toBe(true);
    expect(shownTexts(during)).toEqual(HEARD_TEXTS);

    test.release();
    const after = await settled(test, before.draftId);
    expect(shownTexts(after)).toEqual(NAMED_TEXTS);
    // 換名不前進版號：手機手上的版號還能用。
    expect(lettersOf(after).map((letter) => letter.revision)).toEqual(lettersOf(during).map((letter) => letter.revision));
    expect((after.summary as unknown as { points: { sourceRef: unknown }[] }).points[0]?.sourceRef).toEqual(
      (before.summary as unknown as { points: { sourceRef: unknown }[] }).points[0]?.sourceRef,
    );
    // 出處原話不送去改。
    expect(test.asked[0]?.texts.join()).not.toContain("我們確認一下");

    await assign(test, before.draftId, BRAND_QINGHE, "cm_name_once", "1");
    await runDurableObjectAlarm(stubOf(test.workspace));
    expect(test.asked).toHaveLength(1);
  });

  it("復原歸屬：沒動過的回到原字；使用者改過的整段不動，原本就寫對的也不動", async () => {
    const test = await naming(sameFixes, () => {
      const plan = unassignedPlan();
      return {
        ...plan,
        letters: plan.letters.map((letter) =>
          letter.channel === "line" ? { ...letter, paragraphs: [...letter.paragraphs, { text: "怡君那邊另有副本。" }] } : letter,
        ),
      };
    });
    await addYichun(test);
    const before = await draftFor(test.app, test.token, "rec_names_undo");
    const placeholder = before.brandId;
    await assign(test, before.draftId, BRAND_QINGHE);
    await wake(test);
    test.release();
    const named = await settled(test, before.draftId);
    await editBody(test, emailOf(named), "怡君您好，\n\n報價明天就寄給您。");
    await editTodo(test, named, "明天寄新版報價給陳怡君");

    await assign(test, before.draftId, placeholder);
    const undone = await read(test.app, test.token, before.draftId);

    expect(undone.namesPending ?? false).toBe(false);
    expect(bodyOf(emailOf(undone))).toEqual(["怡君您好，", "報價明天就寄給您。"]);
    expect(todoText(undone)).toBe("明天寄新版報價給陳怡君");
    expect(bodyOf(lineOf(undone))).toEqual(["宜君，週五寄報價給您。", "怡君那邊另有副本。"]);
    expect(emailOf(undone).subject).toBe("給宜君的報價");
    expect((undone.summary as unknown as { conclusion: string }).conclusion).toBe("陳宜君經理要三款禮盒。");
    expect(test.asked).toHaveLength(1);
  });

  it("等模型時使用者改的那一段與待辦不蓋掉；舊版號送來的修改照樣套得上", async () => {
    const test = await naming(sameFixes);
    await addYichun(test);
    const before = await draftFor(test.app, test.token, "rec_names_midedit");
    await assign(test, before.draftId, BRAND_QINGHE);
    await wake(test);
    const during = await read(test.app, test.token, before.draftId);
    await editBody(test, lineOf(during), "宜君，改成週四寄給您。");
    await editTodo(test, during, "週四寄報價給陳宜君");

    test.release();
    const after = await settled(test, before.draftId);

    expect(bodyOf(lineOf(after))).toEqual(["宜君，改成週四寄給您。"]);
    expect(todoText(after)).toBe("週四寄報價給陳宜君");
    expect(bodyOf(emailOf(after))).toEqual(["怡君您好，", "報價週五寄給您。"]);

    // 手機在換名前就打好、換名後才送到：照原版號套用，以使用者的字為準。
    await editBody(test, emailOf(during), "宜君您好，\n\n週四見。");
    expect(bodyOf(emailOf(await read(test.app, test.token, before.draftId)))).toEqual(["宜君您好，", "週四見。"]);
  });

  it("跟換名前後那一段有任何不同就整段不動，不管是誰改的", async () => {
    const test = await naming(sameFixes);
    await addYichun(test);
    const before = await draftFor(test.app, test.token, "rec_names_exact");
    const placeholder = before.brandId;
    const rewrite = (column: "conclusion" | "point", value: string) =>
      sqlOf(test.workspace, (sql) => {
        if (column === "conclusion") sql.exec("UPDATE summary SET conclusion = ? WHERE draft_id = ?", value, before.draftId);
        else sql.exec("UPDATE summary_point SET text = ? WHERE draft_id = ?", value, before.draftId);
      });
    const conclusionOf = (draft: DraftJson) => (draft.summary as unknown as { conclusion: string }).conclusion;
    const pointOf = (draft: DraftJson) => (draft.summary as unknown as { points: { text: string }[] }).points[0]?.text;

    await assign(test, before.draftId, BRAND_QINGHE);
    await wake(test);
    await rewrite("conclusion", "陳宜君經理改要五款。"); // 等模型時變了
    test.release();
    const named = await settled(test, before.draftId);
    expect(conclusionOf(named)).toBe("陳宜君經理改要五款。");
    expect(pointOf(named)).toBe("怡君會跟老闆報告");

    await rewrite("point", "怡君會跟老闆和財務報告"); // 換好之後又變了
    await assign(test, before.draftId, placeholder);
    const undone = await read(test.app, test.token, before.draftId);
    expect(pointOf(undone)).toBe("怡君會跟老闆和財務報告");
    expect(emailOf(undone).subject).toBe("給宜君的報價");
  });

  it("歸屬之前就改過字的待辦與信稿不換", async () => {
    const test = await naming(sameFixes);
    await addYichun(test);
    const before = await draftFor(test.app, test.token, "rec_names_preedit");
    await editTodo(test, before, "週四寄報價給陳宜君");
    await editBody(test, lineOf(before), "宜君，週四寄給您。");

    await assign(test, before.draftId, BRAND_QINGHE);
    await wake(test);
    test.release();
    const after = await settled(test, before.draftId);

    expect(todoText(after)).toBe("週四寄報價給陳宜君");
    expect(bodyOf(lineOf(after))).toEqual(["宜君，週四寄給您。"]);
    expect(emailOf(after).subject).toBe("給怡君的報價");
  });

  it("改歸另一家：先還原再照新品牌換；上一家晚回來的結果整份丟掉", async () => {
    const test = await naming((request) => {
      const contact = request.contacts[0]!;
      const given = contact.name.slice(1);
      return { nameFixes: [{ heard: "陳宜君", correct: contact.name, contactId: contact.contactId }, { heard: "宜君", correct: given, contactId: contact.contactId }] };
    });
    await addYichun(test);
    await namedBrand(test.workspace, BRAND_OTHER, "山嵐茶行");
    await addContact(test.app, test.token, test.workspace, { name: "陳儀君", brandIds: [BRAND_OTHER] });
    const before = await draftFor(test.app, test.token, "rec_names_switch");

    await assign(test, before.draftId, BRAND_QINGHE);
    await wake(test, 1);
    await assign(test, before.draftId, BRAND_OTHER);
    test.release(0); // 晴禾那次晚回來
    await wake(test, 2);
    expect(shownTexts(await read(test.app, test.token, before.draftId))).toEqual(HEARD_TEXTS);
    test.release(1);
    const after = await settled(test, before.draftId);
    expect(emailOf(after).subject).toBe("給儀君的報價");
    expect(todoText(after)).toBe("寄報價給陳儀君");

    // 已經換好再改歸：先回原字，再換成這一家的寫法。
    await assign(test, before.draftId, BRAND_QINGHE);
    await wake(test, 3);
    expect(shownTexts(await read(test.app, test.token, before.draftId))).toEqual(HEARD_TEXTS);
    test.release(2);
    expect(shownTexts(await settled(test, before.draftId))).toEqual(NAMED_TEXTS);
  });
});

describe("namesPending 一定會結束（票 #575）", () => {
  async function assigned(reply: (request: NameContactsRequest) => unknown, recordingId: string) {
    const test = await naming(reply);
    await addYichun(test);
    const draft = await draftFor(test.app, test.token, recordingId);
    await assign(test, draft.draftId, BRAND_QINGHE);
    await wake(test);
    expect((await read(test.app, test.token, draft.draftId)).namesPending).toBe(true);
    return { test, draftId: draft.draftId };
  }

  it.each([
    ["模型失敗", (): unknown => SummarizeFailure.UPSTREAM_UNAVAILABLE],
    ["模型丟例外", (): unknown => { throw new Error("boom"); }],
    ["模型回奇怪的東西", (): unknown => ({ nameFixes: "no" })],
    ["沒有要換的", (): unknown => ({ nameFixes: [] })],
  ])("%s：變回 false、維持原字，歸屬不受影響", async (label, reply) => {
    const { test, draftId } = await assigned(reply, `rec_names_end_${label.length}_${label.charCodeAt(2)}`);
    test.release();
    const after = await settled(test, draftId);
    expect(shownTexts(after)).toEqual(HEARD_TEXTS);
    expect(after.brandId).toBe(BRAND_QINGHE);
  });

  it("模型遲遲不回、或 DO 中途重啟：時間到就是 false，而且不重打", async () => {
    const { test, draftId } = await assigned(sameFixes, "rec_names_stuck");
    const journal = JSON.parse(await journalOf(test.workspace, draftId)) as { job: { claimed?: boolean; until: number } };
    expect(journal.job.claimed).toBe(true);
    expect(journal.job.until).toBeLessThanOrEqual(Date.now() + 90_000);
    // 重啟後記憶體裡沒有那次呼叫，只剩這一列；把時間撥到期限之後。
    await sqlOf(test.workspace, (sql) => {
      sql.exec("UPDATE draft SET name_fixes_json = ? WHERE draft_id = ?", JSON.stringify({ ...journal, job: { ...journal.job, until: Date.now() - 1 } }), draftId);
    });
    expect((await read(test.app, test.token, draftId)).namesPending ?? false).toBe(false);
    await runDurableObjectAlarm(stubOf(test.workspace));
    expect(test.asked).toHaveLength(1);
    test.release();
  });

  it("重啟後留下的已開始工作：還沒到期也不重打", async () => {
    const test = await naming(sameFixes);
    await addYichun(test);
    const draft = await draftFor(test.app, test.token, "rec_names_restart");
    await runInDurableObject(stubOf(test.workspace), async (_instance, state) => {
      const job = { token: "before_restart", brandId: BRAND_QINGHE, until: Date.now() + 60_000, claimed: true };
      state.storage.sql.exec("UPDATE draft SET name_fixes_json = ? WHERE draft_id = ?", JSON.stringify({ tracked: true, job }), draft.draftId);
      await state.storage.setAlarm(Date.now() + 60_000);
    });
    await runDurableObjectAlarm(stubOf(test.workspace));
    expect(test.asked).toHaveLength(0);
  });

  it("超過模型額度：不打模型、變回 false", async () => {
    const test = await naming(sameFixes);
    await addYichun(test);
    const draft = await draftFor(test.app, test.token, "rec_names_quota");
    const bindings = env as unknown as { LLM_TOKENS_PER_DAY?: string | undefined };
    const limit = bindings.LLM_TOKENS_PER_DAY;
    bindings.LLM_TOKENS_PER_DAY = "1";
    try {
      await assign(test, draft.draftId, BRAND_QINGHE);
      await runDurableObjectAlarm(stubOf(test.workspace));
      expect(shownTexts(await settled(test, draft.draftId))).toEqual(HEARD_TEXTS);
      expect(test.asked).toHaveLength(0);
    } finally {
      bindings.LLM_TOKENS_PER_DAY = limit;
    }
  });
});

describe("換名紀錄是草稿原文（票 #575）", () => {
  it.each([
    ["draft-deletion", { scope: "DRAFT_DELETION_SCOPE_DRAFT_ONLY" }],
    ["private-deletion", {}],
  ])("%s 之後跟草稿一起不見", async (route, extra) => {
    const test = await naming(sameFixes);
    await addYichun(test);
    const recordingId = `rec_names_gone_${route.length}`;
    const draft = await draftFor(test.app, test.token, recordingId);
    await assign(test, draft.draftId, BRAND_QINGHE);
    await wake(test);
    test.release();
    await settled(test, draft.draftId);
    expect(await journalOf(test.workspace, draft.draftId)).toContain("宜君");

    const deleted = await call(test.app, "POST", `/v1/recordings/${recordingId}/${route}`, {
      token: test.token,
      json: {
        mutation: { workspace_id: test.workspace, client_mutation_id: `cm_gone_${route}`, entity_id: recordingId, base_revision: "0" },
        ...extra,
      },
    });
    expect(deleted.status).toBe(200);
    const left = await sqlOf(test.workspace, (sql) => sql.exec("SELECT name_fixes_json FROM draft").toArray());
    expect(left).toEqual([]);
  });

  it("不經契約送到手機，日誌裡沒有名字；之後才歸的那次走真的模型 client", async () => {
    const spec = whitelistedSpecs().find((candidate) => candidate.kind === "llm")!;
    const sent: string[] = [];
    let contactId = "";
    const upstream = fakeUpstream((request) => {
      sent.push(request.body ?? "");
      const content = JSON.stringify({ nameFixes: [{ heard: "宜君", correct: "怡君", contactId }] });
      return { sse: [`data: ${JSON.stringify({ choices: [{ delta: { content: echoed(content) } }] })}\n\n`, "data: [DONE]\n\n"] };
    });
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const fake = createFakeProviders({ llm: { draft: unassignedPlan } });
    const client = createOpenkodoLlmClient(ZdrEndpoint.approve(spec), { apiKey: "test-key-not-real", fetch: upstream.fetch, random: () => TEST_CODE });
    // 路由每次請求都把 deps 的供應商交給 DO：alarm 用的也是這一份。
    const providers = { ...fake, llm: { ...fake.llm, nameContacts: client.nameContacts! } };
    const app = makeApp({ providers });
    const test: Naming = { workspace, token, app, asked: [], release: () => undefined };
    contactId = await addYichun(test);
    const logged: string[] = [];
    const spies = (["log", "info", "warn", "error"] as const).map((level) =>
      vi.spyOn(console, level).mockImplementation((...args: unknown[]) => void logged.push(args.map(String).join(" "))),
    );
    try {
      const draft = await draftFor(app, token, "rec_names_private");
      await assign(test, draft.draftId, BRAND_QINGHE);
      await runDurableObjectAlarm(stubOf(workspace));
      const after = await settled(test, draft.draftId);

      expect(emailOf(after).subject).toBe("給怡君的報價");
      expect(sent).toHaveLength(1);
      expect(sent[0]).toContain("陳怡君");
      expect(JSON.stringify(after)).not.toMatch(/nameFixes|name_fixes|tracked|editedTodos|changes/);
      expect(logged.join("\n")).toContain("draft_names");
      expect(logged.join("\n")).not.toMatch(/宜君|怡君/);
    } finally {
      for (const spy of spies) spy.mockRestore();
    }
  });

  it("舊資料的空字串與壞掉的內容：照常打開、不還原", async () => {
    const test = await naming(sameFixes);
    await addYichun(test);
    const draft = await draftFor(test.app, test.token, "rec_names_broken");
    const placeholder = draft.brandId;
    await assign(test, draft.draftId, BRAND_QINGHE);
    await wake(test);
    test.release();
    await settled(test, draft.draftId);
    for (const broken of ["{oops", "[1]", '{"changes":[{"ref":1}]}', ""]) {
      await sqlOf(test.workspace, (sql) => {
        sql.exec("UPDATE draft SET name_fixes_json = ? WHERE draft_id = ?", broken, draft.draftId);
      });
      const opened = await read(test.app, test.token, draft.draftId);
      expect(opened.namesPending ?? false).toBe(false);
      expect(shownTexts(opened)).toEqual(NAMED_TEXTS);
    }
    await assign(test, draft.draftId, placeholder);
    expect(shownTexts(await read(test.app, test.token, draft.draftId))).toEqual(NAMED_TEXTS);
  });
});

describe("模型自己歸的品牌被復原（票 #575）", () => {
  it("名字跟著歸屬回到原本的字", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    let contactId = "";
    const app = appFor(workspace, { draft: () => ({ ...heardPlan(contactId), brandId: BRAND_QINGHE }) });
    await namedBrand(workspace, BRAND_QINGHE, "晴禾選品");
    contactId = await addContact(app, token, workspace, { name: "陳怡君" });
    const draft = await draftFor(app, token, "rec_names_autoundo");
    expect(shownTexts(draft)).toEqual(NAMED_TEXTS);

    const undone = await call<{ draft?: NamedDraft }>(app, "POST", `/v1/drafts/${draft.draftId}/auto-actions/undo`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_names_autoundo", entity_id: draft.draftId, base_revision: String(draft.revision) },
        scope: "DRAFT_AUTO_UNDO_SCOPE_ALL",
      },
    });
    expect(undone.status).toBe(200);
    const after = await read(app, token, draft.draftId);
    expect(after.brandId).not.toBe(BRAND_QINGHE);
    expect(shownTexts(after)).toEqual(HEARD_TEXTS);
  });
});

describe("模型給的換名清單只收得住的那幾筆（票 #575）", () => {
  const TEXT = "陳宜君經理、王經理、王大明、Kelvin 與 Kelvinator 都在，程經理另外約。";

  /** 回寫進 LINE 內文的字：換了什麼一眼看得到。 */
  async function renamed(fixes: (ids: Record<string, string>) => DraftPlan["nameFixes"], body = TEXT): Promise<string> {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const ids: Record<string, string> = {};
    const app = appFor(workspace, {
      draft: () => ({
        ...unassignedPlan(),
        letters: [{ channel: "line", subject: "", paragraphs: [{ text: body }] }],
        nameFixes: fixes(ids) ?? [],
      }),
    });
    await namedBrand(workspace, BRAND_QINGHE, "晴禾選品");
    await namedBrand(workspace, BRAND_OTHER, "山嵐茶行");
    for (const [key, name, title, brandId] of [
      ["yi", "陳怡君", "經理", BRAND_QINGHE],
      ["ming", "王小明", "王經理", BRAND_QINGHE],
      ["daming", "王大明", "", BRAND_QINGHE],
      ["kevin", "Kevin Lin", "", BRAND_QINGHE],
      ["other", "陳儀君", "", BRAND_OTHER],
    ] as const) {
      ids[key] = await addContact(app, token, workspace, { name, title, brandIds: [brandId] });
    }
    const draft = await draftFor(app, token, "rec_names_guard", BRAND_QINGHE);
    return lineOf(draft).paragraphs[0]?.text ?? "";
  }

  it.each([
    ["清單上沒有的 id", () => [{ heard: "陳宜君", correct: "陳怡君", contactId: "contact_nobody" }]],
    ["別的品牌的人", (ids: Record<string, string>) => [{ heard: "陳宜君", correct: "陳儀君", contactId: ids["other"]! }]],
    ["只叫職稱", (ids: Record<string, string>) => [{ heard: "王經理", correct: "王小明", contactId: ids["ming"]! }]],
    ["原字不在文字裡", (ids: Record<string, string>) => [{ heard: "陳亦君", correct: "陳怡君", contactId: ids["yi"]! }]],
    ["寫法不是從姓名來的", (ids: Record<string, string>) => [{ heard: "程經理", correct: "周經理", contactId: ids["yi"]! }]],
    ["把稱呼拉長或縮短", (ids: Record<string, string>) => [{ heard: "程經理", correct: "陳怡君經理", contactId: ids["yi"]! }]],
    ["聽到的本來就是同品牌另一位", (ids: Record<string, string>) => [{ heard: "王大明", correct: "王小明", contactId: ids["ming"]! }]],
    ["同一個寫法指到兩個人", (ids: Record<string, string>) => [
      { heard: "陳宜君", correct: "陳怡君", contactId: ids["yi"]! },
      { heard: "陳宜君", correct: "王小明", contactId: ids["ming"]! },
    ]],
    ["只有一個字", (ids: Record<string, string>) => [{ heard: "程", correct: "陳", contactId: ids["yi"]! }]],
    ["只靠姓稱呼，而聽到的姓本來就有人", (ids: Record<string, string>) => [{ heard: "王經理", correct: "陳經理", contactId: ids["yi"]! }]],
  ])("%s：照聽到的寫", async (_label, fixes) => {
    expect(await renamed(fixes)).toBe(TEXT);
  });

  it("聽錯的姓（文字裡有那位的名）、英文名字照清單換；英文只換整個字", async () => {
    const text = await renamed(
      (ids) => [
        { heard: "程經理", correct: "陳經理", contactId: ids["yi"]! },
        { heard: "Kelvin", correct: "Kevin", contactId: ids["kevin"]! },
      ],
      `${TEXT}怡君也會到。`,
    );
    expect(text).toBe("陳宜君經理、王經理、王大明、Kevin 與 Kelvinator 都在，陳經理另外約。怡君也會到。");
  });

  it.each([
    ["換姓而文字裡沒有那位的名", "程經理，週三見。", "程經理", "陳經理", "陳怡君"],
    ["前面多一個稱呼的也算換姓", "老闆程經理，週三見。", "老闆程經理", "老闆陳經理", "陳怡君"],
    ["單名不能被別的詞裡同一個字佐證", "汪經理明天來。", "汪經理", "王經理", "王明"],
    ["換掉的名字讀音不同", "老闆李國華點頭。", "李國華", "李國豪", "李國豪"],
    ["換掉的姓讀音不相近", "黃經理跟小美都到。", "黃經理", "王經理", "王小美"],
  ])("%s：照聽到的寫", async (_label, text, heard, correct, name) => {
    expect(await renamedFor(name, text, { heard, correct })).toBe(text);
  });

  it.each([
    ["單名帶姓出現在別處", "汪經理，王明會到。", "汪經理", "王經理", "王明", "王經理，王明會到。"],
    ["前後鼻音的姓、文字裡有名", "凌經理好。佩君也在。", "凌經理", "林經理", "林佩君", "林經理好。佩君也在。"],
  ])("%s：換", async (_label, text, heard, correct, name, expected) => {
    expect(await renamedFor(name, text, { heard, correct })).toBe(expected);
  });

  it("換姓而聽到的那個姓另有其人：文字裡有那位的名也照聽到的寫", async () => {
    const text = "程經理好，怡君也會到。";
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    let contactId = "";
    const app = appFor(workspace, {
      draft: () => ({ ...unassignedPlan(), letters: [{ channel: "line", subject: "", paragraphs: [{ text }] }], nameFixes: [{ heard: "程經理", correct: "陳經理", contactId }] }),
    });
    await namedBrand(workspace, BRAND_QINGHE, "晴禾選品");
    contactId = await addContact(app, token, workspace, { name: "陳怡君", title: "經理", brandIds: [BRAND_QINGHE] });
    await addContact(app, token, workspace, { name: "程大同", title: "經理", brandIds: [BRAND_QINGHE] });
    const draft = await draftFor(app, token, "rec_names_same_surname", BRAND_QINGHE);
    expect(lineOf(draft).paragraphs[0]?.text).toBe(text);
  });

  it("只有收件人欄有那位的名，不算佐證", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    let contactId = "";
    const app = appFor(workspace, {
      draft: () => ({
        ...unassignedPlan(),
        letters: [{ channel: "line", subject: "", to: [{ name: "陳怡君", email: "" }], paragraphs: [{ text: "程經理，週三見。" }] }],
        nameFixes: [{ heard: "程經理", correct: "陳經理", contactId }],
      }),
    });
    await namedBrand(workspace, BRAND_QINGHE, "晴禾選品");
    contactId = await addContact(app, token, workspace, { name: "陳怡君", title: "經理", brandIds: [BRAND_QINGHE] });
    const draft = await draftFor(app, token, "rec_names_recipient", BRAND_QINGHE);
    expect(lineOf(draft).paragraphs[0]?.text).toBe("程經理，週三見。");
  });

  /** 清單只有一位：回 LINE 內文。 */
  async function renamedFor(name: string, text: string, fix: { heard: string; correct: string }): Promise<string> {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    let contactId = "";
    const app = appFor(workspace, {
      draft: () => ({ ...unassignedPlan(), letters: [{ channel: "line", subject: "", paragraphs: [{ text }] }], nameFixes: [{ ...fix, contactId }] }),
    });
    await namedBrand(workspace, BRAND_QINGHE, "晴禾選品");
    contactId = await addContact(app, token, workspace, { name, title: "經理", brandIds: [BRAND_QINGHE] });
    const draft = await draftFor(app, token, "rec_names_single", BRAND_QINGHE);
    return lineOf(draft).paragraphs[0]?.text ?? "";
  }
});

it("同一串字也用在普通詞時，不能把連假期間改成連佳琪間", async () => {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  let contactId = "";
  const app = appFor(workspace, {
    draft: () => ({
      ...unassignedPlan(),
      letters: [{ channel: "line", subject: "", paragraphs: [{ text: "假期您好，連假期間照常出貨。" }] }],
      nameFixes: [{ heard: "假期", correct: "佳琪", contactId }],
    }),
  });
  await namedBrand(workspace, BRAND_QINGHE, "晴禾選品");
  contactId = await addContact(app, token, workspace, { name: "王佳琪", brandIds: [BRAND_QINGHE] });
  const draft = await draftFor(app, token, "rec_names_phrase", BRAND_QINGHE);
  expect(bodyOf(lineOf(draft))[0]).toContain("連假期間照常出貨。");
});

it("換名工作到期後，晚到的答案不能再改原字", async () => {
  const test = await naming(sameFixes);
  await addYichun(test);
  const { draftId } = await draftFor(test.app, test.token, "rec_names_late");
  await assign(test, draftId, BRAND_QINGHE);
  await wake(test);
  const journal = JSON.parse(await journalOf(test.workspace, draftId));
  journal.job.until = Date.now() - 1;
  await sqlOf(test.workspace, sql => {
    sql.exec("UPDATE draft SET name_fixes_json = ? WHERE draft_id = ?", JSON.stringify(journal), draftId);
  });
  expect((await read(test.app, test.token, draftId)).namesPending ?? false).toBe(false);
  test.release();
  await until(async () => !JSON.parse(await journalOf(test.workspace, draftId)).job);
  expect(bodyOf(lineOf(await read(test.app, test.token, draftId)))).toEqual(["宜君，週五寄報價給您。"]);
});

it("換名紀錄部分損壞時不復原", async () => {
  const test = await naming(sameFixes);
  await addYichun(test);
  const { draftId, brandId } = await draftFor(test.app, test.token, "rec_names_partial");
  await assign(test, draftId, BRAND_QINGHE);
  await wake(test);
  test.release();
  await settled(test, draftId);
  const journal = JSON.parse(await journalOf(test.workspace, draftId));
  journal.changes[0] = null;
  await sqlOf(test.workspace, sql => {
    sql.exec("UPDATE draft SET name_fixes_json = ? WHERE draft_id = ?", JSON.stringify(journal), draftId);
  });
  await assign(test, draftId, brandId);
  expect(shownTexts(await read(test.app, test.token, draftId))).toEqual(NAMED_TEXTS);
});

it("程經理改為陳經理時，職稱工程經理不改", async () => {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  let contactId = "";
  const app = appFor(workspace, {
    draft: () => ({
      ...unassignedPlan(),
      letters: [{ channel: "line", subject: "", paragraphs: [{ text: "程經理您好，請和工程經理確認交期，謝謝怡君。" }] }],
      nameFixes: [{ heard: "程經理", correct: "陳經理", contactId }],
    }),
  });
  await namedBrand(workspace, BRAND_QINGHE, "晴禾選品");
  contactId = await addContact(app, token, workspace, { name: "陳怡君", brandIds: [BRAND_QINGHE] });
  const draft = await draftFor(app, token, "rec_names_title", BRAND_QINGHE);
  expect(bodyOf(lineOf(draft))[0]).toContain("請和工程經理確認交期");
});
it("同一串字也用在普通詞時，不能把假期改成佳琪", async () => {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  let contactId = "";
  const app = appFor(workspace, {
    draft: () => ({
      ...unassignedPlan(),
      letters: [{ channel: "line", subject: "", paragraphs: [{ text: "假期您好，假期照常出貨。" }] }],
      nameFixes: [{ heard: "假期", correct: "佳琪", contactId }],
    }),
  });
  await namedBrand(workspace, BRAND_QINGHE, "晴禾選品");
  contactId = await addContact(app, token, workspace, { name: "王佳琪", brandIds: [BRAND_QINGHE] });
  const draft = await draftFor(app, token, "rec_names_word", BRAND_QINGHE);
  expect(bodyOf(lineOf(draft))[0]).toContain("假期照常出貨。");
});
it("同一串字也用在普通詞時，不能把國定假期改成國定佳琪", async () => {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  let contactId = "";
  const app = appFor(workspace, {
    draft: () => ({
      ...unassignedPlan(),
      letters: [{ channel: "line", subject: "", paragraphs: [{ text: "假期您好，國定假期照常出貨。" }] }],
      nameFixes: [{ heard: "假期", correct: "佳琪", contactId }],
    }),
  });
  await namedBrand(workspace, BRAND_QINGHE, "晴禾選品");
  contactId = await addContact(app, token, workspace, { name: "王佳琪", brandIds: [BRAND_QINGHE] });
  const draft = await draftFor(app, token, "rec_names_holiday", BRAND_QINGHE);
  expect(bodyOf(lineOf(draft))[0]).toContain("國定假期照常出貨。");
});
it("換名紀錄欄位索引損壞時不復原", async () => {
  const test = await naming(sameFixes);
  await addYichun(test);
  const { draftId, brandId } = await draftFor(test.app, test.token, "rec_names_ref");
  await assign(test, draftId, BRAND_QINGHE);
  await wake(test);
  test.release();
  await settled(test, draftId);
  const journal = JSON.parse(await journalOf(test.workspace, draftId));
  journal.changes[0].ref = [null];
  await sqlOf(test.workspace, sql => {
    sql.exec("UPDATE draft SET name_fixes_json = ? WHERE draft_id = ?", JSON.stringify(journal), draftId);
  });
  await assign(test, draftId, brandId);
  expect(shownTexts(await read(test.app, test.token, draftId))).toEqual(NAMED_TEXTS);
});

it("本身是詞的名字：單獨出現照原字，全名與帶職稱照換", async () => {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  let contactId = "";
  const app = appFor(workspace, {
    draft: () => ({
      ...unassignedPlan(),
      letters: [{ channel: "line", subject: "", paragraphs: [{ text: "王美玲您好，美玲經理請看，美玲收到了嗎？" }] }],
      nameFixes: [
        { heard: "王美玲", correct: "王美鈴", contactId },
        { heard: "美玲經理", correct: "美鈴經理", contactId },
        { heard: "美玲", correct: "美鈴", contactId },
      ],
    }),
  });
  await namedBrand(workspace, BRAND_QINGHE, "晴禾選品");
  contactId = await addContact(app, token, workspace, { name: "王美鈴", title: "經理", brandIds: [BRAND_QINGHE] });
  const draft = await draftFor(app, token, "rec_names_common", BRAND_QINGHE);
  expect(bodyOf(lineOf(draft))[0]).toBe("王美鈴您好，美鈴經理請看，美玲收到了嗎？");
});

interface StoredJournal {
  tracked: unknown;
  changes: { ref: unknown[]; before: unknown; after: unknown }[];
  editedTodos: unknown;
  job?: unknown;
}

const goodJob = { token: "t", brandId: BRAND_QINGHE, until: 0 };

it.each<[string, (journal: StoredJournal) => void]>([
  ["tracked 不是布林", (journal) => (journal.tracked = "yes")],
  ["editedTodos 裡不是字串", (journal) => (journal.editedTodos = [1])],
  ["ref 是沒有的種類", (journal) => (journal.changes[0]!.ref = ["other"])],
  ["ref 少一層", (journal) => (journal.changes[0]!.ref = ["paragraph", "ltr"])],
  ["ref 的序號是字串", (journal) => (journal.changes[0]!.ref = ["point", "0"])],
  ["ref 的收件欄不認得", (journal) => (journal.changes[0]!.ref = ["recipient", "ltr", "from", 0])],
  ["before 不是字串", (journal) => (journal.changes[0]!.before = null)],
  ["job 缺欄位", (journal) => (journal.job = { token: "t" })],
  ["job.claimed 不是布林", (journal) => (journal.job = { ...goodJob, claimed: "yes" })],
])("換名紀錄 %s：整份當沒有，不還原", async (_label, damage) => {
  const test = await naming(sameFixes);
  await addYichun(test);
  const { draftId, brandId } = await draftFor(test.app, test.token, "rec_names_shape");
  await assign(test, draftId, BRAND_QINGHE);
  await wake(test);
  test.release();
  await settled(test, draftId);
  const journal = JSON.parse(await journalOf(test.workspace, draftId)) as StoredJournal;
  damage(journal);
  await sqlOf(test.workspace, (sql) => {
    sql.exec("UPDATE draft SET name_fixes_json = ? WHERE draft_id = ?", JSON.stringify(journal), draftId);
  });
  await assign(test, draftId, brandId);
  expect(shownTexts(await read(test.app, test.token, draftId))).toEqual(NAMED_TEXTS);
});
