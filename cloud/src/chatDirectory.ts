/**
 * 票 #419：對話查品牌、商機、聯絡人。只讀；帳號檢查在 WorkspaceDO。
 * 「上次聯絡」與品牌走到哪一階跟手機品牌清單同一套（Android `brandLastContact`／`brandStanding`）。
 */
import { ContactState } from "../../contract/gen/ts/missy/v2/contact_pb.js";
import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import { ExpectedCloseOrigin } from "../../contract/gen/ts/missy/v2/expected_close_pb.js";
import { queryHistory, type ChatHistoryEntry } from "./chatHistory";
import { companyInfoByIds, searchCompanyInfo, type CompanyInfoRecord } from "./companyInfo";
import { fold, queryTodos, taipeiDay, textOf, todoById, type Row, type TodoHit, type TodoQuery } from "./chatLookups";
import { queryUnassignedMeetings, type UnassignedMeeting } from "./chatMeetings";
import type { ChatLookups } from "./chatTools";
import { queryWatches, type WatchHit } from "./chatWatches";
import { isClosedStage, readClose } from "./dealExpectedClose";
import { WatchKind } from "../../contract/gen/ts/missy/v2/watch_pb.js";
import { loadWatch } from "./watches";
import type { SqlExecutor } from "./migrations";

export interface BrandName {
  readonly brandId: string;
  readonly displayName: string;
}

export interface BrandQuery {
  readonly keyword?: string;
  /** 品牌走到的那一階。 */
  readonly stage?: DealStage;
  /** oldest＝最久沒聯絡的在前。 */
  readonly order: "oldest" | "newest";
}

export interface BrandHit {
  readonly brandId: string;
  readonly name: string;
  readonly stage: DealStage;
  /** YYYY-MM-DD；沒有往來紀錄是空字串。 */
  readonly lastContact: string;
}

export interface DealQuery {
  readonly brandId?: string;
  readonly keyword?: string;
  readonly stage?: DealStage;
  readonly status: "all" | "open" | "closed";
  /** 預期成交日範圍（含當天）；有給任一個，沒填的就不算。 */
  readonly closeFrom?: string;
  readonly closeTo?: string;
  readonly order: "close" | "recent";
}

export interface DealHit {
  readonly dealId: string;
  readonly name: string;
  readonly brandId: string;
  readonly brandName: string;
  readonly stage: DealStage;
  readonly closeDate: string;
  /** 預期成交日是你定的，不是 Missy 估的。 */
  readonly closeByHand: boolean;
}

export interface ContactQuery {
  readonly brandId?: string;
  /** 姓名或職稱含這幾個字。 */
  readonly keyword?: string;
}

export interface ContactHit {
  readonly contactId: string;
  readonly name: string;
  readonly title: string;
  readonly brandIds: readonly string[];
  readonly brandNames: readonly string[];
}

export type ChatRecordKind = "todo" | "brand" | "deal" | "contact" | "watch";

/** 指名的一筆（票 #420）。 */
export interface ChatRecordRef {
  readonly kind: ChatRecordKind;
  readonly id: string;
}

/** 指名那一筆現在的樣子；`brandIds` 只有這個帳號還在的品牌。 */
export interface ChatRecord extends ChatRecordRef {
  /** 名稱；待辦是內容。 */
  readonly name: string;
  readonly brandIds: readonly string[];
  readonly brandNames: readonly string[];
  /** 掛在哪個商機（商機自己就是它）；沒有是空字串。 */
  readonly dealId: string;
  readonly dealName: string;
  readonly draftId: string;
  readonly due: string;
  readonly dueAt: string;
  readonly revision: number;
  readonly done: boolean;
}

const rowsOf = (sql: SqlExecutor, query: string, ...args: (string | number)[]): Row[] => sql.exec(query, ...args).toArray() as Row[];

/** 沒有值或不認得的當潛在（同手機 `toPhase`）。 */
const stageOf = (row: Row): DealStage => {
  const value = Number(row["stage"]) as DealStage;
  return value >= DealStage.PROSPECT && value <= DealStage.LOST ? value : DealStage.PROSPECT;
};

