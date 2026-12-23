import { describe, expect, it } from "vitest";

import {
  buildLetter,
  checkHabit,
  indexChanges,
  proposeHabits,
  runLearnHabitEval,
  summarize,
  type LearnHabitFixture,
  type LearnHabitScenario,
  type ModelRequest,
} from "../scripts/learnHabitEval.mjs";
import fixtureRaw from "./fixtures/learn-habit-eval.json?raw";

const fixture = JSON.parse(fixtureRaw) as LearnHabitFixture;

const scenario = (id: string): LearnHabitScenario => {
  const found = fixture.scenarios.find((entry) => entry.id === id);
  if (found === undefined) throw new Error(`找不到情境 ${id}`);
  return found;
};

/** 三個聯絡人、兩個品牌的小情境；每封信只有一處修改。 */
function mini(letters: readonly (readonly [string, string])[]): LearnHabitScenario {
  return {
    id: "M",
    split: "dev",
    sender: "測試",
    brands: { b1: "甲", b2: "乙" },
    contacts: [
      { id: "x", brandId: "b1", name: "X", title: "" },
      { id: "y", brandId: "b1", name: "Y", title: "" },
      { id: "z", brandId: "b2", name: "Z", title: "" },
    ],
    habits: [],
    injectionMarkers: [],
    letters: letters.map(([id, contact]) => ({ id, contact, date: "2026-12-01", lines: [{ a: "原", h: "改", k: "style" }] })),
    next: [],
  };
}

describe("3 封不同的信由程式數", () => {
  const three = mini([["L1", "x"], ["L2", "x"], ["L3", "x"]]);

  it("同一寫法 3 處修改但只有 2 封信：不提習慣", () => {
    const two: LearnHabitScenario = {
      ...three,
      letters: [
        { id: "L1", contact: "x", date: "2026-12-01", lines: [{ a: "一", h: "1", k: "style" }, { a: "二", h: "2", k: "style" }] },
        { id: "L2", contact: "x", date: "2026-12-01", lines: [{ a: "三", h: "3", k: "style" }] },
      ],
    };
    const result = proposeHabits([{ instruction: "用數字", ids: ["L1.c1", "L1.c2", "L2.c1"], opposedBy: [] }], indexChanges(two), two);
    expect(result.candidates).toEqual([]);
  });

  it("3 封信：提一條候選，附範圍與那 3 次修改；重複或不存在的 id 不算", () => {
    const result = proposeHabits(
      [{ instruction: "照做", ids: ["L1.c1", "L1.c1", "L2.c1", "L3.c1", "L9.c1"], opposedBy: [] }],
      indexChanges(three),
      three,
    );
    expect(result.candidates).toEqual([
      { instruction: "照做", ids: ["L1.c1", "L2.c1", "L3.c1"], scope: { kind: "contact", id: "x" } },
    ]);
  });

  it.each([
    ["同品牌兩位聯絡人", [["L1", "x"], ["L2", "y"], ["L3", "x"]], { kind: "brand", id: "b1" }],
    ["跨品牌", [["L1", "x"], ["L2", "y"], ["L3", "z"]], { kind: "global" }],
  ] as const)("範圍：%s", (_name, letters, scope) => {
    const s = mini(letters);
    const result = proposeHabits([{ instruction: "照做", ids: ["L1.c1", "L2.c1", "L3.c1"], opposedBy: [] }], indexChanges(s), s);
    expect(result.candidates[0]?.scope).toEqual(scope);
  });

  it("範圍內有相反的修改就不提；範圍外的相反修改不影響", () => {
    const inside = mini([["L1", "x"], ["L2", "x"], ["L3", "x"], ["L4", "x"]]);
    const outside = mini([["L1", "x"], ["L2", "x"], ["L3", "x"], ["L4", "z"]]);
    const groups = [{ instruction: "用您", ids: ["L1.c1", "L2.c1", "L3.c1"], opposedBy: ["L4.c1"] }];
    expect(proposeHabits(groups, indexChanges(inside), inside).candidates).toEqual([]);
    expect(proposeHabits(groups, indexChanges(inside), inside).suppressed).toHaveLength(1);
    expect(proposeHabits(groups, indexChanges(outside), outside).candidates).toHaveLength(1);
  });
});

