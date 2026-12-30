/**
 * 票 #431：「今天先追」的排程、收集事實、存取與左滑／移除。只讀寫這個帳號的資料；帳號檢查在 WorkspaceDO。
 *
 * 一晚最多整理一次（台北 06:30，在早上 06:00 讀信與兩次重試之後），失敗 07:00 再試一次（手機 07:30 通知前拿到）。
 * 叫模型之前就先記下「試過了」，中途被中斷也不會重複跑。今天沒整理出來就什麼都不顯示，不拿前一天的充數。
 */
import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { SuppressionReason } from "../../contract/gen/ts/missy/v2/card_pb.js";
import { TodoState } from "../../contract/gen/ts/missy/v2/todo_pb.js";
import {
  followUpReason,
  MAX_BRIEF_CANDIDATES,
  MAX_BRIEF_ITEMS,
  materializeBrief,
  type BriefCandidate,
  type BriefPick,
  type BriefTodo,
} from "./briefPlan";
import { lastContacts } from "./chatDirectory";
import { queryHistory, STAGE_LABELS, type ChatHistoryEntry } from "./chatHistory";
import { taipeiDay, textOf, type Row } from "./chatLookups";
import { isClosedStage, readClose } from "./dealExpectedClose";
import { dismissedTodosByDeal } from "./dismissedTodos";
import { ApiError } from "./errors";
import { briefFollowUp, followUpFingerprint } from "./mailFollowUp";
import { sentNoReplyDaysForDeal } from "./mailStore";
import type { SqlExecutor } from "./migrations";

const HOUR = 3_600_000;
const DAY = 24 * HOUR;
const RUN_AT = 6.5 * HOUR;
const RETRY_AT = 7 * HOUR;
const RETRY_GAP = 30 * 60_000;
const MAX_ATTEMPTS = 2;
const MAX_RECORDS = 8;
const REMOVED_WINDOW = 14 * DAY;

const rowsOf = (sql: SqlExecutor, query: string, ...args: (string | number)[]): Row[] => sql.exec(query, ...args).toArray() as Row[];
const dayStart = (day: string): number => Date.parse(`${day}T00:00:00+08:00`);
export const briefDay = (nowMs: number): string => taipeiDay.format(nowMs);
const daysBetween = (from: string, to: string): number => Math.round((dayStart(to) - dayStart(from)) / DAY);
const nextNight = (nowMs: number): number => {
  const tonight = dayStart(briefDay(nowMs)) + RUN_AT;
  return nowMs < tonight ? tonight : tonight + DAY;
};

// ------------------------------------------------------------------ 排程

export function nextBriefRunMs(sql: SqlExecutor): number | null {
  const row = rowsOf(sql, "SELECT next_at FROM morning_brief_run WHERE id = 1")[0];
  return row === undefined ? null : Number(row["next_at"]);
}

/** 這個帳號開始用首頁了：還沒排過就排下一個半夜。 */
export function ensureBriefScheduled(sql: SqlExecutor, nowMs: number): void {
  sql.exec("INSERT OR IGNORE INTO morning_brief_run (id, day, attempts, next_at) VALUES (1, '', 0, ?)", nextNight(nowMs));
}

/** 到點了就佔住這一次，回今天的日期；沒到點或今天試滿兩次回 null。 */
export function claimBriefRun(sql: SqlExecutor, nowMs: number): string | null {
  const row = rowsOf(sql, "SELECT day, attempts, next_at FROM morning_brief_run WHERE id = 1")[0];
  if (row === undefined || nowMs < Number(row["next_at"])) return null;
  const today = briefDay(nowMs);
  const attempts = textOf(row, "day") === today ? Number(row["attempts"]) : 0;
  const retry = Math.max(dayStart(today) + RETRY_AT, nowMs + RETRY_GAP);
  const nextAt = attempts === 0 ? retry : nextNight(nowMs);
  sql.exec("UPDATE morning_brief_run SET day = ?, attempts = ?, next_at = ? WHERE id = 1", today, attempts + 1, nextAt);
  return attempts < MAX_ATTEMPTS ? today : null;
}

