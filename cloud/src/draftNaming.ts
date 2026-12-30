/**
 * 票 #575：草稿裡的名字換成聯絡人寫法、換品牌時還原、之後才歸品牌時另外問一次模型。
 *
 * `draft.name_fixes_json` 記每一欄換名前後的整段。只有現在的內容仍等於換名後那一段、
 * 而且擁有者不是使用者，才換回去；不反向搜尋取代。
 * 換名不前進信稿與待辦的版號：手機還沒送完的修改照原版號套得上去，以使用者的字為準。
 */
import { fromJson } from "@bufbuild/protobuf";

import { ContactState } from "../../contract/gen/ts/missy/v2/contact_pb.js";
import { FieldOwner, FieldOwnershipSchema, LetterField } from "../../contract/gen/ts/missy/v2/letter_pb.js";
import { DIRECTORY_OBJECT_NAME } from "./directory-do";
import { MAX_DRAFT_CONTACTS_ONE_BRAND } from "./draftContacts";
import {
  acceptNameFixes,
  buildNameFixUserMessage,
  NAME_FIX_SYSTEM,
  renameText,
  type AcceptedNameFix,
  type NamedContact,
} from "./draftNames";
import { estimateTextTokens, type PlanNameFix } from "./draftProtocol";
import { DEFAULT_AUDIO_MINUTES_PER_DAY, DEFAULT_LLM_TOKENS_PER_DAY, positiveInt, type Env } from "./env";
import { mintTraceId, type WorkspaceId } from "./ids";
import type { SqlExecutor } from "./migrations";
import type { LlmClient } from "./providers/llm";
import { jsonArray, num, text } from "./rows";

/** 排進去到沒跑到的上限，以及開始跑之後的上限：過了就當沒有在換，手機不再等。 */
export const NAMING_QUEUED_MS = 120_000;
export const NAMING_RUNNING_MS = 90_000;

type Ref = readonly (string | number)[];
interface Change {
  readonly ref: Ref;
  readonly before: string;
  readonly after: string;
}
interface Job {
  readonly token: string;
  readonly brandId: string;
  readonly until: number;
  readonly claimed?: boolean;
}
interface Journal {
  /** 建草稿時就有紀錄：待辦改過字一定記得到。舊草稿沒有，改用版號保守判斷。 */
  readonly tracked: boolean;
  readonly changes: readonly Change[];
  readonly editedTodos: readonly string[];
  readonly job?: Job;
}

const EMPTY: Journal = { tracked: false, changes: [], editedTodos: [] };

const isRecord = (value: unknown): value is Record<string, unknown> => typeof value === "object" && value !== null && !Array.isArray(value);
const isId = (value: unknown): boolean => typeof value === "string";
const isIndex = (value: unknown): boolean => Number.isInteger(value);
/** `walkTexts` 寫得出的每一種位置：第一個是種類，後面逐格檢查。 */
const REF_SHAPES: ReadonlyMap<unknown, readonly ((part: unknown) => boolean)[]> = new Map([
  ["conclusion", []],
  ["point", [isIndex]],
  ["todo", [isId]],
  ["reminder", [isId]],
  ["subject", [isId]],
  ["paragraph", [isId, isIndex]],
  ["recipient", [isId, (part: unknown) => part === "to" || part === "cc" || part === "bcc", isIndex]],
]);
const isRef = (value: unknown): value is Ref => {
  if (!Array.isArray(value)) return false;
  const [kind, ...parts] = value as readonly unknown[];
  const shape = REF_SHAPES.get(kind);
  return shape !== undefined && shape.length === parts.length && shape.every((check, index) => check(parts[index]));
};
const isChange = (value: unknown): value is Change =>
  isRecord(value) && isRef(value["ref"]) && typeof value["before"] === "string" && typeof value["after"] === "string";
