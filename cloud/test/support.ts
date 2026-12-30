import { createExecutionContext, env, runDurableObjectAlarm, runInDurableObject, waitOnExecutionContext } from "cloudflare:test";

import { createApp, type AppDeps } from "../src/app";
import { signSessionToken, verifySessionToken } from "../src/auth";
import { createFakeProviders } from "../src/providers/index";
import { DIRECTORY_OBJECT_NAME } from "../src/directory-do";
import type { Env } from "../src/env";
import { DeviceId, WorkspaceId } from "../src/ids";
import { setInitialPollDelayForTests } from "../src/asyncTranscriptionRules";

// 測試用：第一次背景輪詢排到 24 小時後，只有測試明確跑 runWorkspaceAlarm 才會接手；
// 避免長整套測試時上一個測試的 alarm 自動在後面的測試裡跑，改到共用配額。
setInitialPollDelayForTests(24 * 60 * 60_000);

export type TestApp = ReturnType<typeof createApp>;

export const WORKSPACE_A = "ws_qinghe";
export const WORKSPACE_B = "ws_other";
export const DEVICE_A = "device_record_phone";
export const DEVICE_B = "device_second_phone";

let workspaceCounter = 0;

/**
 * 每個測試用自己的 workspace：DO 的 SQLite 是正式儲存，測試之間不靠「清空資料庫」
 * 保證獨立，而是靠不同租戶；這同時驗證租戶邊界真的靠 workspace id 分隔。
 */
export function uniqueWorkspace(prefix = "ws_test"): string {
  workspaceCounter += 1;
  return `${prefix}_${workspaceCounter}`;
}

export const BRAND_QINGHE = "brand_qinghe";
export const BRAND_OTHER = "brand_other";

/** 測試預設用假供應商（固定輸出、不打外部 API）；要驗真 client 的測試自己注入。 */
export function makeApp(deps: Partial<AppDeps> = {}): TestApp {
  return createApp({ providers: createFakeProviders(), ...deps });
}

export async function tokenFor(workspace: string, device: string | null = DEVICE_A, ttlSeconds = 3600): Promise<string> {
  const workspaceId = WorkspaceId.parse(workspace);
  if (!workspaceId) throw new Error(`測試用了不合法的 workspace id：${workspace}`);
  const deviceId = device === null ? null : DeviceId.parse(device);
  if (device !== null && !deviceId) throw new Error(`測試用了不合法的 device id：${device}`);
  return signSessionToken(env.DEV_TOKEN_SECRET, { workspaceId, deviceId, ttlSeconds });
}

export interface CallOptions {
  readonly token?: string;
  readonly json?: unknown;
  readonly raw?: Uint8Array;
  readonly headers?: Record<string, string>;
  /** 單一請求覆寫綁定（例如把全域上限調小），不動其他測試共用的 env。 */
  readonly bindings?: Partial<Env>;
}

function bindingsOf(options: CallOptions): typeof env {
  return options.bindings === undefined ? env : ({ ...env, ...options.bindings } as typeof env);
}

export interface CallResult<T> {
  readonly status: number;
  readonly body: T;
  readonly headers: Headers;
}

export async function call<T = Record<string, unknown>>(
  app: TestApp,
  method: string,
  path: string,
  options: CallOptions = {},
): Promise<CallResult<T>> {
  const headers = new Headers(options.headers ?? {});
  if (options.token !== undefined) headers.set("authorization", `Bearer ${options.token}`);
  let body: BodyInit | undefined;
  if (options.raw !== undefined) body = options.raw;
  else if (options.json !== undefined) {
    headers.set("content-type", "application/json");
    body = JSON.stringify(options.json);
  }
  const request = new Request(`https://missy.test${path}`, { method, headers, ...(body === undefined ? {} : { body }) });
  const ctx = createExecutionContext();
  const response = await app.fetch(request, bindingsOf(options), ctx);
  await waitOnExecutionContext(ctx);
  const text = await response.text();
  let parsed: unknown;
  try {
    parsed = text.length === 0 ? undefined : JSON.parse(text);
  } catch {
    throw new Error(`回應不是 JSON（${response.status}）：${text.slice(0, 200)}`);
  }
  return { status: response.status, body: parsed as T, headers: response.headers };
}

