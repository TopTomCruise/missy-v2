import { env, runInDurableObject } from "cloudflare:test";
import { describe, expect, it } from "vitest";

import { call, createDeal, makeApp, tokenFor, uniqueWorkspace, type BrandJson } from "./support";
import { callTool, finish, scriptedModel, type Seen } from "./chat-model";

/**
 * 票 #436：Missy 問選擇題時問句下面直接有選項。查到的那一筆回卡片定位，其他回按鈕上的字；
 * 這裡驗手機實際收到什麼，模型用假的、照劇本回。
 */

interface OptionJson {
  readonly card?: { readonly kind: string; readonly id: string };
  readonly label?: string;
}

interface TurnJson {
  reply?: string;
  actions?: { action: string; todoAdd?: { text: string; brandId?: string; dealId?: string }; brandCreate?: { displayName: string } }[];
  cards?: { kind: string; id: string }[];
  options?: OptionJson[];
}

interface Listed {
  readonly code: string;
  readonly name?: string;
  readonly brand?: string;
}

const setup = makeApp();
let sequence = 0;

async function account(...names: string[]) {
  const workspace = uniqueWorkspace("ws_options");
  const token = await tokenFor(workspace);
  const brands: string[] = [];
  for (const name of names) {
    sequence += 1;
    const brand = await call<BrandJson>(setup, "POST", "/v1/brands", { token, json: { request_id: `req_opt_brand_${sequence}`, display_name: name } });
    brands.push(brand.body.brandId);
  }
  return { workspace, token, brands };
}

type Account = Awaited<ReturnType<typeof account>>;

async function dealIn(who: Account, brandId: string, shortName: string) {
  sequence += 1;
  return (await createDeal(setup, who.token, who.workspace, `cm_opt_deal_${sequence}`, shortName, brandId)).dealId;
}

async function sqlOn(who: Account, statement: string, ...values: string[]) {
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(who.workspace));
  await runInDurableObject(stub, (_instance, ctx) => {
    ctx.storage.sql.exec(statement, ...values);
  });
}

async function twoLan() {
  const who = await account("山嵐茶行", "山嵐茶坊");
  const [shop, house] = who.brands as [string, string];
  const restock = await dealIn(who, shop, "春季補貨");
  const gift = await dealIn(who, house, "禮盒合作");
  return { ...who, shop, house, restock, gift };
}

type Role = "CHAT_ROLE_USER" | "CHAT_ROLE_MISSY";

const say = (app: ReturnType<typeof makeApp>, who: Account, texts: string | readonly (readonly [Role, string])[], extra: Record<string, unknown> = {}) =>
  call<TurnJson>(app, "POST", "/v1/chat/turns", {
    token: who.token,
    json: {
      request_id: `req_opt_ask_${(sequence += 1)}`,
      messages: typeof texts === "string" ? [{ role: "CHAT_ROLE_USER", text: texts }] : texts.map(([role, text]) => ({ role, text })),
      ...extra,
    },
  });

const rows = (seen: Seen, key: "deals" | "brands"): readonly Listed[] => (seen.results.at(-1) as Record<string, readonly Listed[]>)[key] ?? [];
const codes = (seen: Seen, key: "deals" | "brands"): string[] => rows(seen, key).map((row) => row.code);

const asking = (
  reply: string,
  options: readonly string[],
  extra: { cards?: readonly string[]; actions?: readonly unknown[]; questionKind?: string } = {},
) =>
  finish(reply, {
    ...extra,
    options,
    replyKind: "question",
    questionKind: extra.questionKind ?? "pick_record",
  });

const brandCard = (id: string) => ({ card: { kind: "CHAT_CARD_KIND_BRAND", id } });
const dealCard = (id: string) => ({ card: { kind: "CHAT_CARD_KIND_DEAL", id } });

