import { DatabaseSync } from "node:sqlite";
import fc from "fast-check";
import { describe, expect, it } from "vitest";

import {
  applyCustomerHopes,
  buildBrandFactMessage,
  detachDraftFromCareItems,
  reassignDraftCareItems,
  recordHumanAddedFact,
  recordHumanPendingAnswer,
  recordHumanSupplementEdit,
  undoDraftCareItems,
} from "../src/careItemSql";
import { BrandId, DealId, DraftId } from "../src/ids";
import { migrate, type SqlExecutor } from "../src/migrations";

/**
 * 票 #539 獨立屬性測試（對照模型 ＋ node:sqlite 真實執行 careItemSql.ts）：
 * 隨機排列：新會議（new／same／updated）、手填待查、業務補充改字、復原、刪會議、改歸、確認原商機、重送；
 * 舊卡（V42 無出處列）與新卡（V45）都當起點。每一步比對：張數、標題、出處、未動到卡片不變。
 *
 * 紅燈紀錄：
 * - Law 1（刪掉或復原的場次，原話不再出現；沒動到的卡不變）：
 *   把 `detachDraftFromCareItems` 的 `ensureSeededContribution` 拿掉 → 舊卡刪更新場即紅。
 * - Law 2（使用者寫的字不被後續會議改掉；合併後再補答不可復原覆蓋）：
 *   把 `careItems.ts` 的 `if (latestHuman !== undefined)` 拿掉 → 紅燈。
 * - Law 3（確認原品牌與商機不拆卡；改歸只搬該場列）：
 *   把 `reassignDraftCareItems` 的 `currentBrand === input.brandId && currentDeal === input.dealId` 拿掉 → 確認原商機即紅。
 * - Law 4（兩場會議正逆順序收斂一致：張數、標題、出處相同）：
 *   把 `projectCareItem` 排序改成寫入順序 → 逆序即紅。
 */

interface RefContrib {
  readonly id: string;
  readonly draftId: string;
  readonly text: string;
  readonly quote: string;
  readonly changeKind: "new" | "same" | "updated" | "human_edit";
  readonly sourceKind: "meeting" | "business_supplement" | "pending_answer";
  readonly occurredAt: string;
  readonly seq: number;
  undone: boolean;
}

interface RefCard {
  readonly factId: string;
  dealId: string | null;
  brandId: string;
  ownerDraftId: string;
  humanActionSeq: number | null;
  contribs: RefContrib[];
}