/** 沒有 JSON 本文的回應（例如 Hono 預設 404）用這個看狀態碼。 */
export async function callStatus(
  app: TestApp,
  method: string,
  path: string,
  options: CallOptions = {},
): Promise<number> {
  const headers = new Headers(options.headers ?? {});
  if (options.token !== undefined) headers.set("authorization", `Bearer ${options.token}`);
  const request = new Request(`https://missy.test${path}`, { method, headers });
  const ctx = createExecutionContext();
  const response = await app.fetch(request, bindingsOf(options), ctx);
  await waitOnExecutionContext(ctx);
  return response.status;
}

export interface RawCallResult {
  readonly status: number;
  readonly text: string;
  readonly headers: Headers;
}

/** 需要看原始回應字串時用（例如掃描回應裡有沒有夾帶權杖）；平常直接用 `call`。 */
export async function callRaw(
  app: TestApp,
  method: string,
  path: string,
  options: CallOptions = {},
): Promise<RawCallResult> {
  const headers = new Headers(options.headers ?? {});
  if (options.token !== undefined) headers.set("authorization", `Bearer ${options.token}`);
  let body: BodyInit | undefined;
  if (options.raw !== undefined) body = options.raw;
  else if (options.json !== undefined) {
    headers.set("content-type", "application/json");
    body = JSON.stringify(options.json);
  }
  const request = new Request(`https://missy.test${path}`, { method, headers, ...(body === undefined ? {} : { body }) });
  const ctx = createExecutionContext();
  const response = await app.fetch(request, bindingsOf(options), ctx);
  await waitOnExecutionContext(ctx);
  return { status: response.status, text: await response.text(), headers: response.headers };
}

export interface DraftJson {
  draftId: string;
  recordingId: string;
  revision: string;
  pending: PendingJson[];
  todos: TodoJson[];
  letters: LetterJson[];
  summary: { conclusion: string; points: SummaryPointJson[] };
  evidence: EvidenceJson[];
  brandFacts: BrandFactJson[];
  items: { kind: string; itemId: string }[];
  transcript?: { coverage: string; segmentCount: number; transcriptId: string };
  /** 案子（#56）：未歸案時缺欄位；proto3 JSON 會省略空字串。 */
  dealId?: string;
  dealShortName?: string;
  occurredAt?: string;
  assignmentStatus?: string;
  assignmentSource?: string;
  suggestedDealShortName?: string;
  autoAssignmentState?: string;
  autoActionsEnabled?: boolean;
  /** 品牌（#83）：未歸或只有名稱建議時，顯示名稱缺欄位。 */
  brandId?: string;
  brandDisplayName?: string;
  brandAssignmentStatus?: string;
  brandAssignmentSource?: string;
  suggestedBrandName?: string;
  terminologySuggestions?: { term: string; heardAs: string; line: number }[];
  autoActions?: {
    kind: string;
    draftId?: string;
    itemId?: string;
    quote?: string;
    state?: string;
    dealId?: string;
    text?: string;
    term?: { date?: string; text?: string };
    stage?: number;
    done?: boolean;
  }[];
}

export interface PendingJson {
  pendingId: string;
  questionKey: string;
  reason?: string;
  status: string;
  revision: string;
  brandFactId: string;
  confirmable?: boolean;
  answeredWith?: string;
}

export interface TodoJson {
  todoId: string;
  draftId?: string;
  text: string;
  state: string;
  revision: string;
  due?: { state: string; source?: string; dueDate?: string; dueAt?: string };
  snoozedUntil?: string;
  quickReplies?: string[];
  acceptsInput: boolean;
  reminderTitle?: string;
  dealId?: string;
  dealShortName?: string;
  autoState?: string;
  closeSource?: {
    suggestionId: string;
    quote: string;
    closedAt: string;
  };
}