describe("問選擇題直接給選項", () => {
  it("查到的那幾筆：問句下面回它們的卡片定位，照模型排的先後", async () => {
    const who = await twoLan();
    const model = scriptedModel(
      () => [callTool("search_deals", { keyword: "" })],
      (seen) => [asking("你是問哪個案子？", codes(seen, "deals"))],
    );

    const result = await say(model.app, who, "山嵐的案子到哪了");

    expect(result.body.reply).toBe("你是問哪個案子？");
    expect(result.body.options).toHaveLength(2);
    expect(result.body.options).toEqual(expect.arrayContaining([dealCard(who.restock), dealCard(who.gift)]));
  });

  it("查商機帶出來的品牌代號也算查到的", async () => {
    const who = await twoLan();
    const model = scriptedModel(
      () => [callTool("search_deals")],
      () => [asking("你是問哪一家？", ["b1", "b2"], { questionKind: "pick_brand" })],
    );

    const result = await say(model.app, who, "山嵐的案子到哪了");

    expect(result.body.options).toEqual([brandCard(who.shop), brandCard(who.house)]);
  });

  it("日期、要不要這類：回按鈕上的字，重複的只留一個，最多 4 個", async () => {
    const who = await twoLan();
    const model = scriptedModel(() => [asking("要排哪一天？", ["週五", "週五", "下週一", "下週二", "下週三", "下週四"], { questionKind: "choice" })]);

    const result = await say(model.app, who, "幫山嵐茶行約拜訪");

    expect(result.body.options).toEqual([{ label: "週五" }, { label: "下週一" }, { label: "下週二" }, { label: "下週三" }]);
  });

  it("沒有選項可列的問題只有文字", async () => {
    const who = await twoLan();
    const model = scriptedModel(() => [asking("預算大概多少？", [], { questionKind: "open" })]);

    const result = await say(model.app, who, "山嵐茶行有新案子");

    expect(result.body.options ?? []).toEqual([]);
  });

  it("指不到任何一筆的代號不回；剩不到兩個就整組不給", async () => {
    const who = await twoLan();
    const model = scriptedModel(
      () => [callTool("search_deals", { keyword: "春季" })],
      (seen) => [asking("要看哪一個？", [...codes(seen, "deals"), "d9", "t4"])],
      (seen) => [asking("要看哪一個？", [...codes(seen, "deals"), "d9", "t4"])],
    );

    const result = await say(model.app, who, "看一下那個案子");

    expect(result.body.options ?? []).toEqual([]);
  });

  it("查到之後被刪掉的那一筆不當選項", async () => {
    const who = await account("山嵐茶行", "山嵐茶坊", "山嵐食品");
    const model = scriptedModel(
      () => [callTool("search_brands", { keyword: "山嵐" })],
      () => [asking("哪一家？", ["b1", "b2", "b3"])],
    );
    await sqlOn(who, "DELETE FROM brand WHERE brand_id = ?", who.brands[2] as string);

    const result = await say(model.app, who, "山嵐那家最近怎樣");

    expect(result.body.options).toEqual([brandCard(who.brands[0] as string), brandCard(who.brands[1] as string)]);
  });

  it("寄出、刪除的確認不做成選項", async () => {
    const who = await twoLan();
    const model = scriptedModel(() => [asking("確定要寄出報價嗎？", ["寄出", "不用"], { questionKind: "confirm_side_effect" })]);

    const result = await say(model.app, who, "報價寄一寄");

    expect(result.body.options ?? []).toEqual([]);
  });

  it("有動作的回答不給選項", async () => {
    const who = await twoLan();
    const model = scriptedModel(() => [
      asking("要不要順便提醒你？", ["要", "不用"], { actions: [{ action: "todo.add", fields: { text: "回電", brandName: "山嵐茶行" } }] }),
    ]);

    const result = await say(model.app, who, "幫山嵐茶行加待辦：回電");

    expect(result.body.options ?? []).toEqual([]);
  });
});

