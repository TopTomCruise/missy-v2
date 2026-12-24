import { beforeEach, describe, expect, it } from "vitest";

import { materializeDealUpdatePlanWithDiagnostics } from "../src/dealUpdateProtocol";
import { resetGlobalUsage } from "./support";

const INPUT = "系統 3 月 15 日上線，另外 2027/4/8 簽約，尾款下週三付。";
const context = {
  dealId: "deal_a",
  shortName: "五店擴點",
  facts: [],
  todos: [],
  pendings: [],
  asOf: { now: "2026-12-24T02:00:00.000Z", timezone: "Asia/Taipei" },
  progress: { lost: false, entries: [] },
};
const dates = (itemId: string, value: string, quote: string) =>
  materializeDealUpdatePlanWithDiagnostics({ items: [{ kind: "set_progress", itemId, value, quote }] }, `${INPUT}${quote}`, context).plan?.items ?? [];

describe("推進清單的日期要照抄原句", () => {
  beforeEach(resetGlobalUsage);

  it.each([
    ["launch_date", "2027-03-16", "系統 3 月 15 日上線"],
    ["launch_date", "2027-05-15", "系統 3 月 15 日上線"],
    ["signing_date", "2027-08-04", "2027/4/8 簽約"],
    ["signing_date", "2028-04-08", "2027/4/8 簽約"],
    ["launch_date", "2027-03-16", "系統三月十五日上線"],
    ["launch_date", "2027-04-15", "系統 3 月 15 號上線"],
    ["launch_date", "2027-01-16", "下個月 15 號上線"],
  ])("%s 寫成 %s、原句是「%s」：丟掉", (itemId, value, quote) => {
    expect(dates(itemId, value, quote)).toEqual([]);
  });

  it.each([
    ["launch_date", "2027-03-15", "系統 3 月 15 日上線"],
    ["signing_date", "2027-04-08", "2027/4/8 簽約"],
    ["payment_date", "2026-12-30", "尾款下週三付"],
    ["launch_date", "2027-03-15", "系統三月十五日上線"],
    ["launch_date", "2027-03-15", "系統 3/15 上線"],
    ["launch_date", "2027-01-15", "下個月 15 號上線"],
    ["launch_date", "2027-03-31", "系統三月一起上線"],
    ["signing_date", "2027-04-08", "3 月 15 日報價，4 月 8 日簽約"],
  ])("%s 寫成 %s、原句是「%s」：照收", (itemId, value, quote) => {
    expect(dates(itemId, value, quote)).toHaveLength(1);
  });
});
