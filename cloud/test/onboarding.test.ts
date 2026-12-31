/**
 * 票 #498：第一次打開。這裡守兩件事：
 * - 已經有資料的帳號認得出來（手機才不會帶他進問卷與示範）。
 * - 示範內容照使用者填的內容由模型產生，產完不寫任何資料列。
 */
import { describe, expect, it } from "vitest";

import { SummarizeFailure } from "../../contract/gen/ts/missy/v2/summarization_pb.js";
import { materializeChatPlan } from "../src/chatProtocol";
import { buildOnboardingDemoMessage, type DemoSource } from "../src/onboarding";
import { createFakeProviders } from "../src/providers/index";
import { call, makeApp, quotaUsage, resetGlobalUsage, tokenFor, uniqueWorkspace, workspaceRows } from "./support";

interface FirstRunJson {
  hasData?: boolean;
}

async function firstRun(app: ReturnType<typeof makeApp>, token: string) {
  return call<FirstRunJson>(app, "GET", "/v1/first-run", { token });
}

describe("GET /v1/first-run（票 #498）", () => {
  it("全新帳號：沒有資料", async () => {
    const app = makeApp();
    const result = await firstRun(app, await tokenFor(uniqueWorkspace()));
    expect(result.status).toBe(200);
    expect(result.body.hasData ?? false).toBe(false);
  });

  it("建過品牌：有資料", async () => {
    const app = makeApp();
    const token = await tokenFor(uniqueWorkspace());
    const created = await call(app, "POST", "/v1/brands", { token, json: { request_id: "req_first_run_brand", display_name: "晴禾選品" } });
    expect(created.status).toBe(201);

    expect((await firstRun(app, token)).body.hasData).toBe(true);
  });

  it("只填過自我介紹：有資料", async () => {
    const app = makeApp();
    const token = await tokenFor(uniqueWorkspace());
    await call(app, "POST", "/v1/profile", {
      token,
      json: { client_mutation_id: "cm_first_run_profile", changes: [{ field: "USER_PROFILE_FIELD_COMPANY", value: "霽雲算力" }] },
    });

    expect((await firstRun(app, token)).body.hasData).toBe(true);
  });

  it("別人的資料不算我的", async () => {
    const app = makeApp();
    const other = await tokenFor(uniqueWorkspace());
    await call(app, "POST", "/v1/brands", { token: other, json: { request_id: "req_first_run_other", display_name: "晴禾選品" } });

    expect((await firstRun(app, await tokenFor(uniqueWorkspace()))).body.hasData ?? false).toBe(false);
  });
});

interface DemoJson {
  customer?: string;
  contact?: string;
  nextStep?: string;
  todo?: string;
  stage?: string;
  lastTalk?: string;
  need?: string;
  concerns?: string[];
}

const ANSWER = {
  customer: "青嵐智造",
  contact: "陳經理",
  next_step: "約下週看測試機需求",
  todo: "寄規格表給陳經理",
  stage: "提案",
  last_talk: "聊到訓練模型的算力不夠",
  need: "短期要多一批 GPU",
  concerns: ["交期多久", "能不能先試用"],
};

const FILLED = { company: "霽雲算力", sells: "GPU 伺服器租賃", target: "做 AI 模型的新創" };

/** 假模型：記下實際收到的資料，回指定的原始 JSON。 */
function appImagining(answer: unknown = ANSWER) {
  const asked: DemoSource[] = [];
  const app = makeApp({
    providers: createFakeProviders({ llm: { onboardingDemo: (request) => (asked.push(request), answer) } }),
  });
  return { app, asked };
}

const demo = (app: ReturnType<typeof makeApp>, token: string, json: unknown = FILLED) =>
  call<DemoJson>(app, "POST", "/v1/onboarding/demo", { token, json });