describe("沒查就問哪一家", () => {
  it("程式退回讓它先查；查到好幾筆才帶選項問", async () => {
    const who = await twoLan();
    const model = scriptedModel(
      () => [asking("你是問哪一家？", [])],
      () => [callTool("search_brands", { keyword: "山嵐" })],
      (seen) => [asking("你是問哪一家？", codes(seen, "brands"))],
    );

    const result = await say(model.app, who, "山嵐的案子到哪了");

    expect(String(model.seen[1]?.results.at(-1))).toContain("先查");
    expect(result.body.options).toHaveLength(2);
  });

  it("只查到一筆就不問：退回讓它直接做", async () => {
    const who = await twoLan();
    const model = scriptedModel(
      () => [callTool("search_deals", { keyword: "春季" })],
      (seen) => [asking("要加到哪個商機？", codes(seen, "deals"))],
      () => [finish("", { actions: [{ action: "todo.add", fields: { text: "回電", target: "d1" } }] })],
    );

    const result = await say(model.app, who, "春季那個案子加待辦：回電");

    expect(result.body.actions).toMatchObject([{ todoAdd: { text: "回電", brandId: who.shop, dealId: who.restock } }]);
    expect(result.body.options ?? []).toEqual([]);
  });

  it("只退一次；模型還是照問就照它的字回，不讓這一句失敗", async () => {
    const who = await twoLan();
    const model = scriptedModel(
      () => [asking("要加到哪個商機？", [])],
      () => [asking("要加到哪個商機？", [])],
    );

    const result = await say(model.app, who, "那家最近怎樣");

    expect(result.status).toBe(200);
    expect(result.body.reply).toBe("要加到哪個商機？");
    expect(result.body.options ?? []).toEqual([]);
  });

  it("問哪一家、退回後還是沒給：帳號只有兩到四家就把那幾家列出來", async () => {
    const who = await twoLan();
    const model = scriptedModel(
      () => [asking("王小姐是哪一家的窗口？", [], { questionKind: "pick_brand" })],
      () => [asking("王小姐是哪一家的窗口？", [], { questionKind: "pick_brand" })],
    );

    const result = await say(model.app, who, "新增聯絡人王小姐");

    expect(result.body.options).toEqual([brandCard(who.shop), brandCard(who.house)]);
  });

  it("超過四家又沒給：列打開著的、剛看過的，再來是最新建的，共四家", async () => {
    const who = await account("甲行", "乙行", "丙行", "丁行", "戊行", "己行");
    const [a, b, , , e, f] = who.brands as [string, string, string, string, string, string];
    const model = scriptedModel(
      () => [asking("王小姐是哪一家的窗口？", [], { questionKind: "pick_brand" })],
      () => [asking("王小姐是哪一家的窗口？", [], { questionKind: "pick_brand" })],
    );

    const result = await say(model.app, who, "新增聯絡人王小姐", {
      currentBrandId: a,
      recentCards: [{ kind: "CHAT_CARD_KIND_BRAND", id: b, turnsAgo: 1 }],
    });

    expect(result.body.options).toEqual([a, b, f, e].map(brandCard));
  });

  it("拿帳號裡的品牌代號當選項不用先查：清單本來就在它手上", async () => {
    const who = await twoLan();
    const model = scriptedModel(() => [asking("周主任是哪一家的窗口？", ["b1", "b2"])]);

    const result = await say(model.app, who, "山嵐的窗口是周主任");

    expect(model.requests).toHaveLength(1);
    expect(result.body.options).toEqual([brandCard(who.shop), brandCard(who.house)]);
  });

  it("退回之後它改成用猜的寫入、明明有兩家可挑：照原本的問句回，什麼都不寫", async () => {
    const who = await twoLan();
    const model = scriptedModel(
      () => [asking("周主任是哪一家的窗口？", [], { questionKind: "pick_brand" })],
      () => [callTool("search_brands", { keyword: "山嵐" })],
      () => [finish("記在茶坊了", { actions: [{ action: "contact.create", fields: { name: "周主任", brandCode: "b2" } }] })],
    );

    const result = await say(model.app, who, "山嵐的窗口是周主任");

    expect(result.body.actions ?? []).toEqual([]);
    expect(result.body.reply).toBe("周主任是哪一家的窗口？");
    expect(result.body.options).toEqual([brandCard(who.shop), brandCard(who.house)]);
  });

  it("退回之後上游壞了：原本那句提問照回", async () => {
    const who = await twoLan();
    const model = scriptedModel(
      () => [asking("你是問哪一家？", [])],
      () => ({ status: 500 }),
    );

    const result = await say(model.app, who, "那家最近怎樣");

    expect(result.status).toBe(200);
    expect(result.body.reply).toBe("你是問哪一家？");
  });
});