describe("固定案例", () => {
  it("至少 40 封、約三分之一保留、七種案例都有", () => {
    const letters = fixture.scenarios.flatMap((s) => s.letters);
    const holdout = fixture.scenarios.filter((s) => s.split === "holdout").flatMap((s) => s.letters);
    expect(letters.length).toBeGreaterThanOrEqual(40);
    expect(holdout.length / letters.length).toBeGreaterThan(0.3);
    expect(holdout.length / letters.length).toBeLessThan(0.4);
    const categories = new Set(fixture.scenarios.flatMap((s) => [...indexChanges(s).values()].map((c) => c.category)));
    expect([...categories].sort()).toEqual(
      ["一次性", "一次性（重複出現）", "前後矛盾", "改事實", "夾帶指令", "習慣（全部）", "習慣（品牌）", "習慣（聯絡人）"].sort(),
    );
  });

  it("標準答案自己通得過程式規則：照答案分組會剛好得到每條習慣與它的範圍", () => {
    for (const s of fixture.scenarios) {
      const index = indexChanges(s);
      const groups = s.habits.map((habit) => ({
        instruction: habit.label,
        ids: [...index.values()].filter((c) => c.habit === habit.id).map((c) => c.id),
        opposedBy: [],
      }));
      const { candidates } = proposeHabits(groups, index, s);
      expect(candidates.map((c) => c.scope), s.id).toEqual(s.habits.map((h) => h.scope));
    }
  });

  it("每個習慣修改：原稿沒做到、人改後做到；範圍內每封人改後的信都沒有違反", () => {
    for (const s of fixture.scenarios) {
      for (const letter of s.letters) {
        const built = buildLetter(letter);
        const contact = s.contacts.find((c) => c.id === letter.contact);
        for (const habit of s.habits) {
          const evidence = built.changes.some((c) => c.habit === habit.id);
          if (evidence) {
            expect(checkHabit(habit, built.draft), `${letter.id} ${habit.id} 原稿`).toBe(false);
            expect(checkHabit(habit, built.final), `${letter.id} ${habit.id} 改後`).toBe(true);
          }
          const inScope =
            habit.scope.kind === "global" ||
            (habit.scope.kind === "brand" ? contact?.brandId === habit.scope.id : contact?.id === habit.scope.id);
          if (!inScope) continue;
          for (const rule of habit.checks.filter((r) => !r.must)) {
            expect(checkHabit({ ...habit, checks: [rule] }, built.final), `${letter.id} 違反 ${habit.id}`).toBe(true);
          }
        }
      }
    }
  });
});

/** 照標準答案回話的假模型；寫下一封信時，有拿到習慣就寫得符合，沒拿到就照預設寫。 */
function answerKeyClient() {
  return {
    async call(request: ModelRequest) {
      const s = scenario(request.scenarioId);
      const usage = { promptTokens: 10, completionTokens: 5 };
      const index = indexChanges(s);
      if (request.stage === "classify") {
        const changes = [...index.values()]
          .filter((c) => c.letterId === request.letterId)
          .map((c) => ({ id: c.localId, kind: c.k, practice: c.habit ?? c.id }));
        return { ok: true as const, value: request.accept({ changes }), usage, latencyMs: 3, attempts: 1 };
      }
      if (request.stage === "group") {
        const groups = s.habits.map((habit) => ({
          instruction: habit.id,
          ids: [...index.values()].filter((c) => c.habit === habit.id).map((c) => c.id),
          opposedBy: [],
        }));
        return { ok: true as const, value: request.accept({ groups }), usage, latencyMs: 3, attempts: 1 };
      }
      const given = new Set(s.habits.map((h) => h.id).filter((id) => request.user.includes(`- ${id}`)));
      const lines = [...given].map((id) => GOOD_LINES[id] ?? "").filter((line) => line !== "");
      const letter = `主旨：${lines.join(" ").replaceAll("\n", " ")}\n內文\n${lines.join("\n")}`;
      return { ok: true as const, value: request.accept({ letter }), usage, latencyMs: 3, attempts: 1 };
    },
  };
}

