import { describe, expect, it } from "vitest";

import { toTaiwanTraditional } from "../src/providers/opencc";

describe("逐字稿轉台灣正體", () => {
  it.each([
    ["平台后台和台湾的前台", "平台後台和台灣的前台"],
    ["了解，账号我再对账", "了解，帳號我再對帳"],
    ["台灣的平台已經是正體", "台灣的平台已經是正體"],
  ])("用業務日常寫法：%s", (input, expected) => {
    expect(toTaiwanTraditional(input)).toBe(expected);
  });
});
