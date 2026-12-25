/** 票 #442 真模型題庫與評分：不呼叫模型，只驗題庫本身合格、評分抓得到填錯欄與編造。 */
import { describe, expect, it } from "vitest";
import { caseRows, scoreImport, type ImportEvalFixture } from "../scripts/brandImportEval.mjs";
import fixtureRaw from "../scripts/fixtures/brand-import-eval.json?raw";
import { importBatches, materializeImport } from "../src/brandImport";

const fixture = JSON.parse(fixtureRaw) as ImportEvalFixture;
const rowsOf = (item: ImportEvalFixture["cases"][number]) => item.sheets.flatMap((sheet) => sheet.rows);

describe("匯入名單真模型題庫", () => {
  it("至少 12 份虛構名單，涵蓋有表頭、沒表頭、中英混用、合併儲存格、一格多項、純文字貼上", () => {
    expect(fixture.cases.length).toBeGreaterThanOrEqual(12);
    const categories = new Set(fixture.cases.map((item) => item.category));
    for (const category of ["header", "no_header", "mixed_lang", "merged_cells", "multi_item_cell", "pasted_text"]) {
      expect(categories).toContain(category);
    }
  });

  it("至少 10 份寫到案子的名單，含一格塞好幾次往來", () => {
    const deals = fixture.cases.filter((item) => item.category === "deals");
    expect(deals.length).toBeGreaterThanOrEqual(10);
    const crammed = deals.some((item) =>
      item.expect.companies.some((company) =>
        (company.deals ?? []).some((deal) => deal.notes.filter((note) => rowsOf(item).flat().some((cell) => cell.includes(`${note.date} ${note.text}`))).length >= 3),
      ),
    );
    expect(crammed).toBe(true);
  });

  it("每個期望值都在原格裡，電話一律是代號、沒有號碼原文", () => {
    for (const item of fixture.cases) {
      const cells = rowsOf(item).flat();
      for (const company of item.expect.companies) {
        const values = [
          company.name,
          ...company.contacts.flatMap((c) => [c.name, c.title, c.email, ...(c.phones ?? [])]),
          ...(company.deals ?? []).flatMap((d) => [d.name, d.stageText, ...[...d.notes, ...d.todos].flatMap((n) => [n.text, n.date])]),
        ];
        for (const value of values) if (value) expect(cells.some((cell) => cell.includes(value)), `${item.id}：${value}`).toBe(true);
      }
      // 緊湊日期（20261105）不是號碼。
      expect(cells.join(" ").replace(/(?<!\d)20\d{6}(?!\d)/g, ""), item.id).not.toMatch(/\d{7,}|09\d\d[- ]?\d{3}/);
      for (const cell of cells) for (const [, domain] of cell.matchAll(/@([\w.-]+)/g)) expect(domain).toMatch(/(^|\.)example\./);
    }
  });
});

