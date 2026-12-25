/**
 * 票 #443：匯入名單帶商機、階段、往來與待辦。雲端只「看懂」：每個字都要在原列找得到；
 * 沒寫的就留空。日期換算在手機做，雲端只確認「那幾個字真的寫在那一列」。
 */
import { describe, expect, it } from "vitest";

import { createFakeProviders } from "../src/providers/index";
import type { BrandImportBatch } from "../src/providers/llm";

import { call, makeApp, tokenFor, uniqueWorkspace } from "./support";

const PATH = "/v1/brand-imports/analyze";

interface Entry {
  row: number;
  text: string;
  date?: string;
}
interface Deal {
  name?: string;
  stage?: string;
  notes?: Entry[];
  todos?: Entry[];
}
interface Analyzed {
  companies?: { name: string; rows?: number[]; notes?: Entry[]; deals?: Deal[] }[];
}

const rows = (...cells: string[][]) => cells.map((list, index) => ({ row: index + 1, sheet: "", cells: list }));

async function analyze(model: (batch: BrandImportBatch) => unknown, cells: string[][], withDeals = true) {
  const seen: BrandImportBatch[] = [];
  const app = makeApp({
    providers: createFakeProviders({
      llm: {
        brandImport: (batch) => {
          seen.push(batch);
          return model(batch);
        },
      },
    }),
  });
  const result = await call<Analyzed>(app, "POST", PATH, {
    token: await tokenFor(uniqueWorkspace()),
    json: { rows: rows(...cells), with_deals: withDeals },
  });
  expect(result.status).toBe(200);
  return { companies: result.body.companies ?? [], seen };
}

/** 一家公司、一個商機的劇本。 */
const answer = (deal: unknown, extra: Record<string, unknown> = {}) => () => ({
  companies: [{ name: "山霧美業", rows: [1], deals: [deal], ...extra }],
});

const ROW = ["山霧美業", "禮盒案 議價中", "11/28 拜訪過，嫌貴；12/3 寄了報價", "下週寄樣品 12/30前"];

describe("整理名單：商機、往來、待辦", () => {
  it("案名、階段、往來與待辦照原文回來", async () => {
    const { companies } = await analyze(
      answer({
        name: "禮盒案",
        stage: "NEGOTIATION",
        stageText: "議價中",
        notes: [
          { row: 1, date: "11/28", text: "11/28 拜訪過，嫌貴" },
          { row: 1, date: "12/3", text: "12/3 寄了報價" },
        ],
        todos: [{ row: 1, date: "12/30", text: "下週寄樣品" }],
      }),
      [ROW],
    );

    expect(companies[0]?.deals).toEqual([
      {
        name: "禮盒案",
        stage: "DEAL_STAGE_NEGOTIATION",
        notes: [
          { row: 1, date: "11/28", text: "11/28 拜訪過，嫌貴" },
          { row: 1, date: "12/3", text: "12/3 寄了報價" },
        ],
        todos: [{ row: 1, date: "12/30", text: "下週寄樣品" }],
      },
    ]);
  });

  it("模型編的案名、日期、往來一律清掉；沒寫階段的字就沒有階段", async () => {
    const { companies } = await analyze(
      answer({
        name: "官網改版",
        stage: "WON",
        stageText: "已簽約",
        notes: [
          { row: 1, date: "10/1", text: "12/3 寄了報價" },
          { row: 1, text: "客戶很滿意" },
          { row: 7, text: "嫌貴" },
        ],
        todos: [{ row: 1, text: "約老闆吃飯" }],
      }),
      [ROW],
    );

    expect(companies[0]?.deals).toEqual([{ notes: [{ row: 1, text: "12/3 寄了報價" }] }]);
  });

  it("手機沒說認得商機（舊版）：不問也不回商機，模型硬回也丟掉", async () => {
    const { companies, seen } = await analyze(
      answer({ name: "禮盒案", notes: [{ row: 1, text: "嫌貴" }] }, { notes: [{ row: 1, text: "嫌貴" }] }),
      [ROW],
      false,
    );

    expect(companies[0]?.deals).toBeUndefined();
    expect(companies[0]?.notes).toEqual([{ row: 1, text: "嫌貴" }]);
    expect(seen[0]?.withDeals).toBe(false);
  });

  it("只有上次聯絡日期、沒有內容：放品牌備註，不算一個商機", async () => {
    const { companies } = await analyze(
      answer({ notes: [{ row: 1, date: "11/28", text: "上次聯絡：11/28" }] }),
      [["山霧美業", "上次聯絡：11/28"]],
    );

    expect(companies[0]?.deals).toBeUndefined();
    expect(companies[0]?.notes).toEqual([{ row: 1, text: "上次聯絡：11/28" }]);
  });

  it("同一段字同時放在備註和往來：只留往來", async () => {
    const { companies } = await analyze(
      answer({ notes: [{ row: 1, date: "12/3", text: "12/3 寄了報價" }] }, { notes: [{ row: 1, text: "12/3 寄了報價" }] }),
      [ROW],
    );

    expect(companies[0]?.notes).toBeUndefined();
    expect(companies[0]?.deals?.[0]?.notes).toHaveLength(1);
  });

  it("一家兩個案子分開；同一案分在兩批裡併回一個，階段說法不一就不填", async () => {
    const cells: string[][] = [["山霧美業", "禮盒案", "提案中", "11/28 拜訪"], ["山霧美業", "官網案", "成交", "簽了"]];
    for (let index = 0; index < 60; index++) cells.push([`客戶${index}`]);
    cells.push(["山霧美業", "禮盒案", "議價中", "12/3 寄報價"]);
    const { companies } = await analyze((batch) => {
      const own = batch.rows.filter((row) => row.cells[0] === "山霧美業");
      return {
        companies: own.length === 0 ? [] : [
          {
            name: "山霧美業",
            rows: own.map((row) => row.row),
            deals: own.map((row) => ({
              name: row.cells[1],
              stage: row.cells[2] === "成交" ? "WON" : row.cells[2] === "提案中" ? "PROPOSAL" : "NEGOTIATION",
              stageText: row.cells[2],
              notes: [{ row: row.row, text: row.cells[3] }],
            })),
          },
        ],
      };
    }, cells);

    expect(companies[0]?.deals).toEqual([
      { name: "禮盒案", notes: [{ row: 1, text: "11/28 拜訪" }, { row: 63, text: "12/3 寄報價" }] },
      { name: "官網案", stage: "DEAL_STAGE_WON", notes: [{ row: 2, text: "簽了" }] },
    ]);
  });
});
