import fc from "fast-check";
import { describe, expect, it } from "vitest";
import { nearSound } from "../src/nearSound";

/** 常用漢字區段裡任一字，加上沒有讀音的符號。 */
const anyChar = fc.oneof(
  fc.integer({ min: 0x4e00, max: 0x9fff }).map((code) => String.fromCodePoint(code)),
  fc.constantFrom("a", "A", "1", "，", "😀", "々", "𠮷"),
);

describe("換掉的字讀音相近才換（票 #575）", () => {
  it("對調兩個字結果相同", () => {
    fc.assert(fc.property(anyChar, anyChar, (a, b) => nearSound(a, b) === nearSound(b, a)), { seed: 575, numRuns: 2000 });
  });

  it("同一個字一定相近", () => {
    fc.assert(fc.property(anyChar, (a) => nearSound(a, a)), { seed: 575, numRuns: 500 });
  });

  it.each([
    ["不看聲調", "怡", "宜"],
    ["翹舌與平舌 zh/z", "張", "臧"],
    ["翹舌與平舌 ch/c", "程", "曾"],
    ["翹舌與平舌 sh/s", "詩", "思"],
    ["前後鼻音 an/ang", "詹", "張"],
    ["前後鼻音 en/eng", "陳", "程"],
    ["前後鼻音 in/ing", "林", "凌"],
    ["n/l", "倪", "黎"],
    ["f/h", "福", "胡"],
    ["r/l", "榮", "龍"],
    ["多音字有一種相近就算", "單", "善"],
  ])("%s：%s／%s 相近", (_label, a, b) => {
    expect(nearSound(a, b)).toBe(true);
  });

  it.each([
    ["聲母不同", "王", "黃"],
    ["韻母不同", "華", "豪"],
    ["t/l 不在清單", "廷", "霖"],
    ["文與倫", "倫", "文"],
    ["查不到讀音", "王", "𠮷"],
    ["不是漢字", "王", "，"],
  ])("%s：%s／%s 不相近", (_label, a, b) => {
    expect(nearSound(a, b)).toBe(false);
  });
});