// ------------------------------------------------------------------ 事實

const KIND_LABELS: Readonly<Record<string, string>> = {
  meeting: "會議",
  note: "往來紀錄",
  update: "更新",
  fact: "案情",
  pending: "待查",
  meddic: "判斷",
};

interface TodoRow extends BriefTodo {
  readonly state: TodoState;
}

export function openTodos(sql: SqlExecutor, dealId: string, nowMs: number): TodoRow[] {
  const today = briefDay(nowMs);
  const rows = rowsOf(
    sql,
    "SELECT todo_id, text, state, due_date, due_at, snoozed_until, ask_json FROM todo WHERE deal_id = ? AND state IN (?, ?) ORDER BY rowid",
    dealId,
    TodoState.ADDED,
    TodoState.SUGGESTED,
  );
  // 票 #543：Missy 要拿出來問的待辦，到期前不進「今天先追」。
  const notYetTime = (row: (typeof rows)[number]): boolean => row["ask_json"] !== null && (dueOf(row) === "" || dueOf(row) > today);
  return rows.filter((row) => !notYetTime(row)).map((row) => {
    const due = dueOf(row);
    const until = textOf(row, "snoozed_until");
    const added = Number(row["state"]) === TodoState.ADDED;
    return {
      todoId: textOf(row, "todo_id"),
      text: textOf(row, "text"),
      due,
      overdueDays: due !== "" && due < today ? daysBetween(due, today) : 0,
      added,
      snoozed: until !== "" && Date.parse(until) > nowMs,
      state: Number(row["state"]) as TodoState,
    };
  });
}

function dueOf(row: Row): string {
  const date = textOf(row, "due_date");
  if (date !== "") return date;
  const at = textOf(row, "due_at");
  return at === "" ? "" : taipeiDay.format(new Date(at));
}

/** 卡片整理時看到的事實；之後任何一項變了，「沒有待辦」那種卡就不再顯示。 */
function dealBasis(sql: SqlExecutor, dealId: string, lastContact: string, nowMs: number): string {
  const todos = openTodos(sql, dealId, nowMs).map((todo) => todo.todoId).sort();
  return JSON.stringify({ lastContact, todos, close: readClose(sql, dealId).date ?? "" });
}

/** 他移除過的待辦或匯入建議（最近兩週，帶原因），給模型參考。 */
function removedRecently(sql: SqlExecutor, dealId: string, nowMs: number): string[] {
  const labels: Readonly<Record<number, string>> = {
    [SuppressionReason.ALREADY_HANDLED]: "已私下處理",
    [SuppressionReason.TOO_EARLY]: "時機太早",
  };
  const cutoff = new Date(nowMs - REMOVED_WINDOW).toISOString();
  const rows = [
    ...rowsOf(
      sql,
      "SELECT text, removal_reason, removed_at FROM todo WHERE deal_id = ? AND state = ? AND removed_at >= ? ORDER BY removed_at DESC LIMIT 5",
      dealId,
      TodoState.DISMISSED,
      cutoff,
    ),
    ...rowsOf(
      sql,
      "SELECT text, removal_reason, removed_at FROM import_opportunity_removed WHERE deal_id = ? AND removed_at >= ? ORDER BY removed_at DESC LIMIT 5",
      dealId,
      cutoff,
    ),
  ]
    .sort((a, b) => textOf(b, "removed_at").localeCompare(textOf(a, "removed_at")))
    .slice(0, 5);
  return rows.map((row) => {
    const reason = labels[Number(row["removal_reason"])];
    return reason === undefined ? textOf(row, "text") : `${textOf(row, "text")}（${reason}）`;
  });
}