const isJob = (value: unknown): value is Job =>
  isRecord(value) &&
  typeof value["token"] === "string" &&
  typeof value["brandId"] === "string" &&
  typeof value["until"] === "number" &&
  (value["claimed"] === undefined || typeof value["claimed"] === "boolean");

/** 空字串（舊資料）或壞掉的內容都當沒有紀錄：不擋打開草稿，也不還原。 */
function parseJournal(raw: string): Journal {
  if (raw === "") return EMPTY;
  let value: unknown;
  try {
    value = JSON.parse(raw);
  } catch {
    return EMPTY;
  }
  if (!isRecord(value)) return EMPTY;
  const { tracked, changes, editedTodos, job } = value;
  // 任何一層形狀不對就整份不用：只還原一部分，同一份草稿會出現兩種名字。
  if (typeof tracked !== "boolean") return EMPTY;
  if (!Array.isArray(changes) || !changes.every(isChange)) return EMPTY;
  if (!Array.isArray(editedTodos) || !editedTodos.every((id): id is string => typeof id === "string")) return EMPTY;
  if (job !== undefined && !isJob(job)) return EMPTY;
  return { tracked, changes, editedTodos, ...(job === undefined ? {} : { job }) };
}

function loadJournal(sql: SqlExecutor, draftId: string): { journal: Journal; brandId: string } | null {
  const row = sql.exec("SELECT brand_id, name_fixes_json FROM draft WHERE draft_id = ?", draftId).toArray()[0];
  return row === undefined ? null : { journal: parseJournal(text(row, "name_fixes_json")), brandId: text(row, "brand_id") };
}

function saveJournal(sql: SqlExecutor, draftId: string, journal: Journal): void {
  sql.exec("UPDATE draft SET name_fixes_json = ? WHERE draft_id = ?", JSON.stringify(journal), draftId);
}

const RECIPIENT_COLUMNS = [
  ["to", "to_json", LetterField.TO],
  ["cc", "cc_json", LetterField.CC],
  ["bcc", "bcc_json", LetterField.BCC],
] as const;

/**
 * 走過這份草稿所有「可以由程式改」的文字：摘要、重點、待辦、信稿主旨／內文／收件人姓名。
 * 使用者擁有的信稿欄位與改過字的待辦不在內。`visit` 回不同的字就寫回去。
 */