export interface LetterJson {
  letterId: string;
  channel: string;
  subject: string;
  revision: string;
  paragraphs: { text: string; pendingId?: string }[];
  attachments: { attachmentId: string; fileName: string; sizeBytes: string; state: string }[];
  ownership?: { field: string; owner: string; revision: string }[];
  to: { name: string; email: string }[];
}

export interface SummaryPointJson {
  text: string;
  pendingId?: string;
  sourceRef?: { deviceId: string; recordingId: string; startMs: string; endMs: string; excerpt: string };
}

export interface EvidenceJson {
  evidenceId: string;
  facetKey: string;
  status: string;
  point: string;
  pendingId?: string;
  sourceRefs: { excerpt: string; deviceId: string }[];
}

export interface BrandFactSourceJson {
  kind: string;
  draftId?: string;
  quote?: string;
  startMs?: string;
  endMs?: string;
  occurredAt?: string;
}

export interface BrandFactJson {
  brandFactId: string;
  brandId: string;
  text: string;
  pendingId: string;
  dealId?: string;
  /** 確認層級（票 #58）；proto3 JSON 不輸出 UNSPECIFIED。 */
  state?: string;
  source?: BrandFactSourceJson;
  sources?: BrandFactSourceJson[];
  confirmedAt?: string;
  laterUntil?: string;
  revision?: string;
}

export interface DealJson {
  dealId: string;
  brandId: string;
  shortName: string;
  revision: string;
  createdAt?: string;
  updatedAt?: string;
  /** 品牌顯示名稱（#83）；品牌還沒有資料時缺欄位。 */
  brandDisplayName?: string;
  /** 商機階段與紀錄（#395）。 */
  stage?: string;
  stageHistory?: { fromStage?: string; toStage?: string; changedAt?: string; actor?: string }[];
  /** 往來紀錄（#396）。 */
  lastNoteOn?: string;
  notesRevision?: string;
}

export interface DealListJson {
  workspaceId: string;
  brandId: string;
  deals: DealJson[];
}

/** 這個帳號所有品牌的案子（做歸案清單分組用；不是單一品牌）。 */
export interface WorkspaceDealsJson {
  workspaceId: string;
  deals: DealJson[];
}

export interface DealSnapshotJson {
  workspaceId: string;
  deal: DealJson;
  facts: BrandFactJson[];
  todos: TodoJson[];
  draftIds: string[];
  notes?: { noteId: string; dealId: string; text: string; occurredOn: string; revision: string }[];
  appliedUpdates?: { suggestionId: string; createdAt?: string; items?: { addFact?: { text: string } }[] }[];
  progress?: {
    revision?: string;
    entries?: { itemId: string; done?: boolean; value?: { date?: string; text?: string }; revision?: string }[];
    candidates?: { itemId: string; state?: string; autoState?: string; quote?: string }[];
  };
  expectedClose?: {
    date?: string;
    origin?: string;
    revision?: string;
    basis?: { draftId?: string; quote?: string };
    suggestion?: { date?: string; basis?: { draftId?: string; quote?: string } };
  };
  autoActions?: {
    kind: string;
    draftId?: string;
    itemId?: string;
    quote?: string;
    state?: string;
    dealId?: string;
    text?: string;
    stage?: number;
    done?: boolean;
  }[];
  meddic?: {
    evidence: { draftId: string; facetKey: string; status: string; pendingId?: string; sourceRefs?: { excerpt?: string }[] };
    recordingId: string;
    occurredAt?: string;
    pending?: { pendingId: string; status: string; revision: string };
    answer?: string;
  }[];
}

export interface DealMutationResultJson {
  receipt: ReceiptJson;
  deal: DealJson;
}

export interface BrandJson {
  workspaceId: string;
  brandId: string;
  displayName: string;
  revision: string;
  createdAt?: string;
  updatedAt?: string;
}

export interface BrandListJson {
  workspaceId: string;
  brands: BrandJson[];
}

export interface BrandMutationResultJson {
  receipt: ReceiptJson;
  brand: BrandJson;
}

export interface BrandAssignmentResultJson {
  receipt: ReceiptJson;
  brand: BrandJson;
  previousBrandId?: string;
  previousDealId?: string;
}

