import { DatabaseSync } from "node:sqlite";
import fc from "fast-check";
import { describe, expect, it } from "vitest";

import { BrandFactState } from "../../contract/gen/ts/missy/v2/pending_pb.js";
import { projectCareItem } from "../src/careItems";
import {
  applyCustomerHopes,
  buildBrandFactMessage,
  careItemSourceToJson,
  loadCareItemContributions,
  nextCareItemSeq,
  reassignDraftCareItems,
  recordHumanAddedFact,
  recordHumanPendingAnswer,
  recordHumanSupplementEdit,
  undoDraftCareItems,
} from "../src/careItemSql";
import { BrandId, DealId, DraftId } from "../src/ids";
import { migrate, type SqlExecutor } from "../src/migrations";
import { applyPrivateDeletion } from "../src/privateDeletion";

/**
 * 票 #539 屬性測試：node:sqlite 真的跑 careItemSql.ts 與刪除入口 applyPrivateDeletion。
 *
 * 每個動作後檢查兩層：
 * 1. 只從「每段內容原本是哪一場講的、那一場現在在哪個商機」就能推出的定律，不管卡片怎麼合併或拆：
 *    - 每個商機看得到的會議原話，剛好是現在歸在那裡、沒復原也沒刪掉的那幾場講的，一句不多一句不少。
 *    - 標成私人的那一場，卡片與出處兩張表都找不到它的任何字（含手填的待查答案）。
 *    - 待查的答案跟著它那一場走；沒有空白卡；快取等於投影。
 * 2. 對照模型（下面的 Topic）：每張卡的標題與出處。
 *    原話都不重複，用標題加出處就能對到卡片，所以模型不需要知道正式程式怎麼取卡片編號。
 *    會議的短標題有時刻意跟卡片原本的字一樣，才抓得到「看起來沒變」就漏掉的情況。
 *
 * 紅燈紀錄（careItemSql.ts、careItems.ts 各改壞一處，皆變紅）：填答或舊填答不記哪一場、離開後不換歸屬、
 * 只剩業務補充仍留卡、同商機也拆卡、填答不留原編號、有別場也整張搬、已確認不留字、私人也留字、
 * 不鎖使用者的字、照到達順序排、快取不更新、刪草稿時字看起來沒變就不留。
 */

/** 升級過的空資料庫；每一輪在交易裡跑完就回滾，不必每輪重跑升級。 */
function migratedDb(): ReturnType<typeof makeSqliteExecutor> {
  const made = makeSqliteExecutor();
  migrate(made.sql);
  return made;
}

function makeSqliteExecutor(): { db: DatabaseSync; sql: SqlExecutor } {
  const db = new DatabaseSync(":memory:");
  const sql: SqlExecutor = {
    exec(query: string, ...bindings: unknown[]) {
      const stmt = db.prepare(query);
      const isRead = /^\s*SELECT/i.test(query);
      const params = bindings.map((v) => (v === undefined ? null : (v as string | number | bigint | null)));
      if (isRead) {
        const list = stmt.all(...params) as Record<string, unknown>[];
        return {
          toArray: () => list,
          one: () => {
            if (list.length !== 1) throw new Error(`expected 1 row, got ${list.length}`);
            return list[0]!;
          },
          rowsWritten: 0,
        };
      }
      const res = stmt.run(...params);
      return {
        toArray: () => [],
        one: () => {
          throw new Error("no rows");
        },
        rowsWritten: Number(res.changes),
      };
    },
  };
  return { db, sql };
}

// ------------------------------------------------------------------ 對照模型

interface Said {
  /** 哪一場講的；null = 業務補充，或草稿刪掉後只留下文字的確認內容。 */
  by: number | null;
  readonly kind: "meeting" | "answer" | "supplement";
  readonly text: string;
  quote: string | null;
  readonly at: string;
  order: number;
  change: "new" | "same" | "updated";
  undone: boolean;
}