interface CardView {
  readonly text: string;
  readonly quotes: readonly string[];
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

function projectRef(card: RefCard): CardView | null {
  const active = card.contribs.filter((c) => !c.undone);
  if (active.length === 0) return null;
  const cmp = (a: RefContrib, b: RefContrib) =>
    Date.parse(a.occurredAt) - Date.parse(b.occurredAt) ||
    a.draftId.localeCompare(b.draftId) ||
    a.id.localeCompare(b.id);
  const human = active
    .filter((c) => c.sourceKind === "pending_answer" || c.sourceKind === "business_supplement")
    .sort((a, b) => a.seq - b.seq || cmp(a, b));
  const latestHuman = human.at(-1);
  const meetings = active.filter((c) => c.sourceKind === "meeting").sort(cmp);
  let text: string;
  if (latestHuman !== undefined) {
    text = latestHuman.text;
  } else {
    text = meetings[0]!.text;
    let sawUpdated = meetings[0]!.changeKind === "updated";
    for (const m of meetings.slice(1)) {
      if (m.changeKind === "updated") {
        text = m.text;
        sawUpdated = true;
      } else if (sawUpdated && m.changeKind === "new") {
        text = m.text;
      }
    }
  }
  const seenSources = new Set<string>();
  const quotes: string[] = [];
  for (const c of active) {
    if (c.sourceKind === "pending_answer") continue;
    if (latestHuman?.sourceKind === "pending_answer" && c.sourceKind === "business_supplement" && c.seq < latestHuman.seq) {
      continue;
    }
    const key = `${c.sourceKind}:${c.sourceKind === "business_supplement" ? "" : c.draftId}:${c.quote}`;
    if (seenSources.has(key)) continue;
    seenSources.add(key);
    quotes.push(c.quote);
  }
  quotes.sort();
  return { text, quotes };
}

function readDealView(sql: SqlExecutor, dealId: string): Map<string, CardView> {
  const out = new Map<string, CardView>();
  const factRows = sql.exec("SELECT * FROM brand_fact WHERE deal_id = ?", dealId).toArray() as Record<string, unknown>[];
  for (const row of factRows) {
    const msg = buildBrandFactMessage(sql, "ws_oracle", row);
    out.set(msg.brandFactId, {
      text: msg.text,
      quotes: msg.sources.map((s) => s.quote).sort(),
    });
  }
  return out;
}

const BRAND = BrandId.trust("brand_oracle");
const DEAL_A = DealId.trust("deal_oracle_a");
const DEAL_B = DealId.trust("deal_oracle_b");
const UNTOUCHED_DEAL = DealId.trust("deal_oracle_keep");

type Op =
  | { readonly kind: "merge"; readonly draftNo: number; readonly change: "same" | "updated"; readonly day: number; readonly text: string }
  | { readonly kind: "replay"; readonly draftNo: number; readonly change: "same" | "updated"; readonly day: number; readonly text: string }
  | { readonly kind: "pending_answer"; readonly text: string }
  | { readonly kind: "supplement"; readonly text: string }
  | { readonly kind: "undo"; readonly draftNo: number }
  | { readonly kind: "delete"; readonly draftNo: number }
  | { readonly kind: "reassign"; readonly draftNo: number; readonly toDeal: "a" | "b" }
  | { readonly kind: "confirm_same"; readonly draftNo: number };

const opArb: fc.Arbitrary<Op> = fc.oneof(
  fc.record({
    kind: fc.constant("merge" as const),
    draftNo: fc.integer({ min: 2, max: 6 }),
    change: fc.constantFrom("same" as const, "updated" as const),
    day: fc.integer({ min: 10, max: 28 }),
    text: fc.constantFrom("五店上線", "三店先上", "兩店試營運", "北區先開"),
  }),
  fc.record({
    kind: fc.constant("replay" as const),
    draftNo: fc.integer({ min: 2, max: 4 }),
    change: fc.constantFrom("same" as const, "updated" as const),
    day: fc.integer({ min: 10, max: 28 }),
    text: fc.constantFrom("五店上線", "三店先上"),
  }),
  fc.record({
    kind: fc.constant("pending_answer" as const),
    text: fc.constantFrom("手填兩成", "手填四成"),
  }),
  fc.record({
    kind: fc.constant("supplement" as const),
    text: fc.constantFrom("補充兩店", "補充一店"),
  }),
  fc.record({ kind: fc.constant("undo" as const), draftNo: fc.integer({ min: 2, max: 6 }) }),
  fc.record({ kind: fc.constant("delete" as const), draftNo: fc.integer({ min: 1, max: 6 }) }),
  fc.record({
    kind: fc.constant("reassign" as const),
    draftNo: fc.integer({ min: 1, max: 6 }),
    toDeal: fc.constantFrom("a" as const, "b" as const),
  }),
  fc.record({ kind: fc.constant("confirm_same" as const), draftNo: fc.integer({ min: 1, max: 6 }) }),
);

const startArb = fc.constantFrom<"new_meeting" | "legacy_meeting" | "legacy_answer" | "new_supplement">(
  "new_meeting",
  "legacy_meeting",
  "legacy_answer",
  "new_supplement",
);

describe("票 #539 客戶在意的事屬性定律（oracle）", () => {
  it("隨機操作序列：張數、標題、出處與對照模型一致，不遺留刪掉／復原的原話、不覆蓋人寫字、未動到卡不變", () => {
    const seed = 20261230;
    fc.assert(
      fc.property(startArb, fc.array(opArb, { minLength: 1, maxLength: 15 }), (start, ops) => {
        const { db, sql } = makeSqliteExecutor();
        try {
          migrate(sql);
          sql.exec("INSERT INTO brand (brand_id, display_name, revision, listed, created_at, updated_at) VALUES (?, '晴禾', 1, 1, '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z')", BRAND);
          sql.exec("INSERT INTO deal (deal_id, brand_id, short_name, stage, revision, created_at, updated_at) VALUES (?, ?, 'A案', 1, 1, '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z')", DEAL_A, BRAND);
          sql.exec("INSERT INTO deal (deal_id, brand_id, short_name, stage, revision, created_at, updated_at) VALUES (?, ?, 'B案', 1, 1, '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z')", DEAL_B, BRAND);
          sql.exec("INSERT INTO deal (deal_id, brand_id, short_name, stage, revision, created_at, updated_at) VALUES (?, ?, '別案', 1, 1, '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z')", UNTOUCHED_DEAL, BRAND);

          // 沒動到的卡片哨兵
          recordHumanAddedFact(sql, {
            factId: "bfact_untouched",
            brandId: BRAND,
            dealId: UNTOUCHED_DEAL,
            text: "不動的卡",
            quote: "不動的原話",
            occurredAt: "2026-12-01T00:00:00.000Z",
          });

          const cards = new Map<string, RefCard>();
          const mainId = "bfact_main";
          const usedDrafts = new Set<string>(["draft_1"]);
          const draftDeals = new Map<string, DealId>([["draft_1", DEAL_A]]);
          const deletedDrafts = new Set<string>();
          const undoneDrafts = new Set<string>();
          let seq = 2; // bfact_untouched 佔用 fact_seq = 1
          let lockedHumanText: string | null = null;
          const draftIdOf = (n: number) => DraftId.trust(`draft_${n}`);

          if (start === "new_meeting") {
            applyCustomerHopes(sql, {
              draftId: draftIdOf(1),
              brandId: BRAND,
              dealId: DEAL_A,
              startedAt: "2026-12-15T02:00:00.000Z",
              createdAt: "2026-12-15T02:00:00.000Z",
              hopes: [{ text: "起始五店", change: "new", sourceRef: { startMs: 1000, endMs: 2000, excerpt: "Q_draft_1" } }],
              newFactIdFor: () => mainId,
            });
            cards.set(mainId, {
              factId: mainId,
              dealId: DEAL_A,
              brandId: BRAND,
              ownerDraftId: "draft_1",
              humanActionSeq: null,
              contribs: [{ id: "draft_1:hope:0", draftId: "draft_1", text: "起始五店", quote: "Q_draft_1", changeKind: "new", sourceKind: "meeting", occurredAt: "2026-12-15T02:00:00.000Z", seq: seq++, undone: false }],
            });
          } else if (start === "legacy_meeting") {
            sql.exec(
              `INSERT INTO brand_fact (brand_fact_id, draft_id, brand_id, text, pending_id, created_at, deal_id, state, source_json, revision)
               VALUES (?, 'draft_1', ?, '舊五店', NULL, '2026-12-15T02:00:00.000Z', ?, 2, ?, 1)`,
              mainId, BRAND, DEAL_A,
              JSON.stringify({ kind: "BRAND_FACT_SOURCE_KIND_MEETING", draftId: "draft_1", quote: "Q_draft_1", startMs: "1000", occurredAt: "2026-12-15T02:00:00Z" }),
            );
            cards.set(mainId, {
              factId: mainId,
              dealId: DEAL_A,
              brandId: BRAND,
              ownerDraftId: "draft_1",
              humanActionSeq: null,
              contribs: [{ id: `seed:${mainId}`, draftId: "draft_1", text: "舊五店", quote: "Q_draft_1", changeKind: "new", sourceKind: "meeting", occurredAt: "2026-12-15T02:00:00.000Z", seq: 0, undone: false }],
            });
          } else if (start === "legacy_answer") {
            sql.exec(
              `INSERT INTO brand_fact (brand_fact_id, draft_id, brand_id, text, pending_id, created_at, deal_id, state, source_json, revision)
               VALUES (?, 'draft_1', ?, '舊手填', 'pend_1', '2026-12-15T02:00:00.000Z', ?, 1, NULL, 1)`,
              mainId, BRAND, DEAL_A,
            );
            lockedHumanText = "舊手填";
            cards.set(mainId, {
              factId: mainId,
              dealId: DEAL_A,
              brandId: BRAND,
              ownerDraftId: "draft_1",
              humanActionSeq: null,
              contribs: [{ id: `seed:${mainId}`, draftId: "", text: "舊手填", quote: "", changeKind: "human_edit", sourceKind: "pending_answer", occurredAt: "2026-12-15T02:00:00.000Z", seq: 0, undone: false }],
            });
          } else {
            recordHumanAddedFact(sql, {
              factId: mainId,
              brandId: BRAND,
              dealId: DEAL_A,
              text: "補充初始",
              quote: "Q_supp_init",
              occurredAt: "2026-12-15T02:00:00.000Z",
            });
            lockedHumanText = "補充初始";
            const initSeq = seq++;
            cards.set(mainId, {
              factId: mainId,
              dealId: DEAL_A,
              brandId: BRAND,
              ownerDraftId: "",
              humanActionSeq: initSeq,
              contribs: [{ id: `supp:${mainId}:${initSeq}`, draftId: "", text: "補充初始", quote: "Q_supp_init", changeKind: "human_edit", sourceKind: "business_supplement", occurredAt: "2026-12-15T02:00:00.000Z", seq: initSeq, undone: false }],
            });
          }

          for (let stepIdx = 0; stepIdx < ops.length; stepIdx++) {
            const op = ops[stepIdx]!;
            const mainCard = cards.get(mainId);
            const ts = `2026-12-${String(op.kind === "merge" || op.kind === "replay" ? op.day : 20).padStart(2, "0")}T02:00:${String(stepIdx).padStart(2, "0")}.000Z`;

            if (op.kind === "merge" || op.kind === "replay") {
              const dId = draftIdOf(op.draftNo);
              if (deletedDrafts.has(dId)) continue;
              const alreadyUsed = usedDrafts.has(dId);
              if (op.kind === "merge" && alreadyUsed) continue;
              if (op.kind === "replay" && !alreadyUsed) continue;
              const quote = `Q_${dId}`;
              const targetExistsOnA = mainCard !== undefined && mainCard.dealId === DEAL_A;
              applyCustomerHopes(sql, {
                draftId: dId,
                brandId: BRAND,
                dealId: DEAL_A,
                startedAt: ts,
                createdAt: ts,
                hopes: [{ text: op.text, ...(targetExistsOnA ? { matchFactId: mainId, change: op.change } : { change: "new" }), sourceRef: { startMs: 1000, endMs: 2000, excerpt: quote } }],
                newFactIdFor: () => `bfact_new_${dId}`,
              });
              if (!alreadyUsed) {
                usedDrafts.add(dId);
                draftDeals.set(dId, DEAL_A);
                if (targetExistsOnA) {
                  mainCard.contribs.push({ id: `${dId}:hope:0`, draftId: dId, text: op.text, quote, changeKind: op.change, sourceKind: "meeting", occurredAt: ts, seq: seq++, undone: false });
                } else {
                  const newId = `bfact_new_${dId}`;
                  cards.set(newId, {
                    factId: newId,
                    dealId: DEAL_A,
                    brandId: BRAND,
                    ownerDraftId: dId,
                    humanActionSeq: null,
                    contribs: [{ id: `${dId}:hope:0`, draftId: dId, text: op.text, quote, changeKind: "new", sourceKind: "meeting", occurredAt: ts, seq: seq++, undone: false }],
                  });
                }
              }
            } else if (op.kind === "pending_answer" && mainCard !== undefined && mainCard.dealId === DEAL_A) {
              const s = seq++;
              recordHumanPendingAnswer(sql, {
                factId: mainId,
                draftId: draftIdOf(1),
                brandId: BRAND,
                dealId: DEAL_A,
                pendingId: "pend_1",
                text: op.text,
                createdAt: ts,
              });
              mainCard.contribs.push({ id: `ans:${s}`, draftId: "", text: op.text, quote: "", changeKind: "human_edit", sourceKind: "pending_answer", occurredAt: ts, seq: s, undone: false });
              mainCard.humanActionSeq = s;
              lockedHumanText = op.text;
            } else if (op.kind === "supplement" && mainCard !== undefined && mainCard.dealId === DEAL_A) {
              const suppQuote = `Q_supp_${stepIdx + 1}`;
              const ok = recordHumanSupplementEdit(sql, {
                factId: mainId,
                dealId: DEAL_A,
                text: op.text,
                quote: suppQuote,
                occurredAt: ts,
              });
              if (ok) {
                const s = seq++;
                mainCard.contribs.push({ id: `supp:${s}`, draftId: "", text: op.text, quote: suppQuote, changeKind: "human_edit", sourceKind: "business_supplement", occurredAt: ts, seq: s, undone: false });
                mainCard.humanActionSeq = s;
                lockedHumanText = op.text;
              }
            } else if (op.kind === "undo") {
              const dId = draftIdOf(op.draftNo);
              if (deletedDrafts.has(dId)) continue;
              const target = cards.get(mainId)?.contribs.find((c) => c.sourceKind === "meeting" && c.draftId === dId && c.changeKind !== "new");
              undoDraftCareItems(sql, dId, mainId, ts);
              if (target && !target.undone) {
                const mc = cards.get(mainId)!;
                const blocked = mc.humanActionSeq !== null && mc.humanActionSeq > target.seq;
                if (!blocked) {
                  target.undone = true;
                  undoneDrafts.add(dId);
                  if (projectRef(mc) === null) cards.delete(mainId);
                }
              }
            } else if (op.kind === "delete") {
              const dId = draftIdOf(op.draftNo);
              const kept = detachDraftFromCareItems(sql, dId);
              for (const [id, c] of [...cards.entries()]) {
                const hadOwn = c.ownerDraftId === dId;
                c.contribs = c.contribs.filter((x) => !(x.sourceKind === "meeting" && x.draftId === dId));
                if (!kept.has(id) && hadOwn) {
                  sql.exec("DELETE FROM brand_fact WHERE brand_fact_id = ?", id);
                  sql.exec("DELETE FROM brand_fact_contribution WHERE brand_fact_id = ?", id);
                  cards.delete(id);
                } else if (hadOwn) {
                  const nextOwner = c.contribs.filter((x) => !x.undone && x.sourceKind === "meeting").at(-1)?.draftId ?? "";
                  c.ownerDraftId = nextOwner;
                }
              }
              deletedDrafts.add(dId);
            } else if (op.kind === "confirm_same") {
              // 規則 5：目的品牌與商機沒變時絕不拆卡。
              const beforeA = readDealView(sql, DEAL_A);
              const beforeB = readDealView(sql, DEAL_B);
              const dId = draftIdOf(op.draftNo);
              const currentDeal = draftDeals.get(dId) ?? DEAL_A;
              reassignDraftCareItems(sql, { draftId: dId, brandId: BRAND, dealId: currentDeal });
              expect(readDealView(sql, DEAL_A)).toEqual(beforeA);
              expect(readDealView(sql, DEAL_B)).toEqual(beforeB);
            } else if (op.kind === "reassign") {
              const dId = draftIdOf(op.draftNo);
              const targetDeal = op.toDeal === "a" ? DEAL_A : DEAL_B;
              draftDeals.set(dId, targetDeal);
              reassignDraftCareItems(sql, { draftId: dId, brandId: BRAND, dealId: targetDeal });
              // 重建對照模型中該場搬移後的樣子
              for (const [id, c] of [...cards.entries()]) {
                if (c.dealId === targetDeal) continue;
                const mine = c.contribs.filter((x) => x.sourceKind === "meeting" && x.draftId === dId);
                if (mine.length === 0) {
                  if (c.ownerDraftId === dId) c.dealId = targetDeal;
                  continue;
                }
                const others = c.contribs.filter((x) => !x.undone && !(x.sourceKind === "meeting" && x.draftId === dId));
                if (others.length === 0) {
                  c.dealId = targetDeal;
                } else {
                  c.contribs = c.contribs.filter((x) => !(x.sourceKind === "meeting" && x.draftId === dId));
                  mine.forEach((m, idx) => {
                    if (m.undone) return;
                    const newId = `bfact_split_${dId}_${idx}_${m.id.replace(/[^A-Za-z0-9_]/g, "_")}`;
                    cards.set(newId, {
                      factId: newId,
                      dealId: targetDeal,
                      brandId: BRAND,
                      ownerDraftId: dId,
                      humanActionSeq: null,
                      contribs: [{ ...m, changeKind: "new" }],
                    });
                  });
                  if (c.ownerDraftId === dId) {
                    c.ownerDraftId = c.contribs.filter((x) => !x.undone && x.sourceKind === "meeting").at(-1)?.draftId ?? "";
                  }
                }
              }
            }

            // 不變量 1：沒動到的卡片一字不變
            const untouched = readDealView(sql, UNTOUCHED_DEAL);
            expect(untouched.get("bfact_untouched")).toEqual({ text: "不動的卡", quotes: ["不動的原話"] });

            // 不變量 2：删掉的場次原話不得再出現在任何案子
            const viewA = readDealView(sql, DEAL_A);
            const viewB = readDealView(sql, DEAL_B);
            const allQuotes = [...viewA.values(), ...viewB.values()].flatMap((v) => v.quotes);
            for (const d of deletedDrafts) expect(allQuotes).not.toContain(`Q_${d}`);
            for (const u of undoneDrafts) expect(allQuotes).not.toContain(`Q_${u}`);

            // 不變量 3：使用者寫過字的卡片文字不得被後續會議改掉
            const mainView = viewA.get(mainId) ?? viewB.get(mainId);
            if (lockedHumanText !== null && mainView !== undefined) {
              expect(mainView.text).toBe(lockedHumanText);
            }

            // 不變量 4：逐案比對張數、標題、出處與對照模型完全一致
            for (const dealId of [DEAL_A, DEAL_B]) {
              const expected = new Map<string, CardView>();
              for (const c of cards.values()) {
                if (c.dealId !== dealId) continue;
                const v = projectRef(c);
                if (v !== null) expected.set(c.factId, v);
              }
              const actual = dealId === DEAL_A ? viewA : viewB;
              expect(actual).toEqual(expected);
            }
          }
        } finally {
          db.close();
        }
      }),
      { seed, numRuns: 80 },
    );
  });

  it("任意兩場會議正逆順序到達：張數、標題、出處一致", () => {
    const seed = 5392026;
    fc.assert(
      fc.property(
        fc.constantFrom("same" as const, "updated" as const),
        fc.constantFrom("五店上線", "北區五店三月開"),
        fc.constantFrom("三店先上", "改三店旗艦先開"),
        (change, textA, textB) => {
          const runOrder = (firstIsA: boolean): CardView[] => {
            const { db, sql } = makeSqliteExecutor();
            try {
              migrate(sql);
              sql.exec("INSERT INTO brand (brand_id, display_name, revision, listed, created_at, updated_at) VALUES (?, '晴禾', 1, 1, '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z')", BRAND);
              sql.exec("INSERT INTO deal (deal_id, brand_id, short_name, stage, revision, created_at, updated_at) VALUES (?, ?, 'A案', 1, 1, '2026-12-01T00:00:00.000Z', '2026-12-01T00:00:00.000Z')", DEAL_A, BRAND);
              const first = firstIsA
                ? { id: DraftId.trust("draft_a"), at: "2026-12-10T02:00:00.000Z", text: textA, quote: "QA" }
                : { id: DraftId.trust("draft_b"), at: "2026-12-20T02:00:00.000Z", text: textB, quote: "QB" };
              const second = firstIsA
                ? { id: DraftId.trust("draft_b"), at: "2026-12-20T02:00:00.000Z", text: textB, quote: "QB" }
                : { id: DraftId.trust("draft_a"), at: "2026-12-10T02:00:00.000Z", text: textA, quote: "QA" };
              applyCustomerHopes(sql, {
                draftId: first.id,
                brandId: BRAND,
                dealId: DEAL_A,
                startedAt: first.at,
                createdAt: first.at,
                hopes: [{ text: first.text, change: "new", sourceRef: { startMs: 1000, endMs: 2000, excerpt: first.quote } }],
                newFactIdFor: () => "bfact_card",
              });
              applyCustomerHopes(sql, {
                draftId: second.id,
                brandId: BRAND,
                dealId: DEAL_A,
                startedAt: second.at,
                createdAt: second.at,
                hopes: [{ text: second.text, matchFactId: "bfact_card", change, sourceRef: { startMs: 1000, endMs: 2000, excerpt: second.quote } }],
                newFactIdFor: () => "bfact_card_2",
              });
              return [...readDealView(sql, DEAL_A).values()];
            } finally {
              db.close();
            }
          };
          expect(runOrder(false)).toEqual(runOrder(true));
        },
      ),
      { seed, numRuns: 40 },
    );
  });
});