export interface BrandFactMutationResultJson {
  receipt: ReceiptJson;
  fact: BrandFactJson;
}

export interface ReceiptJson {
  workspaceId: string;
  status: string;
  revision: string;
  mutation: { clientMutationId: string; entityId: string; baseRevision: string };
  conflicts: { field: string; baseRevision: string; serverRevision: string; suggestionId: string }[];
  appliedAt: string;
}

/** 走完整條「上傳音訊段 → 假 STT → 記錄進度」的路徑。 */
export async function uploadSegments(
  app: TestApp,
  token: string,
  recordingId: string,
  count: number,
  options: { bytes?: Uint8Array; headers?: Record<string, string> } = {},
): Promise<void> {
  for (let index = 0; index < count; index++) {
    const audio = options.bytes ?? new Uint8Array([index, 1, 2, 3]);
    const result = await call(app, "PUT", `/v1/recordings/${recordingId}/segments/${index}`, {
      token,
      raw: audio,
      headers: {
        "x-recording-started-at": "1797000000000",
        "x-local-digest": `sha256_seg_${index}`,
        "x-segment-start-ms": String(index * 600_000),
        "x-segment-end-ms": String(index * 600_000 + 600_000),
        ...(options.headers ?? {}),
      },
    });
    if (result.status !== 202 && result.status !== 200) {
      throw new Error(`上傳第 ${index} 段失敗：${result.status} ${JSON.stringify(result.body)}`);
    }
  }
}

/** 把 DO 內非同步工作的時間欄位推到現在以前，讓下一次 alarm 立刻接手（模擬時間流逝）。 */
export async function makeAsyncWorkDue(workspace: string): Promise<void> {
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
  await runInDurableObject(stub, (_instance, state) => {
    state.storage.sql.exec("UPDATE async_transcription_job SET next_poll_at = 0");
    state.storage.sql.exec("UPDATE transcription_job SET next_draft_at = 0");
  });
}

/** 跑一次這個 workspace 的 DO alarm（先把背景工作的到期時間推到现在，模擬手機收工後雲端接手）。 */
export async function runWorkspaceAlarm(workspace: string): Promise<boolean> {
  await makeAsyncWorkDue(workspace);
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
  return runDurableObjectAlarm(stub);
}

/** 直接讀 pull 回應（手機拉回暫存逐字稿與草稿編號）。 */
export async function pullTranscription(app: TestApp, token: string, recordingId: string) {
  const result = await call<{
    state: string;
    draftId?: string;
    transcripts: { index: number; text: string; segments: { speakerLabel: string; startMs: string; endMs: string; text: string }[] }[];
    failure?: string;
  }>(app, "GET", `/v1/recordings/${recordingId}/transcription/pull`, { token });
  return {
    ...result,
    body: {
      ...result.body,
      transcripts: (result.body.transcripts ?? []).map((item) => ({
        ...item,
        index: item.index ?? 0,
        segments: (item.segments ?? []).map((segment) => ({
          ...segment,
          startMs: segment.startMs ?? "0",
          endMs: segment.endMs ?? "0",
        })),
      })),
    },
  };
}

/** 新協定的最小請求：一段逐字稿、固定會議時間；測試要特別形狀時再覆寫。 */
export function draftRequestJson(
  transcript = "林經理：總部這邊就能簽。我們希望下週三再對一次欄位。",
  brandId?: string,
  overrides: Record<string, unknown> = {},
): Record<string, unknown> {
  return {
    ...(brandId === undefined ? {} : { brandId }),
    transcript: [{ speakerLabel: "講者", startMs: 0, endMs: 2_892_000, text: transcript }],
    startedAt: "2026-12-11T06:00:00.000Z",
    timezone: "Asia/Taipei",
    durationMs: 2_892_000,
    segmentCount: 5,
    missingRanges: [],
    ...overrides,
  };
}