interface Topic {
  deal: string;
  /** 這張卡是哪一場帶出來的；null = 業務自己加的，或已和草稿脫鉤。 */
  home: number | null;
  confirmed: boolean;
  touchedAt: number;
  said: Said[];
}

const live = (topic: Topic) => topic.said.filter((item) => !item.undone);
const roots = (topic: Topic) => live(topic).filter((item) => item.kind !== "supplement");
const byTime = (items: readonly Said[]) => [...items].sort((a, b) => a.at.localeCompare(b.at));
const lastWritten = (topic: Topic) =>
  live(topic).filter((item) => item.kind !== "meeting").sort((a, b) => b.order - a.order)[0];

/** 使用者寫過就用他最後寫的；否則用最早那次的說法，有人改過之後就用最後一次改的。 */
function titleOf(topic: Topic): string {
  const written = lastWritten(topic);
  if (written !== undefined) return written.text;
  const said = byTime(roots(topic));
  const firstChange = said.findIndex((item) => item.change === "updated");
  if (firstChange < 0) return said[0]?.text ?? "";
  return said.slice(firstChange).filter((item) => item.change !== "same").at(-1)!.text;
}

function quotesOf(topic: Topic): string[] {
  const written = lastWritten(topic);
  return live(topic)
    .filter((item) => item.quote !== null)
    .filter((item) => !(item.kind === "supplement" && written?.kind === "answer" && item.order < written.order))
    .map((item) => item.quote!)
    .sort();
}

/** 第 n 場離開後，這張卡還在不在、算誰的。 */
function survives(topic: Topic, n: number): boolean {
  if (live(topic).length === 0) return false;
  if (topic.home !== n || live(topic).some((item) => item.by === n)) return true;
  const left = byTime(roots(topic));
  if (left.length === 0) return false;
  const meeting = left.filter((item) => item.kind === "meeting").at(-1);
  topic.home = left.some((item) => item.by === null) ? null : (meeting ?? left.at(-1)!).by;
  return true;
}

// ------------------------------------------------------------------ 動作

const DEALS = ["deal_a", "deal_b", "deal_c", ""] as const; // c 屬於另一個品牌，"" 是還沒歸案
const brandOf = (deal: string) => BrandId.trust(deal === "deal_c" ? "brand_other" : "brand_main");
const dealIdOf = (deal: string) => (deal === "" ? null : DealId.trust(deal));
const draftOf = (n: number) => DraftId.trust(`draft_${n}`);

const nth = fc.nat({ max: 20 });
const meetingNo = fc.integer({ min: 1, max: 5 }); // 場次少，動作才會落在同一張卡上
const dealArb = fc.constantFrom("deal_a", "deal_a", "deal_a", ...DEALS);
const hopeArb = fc.record({ target: fc.option(nth, { nil: null, freq: 5 }), echo: fc.boolean(), change: fc.constantFrom("same" as const, "updated" as const) });
const START = ["會議", "舊會議", "舊的已確認", "舊的手填答案", "舊的業務改字", "業務自己加的", "手填後別場講同樣的字"] as const;

const opArb = fc.oneof(
  { weight: 5, arbitrary: fc.record({ kind: fc.constant("meeting" as const), n: meetingNo, deal: dealArb, day: fc.integer({ min: 1, max: 28 }), hopes: fc.array(hopeArb, { minLength: 1, maxLength: 2 }) }) },
  { weight: 2, arbitrary: fc.record({ kind: fc.constant("answer" as const), n: fc.integer({ min: 1, max: 2 }) }) },
  { weight: 1, arbitrary: fc.record({ kind: fc.constant("supplement" as const), target: nth }) },
  { weight: 1, arbitrary: fc.record({ kind: fc.constant("add" as const), deal: fc.constantFrom("deal_a", "deal_b") }) },
  { weight: 1, arbitrary: fc.record({ kind: fc.constant("confirm" as const), target: nth }) },
  { weight: 2, arbitrary: fc.record({ kind: fc.constant("undo" as const), n: meetingNo }) },
  { weight: 3, arbitrary: fc.record({ kind: fc.constant("delete" as const), n: meetingNo, scope: fc.constantFrom("private_call" as const, "draft_only" as const) }) },
  { weight: 3, arbitrary: fc.record({ kind: fc.constant("reassign" as const), n: meetingNo, deal: fc.constantFrom(...DEALS) }) },
  { weight: 1, arbitrary: fc.record({ kind: fc.constant("same_deal" as const), n: meetingNo }) },
);