describe("程式自己問的", () => {
  it("打的名字對到兩家：那兩家就是選項", async () => {
    const who = await twoLan();
    const model = scriptedModel(() => [finish("", { actions: [{ action: "todo.add", fields: { text: "回電", brandName: "山嵐" } }] })]);

    const result = await say(model.app, who, "幫山嵐加待辦：回電");

    expect(result.body.reply).toContain("要記在");
    expect(result.body.options).toEqual([brandCard(who.shop), brandCard(who.house)]);
  });

  it("沒有這個品牌、要不要先新增：要／不用", async () => {
    const who = await twoLan();
    const model = scriptedModel(() => [finish("", { actions: [{ action: "todo.add", fields: { text: "回電", brandName: "海風" } }] })]);

    const result = await say(model.app, who, "幫海風加待辦：回電");

    expect(result.body.options).toEqual([{ label: "要" }, { label: "不用" }]);
  });

  it("只貼了名字、問是不是要新增：要／不用", async () => {
    const who = await twoLan();
    const model = scriptedModel(() => [finish("", { actions: [{ action: "brand.create", fields: { displayName: "海風" } }] })]);

    const result = await say(model.app, who, "海風");

    expect(result.body.reply).toContain("你是要新增品牌");
    expect(result.body.options).toEqual([{ label: "要" }, { label: "不用" }]);
  });

  it("沒說哪一家、品牌只有兩到四家：全部列出來", async () => {
    const who = await twoLan();
    const model = scriptedModel(() => [finish("", { actions: [{ action: "todo.add", fields: { text: "回電" } }] })]);

    const result = await say(model.app, who, "加待辦：回電");

    expect(result.body.options).toEqual([brandCard(who.shop), brandCard(who.house)]);
  });
});

describe("按下某一筆", () => {
  const history = [
    ["CHAT_ROLE_USER", "幫山嵐加待辦：回電"],
    ["CHAT_ROLE_MISSY", "「回電」要記在山嵐茶行還是山嵐茶坊？"],
    ["CHAT_ROLE_USER", "山嵐茶坊"],
  ] as const;
  const pickedBrand = (id: string) => ({ picked: { kind: "CHAT_CARD_KIND_BRAND", id } });

  it("模型看得到按的是哪一筆；做的事落在那一筆", async () => {
    const who = await twoLan();
    let picked = "";
    const model = scriptedModel((seen) => {
      picked = (seen.user as unknown as { picked?: string }).picked ?? "";
      return [finish("", { actions: [{ action: "todo.add", fields: { text: "回電", target: picked } }] })];
    });

    const result = await say(model.app, who, history, pickedBrand(who.house));

    expect(picked).not.toBe("");
    expect(result.body.actions).toMatchObject([{ todoAdd: { brandId: who.house } }]);
  });

  it("模型指到別家：以他按的那一筆為準", async () => {
    const who = await twoLan();
    const model = scriptedModel(() => [finish("", { actions: [{ action: "todo.add", fields: { text: "回電", target: "b1" } }] })]);

    const result = await say(model.app, who, history, pickedBrand(who.house));

    expect(result.body.actions).toMatchObject([{ todoAdd: { brandId: who.house } }]);
  });

  it("按的是商機、模型掛到同一家的別案：掛回他按的那一案", async () => {
    const who = await account("山嵐茶行");
    const brand = who.brands[0] as string;
    const spring = await dealIn(who, brand, "春季補貨");
    const autumn = await dealIn(who, brand, "秋季檔期");
    const model = scriptedModel(
      () => [callTool("search_deals")],
      (seen) => [
        finish("", { actions: [{ action: "todo.add", fields: { text: "回電", target: rows(seen, "deals").find((row) => row.name === "春季補貨")?.code } }] }),
      ],
    );

    const result = await say(
      model.app,
      who,
      [
        ["CHAT_ROLE_USER", "山嵐茶行加待辦：回電"],
        ["CHAT_ROLE_MISSY", "「回電」要掛在哪個商機？"],
        ["CHAT_ROLE_USER", "秋季檔期"],
      ],
      { picked: { kind: "CHAT_CARD_KIND_DEAL", id: autumn } },
    );

    expect(spring).not.toBe(autumn);
    expect(result.body.actions).toMatchObject([{ todoAdd: { dealId: autumn } }]);
  });

  it("按的那一筆剛被刪掉：說找不到，不問模型、不改做別筆", async () => {
    const who = await twoLan();
    await sqlOn(who, "DELETE FROM brand WHERE brand_id = ?", who.house);
    const model = scriptedModel();

    const result = await say(model.app, who, history, pickedBrand(who.house));

    expect(result.body.reply).toBe("找不到你指的那一筆，可能已經刪掉了。");
    expect(result.body.actions ?? []).toEqual([]);
    expect(model.requests).toHaveLength(0);
  });

  it("別的帳號的 id 按不到任何東西", async () => {
    const who = await twoLan();
    const other = await twoLan();
    const model = scriptedModel();

    const result = await say(model.app, who, history, pickedBrand(other.house));

    expect(result.body.actions ?? []).toEqual([]);
    expect(result.body.reply).toBe("找不到你指的那一筆，可能已經刪掉了。");
  });
});