/**
 * 測試夾具：把「手機已經知道、先前某場建立過」的品牌先放進品牌表。
 * 正式流程沒有「直接建品牌」的端點（品牌來自草稿建立時的備用列、改選新建、或升級），
 * 但大量案子／歸案測試只關心案子本身；先鋪好品牌列，才不用每一條都重跑整段品牌流程。
 */
export async function seedFixtureBrand(workspace: string, brandId: string): Promise<void> {
  const { runInDurableObject } = await import("cloudflare:test");
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
  const now = new Date().toISOString();
  await runInDurableObject(stub, (_instance, state) => {
    state.storage.sql.exec(
      `INSERT OR IGNORE INTO brand (brand_id, display_name, revision, created_at, updated_at) VALUES (?, '未命名品牌', 1, ?, ?)`,
      brandId,
      now,
      now,
    );
  });
}

export async function createDraft(
  app: TestApp,
  token: string,
  recordingId: string,
  brandId: string = BRAND_QINGHE,
  transcript = "林經理：總部這邊就能簽。我們希望下週三再對一次欄位。",
): Promise<DraftJson> {
  if (brandId !== "") {
    // 有些測試刻意用假時鐘簽出「過期／換發」的 token；驗不過就別鋪品牌，請求本身才是在測的東西。
    try {
      const session = await verifySessionToken(env.DEV_TOKEN_SECRET, token, Math.floor(Date.now() / 1000));
      await seedFixtureBrand(session.workspaceId, brandId);
    } catch {
      // 驗簽失敗：讓端點自己回 401，不在夾具裡先炸。
    }
  }
  const result = await call<DraftJson>(app, "POST", `/v1/recordings/${recordingId}/draft`, {
    token,
    json: draftRequestJson(transcript, brandId),
  });
  if (result.status !== 201 && result.status !== 200) {
    throw new Error(`建立草稿失敗：${result.status} ${JSON.stringify(result.body)}`);
  }
  return result.body;
}

let contactMutationCounter = 0;

/** 走正式的 POST /v1/contacts 建聯絡人（品牌列順手鋪好），回雲端發的 contactId。 */
export async function addContact(
  app: TestApp,
  token: string,
  workspace: string,
  input: { readonly name?: string; readonly email?: string; readonly title?: string; readonly brandIds?: readonly string[] },
): Promise<string> {
  contactMutationCounter += 1;
  const brandIds = input.brandIds ?? [BRAND_QINGHE];
  for (const brandId of brandIds) await seedFixtureBrand(workspace, brandId);
  const result = await call<{ contact?: { contactId: string } }>(app, "POST", "/v1/contacts", {
    token,
    json: {
      mutation: {
        workspace_id: workspace,
        client_mutation_id: `cm_fixture_contact_${contactMutationCounter}`,
        entity_id: workspace,
        base_revision: "0",
      },
      brand_ids: brandIds,
      name: input.name ?? "",
      email: input.email ?? "",
      title: input.title ?? "",
    },
  });
  const contactId = result.body.contact?.contactId;
  if (contactId === undefined) throw new Error(`建立聯絡人失敗：${result.status} ${JSON.stringify(result.body)}`);
  return contactId;
}

/** 全域計數跨測試累計（同一個測試檔共用 DO storage）；配額測試前先歸零才可重現。 */
export async function resetGlobalUsage(): Promise<void> {
  const { runInDurableObject } = await import("cloudflare:test");
  const stub = env.DIRECTORY.get(env.DIRECTORY.idFromName(DIRECTORY_OBJECT_NAME));
  await runInDurableObject(stub, (_instance, state) => {
    state.storage.sql.exec("DELETE FROM quota_day");
  });
}

/** 掃描這個 workspace 的 DO SQLite 全部表，確認敏感正文沒有落地。 */
export async function storageContains(workspace: string, needle: string): Promise<boolean> {
  const { runInDurableObject } = await import("cloudflare:test");
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
  return runInDurableObject(stub, (_instance, state) => {
    const tables = state.storage.sql
      .exec("SELECT name FROM sqlite_master WHERE type = 'table'")
      .toArray() as { name: string }[];
    for (const table of tables) {
      // DO 的內部 metadata 表（alarm 等）不給 SELECT；只掃使用者表。
      if (table.name.startsWith("_cf_")) continue;
      const rows = state.storage.sql.exec(`SELECT * FROM "${table.name}"`).toArray() as Record<string, unknown>[];
      if (JSON.stringify(rows).includes(needle)) return true;
    }
    return false;
  });
}