class World {
  readonly db: DatabaseSync;
  readonly sql: SqlExecutor;
  topics: Topic[] = [];
  readonly dealOfDraft = new Map<number, string>();
  readonly gone = new Set<number>();
  readonly privateOnes = new Set<number>();
  readonly answered = new Set<number>();
  private tick = 0;
  private clock = 0;
  private readonly echoed = new Set<string>();
  private readonly words = new Map<number, string[]>();

  constructor({ db, sql }: ReturnType<typeof makeSqliteExecutor>) {
    this.db = db;
    this.sql = sql;
    db.exec("BEGIN");
    const at = "2026-11-01T00:00:00.000Z";
    for (const brand of ["brand_main", "brand_other"]) {
      sql.exec("INSERT INTO brand (brand_id, display_name, revision, listed, created_at, updated_at) VALUES (?, ?, 1, 1, ?, ?)", brand, brand, at, at);
    }
    for (const deal of DEALS.filter((id) => id !== "")) {
      sql.exec("INSERT INTO deal (deal_id, brand_id, short_name, stage, revision, created_at, updated_at) VALUES (?, ?, ?, 1, 1, ?, ?)", deal, brandOf(deal), deal, at, at);
    }
  }

  /** 每次都不同的時間與序號，順便當作不重複的字尾。 */
  private stamp(day = 28): { at: string; id: number } {
    this.tick += 1;
    return { at: `2026-12-${String(day).padStart(2, "0")}T02:${String(this.tick).padStart(2, "0")}:00.000Z`, id: this.tick };
  }

  /** 模型自己的先後，不讀正式程式的序號。 */
  private get order(): number {
    this.clock += 10;
    return this.clock;
  }

  private remember(n: number, ...words: string[]): void {
    this.words.set(n, [...(this.words.get(n) ?? []), ...words]);
  }

  private rowsIn(deal: string): Record<string, unknown>[] {
    return this.sql.exec("SELECT * FROM brand_fact WHERE COALESCE(deal_id, '') = ? ORDER BY rowid", deal).toArray() as Record<string, unknown>[];
  }

  /** 用標題與出處對到卡片；兩張都沒有出處又同字時分不出來，回 null 跳過這個動作。 */
  private factIdOf(topic: Topic): string | null {
    const want = JSON.stringify([titleOf(topic), quotesOf(topic)]);
    const found = this.rowsIn(topic.deal).filter((row) => {
      const message = buildBrandFactMessage(this.sql, "ws", row);
      return JSON.stringify([message.text, message.sources.map((source) => source.quote).sort()]) === want;
    });
    expect(found.length).toBeGreaterThan(0);
    return found.length === 1 ? String(found[0]!["brand_fact_id"]) : null;
  }