describe("POST /v1/onboarding/demo（票 #498）", () => {
  it("照填的內容產生一個示範客戶", async () => {
    const { app, asked } = appImagining();

    const result = await demo(app, await tokenFor(uniqueWorkspace()));

    expect(result.status).toBe(200);
    expect(result.body).toEqual({
      customer: "青嵐智造",
      contact: "陳經理",
      nextStep: "約下週看測試機需求",
      todo: "寄規格表給陳經理",
      stage: "DEAL_STAGE_PROPOSAL",
      lastTalk: "聊到訓練模型的算力不夠",
      need: "短期要多一批 GPU",
      concerns: ["交期多久", "能不能先試用"],
    });
    expect(buildOnboardingDemoMessage(asked[0]!)).toContain("GPU 伺服器租賃");
  });

  it("讀網址、傳檔案存進的公司資料也拿來用；沒帶的欄位用已存的自我介紹", async () => {
    const { app, asked } = appImagining();
    const token = await tokenFor(uniqueWorkspace());
    await call(app, "POST", "/v1/profile", {
      token,
      json: { client_mutation_id: "cm_demo_profile", changes: [{ field: "USER_PROFILE_FIELD_COMPANY", value: "霽雲算力" }] },
    });
    const saved = await call(app, "POST", "/v1/company-info/batch", {
      token,
      json: {
        client_mutation_id: "cm_demo_info",
        items: [{ category: "產品", content: "H100 測試機可以按週租", source: { kind: "COMPANY_INFO_SOURCE_KIND_URL", url: "https://example.com" } }],
      },
    });
    expect(saved.status).toBe(200);

    expect((await demo(app, token, { sells: "GPU 伺服器租賃" })).status).toBe(200);

    expect(asked[0]).toMatchObject({ company: "霽雲算力", sells: "GPU 伺服器租賃", companyInfo: ["H100 測試機可以按週租"] });
  });

  it("電話號碼不送給模型", async () => {
    const { app, asked } = appImagining();
    await demo(app, await tokenFor(uniqueWorkspace()), { ...FILLED, target: "找 0912345678 那種客戶" });
    expect(buildOnboardingDemoMessage(asked[0]!)).not.toContain("0912345678");
  });

  it("產完不寫任何資料：帳號還是沒有資料", async () => {
    const ws = uniqueWorkspace();
    const token = await tokenFor(ws);
    const { app } = appImagining();

    expect((await demo(app, token)).status).toBe(200);

    expect((await firstRun(app, token)).body.hasData ?? false).toBe(false);
    expect(await workspaceRows(ws)).not.toContain("青嵐智造");
  });

  it("模型失敗、少一塊內容：回錯誤、不佔當天額度", async () => {
    for (const answer of [SummarizeFailure.UPSTREAM_UNAVAILABLE, { ...ANSWER, todo: " " }, { ...ANSWER, concerns: [] }]) {
      await resetGlobalUsage();
      const { app } = appImagining(answer);
      expect((await demo(app, await tokenFor(uniqueWorkspace()))).status).toBe(502);
      expect((await quotaUsage()).tokens).toBe(0);
    }
  });

  it("過長的填寫內容不叫模型", async () => {
    const { app, asked } = appImagining();
    expect((await demo(app, await tokenFor(uniqueWorkspace()), { ...FILLED, sells: "字".repeat(2_001) })).status).toBe(400);
    expect(asked).toEqual([]);
  });
});

// 審查 PR #615 第一輪：名單空的也不能由程式替模型補客戶。
describe("第一個真客戶（票 #498）", () => {
  const plan = (said: string, actions: unknown[], brands: { brandId: string; displayName: string }[] = []) =>
    materializeChatPlan({ reply: "", actions }, { brands, turns: [{ role: "user", text: said }] });
  const todo = (brandName: string, text: string) => ({ action: "todo.add", fields: { brandName, text } });

  it("待辦不可補他沒說的人名", () => {
    const result = plan("我在追青杉智能，明天要寄報價單給他們", [todo("青杉智能", "寄報價單給王經理")]);
    expect(JSON.stringify(result?.actions)).not.toContain("王經理");
  });

  it("兩家客戶：第二家被模型寫錯時，不能掛到第一家", () => {
    const result = plan("青杉智能要寄報價單，山蘭科技要約看樣品", [todo("青杉智能", "寄報價單"), todo("山嵐科技", "約看樣品")]);
    expect(result?.actions).not.toContainEqual(expect.objectContaining({ text: "約看樣品", brand: { brandActionIndex: 0 } }));
  });

  it("模型判斷是第一個客戶、附了 brand.create：建客戶並掛上待辦", () => {
    const result = plan("我在追青杉智能，下週要約他們看測試機", [
      { action: "brand.create", fields: { displayName: "青杉智能" } },
      todo("青杉智能", "約看測試機"),
    ]);
    expect(result?.actions).toMatchObject([
      { action: "brand.create", displayName: "青杉智能" },
      { action: "todo.add", text: "約看測試機", brand: { brandActionIndex: 0 } },
    ]);
  });

  it("已經有客戶的帳號照舊先問", () => {
    const result = plan("我在追青杉智能，下週要約他們看測試機", [todo("青杉智能", "約看測試機")], [{ brandId: "brand_a", displayName: "晴禾選品" }]);
    expect(result?.reply).toBe("還沒有「青杉智能」這個品牌，要先新增嗎？");
    expect(result?.actions).toEqual([]);
  });

  it("模型編的名字（他沒打過）不建", () => {
    const result = plan("我明天要回他", [todo("黑潮資訊", "回電")]);
    expect(result?.actions.map((action) => action.action)).not.toContain("brand.create");
  });
});