/**
 * 讀出這個 workspace 的 WorkspaceDO 全部使用者表內容（順序固定）。
 * 兩種請求前後比對同一份字串，就能斷言「這個請求沒有寫入任何一列」；
 * 不用逐一知道有哪些表，新表自動被涵蓋。
 */
export async function workspaceRows(workspace: string): Promise<string> {
  const { runInDurableObject } = await import("cloudflare:test");
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
  return runInDurableObject(stub, (_instance, state) => {
    const tables = state.storage.sql
      .exec("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name")
      .toArray() as { name: string }[];
    const dump: Record<string, unknown> = {};
    for (const table of tables) {
      // DO 的內部 metadata 表（alarm 等）不給 SELECT；只掃使用者表。
      if (table.name.startsWith("_cf_")) continue;
      dump[table.name] = state.storage.sql.exec(`SELECT * FROM "${table.name}"`).toArray();
    }
    return JSON.stringify(dump);
  });
}

/** 讀出 WorkspaceDO 的待刪清單（只剩 id 與次數，沒有任何內容）。 */
export async function pendingCleanupRows(workspace: string): Promise<
  { resource: string; externalId: string; attempts: number; createdAt: string; stuckAt: string | null }[]
> {
  const { runInDurableObject } = await import("cloudflare:test");
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
  return runInDurableObject(stub, (_instance, state) => {
    const rows = state.storage.sql
      .exec("SELECT resource, external_id, attempts, created_at, stuck_at FROM pending_cleanup ORDER BY resource")
      .toArray() as { resource: string; external_id: string; attempts: number; created_at: string; stuck_at: string | null }[];
    return rows.map((row) => ({
      resource: row.resource,
      externalId: row.external_id,
      attempts: row.attempts,
      createdAt: row.created_at,
      stuckAt: row.stuck_at,
    }));
  });
}

/** 讀出當日全域用量（DirectoryDO），確認重送不會重複扣。 */
export async function quotaUsage(): Promise<{ audioMs: number; tokens: number }> {
  const { runInDurableObject } = await import("cloudflare:test");
  const stub = env.DIRECTORY.get(env.DIRECTORY.idFromName(DIRECTORY_OBJECT_NAME));
  return runInDurableObject(stub, (_instance, state) => {
    const row = state.storage.sql.exec("SELECT audio_ms, tokens FROM quota_day").toArray()[0] as
      | { audio_ms: number; tokens: number }
      | undefined;
    return { audioMs: row?.audio_ms ?? 0, tokens: row?.tokens ?? 0 };
  });
}

/** 讀出所有日桶（跨午夜測試要同時看舊日與新日）。 */
export async function quotaDays(): Promise<{ day: string; audioMs: number; tokens: number }[]> {
  const { runInDurableObject } = await import("cloudflare:test");
  const stub = env.DIRECTORY.get(env.DIRECTORY.idFromName(DIRECTORY_OBJECT_NAME));
  return runInDurableObject(stub, (_instance, state) => {
    const rows = state.storage.sql.exec("SELECT day, audio_ms, tokens FROM quota_day ORDER BY day").toArray() as {
      day: string;
      audio_ms: number;
      tokens: number;
    }[];
    return rows.map((row) => ({ day: row.day, audioMs: row.audio_ms, tokens: row.tokens }));
  });
}

export function letterOfChannel(draft: DraftJson, channel: "EMAIL" | "LINE"): LetterJson {
  const letter = draft.letters.find((item) => item.channel === `LETTER_CHANNEL_${channel}`);
  if (!letter) throw new Error(`草稿沒有 ${channel} 信稿`);
  return letter;
}

export function pendingByKey(draft: DraftJson, questionKey: string): PendingJson {
  const pending = draft.pending.find((item) => item.questionKey === questionKey);
  if (!pending) throw new Error(`草稿沒有待查 ${questionKey}`);
  return pending;
}