  meeting(n: number, deal: string, day: number, hopes: readonly { target: number | null; echo: boolean; change: "same" | "updated" }[]): void {
    if (this.dealOfDraft.has(n)) return;
    const { at, id } = this.stamp(day);
    this.dealOfDraft.set(n, deal);
    this.sql.exec(
      "INSERT INTO draft (draft_id, recording_id, brand_id, deal_id, revision, state, created_at, framework_json) VALUES (?, ?, ?, ?, 1, 1, ?, '{}')",
      draftOf(n), `rec_${n}`, brandOf(deal), dealIdOf(deal), at,
    );
    const here = deal === "" ? [] : this.topics.filter((topic) => topic.deal === deal);
    const used = new Set<Topic>();
    let order = this.order;
    const added: Topic[] = [];
    const plan = hopes.map((hope, index) => {
      const quote = `第${n}場原話${id}-${index}`;
      const picked = hope.target === null || here.length === 0 ? undefined : here[hope.target % here.length]!;
      const matchFactId = picked === undefined ? undefined : (this.factIdOf(picked) ?? undefined);
      const target = matchFactId === undefined ? undefined : picked;
      const text = hope.echo && target !== undefined ? titleOf(target) : `第${n}場說法${id}-${index}`;
      if (hope.echo && target !== undefined) this.echoed.add(text);
      this.remember(n, text, quote);
      const merged = target !== undefined && !used.has(target);
      if (merged) used.add(target);
      const said: Said = { by: n, kind: "meeting", text, quote, at, order: order++, change: merged ? hope.change : "new", undone: false };
      return { hope: { text, ...(matchFactId === undefined ? { change: "new" as const } : { change: hope.change, matchFactId }), sourceRef: { startMs: 1000, endMs: 2000, excerpt: quote } }, merged, target, said };
    });
    for (const item of plan) {
      if (item.merged) item.target!.said.push(item.said);
      else added.push({ deal, home: n, confirmed: false, touchedAt: 0, said: [item.said] });
    }
    this.topics.push(...added);
    const apply = () =>
      applyCustomerHopes(this.sql, {
        draftId: draftOf(n), brandId: brandOf(deal), dealId: dealIdOf(deal), startedAt: at, createdAt: at,
        hopes: plan.map((item) => item.hope), newFactIdFor: (_draft, index) => `bfact_${n}_hope_${index}`,
      });
    apply();
    apply(); // 重送同一場不能多一筆
  }

  answer(n: number): void {
    const deal = this.dealOfDraft.get(n);
    if (deal === undefined || this.gone.has(n)) return;
    const { at, id } = this.stamp();
    const text = `第${n}場手填${id}`;
    this.remember(n, text);
    const said: Said = { by: n, kind: "answer", text, quote: null, at, order: this.order, change: "new", undone: false };
    const own = this.topics.find((topic) => topic.said.some((item) => item.kind === "answer" && item.by === n));
    const topic = own ?? { deal, home: n, confirmed: true, touchedAt: 0, said: [] };
    if (own === undefined) this.topics.push(topic);
    topic.said.push(said);
    topic.touchedAt = said.order;
    this.answered.add(n);
    recordHumanPendingAnswer(this.sql, {
      factId: `bfact_answer_${n}`, draftId: draftOf(n), brandId: brandOf(deal), dealId: dealIdOf(deal), pendingId: `pending_${n}`, text, createdAt: at,
    });
  }

  supplement(topic: Topic): void {
    if (topic.deal === "") return;
    const factId = this.factIdOf(topic);
    if (factId === null) return;
    const { at, id } = this.stamp();
    const said: Said = { by: null, kind: "supplement", text: `補充${id}`, quote: `補充原話${id}`, at, order: this.order, change: "new", undone: false };
    topic.said.push(said);
    topic.touchedAt = said.order;
    expect(recordHumanSupplementEdit(this.sql, { factId, dealId: DealId.trust(topic.deal), text: said.text, quote: said.quote!, occurredAt: at })).toBe(true);
  }

  add(deal: string): void {
    const { at, id } = this.stamp();
    const said: Said = { by: null, kind: "supplement", text: `補充${id}`, quote: `補充原話${id}`, at, order: this.order, change: "new", undone: false };
    this.topics.push({ deal, home: null, confirmed: true, touchedAt: said.order, said: [said] });
    recordHumanAddedFact(this.sql, { factId: `bfact_add_${id}`, brandId: brandOf(deal), dealId: DealId.trust(deal), text: said.text, quote: said.quote!, occurredAt: at });
  }