function walkTexts(sql: SqlExecutor, draftId: string, journal: Journal, visit: (ref: Ref, value: string) => string): void {
  const column = (ref: Ref, value: string, write: (next: string) => void): void => {
    const next = visit(ref, value);
    if (next !== value) write(next);
  };
  for (const row of sql.exec("SELECT conclusion FROM summary WHERE draft_id = ?", draftId).toArray()) {
    column(["conclusion"], text(row, "conclusion"), (next) => {
      sql.exec("UPDATE summary SET conclusion = ? WHERE draft_id = ?", next, draftId);
    });
  }
  for (const row of sql.exec("SELECT idx, text FROM summary_point WHERE draft_id = ? ORDER BY idx", draftId).toArray()) {
    const index = num(row, "idx");
    column(["point", index], text(row, "text"), (next) => {
      sql.exec("UPDATE summary_point SET text = ? WHERE draft_id = ? AND idx = ?", next, draftId, index);
    });
  }
  for (const row of sql.exec("SELECT todo_id, text, reminder_title, revision FROM todo WHERE draft_id = ?", draftId).toArray()) {
    const todoId = text(row, "todo_id");
    if (journal.editedTodos.includes(todoId) || (!journal.tracked && num(row, "revision") > 1)) continue;
    column(["todo", todoId], text(row, "text"), (next) => {
      sql.exec("UPDATE todo SET text = ? WHERE todo_id = ?", next, todoId);
    });
    column(["reminder", todoId], text(row, "reminder_title"), (next) => {
      sql.exec("UPDATE todo SET reminder_title = ? WHERE todo_id = ?", next, todoId);
    });
  }
  const letters = sql
    .exec("SELECT letter_id, subject, to_json, cc_json, bcc_json, paragraphs_json, ownership_json FROM letter WHERE draft_id = ?", draftId)
    .toArray();
  for (const row of letters) {
    const letterId = text(row, "letter_id");
    const human = new Set(
      jsonArray(text(row, "ownership_json"))
        .map((item) => fromJson(FieldOwnershipSchema, item))
        .filter((entry) => entry.owner === FieldOwner.HUMAN)
        .map((entry) => entry.field),
    );
    if (!human.has(LetterField.SUBJECT)) {
      column(["subject", letterId], text(row, "subject"), (next) => {
        sql.exec("UPDATE letter SET subject = ? WHERE letter_id = ?", next, letterId);
      });
    }
    /** JSON 欄裡每一項的某個字串；其餘鍵原樣留著。 */
    const list = (name: "paragraphs_json" | "to_json" | "cc_json" | "bcc_json", key: "text" | "name", ref: (index: number) => Ref): void => {
      let changed = false;
      const next = jsonArray(text(row, name)).map((item, index) => {
        if (!isRecord(item)) return item;
        const value = item[key];
        if (typeof value !== "string") return item;
        const renamed = visit(ref(index), value);
        if (renamed === value) return item;
        changed = true;
        return { ...item, [key]: renamed };
      });
      // 欄名只來自上面的字面型別。
      if (changed) sql.exec(`UPDATE letter SET ${name} = ? WHERE letter_id = ?`, JSON.stringify(next), letterId);
    };
    if (!human.has(LetterField.BODY)) list("paragraphs_json", "text", (index) => ["paragraph", letterId, index]);
    for (const [side, name, field] of RECIPIENT_COLUMNS) {
      if (!human.has(field)) list(name, "name", (index) => ["recipient", letterId, side, index]);
    }
  }
}

function writableTexts(sql: SqlExecutor, draftId: string, journal: Journal): Map<string, string> {
  const texts = new Map<string, string>();
  walkTexts(sql, draftId, journal, (ref, value) => {
    if (value !== "") texts.set(JSON.stringify(ref), value);
    return value;
  });
  return texts;
}

/** `writableTexts` 裡收件人欄的鍵開頭（鍵是 `Ref` 的 JSON）。 */
const RECIPIENT_KEY = '["recipient",';

function bodyTexts(texts: ReadonlyMap<string, string>): string[] {
  return [...texts].filter(([ref]) => !ref.startsWith(RECIPIENT_KEY)).map(([, value]) => value);
}

/** 換名並回傳每一欄的前後整段。`unchangedSince` 有給時，只改還跟當時一樣的欄位。 */
function renameDraft(
  sql: SqlExecutor,
  draftId: string,
  journal: Journal,
  fixes: readonly AcceptedNameFix[],
  unchangedSince?: ReadonlyMap<string, string>,
): Change[] {
  const changes: Change[] = [];
  walkTexts(sql, draftId, journal, (ref, value) => {
    if (unchangedSince !== undefined && unchangedSince.get(JSON.stringify(ref)) !== value) return value;
    const next = renameText(value, fixes);
    if (next !== value) changes.push({ ref, before: value, after: next });
    return next;
  });
  return changes;
}

/** 這個品牌仍在、有姓名的聯絡人；順序同 `contactCandidates`（有 Email 優先、新到舊）。 */
function brandContacts(sql: SqlExecutor, brandId: string): NamedContact[] {
  return sql
    .exec(
      `SELECT c.contact_id, c.name, c.title FROM contact c JOIN contact_brand cb ON cb.contact_id = c.contact_id
        WHERE cb.brand_id = ? AND c.state = ? AND c.name <> ''
        ORDER BY (c.email_norm <> '') DESC, c.updated_at DESC, c.rowid DESC`,
      brandId,
      ContactState.ACTIVE,
    )
    .toArray()
    .map((row) => ({ contactId: text(row, "contact_id"), name: text(row, "name"), title: text(row, "title") }));
}