describe("審查 #439 退修", () => {
  it("A1 待辦內容有「寄出」：問記在哪一家，照樣有那兩家可按", async () => {
    const who = await twoLan();
    const model = scriptedModel(() => [asking("你要把「寄出報價單」記在哪一家？", ["b1", "b2"], { questionKind: "pick_brand" })]);
    const result = await say(model.app, who, "幫山嵐加待辦：寄出報價單");
    expect(result.body.options).toEqual([brandCard(who.shop), brandCard(who.house)]);
  });

  it("A2 問要寄給哪一家：是在挑哪一筆，不是寄出的確認", async () => {
    const who = await twoLan();
    const model = scriptedModel(() => [asking("報價要寄給哪一家？", ["b1", "b2"], { questionKind: "pick_brand" })]);
    const result = await say(model.app, who, "幫山嵐記一下要寄報價");
    expect(result.body.options).toEqual([brandCard(who.shop), brandCard(who.house)]);
  });

  it("A3 程式自己問、待辦內容有「要寄給」：那兩家還是可按", async () => {
    const who = await twoLan();
    const model = scriptedModel(() => [finish("", { actions: [{ action: "todo.add", fields: { text: "報價要寄給陳經理", brandName: "山嵐" } }] })]);
    const result = await say(model.app, who, "幫山嵐加待辦：報價要寄給陳經理");
    expect(result.body.reply).toContain("要記在");
    expect(result.body.options).toEqual([brandCard(who.shop), brandCard(who.house)]);
  });

  it("B 帳號有五家、沒說哪一家：反問時也有 2 到 4 家可按", async () => {
    const who = await account("甲行", "乙行", "丙行", "丁行", "戊行");
    const model = scriptedModel(
      () => [finish("", { actions: [{ action: "todo.add", fields: { text: "回電" } }] })],
      () => [asking("「回電」要記在哪個品牌？", ["b1", "b2", "b3"])],
    );

    const result = await say(model.app, who, "加待辦：回電");

    expect(result.body.reply).toContain("要記在哪個品牌？");
    const offered = (result.body.options ?? []).flatMap((option) => option.card?.id ?? []);
    expect(offered.length).toBeGreaterThanOrEqual(2);
    expect(offered.length).toBeLessThanOrEqual(4);
    expect(who.brands).toEqual(expect.arrayContaining(offered));
  });
});

describe("同一根因：內容裡的「寄出」不是確認", () => {
  it("questionKind=choice 的按鈕標籤照原樣回（不用中文正則猜）；寄出確認走 questionKind=confirm_side_effect 一律空陣列", async () => {
    const who = await twoLan();
    const choiceModel = scriptedModel(() => [asking("要先做哪一種？", ["寄出報價單", "回電"], { questionKind: "choice" })]);
    const confirmModel = scriptedModel(() => [asking("確定要寄出？", ["寄出", "不用"], { questionKind: "confirm_side_effect" })]);

    expect((await say(choiceModel.app, who, "幫我記一下")).body.options).toEqual([{ label: "寄出報價單" }, { label: "回電" }]);
    expect((await say(confirmModel.app, who, "寄出報價")).body.options ?? []).toEqual([]);
  });

  it("只貼了「寄出報價單」、程式問是不是要新增待辦：照樣有要／不用", async () => {
    const who = await twoLan();
    const model = scriptedModel(() => [finish("", { actions: [{ action: "todo.add", fields: { text: "寄出報價單", brandName: "山嵐茶行" } }] })]);

    const result = await say(model.app, who, "寄出報價單");

    expect(result.body.reply).toContain("你是要新增待辦「寄出報價單」嗎");
    expect(result.body.options).toEqual([{ label: "要" }, { label: "不用" }]);
  });
});