  /** 與 WorkspaceDO 的「確認」同樣寫法：已確認就什麼都不做。 */
  confirm(topic: Topic): void {
    if (topic.confirmed) return;
    const factId = this.factIdOf(topic);
    if (factId === null) return;
    topic.confirmed = true;
    topic.touchedAt = this.order;
    this.sql.exec("UPDATE brand_fact SET state = ?, human_action_seq = ? WHERE brand_fact_id = ?", BrandFactState.CONFIRMED, nextCareItemSeq(this.sql), factId);
  }

  undo(n: number): void {
    if (this.gone.has(n)) return;
    this.topics = this.topics.filter((topic) => {
      let changed = false;
      for (const item of topic.said) {
        const mergedIn = item.by === n && item.kind === "meeting" && item.change !== "new";
        if (!mergedIn || item.undone || topic.touchedAt > item.order || (lastWritten(topic)?.order ?? 0) > item.order) continue;
        item.undone = true;
        changed = true;
      }
      return !changed || survives(topic, n);
    });
    undoDraftCareItems(this.sql, draftOf(n), "");
  }

  delete(n: number, scope: "private_call" | "draft_only"): void {
    if (!this.dealOfDraft.has(n) || this.gone.has(n)) return;
    this.gone.add(n);
    this.answered.delete(n);
    if (scope === "private_call") this.privateOnes.add(n);
    this.topics = this.topics.filter((topic) => {
      if (scope === "draft_only" && topic.confirmed) {
        for (const item of live(topic)) if (item.by === n) Object.assign(item, { by: null, quote: null });
        if (topic.home === n) topic.home = null;
      }
      topic.said = topic.said.filter((item) => item.by !== n);
      return survives(topic, n);
    });
    applyPrivateDeletion(this.sql, `rec_${n}`, { entityId: `rec_${n}`, clientMutationId: `del_${n}` }, scope);
  }

  reassign(n: number, deal: string): void {
    const from = this.dealOfDraft.get(n);
    if (from === undefined || this.gone.has(n)) return;
    this.dealOfDraft.set(n, deal);
    this.sql.exec("UPDATE draft SET brand_id = ?, deal_id = ? WHERE draft_id = ?", brandOf(deal), dealIdOf(deal), draftOf(n));
    reassignDraftCareItems(this.sql, { draftId: draftOf(n), brandId: brandOf(deal), dealId: dealIdOf(deal) });
    if (from === deal) return;
    const next: Topic[] = [];
    for (const topic of this.topics) {
      const mine = live(topic).filter((item) => item.by === n);
      const others = roots(topic).filter((item) => item.by !== n);
      if (topic.home === n && others.length === 0) {
        topic.deal = deal; // 只有這一場的卡整張搬
      } else if (mine.length > 0) {
        const answered = mine.some((item) => item.kind === "answer");
        next.push({ deal, home: n, confirmed: answered, touchedAt: answered ? topic.touchedAt : 0, said: mine.map((item) => (answered ? item : { ...item, change: "new" as const })) });
        topic.said = topic.said.filter((item) => item.by !== n);
        if (answered) {
          topic.confirmed = live(topic).some((item) => item.by === null);
          topic.touchedAt = 0;
        }
        if (!survives(topic, n)) continue;
      } else {
        topic.said = topic.said.filter((item) => item.by !== n);
        if (!survives(topic, n)) continue;
      }
      next.push(topic);
    }
    this.topics = next;
  }