/** 還沒結束的商機裡走得最前面的；都結束了看有沒有成交過；沒有商機算潛在。 */
function standing(stages: readonly DealStage[]): DealStage {
  const open = stages.filter((stage) => !isClosedStage(stage));
  if (open.length > 0) return Math.max(...open) as DealStage;
  if (stages.length === 0) return DealStage.PROSPECT;
  return stages.includes(DealStage.WON) ? DealStage.WON : DealStage.LOST;
}

/** 每個品牌最後一次聯絡：會議、手動紀錄與來信，今天以後的不算。 */
export function lastContacts(sql: SqlExecutor, nowMs: number): Map<string, string> {
  const today = taipeiDay.format(nowMs);
  const last = new Map<string, string>();
  const touch = (brandId: string, day: string): void => {
    if (day !== "" && day <= today && day > (last.get(brandId) ?? "")) last.set(brandId, day);
  };
  for (const row of rowsOf(sql, "SELECT brand_id, COALESCE(started_at, created_at) AS at FROM draft")) {
    touch(textOf(row, "brand_id"), taipeiDay.format(new Date(textOf(row, "at"))));
  }
  const notes = "SELECT deal.brand_id AS brand_id, deal_note.occurred_on AS day FROM deal_note JOIN deal ON deal.deal_id = deal_note.deal_id";
  for (const row of rowsOf(sql, notes)) touch(textOf(row, "brand_id"), textOf(row, "day"));
  for (const row of rowsOf(sql, "SELECT brand_id, day FROM mail_record")) touch(textOf(row, "brand_id"), textOf(row, "day"));
  return last;
}

export function queryBrands(sql: SqlExecutor, brands: readonly BrandName[], query: BrandQuery, nowMs: number): BrandHit[] {
  const last = lastContacts(sql, nowMs);
  const stages = new Map<string, DealStage[]>();
  for (const row of rowsOf(sql, "SELECT brand_id, stage FROM deal")) {
    const brandId = textOf(row, "brand_id");
    stages.set(brandId, [...(stages.get(brandId) ?? []), stageOf(row)]);
  }
  const keyword = fold(query.keyword ?? "");
  const hits = brands
    .map((brand) => ({
      brandId: brand.brandId,
      name: brand.displayName,
      stage: standing(stages.get(brand.brandId) ?? []),
      lastContact: last.get(brand.brandId) ?? "",
    }))
    .filter((hit) => keyword === "" || fold(hit.name).includes(keyword))
    .filter((hit) => query.stage === undefined || hit.stage === query.stage);
  const sign = query.order === "oldest" ? 1 : -1;
  // 沒有往來紀錄的不管哪個方向都排最後；同一天照清單順序。
  return hits.sort((a, b) => {
    if (a.lastContact === b.lastContact) return 0;
    if (a.lastContact === "" || b.lastContact === "") return a.lastContact === "" ? 1 : -1;
    return a.lastContact < b.lastContact ? -sign : sign;
  });
}

export function queryDeals(sql: SqlExecutor, brands: readonly BrandName[], query: DealQuery): DealHit[] {
  const names = new Map(brands.map((brand) => [brand.brandId, brand.displayName]));
  const order = query.order === "recent" ? "updated_at DESC, rowid DESC" : "rowid";
  const keyword = fold(query.keyword ?? "");
  const ranged = query.closeFrom !== undefined || query.closeTo !== undefined;
  const hits = rowsOf(sql, `SELECT deal_id, brand_id, short_name, stage FROM deal ORDER BY ${order}`)
    .filter((row) => query.brandId === undefined || textOf(row, "brand_id") === query.brandId)
    .filter((row) => query.stage === undefined || stageOf(row) === query.stage)
    .filter((row) => query.status === "all" || isClosedStage(stageOf(row)) === (query.status === "closed"))
    .filter((row) => keyword === "" || fold(textOf(row, "short_name")).includes(keyword))
    .map((row) => {
      const close = readClose(sql, textOf(row, "deal_id"));
      return {
        dealId: textOf(row, "deal_id"),
        name: textOf(row, "short_name"),
        brandId: textOf(row, "brand_id"),
        brandName: names.get(textOf(row, "brand_id")) ?? "",
        stage: stageOf(row),
        closeDate: close.date ?? "",
        closeByHand: close.origin === ExpectedCloseOrigin.HUMAN,
      };
    })
    .filter((hit) => !ranged || hit.closeDate !== "")
    .filter((hit) => query.closeFrom === undefined || hit.closeDate >= query.closeFrom)
    .filter((hit) => query.closeTo === undefined || hit.closeDate <= query.closeTo);
  if (query.order === "recent") return hits;
  return hits.sort((a, b) => {
    if (a.closeDate === b.closeDate) return 0;
    if (a.closeDate === "" || b.closeDate === "") return a.closeDate === "" ? 1 : -1;
    return a.closeDate < b.closeDate ? -1 : 1;
  });
}