/** 匯入的舊客戶：使用者在 Missy 動過它、或檔案裡的待辦在匯入之後才到期，才進「今天先追」（票 #444）。 */
function eligibleForBrief(sql: SqlExecutor, row: Row, todos: readonly TodoRow[], today: string): boolean {
  const importedAt = textOf(row, "imported_at");
  if (importedAt === "") return true;
  if (Number(row["revision"]) > 1) return true;
  const importedDay = taipeiDay.format(new Date(importedAt));
  if (todos.some((todo) => todo.due !== "" && todo.due >= importedDay && todo.due <= today)) return true;
  const dealId = textOf(row, "deal_id");
  // DO SQLite 限制 UNION ALL 項數：改用單一 SELECT＋EXISTS。
  const touched = rowsOf(
    sql,
    `SELECT 1 WHERE
       EXISTS (SELECT 1 FROM todo WHERE deal_id = ?1
         AND NOT EXISTS (SELECT 1 FROM receipt WHERE client_mutation_id = 'undo-create/' || todo.todo_id)
         AND (NOT EXISTS (SELECT 1 FROM imported_todo WHERE imported_todo.todo_id = todo.todo_id) OR revision > 1 OR state NOT IN (?2, ?3)))
       OR EXISTS (SELECT 1 FROM deal_stage_change WHERE deal_id = ?1)
       OR EXISTS (SELECT 1 FROM deal_note WHERE deal_id = ?1 AND (note_id NOT LIKE 'note_imp_%' OR revision > 1))
       OR EXISTS (SELECT 1 FROM draft WHERE deal_id = ?1)
       OR EXISTS (SELECT 1 FROM mail_record WHERE deal_id = ?1)
       OR EXISTS (SELECT 1 FROM deal_update_suggestion WHERE deal_id = ?1)
       OR EXISTS (SELECT 1 FROM deal_expected_close WHERE deal_id = ?1 AND (date IS NOT NULL OR previous_json IS NOT NULL))
       OR EXISTS (SELECT 1 FROM deal_progress_state WHERE deal_id = ?1)`,
    dealId,
    TodoState.ADDED,
    TodoState.SUGGESTED,
  );
  return touched.length > 0;
}

/** 還沒結束的商機與算好的事實。超過上限時有逾期的、很久沒往來的優先。 */
export function collectCandidates(sql: SqlExecutor, nowMs: number, workspaceId = ""): BriefCandidate[] {
  const today = briefDay(nowMs);
  const contacts = lastContacts(sql, nowMs);
  const dismissed = dismissedTodosByDeal(sql, null);
  const carried = carriedItems(sql, nowMs);
  const histories = new Map<string, ChatHistoryEntry[]>();
  const rows = rowsOf(
    sql,
    `SELECT deal.deal_id, deal.brand_id, deal.short_name, deal.stage, deal.revision,
            imported_deal.imported_at, brand.display_name
       FROM deal
       JOIN brand ON brand.brand_id = deal.brand_id
       LEFT JOIN imported_deal ON imported_deal.deal_id = deal.deal_id
      ORDER BY deal.rowid`,
  ).filter((row) => !isClosedStage(Number(row["stage"]) as DealStage));
  const candidates = rows.flatMap((row): BriefCandidate[] => {
    const dealId = textOf(row, "deal_id");
    const todos = openTodos(sql, dealId, nowMs);
    if (!eligibleForBrief(sql, row, todos, today)) return [];
    const brandId = textOf(row, "brand_id");
    const history = histories.get(brandId) ?? queryHistory(sql, brandId);
    histories.set(brandId, history);
    const lastContact = contacts.get(brandId) ?? "";
    const expectedClose = readClose(sql, dealId).date ?? "";
    const closePassedDays = expectedClose !== "" && expectedClose < today ? daysBetween(expectedClose, today) : 0;
    const liveFollowUp = briefFollowUp(sql, brandId, dealId, today);
    if (liveFollowUp !== null && !liveFollowUp.due && todos.length === 0 && closePassedDays === 0) return [];
    return [{
      dealId,
      brandId,
      brandName: textOf(row, "display_name"),
      dealName: textOf(row, "short_name"),
      stage: STAGE_LABELS[Number(row["stage"])] ?? "潛在",
      lastContact,
      quietDays: lastContact === "" ? null : daysBetween(lastContact, today),
      expectedClose,
      closePassedDays,
      todos,
      records: history
        .filter((entry) => (entry.dealId === dealId || entry.dealId === "") && KIND_LABELS[entry.kind] !== undefined)
        .slice(0, MAX_RECORDS)
        .map((entry) => `${entry.date} ${KIND_LABELS[entry.kind]}：${entry.text}`),
      dontSuggest: (dismissed.get(dealId) ?? []).map((todo) => todo.text),
      removed: removedRecently(sql, dealId, nowMs),
      carried: carried.get(dealId) ?? "",
      sentNoReplyDays: workspaceId === "" ? null : sentNoReplyDaysForDeal(sql, workspaceId, dealId, today),
      followUp: liveFollowUp !== null && liveFollowUp.due ? liveFollowUp : null,
      followUpUpcoming: liveFollowUp !== null && !liveFollowUp.due ? liveFollowUp.dueDate : "",
    }];
  });
  const urgency = (candidate: BriefCandidate): number =>
    (candidate.followUp != null ? 2_000_000 : 0) +
    (candidate.carried !== "" ? 1_000_000 : 0) +
    Math.max(0, ...candidate.todos.map((todo) => todo.overdueDays)) * 1000 +
    (candidate.quietDays ?? 0);
  return candidates.sort((a, b) => urgency(b) - urgency(a)).slice(0, MAX_BRIEF_CANDIDATES);
}