/** 建立案子的請求：新實體沒有版本可比，base_revision 固定 0（deal.proto CreateDeal）。 */
export function createDealBody(workspace: string, brandId: string, clientMutationId: string, shortName: string) {
  return {
    mutation: {
      workspace_id: workspace,
      client_mutation_id: clientMutationId,
      entity_id: brandId,
      base_revision: "0",
    },
    brand_id: brandId,
    short_name: shortName,
  };
}

export async function createDeal(
  app: TestApp,
  token: string,
  workspace: string,
  clientMutationId: string,
  shortName: string,
  brandId: string = BRAND_QINGHE,
): Promise<DealJson> {
  await seedFixtureBrand(workspace, brandId);
  const result = await call<DealMutationResultJson>(app, "POST", `/v1/brands/${brandId}/deals`, {
    token,
    json: createDealBody(workspace, brandId, clientMutationId, shortName),
  });
  if (result.status !== 201 || result.body.receipt.status !== "RECEIPT_STATUS_APPLIED") {
    throw new Error(`建立商機失敗：${result.status} ${JSON.stringify(result.body)}`);
  }
  return result.body.deal;
}

export async function listDeals(app: TestApp, token: string, brandId: string = BRAND_QINGHE): Promise<DealListJson> {
  const result = await call<DealListJson>(app, "GET", `/v1/brands/${brandId}/deals`, { token });
  if (result.status !== 200) throw new Error(`讀商機清單失敗：${result.status}`);
  return result.body;
}

/** 這個帳號所有品牌的案子：歸案清單依品牌分組前先拿這一份。 */
export async function listAllDeals(app: TestApp, token: string): Promise<WorkspaceDealsJson> {
  const result = await call<WorkspaceDealsJson>(app, "GET", `/v1/deals`, { token });
  if (result.status !== 200) throw new Error(`讀所有商機的清單失敗：${result.status}`);
  return result.body;
}

/**
 * 測試用標準 PCM WAV，固定成手機 `WavSegmentWriter` 會產生的標頭形狀：
 * 44-byte 標頭、PCM(1)、16 kHz、單聲道、16-bit（byteRate 32000、blockAlign 2）。
 * 可指定 dataBytes 或 durationMs；marker 會寫進 data 開頭，方便掃描是否外洩。
 */
export function wavBytes(
  options: {
    readonly durationMs?: number;
    readonly dataBytes?: number;
    readonly marker?: string;
  } = {},
): Uint8Array {
  const sampleRate = 16_000;
  const bitsPerSample = 16;
  const channels = 1;
  const blockAlign = channels * (bitsPerSample / 8);
  const byteRate = sampleRate * blockAlign;
  const frames =
    options.dataBytes === undefined
      ? Math.round(((options.durationMs ?? 1_000) * sampleRate) / 1000)
      : Math.floor(options.dataBytes / blockAlign);
  const dataBytes = options.dataBytes ?? frames * blockAlign;
  const bytes = new Uint8Array(44 + dataBytes);
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const ascii = (offset: number, text: string): void => {
    for (let index = 0; index < text.length; index++) bytes[offset + index] = text.charCodeAt(index);
  };
  ascii(0, "RIFF");
  view.setUint32(4, 36 + dataBytes, true);
  ascii(8, "WAVE");
  ascii(12, "fmt ");
  view.setUint32(16, 16, true);
  view.setUint16(20, 1, true);
  view.setUint16(22, channels, true);
  view.setUint32(24, sampleRate, true);
  view.setUint32(28, byteRate, true);
  view.setUint16(32, blockAlign, true);
  view.setUint16(34, bitsPerSample, true);
  ascii(36, "data");
  view.setUint32(40, dataBytes, true);
  if (options.marker !== undefined) {
    const marker = new TextEncoder().encode(options.marker);
    if (marker.byteLength > dataBytes) throw new Error("marker 比 WAV data 長");
    bytes.set(marker, 44);
  }
  return bytes;
}