/** 建草稿的同一個交易內：會後整理那次模型呼叫已經給了清單，不另外打。 */
export function nameNewDraft(sql: SqlExecutor, draftId: string, brandId: string, fixes: readonly PlanNameFix[]): void {
  const journal: Journal = { tracked: true, changes: [], editedTodos: [] };
  const texts = writableTexts(sql, draftId, journal);
  const accepted = acceptNameFixes(fixes, brandContacts(sql, brandId), [...texts.values()], bodyTexts(texts));
  saveJournal(sql, draftId, { ...journal, changes: renameDraft(sql, draftId, journal, accepted) });
}

/**
 * 草稿的品牌換了（呼叫端負責交易）：先把上一家換的名字還原，新品牌有聯絡人才排一次換名。
 * 佔位品牌沒有聯絡人，所以復原歸屬只還原、不排工作。
 */
export function moveDraftNames(sql: SqlExecutor, draftId: string, brandId: string, nowMs = Date.now()): void {
  const loaded = loadJournal(sql, draftId);
  if (loaded === null) return;
  const { job: _dropped, ...journal } = loaded.journal;
  const restore = new Map(journal.changes.map((change) => [JSON.stringify(change.ref), change]));
  if (restore.size > 0) {
    walkTexts(sql, draftId, journal, (ref, value) => {
      const change = restore.get(JSON.stringify(ref));
      return change !== undefined && change.after === value ? change.before : value;
    });
  }
  const queue = brandContacts(sql, brandId).length > 0 && writableTexts(sql, draftId, journal).size > 0;
  saveJournal(sql, draftId, {
    ...journal,
    changes: [],
    ...(queue ? { job: { token: crypto.randomUUID(), brandId, until: nowMs + NAMING_QUEUED_MS } } : {}),
  });
}

/** 使用者改過（或套用建議改過）字的待辦，之後不換也不還原。 */
export function noteDraftTodoEdit(sql: SqlExecutor, todoId: string): void {
  const todo = sql.exec("SELECT draft_id FROM todo WHERE todo_id = ?", todoId).toArray()[0];
  if (todo === undefined) return;
  const draftId = text(todo, "draft_id");
  const loaded = loadJournal(sql, draftId);
  if (loaded === null || loaded.journal.editedTodos.includes(todoId)) return;
  saveJournal(sql, draftId, { ...loaded.journal, editedTodos: [...loaded.journal.editedTodos, todoId] });
}

export function draftNamesPending(raw: string, nowMs = Date.now()): boolean {
  return (parseJournal(raw).job?.until ?? 0) > nowMs;
}

function queuedDrafts(sql: SqlExecutor, nowMs: number): string[] {
  return sql
    .exec(`SELECT draft_id, name_fixes_json FROM draft WHERE name_fixes_json LIKE '%"job":%'`)
    .toArray()
    .filter((row) => {
      const job = parseJournal(text(row, "name_fixes_json")).job;
      return job !== undefined && job.claimed !== true && job.until > nowMs;
    })
    .map((row) => text(row, "draft_id"));
}

/** 還沒開始跑的換名要馬上叫醒 DO；開始過的不重打，只等它自己到期。 */
export function nextNamingMs(sql: SqlExecutor, nowMs: number): number | null {
  return queuedDrafts(sql, nowMs).length > 0 ? nowMs : null;
}

interface NamingDeps {
  readonly env: Env;
  readonly workspaceId: WorkspaceId;
  readonly sql: SqlExecutor;
  readonly transaction: <T>(work: () => T) => T;
  readonly llm: () => LlmClient;
}

interface Claimed {
  readonly draftId: string;
  readonly job: Job;
  readonly contacts: readonly NamedContact[];
  readonly snapshot: ReadonlyMap<string, string>;
}