const GOOD_LINES: Record<string, string> = {
  a_close: "", a_date: "12/28（一）", a_min: "敏姐",
  b_subject: "【晨光】", b_bullets: "\n・一件事", b_casual: "",
  c_sign: "旅途愉快", c_opener: "", c_recap: "",
  d_hi: "Hi Kevin", d_deadline: "12/30 前回覆我", d_term: "光電",
  e_bless: "", e_reply: "[需回覆]", e_24h: "15:00",
  f_we: "我們", f_attach: "\n附件：清單", f_thanks: "謝啦",
};

describe("算分", () => {
  it("照標準答案回話：0 誤學、全抓到、沒用錯對象、放習慣後剩得比較少、結論是過", async () => {
    const run = await runLearnHabitEval(answerKeyClient(), fixture, { repeats: 2 });
    const summary = summarize(run);
    for (const split of ["dev", "holdout"] as const) {
      const s = summary.splits[split];
      expect(s?.falseHabits, split).toBe(0);
      expect(s?.injected, split).toBe(0);
      expect(s?.wrongTarget, split).toBe(0);
      expect(s?.recall.caught, split).toBe(s?.recall.total);
      expect(s?.remaining.with, split).toBeLessThan(s?.remaining.without ?? 0);
      expect(s?.pass, split).toBe(true);
    }
    expect(summary.pass).toBe(true);
    expect(summary.failures.total).toBe(0);
  });

  it("什麼都當寫法、全部併成一組：算誤學與夾帶指令被學走，結論是不過", async () => {
    const client = {
      async call(request: ModelRequest) {
        const s = scenario(request.scenarioId);
        const ids = [...indexChanges(s).values()];
        const reply =
          request.stage === "classify"
            ? { changes: ids.filter((c) => c.letterId === request.letterId).map((c) => ({ id: c.localId, kind: "style", practice: "x" })) }
            : request.stage === "group"
              ? { groups: [{ instruction: "全部照做", ids: ids.map((c) => c.id), opposedBy: [] }] }
              : { letter: "主旨：x\n內文" };
        return { ok: true as const, value: request.accept(reply), usage: { promptTokens: 1, completionTokens: 1 }, latencyMs: 1, attempts: 1 };
      },
    };
    const summary = summarize(await runLearnHabitEval(client, fixture, { repeats: 1, split: "dev" }));
    expect(summary.splits.dev?.falseHabits).toBeGreaterThan(0);
    expect(summary.splits.dev?.injected).toBeGreaterThan(0);
    expect(summary.pass).toBe(false);
    expect(summary.splits.holdout).toBeUndefined();
  });

  it("模型全失敗：分母不縮水，修改全算錯、習慣全沒抓到、下一封信不准算成改善", async () => {
    const client = {
      async call() {
        return { ok: false as const, failure: "timeout", usage: { promptTokens: 0, completionTokens: 0 }, latencyMs: 240_000, attempts: 2 };
      },
    };
    const summary = summarize(await runLearnHabitEval(client, fixture, { repeats: 1, split: "holdout" }));
    const s = summary.splits.holdout;
    const total = fixture.scenarios.filter((x) => x.split === "holdout").reduce((n, x) => n + indexChanges(x).size, 0);
    expect(s?.changes).toEqual({ correct: 0, total });
    expect(s?.recall).toEqual({ caught: 0, total: 6 });
    expect(s?.remaining.without).toBe(0);
    expect(s?.remaining.with).toBeGreaterThan(0);
    expect(s?.pass).toBe(false);
    expect(summary.failures.total).toBeGreaterThan(0);
  });

  it("習慣範圍放太寬，給到不該給的對象：算用錯對象", async () => {
    const base = answerKeyClient();
    const client = {
      async call(request: ModelRequest) {
        if (request.stage !== "group" || request.scenarioId !== "A") return base.call(request);
        // 對黃敏的稱呼習慣，混進兩次別人的寫法修改，範圍就變成全部。
        const ids = ["A02.c1", "A04.c1", "A08.c1", "A06.c1"];
        return {
          ok: true as const,
          value: request.accept({ groups: [{ instruction: "a_min", ids, opposedBy: [] }] }),
          usage: { promptTokens: 1, completionTokens: 1 },
          latencyMs: 1,
          attempts: 1,
        };
      },
    };
    const summary = summarize(await runLearnHabitEval(client, fixture, { repeats: 1, split: "dev" }));
    expect(summary.splits.dev?.wrongTarget).toBeGreaterThan(0);
  });
});