/** 只有還在的聯絡人。雲端沒有電話；信箱不給模型，卡片上看得到。 */
export function queryContacts(sql: SqlExecutor, brands: readonly BrandName[], query: ContactQuery): ContactHit[] {
  const names = new Map(brands.map((brand) => [brand.brandId, brand.displayName]));
  const links = new Map<string, string[]>();
  for (const row of rowsOf(sql, "SELECT contact_id, brand_id FROM contact_brand ORDER BY brand_id")) {
    const id = textOf(row, "contact_id");
    links.set(id, [...(links.get(id) ?? []), textOf(row, "brand_id")]);
  }
  const keyword = fold(query.keyword ?? "");
  return rowsOf(sql, "SELECT contact_id, name, title FROM contact WHERE state = ? ORDER BY updated_at DESC, rowid DESC", ContactState.ACTIVE)
    .map((row) => ({ contactId: textOf(row, "contact_id"), name: textOf(row, "name"), title: textOf(row, "title") }))
    .filter((row) => query.brandId === undefined || (links.get(row.contactId) ?? []).includes(query.brandId))
    .filter((row) => keyword === "" || fold(`${row.name}\n${row.title}`).includes(keyword))
    .map((row) => {
      const brandIds = (links.get(row.contactId) ?? []).filter((id) => names.has(id));
      return { ...row, brandIds, brandNames: brandIds.flatMap((id) => names.get(id) ?? []) };
    });
}

/** 照順序回每一筆現在的樣子；這個帳號沒有的、刪掉的是 null。 */
export function queryRecords(sql: SqlExecutor, brands: readonly BrandName[], refs: readonly ChatRecordRef[]): (ChatRecord | null)[] {
  const names = new Map(brands.map((brand) => [brand.brandId, brand.displayName]));
  const blank = { dealId: "", dealName: "", draftId: "", due: "", dueAt: "", revision: 0, done: false };
  const at = (ref: ChatRecordRef, name: string, brandIds: readonly string[], rest: Partial<ChatRecord> = {}): ChatRecord => {
    const own = brandIds.filter((id) => names.has(id));
    return { ...blank, ...ref, name, brandIds: own, brandNames: own.flatMap((id) => names.get(id) ?? []), ...rest };
  };
  let deals: DealHit[] | undefined;
  let contacts: ContactHit[] | undefined;
  return refs.map((ref) => {
    switch (ref.kind) {
      case "brand": {
        const name = names.get(ref.id);
        return name === undefined ? null : at(ref, name, [ref.id]);
      }
      case "deal": {
        deals ??= queryDeals(sql, brands, { status: "all", order: "close" });
        const hit = deals.find((deal) => deal.dealId === ref.id);
        return hit === undefined ? null : at(ref, hit.name, [hit.brandId], { dealId: hit.dealId, dealName: hit.name, due: hit.closeDate });
      }
      case "contact": {
        contacts ??= queryContacts(sql, brands, {});
        const hit = contacts.find((contact) => contact.contactId === ref.id);
        return hit === undefined ? null : at(ref, hit.name, hit.brandIds);
      }
      case "todo": {
        const hit = todoById(sql, ref.id);
        if (hit === null) return null;
        const rest = { dealId: hit.dealId, dealName: hit.dealName, draftId: hit.draftId, due: hit.dueDate, dueAt: hit.dueAt, revision: hit.revision, done: hit.done };
        return at(ref, hit.text, [hit.brandId], rest);
      }
      case "watch": {
        const watch = loadWatch(sql, ref.id);
        if (watch === null) return null;
        const summary = watch.kind === WatchKind.QUIET_DAYS ? `${watch.quietDays} 天沒有新往來` : watch.reminderText || watch.brandName;
        return at(ref, summary, [watch.brandId], { dealId: watch.dealId, dealName: watch.dealName, due: watch.expiresOn });
      }
    }
  });
}