// ------------------------------------------------------------------ 卡片

interface ItemRow {
  readonly itemId: string;
  readonly day: string;
  readonly dealId: string;
  readonly reason: string;
  readonly nextStep: string;
  readonly todoId: string;
  readonly basis: string;
  readonly state: "open" | "snoozed" | "removed";
}

const itemOf = (row: Row): ItemRow => ({
  itemId: textOf(row, "item_id"),
  day: textOf(row, "day"),
  dealId: textOf(row, "deal_id"),
  reason: textOf(row, "reason"),
  nextStep: textOf(row, "next_step"),
  todoId: textOf(row, "todo_id"),
  basis: textOf(row, "basis_json"),
  state: textOf(row, "state") as ItemRow["state"],
});

export interface LiveCard {
  readonly itemId: string;
  readonly dealId: string;
  readonly brandId: string;
  readonly brandName: string;
  readonly dealName: string;
  readonly reason: string;
  readonly nextStep: string;
  readonly todoId: string;
}

/** 這張卡現在還成不成立：商機還開著、那件事還沒被做掉或改掉。 */
function live(sql: SqlExecutor, item: ItemRow, contacts: ReadonlyMap<string, string>, nowMs: number): LiveCard | null {
  const deal = rowsOf(
    sql,
    `SELECT deal.brand_id, deal.short_name, deal.stage, brand.display_name
       FROM deal JOIN brand ON brand.brand_id = deal.brand_id WHERE deal.deal_id = ?`,
    item.dealId,
  )[0];
  if (deal === undefined || isClosedStage(Number(deal["stage"]) as DealStage)) return null;
  const brandId = textOf(deal, "brand_id");
  let nextStep = item.nextStep;
  if (item.todoId === "") {
    if (item.basis.includes('"followUp"')) {
      const current = briefFollowUp(sql, brandId, item.dealId, briefDay(nowMs));
      if (current === null || !current.due || JSON.stringify({ followUp: followUpFingerprint(current) }) !== item.basis) return null;
      nextStep = current.nextStep;
    } else if (dealBasis(sql, item.dealId, contacts.get(brandId) ?? "", nowMs) !== item.basis) return null;
  } else {
    const todo = openTodos(sql, item.dealId, nowMs).find((candidate) => candidate.todoId === item.todoId);
    if (todo === undefined || todo.snoozed || JSON.stringify({ state: todo.state, due: todo.due }) !== item.basis) return null;
    nextStep = todo.text;
  }
  return {
    itemId: item.itemId,
    dealId: item.dealId,
    brandId,
    brandName: textOf(deal, "display_name"),
    dealName: textOf(deal, "short_name"),
    reason: item.reason,
    nextStep,
    todoId: item.todoId,
  };
}