describe("評分", () => {
  const batchRows = [{ row: 1, sheet: "", cells: ["山嵐茶行", "陳怡君", "經理", "〔電話1〕"] }];
  const expected = {
    companies: [{ name: "山嵐茶行", contacts: [{ name: "陳怡君", title: "經理", phones: ["〔電話1〕"] }] }],
  };
  const plan = (contact: object, name = "山嵐茶行") => ({
    headerRows: [],
    companies: [{ name, rows: [1], unsure: false, notes: [], contacts: [{ row: 1, name: "陳怡君", title: "經理", email: "", phones: ["〔電話1〕"], ...contact }] }],
  });

  it("全對：沒有填錯欄、沒有編造、沒有漏", () => {
    const final = { companies: plan({}).companies, unclearRows: [] };
    expect(scoreImport(expected, batchRows, [plan({})], final)).toMatchObject({ misfiled: 0, missed: 0, extra: 0, fabricatedRaw: 0, fabricatedShown: 0 });
  });

  it("職稱填到姓名欄算填錯欄；原格沒有的值算編造", () => {
    const wrong = plan({ name: "經理", title: "", email: "boss@example.com" });
    const score = scoreImport(expected, batchRows, [wrong], { companies: wrong.companies, unclearRows: [] });
    expect(score.misfiled).toBeGreaterThan(0);
    expect(score.fabricatedRaw).toBe(1);
    expect(score.fabricatedShown).toBe(1);
  });

  it("日期抄錯、借用到沒日期的那筆、階段看錯、往來漏掉各自算；原格沒有的往來算編造", () => {
    const rows = [{ row: 1, sheet: "", cells: ["山嵐茶行", "議價中", "10/3 初訪；10/21 寄樣品；談價格"] }];
    const want = {
      companies: [{
        name: "山嵐茶行",
        contacts: [],
        deals: [{ stage: "NEGOTIATION" as const, notes: [{ text: "初訪", date: "10/3" }, { text: "寄樣品", date: "10/21" }, { text: "談價格", date: "" }], todos: [] }],
      }],
    };
    const got = {
      headerRows: [],
      companies: [{
        name: "山嵐茶行", rows: [1], unsure: false, contacts: [], notes: [],
        deals: [{ name: "", stage: 2, notes: [{ row: 1, text: "初訪", date: "10/21" }, { row: 1, text: "談價格", date: "10/3" }, { row: 1, text: "簽約了", date: "" }], todos: [] }],
      }],
    };
    const score = scoreImport(want, rows, [got], { companies: got.companies, unclearRows: [] });
    expect(score).toMatchObject({ stageWrong: 1, dateWrong: 2, entryMissed: 1, entryExtra: 1, fabricatedRaw: 1, dealMissed: 0, dealExtra: 0 });
  });

  it("同一段字出現兩次、順序顛倒但各自對到正確日期，不算日期配錯", () => {
    const rows = [{ row: 1, sheet: "", cells: ["山嵐茶行", "11/1 電話聯絡；11/15 電話聯絡"] }];
    const want = {
      companies: [{
        name: "山嵐茶行",
        contacts: [],
        deals: [{ notes: [{ text: "電話聯絡", date: "11/1" }, { text: "電話聯絡", date: "11/15" }], todos: [] }],
      }],
    };
    const got = {
      headerRows: [],
      companies: [{
        name: "山嵐茶行", rows: [1], unsure: false, contacts: [], notes: [],
        deals: [{ name: "", stage: 0, notes: [{ row: 1, text: "電話聯絡", date: "11/15" }, { row: 1, text: "電話聯絡", date: "11/1" }], todos: [] }],
      }],
    };
    expect(scoreImport(want, rows, [got], { companies: got.companies, unclearRows: [] })).toMatchObject({ dateWrong: 0, entryMissed: 0, entryExtra: 0 });
  });

  it("漏掉的公司與多出的公司分開算", () => {
    const other = plan({}, "陳怡君");
    expect(scoreImport(expected, batchRows, [other], { companies: other.companies, unclearRows: [] })).toMatchObject({ missed: 1, extra: 1 });
  });
});

describe("題庫和程式核對一致", () => {
  it.each(fixture.cases.map((item) => [item.id, item] as const))("%s：模型全對時，每一項都是 0", (_id, item) => {
    const rows = caseRows(item);
    const rowWith = (values: readonly (string | undefined)[]) =>
      rows.find((row) => values.every((value) => !value || row.cells.some((cell) => cell.includes(value))))?.row ?? 0;
    const companies = item.expect.companies.map((company) => ({
      name: company.name,
      rows: rows.filter((row) => row.cells.some((cell) => cell.includes(company.name))).map((row) => row.row),
      unsure: false,
      contacts: company.contacts.map((c) => ({
        row: rowWith([company.name, c.name, c.title, c.email, ...(c.phones ?? [])]),
        name: c.name ?? "",
        title: c.title ?? "",
        email: c.email ?? "",
        phones: [...(c.phones ?? [])],
      })),
      notes: (company.notes ?? []).map((text) => ({ row: rowWith([company.name, text]), text })),
      deals: (company.deals ?? []).map((deal) => {
        const entry = (n: { text: string; date?: string }) => ({ row: rowWith([n.text, n.date]), text: n.text, date: n.date ?? "" });
        const stages = { PROSPECT: 1, PROPOSAL: 2, NEGOTIATION: 3, WON: 4, LOST: 5 };
        return {
          name: deal.name ?? "",
          stage: deal.stage ? stages[deal.stage] : 0,
          stageText: deal.stageText ?? "",
          notes: deal.notes.map(entry),
          todos: deal.todos.map(entry),
        };
      }),
    }));
    const placed = new Set([...companies.flatMap((company) => company.rows), ...(item.expect.unclearRows ?? [])]);
    const headerRows = rows.filter((row) => !placed.has(row.row)).map((row) => row.row);
    const plans = importBatches(rows, true).map((batch) => ({ batch, plan: { companies, headerRows } }));
    const score = scoreImport(item.expect, rows, plans.map(({ plan }) => plan), materializeImport(plans));
    expect(Object.values(score)).toEqual(Array(14).fill(0));
  });
});
