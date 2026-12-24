import { beforeEach, describe, expect, it, vi } from "vitest";

import { DEAL_UPDATE_SYSTEM } from "../src/dealUpdateProtocol";
import { compileDraftLines, draftSystemPrompt, materializeDraftPlanWithDiagnostics } from "../src/draftProtocol";
import { createFakeProviders } from "../src/providers";
import { call, createDeal, makeApp, resetGlobalUsage, tokenFor, uniqueWorkspace } from "./support";

/**
 * 推進項目之後會照產業抽換（Tom 12/24）：給模型看的項目和項目代號的核對，
 * 都只從 `contract/deal-progress-catalog.json` 來。這裡在清單上多放一個虛構項目。
 */
vi.mock("../../contract/deal-progress-catalog.json", async (original) => {
  const catalog = (await original<{ default: { items: unknown[] } }>()).default;
  const extra = {
    id: "site_survey",
    label: "現場場勘",
    stage: "DEAL_STAGE_PROPOSAL",
    kind: "action",
    hint: "已經到客戶現場量過尺寸。只約了時間不算。",
  };
  return { default: { ...catalog, items: [...catalog.items, extra] } };
});

interface SuggestionJson {
  suggestionId: string;
  items?: { setProgress?: { itemId: string } }[];
}
interface ProgressJson {
  progress?: { entries?: { itemId: string; done?: boolean }[] };
}

describe("推進清單多一個項目", () => {
  beforeEach(resetGlobalUsage);

  it("提示詞跟著列出代號、名稱和判斷說明", () => {
    expect(DEAL_UPDATE_SYSTEM).toContain("site_survey（現場場勘，勾選類，不填 value）：已經到客戶現場量過尺寸。只約了時間不算。");
  });

  it("會後草稿的提示詞和核對也認得", () => {
    expect(draftSystemPrompt()).toContain("site_survey（現場場勘，勾選類，不填 value）");
    const lines = compileDraftLines([{ speakerLabel: "業務", startMs: 0, endMs: 1000, text: "昨天去現場量過尺寸了。" }]);
    const parsed = materializeDraftPlanWithDiagnostics(
      { conclusion: "場勘做完。", progress: [{ itemId: "site_survey", lines: [1] }] },
      lines,
      "Asia/Taipei",
      [],
    );
    expect(parsed.plan?.progress?.map((one) => one.itemId)).toEqual(["site_survey"]);
  });

  it("模型提了就收得下，按了之後清單真的勾上", async () => {
    const workspace = uniqueWorkspace();
    const token = await tokenFor(workspace);
    const items = [{ kind: "set_progress", itemId: "site_survey", quote: "昨天去現場量過尺寸了" }];
    const app = makeApp({ providers: createFakeProviders({ llm: { dealUpdate: () => ({ items }) } }) });
    const deal = await createDeal(app, token, workspace, "cm_swap_deal", "五店擴點");
    const suggestion = await call<SuggestionJson>(app, "POST", `/v1/deals/${deal.dealId}/update-suggestions`, {
      token,
      json: { text: "昨天去現場量過尺寸了。", clientMutationId: "cm_swap_input" },
    });
    expect(suggestion.body.items?.map((item) => item.setProgress?.itemId)).toEqual(["site_survey"]);

    await call(app, "POST", `/v1/deals/${deal.dealId}/update-suggestions/${suggestion.body.suggestionId}/apply`, {
      token,
      json: {
        mutation: { workspace_id: workspace, client_mutation_id: "cm_swap_apply", entity_id: suggestion.body.suggestionId, base_revision: "0" },
        progress_indexes: [0],
      },
    });
    const read = await call<ProgressJson>(app, "GET", `/v1/deals/${deal.dealId}`, { token });
    expect(read.body.progress?.entries).toMatchObject([{ itemId: "site_survey", done: true }]);
  });
});