  /** 把目前的卡片變回升級前的樣子：沒有出處列，只剩 brand_fact 那一列。 */
  downgrade(kind: (typeof START)[number]): void {
    const topic = this.topics[0]!;
    if (kind === "舊的業務改字") {
      // 舊版「更新狀況」直接蓋掉原字與出處，卡片仍歸原本那一場。
      const said: Said = { by: null, kind: "supplement", text: "舊改字", quote: "舊改字原話", at: "2026-12-02T00:00:00.000Z", order: 0, change: "new", undone: false };
      topic.said = [said];
      const source = { kind: "business_supplement" as const, draftId: "", quote: said.quote!, startMs: 0, endMs: 0, occurredAt: said.at };
      this.sql.exec("UPDATE brand_fact SET text = ?, source_json = ?", said.text, careItemSourceToJson(source));
    }
    if (kind === "舊的已確認") {
      topic.confirmed = true;
      this.sql.exec("UPDATE brand_fact SET state = ?", BrandFactState.CONFIRMED);
    }
    topic.touchedAt = 0;
    for (const item of topic.said) item.order = 0;
    this.sql.exec("DELETE FROM brand_fact_contribution");
    this.sql.exec("UPDATE brand_fact SET human_action_seq = NULL");
  }

  check(): void {
    const seen: string[] = [];
    for (const deal of DEALS) {
      const cards = this.rowsIn(deal).map((row) => {
        const message = buildBrandFactMessage(this.sql, "ws", row);
        const rowsOfCard = loadCareItemContributions(this.sql, message.brandFactId);
        if (rowsOfCard.length > 0) {
          const projected = projectCareItem(rowsOfCard);
          const source = projected.primarySource === null ? null : careItemSourceToJson(projected.primarySource);
          expect([row["text"], row["source_json"]]).toEqual([projected.text, source]); // 快取等於投影
        }
        return { title: message.text, quotes: message.sources.map((source) => source.quote).sort() };
      });
      const byTitle = (list: { title: string; quotes: string[] }[]) => [...list].sort((a, b) => `${a.title}|${a.quotes}`.localeCompare(`${b.title}|${b.quotes}`));

      expect(cards.map((card) => card.title)).not.toContain("");
      // 定律：看得到的會議原話＝現在歸在這裡的那幾場講的。
      const meetingQuotes = cards.flatMap((card) => card.quotes).filter((quote) => quote.startsWith("第")).sort();
      const expected = this.topics
        .flatMap((topic) => live(topic))
        .filter((item) => item.kind === "meeting" && item.by !== null && this.dealOfDraft.get(item.by) === deal)
        .map((item) => item.quote!)
        .sort();
      expect(meetingQuotes).toEqual(expected);
      seen.push(...meetingQuotes);

      expect(byTitle(cards)).toEqual(byTitle(this.topics.filter((topic) => topic.deal === deal).map((topic) => ({ title: titleOf(topic), quotes: quotesOf(topic) }))));
    }
    for (const n of this.gone) expect(seen.some((quote) => quote.startsWith(`第${n}場`))).toBe(false);
    const stored = JSON.stringify([
      this.sql.exec("SELECT * FROM brand_fact").toArray(),
      this.sql.exec("SELECT * FROM brand_fact_contribution").toArray(),
    ]);
    // 別場也講過同樣的字，就是別場的內容，不算殘留。
    for (const n of this.privateOnes) {
      for (const word of this.words.get(n) ?? []) if (!this.echoed.has(word)) expect(stored).not.toContain(word);
    }
    for (const n of this.answered) {
      const at = this.sql.exec("SELECT COALESCE(deal_id, '') AS deal FROM brand_fact WHERE brand_fact_id = ?", `bfact_answer_${n}`).toArray();
      expect(at).toEqual([{ deal: this.dealOfDraft.get(n) }]);
    }
  }
}

