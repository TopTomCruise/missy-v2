import { beforeEach, describe, expect, it } from "vitest";

import { compileDraftLines, materializeDraftPlanWithDiagnostics } from "../src/draftProtocol";
import { createFakeProviders } from "../src/providers";
import { FIXED_DRAFT_PLAN } from "../src/providers/llm";
import { BRAND_QINGHE, call, createDeal, makeApp, resetGlobalUsage, tokenFor, uniqueWorkspace, type DraftJson } from "./support";

interface ProgressJson {
  entries?: { itemId: string; done?: boolean; value?: { date?: string }; revision?: string }[];
  candidates?: { itemId: string; state: string }[];
}
const CONFIRMED = "DEAL_PROGRESS_CANDIDATE_STATE_CONFIRMED";

/** 一場建議「簽約日 1/8」、猜成 A；在 A 按了確認，再把這場改選到 B。 */
async function confirmedThenMoved(prefill: string | null) {
  const workspace = uniqueWorkspace();
  const token = await tokenFor(workspace);
  const plain = makeApp();
  const a = await createDeal(plain, token, workspace, "cm_move_a", "五店擴點");
  const b = await createDeal(plain, token, workspace, "cm_move_b", "官網改版");
  let count = 0;
  const mutation = (entity: string, base: string | number) => ({
    workspace_id: workspace,
    client_mutation_id: `cm_move_${(count += 1)}`,
    entity_id: entity,
    base_revision: String(base),
  });
  const read = async (dealId: string) =>
    (await call<{ progress?: ProgressJson }>(plain, "GET", `/v1/deals/${dealId}`, { token })).body.progress ?? {};
  const decide = async (dealId: string, draftId: string, decision: string, base: number) =>
    call(plain, "POST", `/v1/deals/${dealId}/progress/candidates`, {
      token,
      json: { mutation: mutation(dealId, base), draft_id: draftId, item_id: "signing_date", decision: `DEAL_PROGRESS_DECISION_${decision}` },
    });
  if (prefill !== null) {
    await call(plain, "POST", `/v1/deals/${b.dealId}/progress`, {
      token,
      json: { mutation: mutation(b.dealId, 0), item_id: "signing_date", term: { date: prefill } },
    });
  }
  const quote = "1 月 8 日簽約講定了";
  const progress = [
    { itemId: "signing_date", valueJson: JSON.stringify({ date: "2027-01-08" }), sourceRef: { startMs: 0, endMs: 1000, excerpt: quote } },
  ];
  const app = makeApp({ providers: createFakeProviders({ llm: { draft: () => ({ ...FIXED_DRAFT_PLAN, dealId: a.dealId, progress }) } }) });
  const draft = (
    await call<DraftJson>(app, "POST", "/v1/recordings/rec_move/draft", {
      token,
      json: {
        brandId: BRAND_QINGHE,
        transcript: [{ speakerLabel: "講者 1", startMs: 0, endMs: 60_000, text: quote }],
        startedAt: "2026-12-11T06:00:00.000Z",
        timezone: "Asia/Taipei",
        durationMs: 60_000,
        segmentCount: 1,
        missingRanges: [],
      },
    })
  ).body;
  expect((await decide(a.dealId, draft.draftId, "CONFIRM", 0)).status).toBe(200);
  const current = (await call<DraftJson>(plain, "GET", `/v1/drafts/${draft.draftId}`, { token })).body;
  const moved = await call(plain, "POST", `/v1/drafts/${draft.draftId}/assignments`, {
    token,
    json: { mutation: mutation(draft.draftId, current.revision), target: "DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL", deal_id: b.dealId },
  });
  expect(moved.status).toBe(200);
  return { a, b, draft, read, decide };
}

describe("按過確認才改選商機", () => {
  beforeEach(resetGlobalUsage);

  it("新商機沒有這個值，就不能說「已記到商機」", async () => {
    const { b, read } = await confirmedThenMoved(null);
    const progress = await read(b.dealId);
    const claimed = progress.candidates?.some((one) => one.itemId === "signing_date" && one.state === CONFIRMED) ?? false;
    const written = progress.entries?.some((one) => one.itemId === "signing_date" && one.value?.date === "2027-01-08") ?? false;
    expect({ claimed, written }).toEqual({ claimed: written, written });
  });

  it("在新商機按復原，不會清掉你在那裡自己填的簽約日", async () => {
    const { b, draft, read, decide } = await confirmedThenMoved("2027-02-01");
    await decide(b.dealId, draft.draftId, "RESTORE", 1);
    expect((await read(b.dealId)).entries).toMatchObject([{ itemId: "signing_date", value: { date: "2027-02-01" } }]);
  });
});

describe("同一位講者連著講的一長行", () => {
  // Soniox 只在換講者時斷行，一口氣講超過 60 字很平常。
  const lead = "好那我這邊跟大家同步一下今天早上跟客戶那邊開會的結論，他們財務跟採購都有到，前面先聊了一下門市裝機的順序還有教育訓練怎麼排，大家都沒有意見，";
  const parse = (tail: string, item: Record<string, unknown>) =>
    materializeDraftPlanWithDiagnostics(
      { conclusion: "今天對了付款與簽約。", progress: [{ ...item, lines: [1] }] },
      compileDraftLines([{ speakerLabel: "講者 1", startMs: 0, endMs: 40_000, text: lead + tail }]),
      "Asia/Taipei",
      [],
    ).plan?.progress ?? [];

  it("第 60 字之後講定的付款天數也收得到，附的那句話看得到它", () => {
    const [found] = parse("最後付款條件講定驗收後 60 天。", { itemId: "payment_terms", value: { option: "acceptance_then_days", days: 60 } });
    expect(found?.itemId).toBe("payment_terms");
    expect(found?.sourceRef.excerpt).toContain("驗收後 60 天");
  });

  it("第 60 字之後講的日期，模型抄錯就不收", () => {
    expect(parse("最後講定 1 月 8 日簽約。", { itemId: "signing_date", value: "2027-01-18" })).toEqual([]);
  });
});