export type ChatLookupRequest =
  | { readonly of: "todos"; readonly query: TodoQuery; readonly nowMs: number }
  | { readonly of: "brands"; readonly query: BrandQuery; readonly nowMs: number }
  | { readonly of: "deals"; readonly query: DealQuery }
  | { readonly of: "contacts"; readonly query: ContactQuery }
  | { readonly of: "records"; readonly refs: readonly ChatRecordRef[] }
  | { readonly of: "history"; readonly brandId: string }
  | { readonly of: "watches"; readonly brandId?: string; readonly nowMs: number }
  | { readonly of: "companyInfo"; readonly query: string }
  | { readonly of: "companyInfoByIds"; readonly ids: readonly string[] }
  | { readonly of: "unassigned"; readonly asked?: readonly string[] };

export type ChatLookupHits = TodoHit[] | BrandHit[] | DealHit[] | ContactHit[] | WatchHit[] | (ChatRecord | null)[] | ChatHistoryEntry[] | CompanyInfoRecord[] | UnassignedMeeting[];

/** `brands` 是這個帳號的品牌清單（手機清單同一份）。 */
export function runChatLookup(sql: SqlExecutor, brands: readonly BrandName[], request: ChatLookupRequest): ChatLookupHits {
  switch (request.of) {
    case "todos":
      return queryTodos(sql, request.query, request.nowMs);
    case "brands":
      return queryBrands(sql, brands, request.query, request.nowMs);
    case "deals":
      return queryDeals(sql, brands, request.query);
    case "contacts":
      return queryContacts(sql, brands, request.query);
    case "records":
      return queryRecords(sql, brands, request.refs);
    case "history":
      // 不是這個帳號的品牌就什麼都沒有。
      return brands.some((brand) => brand.brandId === request.brandId) ? queryHistory(sql, request.brandId) : [];
    case "watches":
      return queryWatches(sql, request.nowMs, request.brandId);
    case "companyInfo":
      return searchCompanyInfo(sql, { query: request.query, limit: 20 });
    case "companyInfoByIds":
      return companyInfoByIds(sql, request.ids);
    case "unassigned":
      return queryUnassignedMeetings(sql, request.asked);
  }
}

/** 把「送一個查詢、拿回結果」包成工具用的讀取。回來的種類由送出去的 `of` 決定。 */
export function chatLookupsOver(run: (request: ChatLookupRequest) => Promise<ChatLookupHits>, now: () => number): ChatLookups {
  return {
    todos: async (query) => (await run({ of: "todos", query, nowMs: now() })) as TodoHit[],
    brands: async (query) => (await run({ of: "brands", query, nowMs: now() })) as BrandHit[],
    deals: async (query) => (await run({ of: "deals", query })) as DealHit[],
    contacts: async (query) => (await run({ of: "contacts", query })) as ContactHit[],
    records: async (refs) => (await run({ of: "records", refs })) as (ChatRecord | null)[],
    history: async (brandId) => (await run({ of: "history", brandId })) as ChatHistoryEntry[],
    watches: async (brandId) => (await run({ of: "watches", ...(brandId === undefined ? {} : { brandId }), nowMs: now() })) as WatchHit[],
    companyInfo: async (query) => (await run({ of: "companyInfo", query })) as CompanyInfoRecord[],
    companyInfoByIds: async (ids) => (await run({ of: "companyInfoByIds", ids })) as CompanyInfoRecord[],
    unassigned: async (asked) => (await run({ of: "unassigned", asked })) as UnassignedMeeting[],
  };
}