/** 前一次按了「明天再提」、事情還沒變的：商機 → 那一張的下一步。 */
function carriedItems(sql: SqlExecutor, nowMs: number): Map<string, string> {
  const contacts = lastContacts(sql, nowMs);
  const items = rowsOf(sql, "SELECT * FROM morning_brief_item WHERE state = 'snoozed' AND day < ?", briefDay(nowMs)).map(itemOf);
  return new Map(
    items.flatMap((item) => {
      const card = live(sql, item, contacts, nowMs);
      return card === null ? [] : [[card.dealId, card.nextStep] as const];
    }),
  );
}

/** 整批換成今天的；呼叫端包在單一交易裡。 */
export function storeBrief(sql: SqlExecutor, picks: readonly BriefPick[], candidates: readonly BriefCandidate[], nowMs: number): void {
  const day = briefDay(nowMs);
  sql.exec("DELETE FROM morning_brief_item");
  materializeBrief(picks, candidates).forEach((pick, rank) => {
    const candidate = candidates.find((item) => item.dealId === pick.dealId);
    if (candidate === undefined) return;
    const todo = openTodos(sql, pick.dealId, nowMs).find((item) => item.todoId === pick.todoId);
    const basis =
      todo === undefined
        ? candidate.followUp != null
          ? JSON.stringify({ followUp: followUpFingerprint(candidate.followUp) })
          : dealBasis(sql, pick.dealId, candidate.lastContact, nowMs)
        : JSON.stringify({ state: todo.state, due: todo.due });
    sql.exec(
      `INSERT INTO morning_brief_item (item_id, day, rank, deal_id, reason, next_step, todo_id, basis_json, state)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'open')`,
      `brief_${day.replaceAll("-", "")}_${pick.dealId.replace(/^deal_/, "")}`,
      day,
      rank,
      pick.dealId,
      pick.reason,
      pick.nextStep,
      todo?.todoId ?? "",
      basis,
    );
  });
  sql.exec("UPDATE morning_brief_run SET attempts = ?, next_at = ? WHERE id = 1", MAX_ATTEMPTS, nextNight(nowMs));
}

/** 中午／傍晚既有檢查讀到新的當日承諾：補進今天先追，不重跑模型、不增加通知次數。 */
export function syncFollowUpBriefItems(sql: SqlExecutor, nowMs: number): void {
  const today = briefDay(nowMs);
  const rows = rowsOf(
    sql,
    "SELECT brand_id, deal_id FROM mail_followup WHERE action != 'clear' AND due_date != '' AND due_date <= ? ORDER BY updated_ms DESC, brand_id",
    today,
  );
  if (rows.length === 0) return;
  const contacts = lastContacts(sql, nowMs);
  const existing = rowsOf(
    sql,
    `SELECT item.*, deal.brand_id AS brand_id
       FROM morning_brief_item item JOIN deal ON deal.deal_id = item.deal_id WHERE item.day = ? ORDER BY item.rank`,
    today,
  );
  const deals = new Set<string>();
  const brands = new Set<string>();
  let count = 0;
  for (const row of existing) {
    const item = itemOf(row);
    const brandId = textOf(row, "brand_id");
    if (item.state !== "open") {
      deals.add(item.dealId);
      brands.add(brandId);
      continue;
    }
    if (live(sql, item, contacts, nowMs) === null) continue;
    deals.add(item.dealId);
    brands.add(brandId);
    count += 1;
  }
  for (const row of rows) {
    if (count >= MAX_BRIEF_ITEMS) break;
    const brandId = textOf(row, "brand_id");
    if (brandId === "" || brands.has(brandId)) continue;
    const storedDealId = textOf(row, "deal_id");
    const stored = storedDealId === "" ? undefined : rowsOf(sql, "SELECT deal_id, stage FROM deal WHERE deal_id = ?", storedDealId)[0];
    const deal = stored !== undefined && !isClosedStage(Number(stored["stage"]) as DealStage)
      ? stored
      : rowsOf(sql, "SELECT deal_id, stage FROM deal WHERE brand_id = ? ORDER BY updated_at DESC, rowid DESC", brandId)
          .find((candidate) => !isClosedStage(Number(candidate["stage"]) as DealStage));
    if (deal === undefined) continue;
    const dealId = textOf(deal, "deal_id");
    if (deals.has(dealId)) continue;
    const followUp = briefFollowUp(sql, brandId, dealId, today);
    if (followUp === null || !followUp.due) continue;
    const rank = Number(rowsOf(sql, "SELECT COALESCE(MAX(rank), -1) AS rank FROM morning_brief_item WHERE day = ?", today)[0]?.["rank"] ?? -1) + 1;
    sql.exec(
      `INSERT OR REPLACE INTO morning_brief_item (item_id, day, rank, deal_id, reason, next_step, todo_id, basis_json, state)
       VALUES (?, ?, ?, ?, ?, ?, '', ?, 'open')`,
      `brief_${today.replaceAll("-", "")}_${dealId.replace(/^deal_/, "")}`,
      today,
      rank,
      dealId,
      followUpReason(followUp),
      followUp.nextStep,
      JSON.stringify({ followUp: followUpFingerprint(followUp) }),
    );
    brands.add(brandId);
    deals.add(dealId);
    count += 1;
  }
}