/** 先落「已開始」再打模型：重送、alarm 重試、DO 重啟都不會再打第二次。 */
function claim(sql: SqlExecutor, draftId: string): Claimed | null {
  const loaded = loadJournal(sql, draftId);
  const queued = loaded?.journal.job;
  if (loaded === null || queued === undefined || queued.claimed === true) return null;
  const job: Job = { ...queued, claimed: true, until: Date.now() + NAMING_RUNNING_MS };
  saveJournal(sql, draftId, { ...loaded.journal, job });
  return {
    draftId,
    job,
    contacts: brandContacts(sql, job.brandId).slice(0, MAX_DRAFT_CONTACTS_ONE_BRAND),
    snapshot: writableTexts(sql, draftId, loaded.journal),
  };
}

/** 結束一件工作。模型回來時品牌已經換過（token 或品牌對不上），或工作已到期，就整份丟掉。 */
function finish(sql: SqlExecutor, claimed: Claimed, fixes: readonly PlanNameFix[]): void {
  const loaded = loadJournal(sql, claimed.draftId);
  if (loaded?.journal.job?.token !== claimed.job.token) return;
  const { job: _done, ...journal } = loaded.journal;
  if (loaded.brandId !== claimed.job.brandId || loaded.journal.job.until <= Date.now()) {
    saveJournal(sql, claimed.draftId, journal);
    return;
  }
  const accepted = acceptNameFixes(fixes, brandContacts(sql, claimed.job.brandId), [...claimed.snapshot.values()], bodyTexts(claimed.snapshot));
  saveJournal(sql, claimed.draftId, { ...journal, changes: renameDraft(sql, claimed.draftId, journal, accepted, claimed.snapshot) });
}

/** 一次歸屬打一次模型；額度不夠、失敗、逾時都不重試，草稿維持原字。 */
async function askNames(deps: NamingDeps, claimed: Claimed): Promise<readonly PlanNameFix[]> {
  const llm = deps.llm();
  if (llm.nameContacts === undefined || claimed.contacts.length === 0 || claimed.snapshot.size === 0) return [];
  const request = { contacts: claimed.contacts, texts: [...claimed.snapshot.values()] };
  const directory = deps.env.DIRECTORY.get(deps.env.DIRECTORY.idFromName(DIRECTORY_OBJECT_NAME));
  const reserved = estimateTextTokens(`${NAME_FIX_SYSTEM}${buildNameFixUserMessage(request)}`);
  const spent = await directory.spend({
    audioMs: 0,
    tokens: reserved,
    audioLimitMs: positiveInt(deps.env.AUDIO_MINUTES_PER_DAY, DEFAULT_AUDIO_MINUTES_PER_DAY) * 60_000,
    tokenLimit: positiveInt(deps.env.LLM_TOKENS_PER_DAY, DEFAULT_LLM_TOKENS_PER_DAY),
    nowMs: Date.now(),
  });
  if (!spent.ok) return [];
  let used: number | null = null;
  try {
    const result = await llm.nameContacts({ ...request, workspaceId: deps.workspaceId, traceId: mintTraceId() });
    used = result.usage?.totalTokens ?? null;
    return result.ok ? result.value : [];
  } finally {
    await directory.settle({ day: spent.day, audioMsDelta: 0, tokensDelta: (used ?? 0) - reserved });
  }
}

/** DO alarm：跑掉所有排隊中的換名。任何一件出錯都只結束它自己，不影響 alarm 的其他工作。 */
export async function runDraftNaming(deps: NamingDeps): Promise<void> {
  await Promise.all(
    queuedDrafts(deps.sql, Date.now()).map(async (draftId) => {
      const claimed = deps.transaction(() => claim(deps.sql, draftId));
      if (claimed === null) return;
      let fixes: readonly PlanNameFix[] = [];
      try {
        fixes = await askNames(deps, claimed);
      } catch {
        // 供應商或帳本丟例外：當這次沒換到，不重試。
      }
      deps.transaction(() => finish(deps.sql, claimed, fixes));
    }),
  );
}