describe("票 #539 客戶在意的事屬性定律（oracle）", () => {
  it.each([20261230, 5390004, 77, 991])("隨機操作：每段內容都在它那一場所在的商機，標題與出處符合對照模型（種子 %i）", (seed) => {
    const base = migratedDb();
    fc.assert(
      fc.property(fc.constantFrom(...START), fc.array(opArb, { minLength: 1, maxLength: 14 }), (start, ops) => {
        const world = new World(base);
        try {
          if (start === "業務自己加的") world.add("deal_a");
          else if (start === "舊的手填答案" || start === "手填後別場講同樣的字") {
            world.dealOfDraft.set(1, "deal_a");
            world.sql.exec("INSERT INTO draft (draft_id, recording_id, brand_id, deal_id, revision, state, created_at, framework_json) VALUES ('draft_1', 'rec_1', 'brand_main', 'deal_a', 1, 1, '2026-12-01T00:00:00.000Z', '{}')");
            world.answer(1);
            if (start === "手填後別場講同樣的字") world.meeting(2, "deal_a", 20, [{ target: 0, echo: true, change: "same" }]);
          } else world.meeting(1, "deal_a", 15, [{ target: null, echo: false, change: "same" }]);
          if (start.startsWith("舊")) world.downgrade(start);
          world.check();

          for (const op of ops) {
            const pick = (index: number) => (world.topics.length === 0 ? undefined : world.topics[index % world.topics.length]);
            if (op.kind === "meeting") world.meeting(op.n, op.deal, op.day, op.hopes);
            else if (op.kind === "answer") world.answer(op.n);
            else if (op.kind === "add") world.add(op.deal);
            else if (op.kind === "undo") world.undo(op.n);
            else if (op.kind === "delete") world.delete(op.n, op.scope);
            else if (op.kind === "reassign") world.reassign(op.n, op.deal);
            else if (op.kind === "same_deal") world.reassign(op.n, world.dealOfDraft.get(op.n) ?? "");
            else {
              const topic = pick(op.target);
              if (topic !== undefined) world[op.kind](topic);
            }
            world.check();
          }
        } finally {
          world.db.exec("ROLLBACK");
        }
      }),
      { seed, numRuns: 400 },
    );
  }, 30_000); // 單跑約 2.5 秒；機器忙的時候會超過預設的 5 秒

  it("同一件事的二到四場會議，不管哪一場先整理好，標題與出處都一樣", () => {
    const { db, sql } = migratedDb();
    fc.assert(
      fc.property(
        fc.constantFrom("same" as const, "updated" as const),
        fc.uniqueArray(fc.integer({ min: 1, max: 28 }), { minLength: 2, maxLength: 4 }).chain((days) =>
          fc.tuple(fc.shuffledSubarray(days, { minLength: days.length }), fc.shuffledSubarray(days, { minLength: days.length }))),
        (change, [first, second]) => {
          const run = (days: readonly number[]) => {
            db.exec("BEGIN");
            try {
              days.forEach((day, index) => {
                const at = `2026-12-${String(day).padStart(2, "0")}T02:00:00.000Z`;
                applyCustomerHopes(sql, {
                  draftId: DraftId.trust(`draft_${day}`), brandId: brandOf("deal_a"), dealId: DealId.trust("deal_a"), startedAt: at, createdAt: at,
                  hopes: [{ text: `說法${day}`, ...(index === 0 ? { change: "new" as const } : { change, matchFactId: "bfact_card" }), sourceRef: { startMs: 1000, endMs: 2000, excerpt: `原話${day}` } }],
                  newFactIdFor: () => "bfact_card",
                });
              });
              const facts = sql.exec("SELECT * FROM brand_fact").toArray().map((row) => buildBrandFactMessage(sql, "ws", row));
              return facts.map((fact) => ({ title: fact.text, quotes: fact.sources.map((source) => source.quote) }));
            } finally {
              db.exec("ROLLBACK");
            }
          };
          const byDay = [...first].sort((a, b) => a - b);
          const expected = [{ title: `說法${change === "same" ? byDay[0] : byDay.at(-1)}`, quotes: [...byDay].reverse().map((day) => `原話${day}`) }];
          expect(run(first)).toEqual(expected);
          expect(run(second)).toEqual(expected);
        },
      ),
      { seed: 5392026, numRuns: 100 },
    );
  }, 30_000);
});