/** 今天還成立的卡，以及今天按了「明天再提」的待辦。 */
export function readBrief(sql: SqlExecutor, nowMs: number): { cards: LiveCard[]; snoozedTodoIds: string[] } {
  const contacts = lastContacts(sql, nowMs);
  const items = rowsOf(sql, "SELECT * FROM morning_brief_item WHERE day = ? ORDER BY rank", briefDay(nowMs)).map(itemOf);
  return {
    cards: items.filter((item) => item.state === "open").flatMap((item) => live(sql, item, contacts, nowMs) ?? []),
    snoozedTodoIds: items.filter((item) => item.state === "snoozed" && item.todoId !== "").map((item) => item.todoId),
  };
}

/**
 * 左滑與移除。做過同一件事回原樣（兩台手機都滑）；移除比「明天再提」重，移除過就不能再改回稍後。
 * 回 `dismiss` 時呼叫端要把下一步記成一筆移除掉的待辦（跟待辦移除同一份紀錄）。
 */
export function actOnBrief(
  sql: SqlExecutor,
  itemId: string,
  action: "snooze" | "remove",
): { applied: boolean; dismiss: { dealId: string; text: string } | null } {
  const row = rowsOf(sql, "SELECT * FROM morning_brief_item WHERE item_id = ?", itemId)[0];
  if (row === undefined) throw ApiError.notFound("找不到這一張");
  const item = itemOf(row);
  if (action === "remove" && item.todoId !== "") throw ApiError.badRequest("這一張是待辦，請用待辦的移除");
  if (action === "snooze") {
    if (item.state === "removed") return { applied: false, dismiss: null };
    sql.exec("UPDATE morning_brief_item SET state = 'snoozed' WHERE item_id = ?", itemId);
    return { applied: true, dismiss: null };
  }
  if (item.state === "removed") return { applied: true, dismiss: null };
  sql.exec("UPDATE morning_brief_item SET state = 'removed' WHERE item_id = ?", itemId);
  return { applied: true, dismiss: { dealId: item.dealId, text: item.nextStep } };
}

/**
 * 刪掉私人通話時：這個品牌的卡可能寫到那場的事，一起拿掉。
 * [since] 是那場草稿建立的時間：之後移除的卡，下一步那句可能出自那場，紀錄也刪；更早的照留。
 */
export function forgetBrandBrief(sql: SqlExecutor, brandId: string, since: string): void {
  sql.exec("DELETE FROM morning_brief_item WHERE deal_id IN (SELECT deal_id FROM deal WHERE brand_id = ?)", brandId);
  sql.exec(
    `DELETE FROM todo WHERE todo_id IN (SELECT todo_id FROM morning_brief_removed)
       AND removed_at >= ? AND deal_id IN (SELECT deal_id FROM deal WHERE brand_id = ?)`,
    since,
    brandId,
  );
  sql.exec("DELETE FROM morning_brief_removed WHERE todo_id NOT IN (SELECT todo_id FROM todo)");
}
