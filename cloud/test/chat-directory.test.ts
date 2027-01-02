import { env, runInDurableObject } from "cloudflare:test";
import { describe, expect, it } from "vitest";

import vectors from "../../contract/vectors/brand-last-contact.json";
import { queryBrands } from "../src/chatDirectory";
import { createFakeProviders } from "../src/providers/index";
import { FIXED_DRAFT_PLAN } from "../src/providers/llm";
import { addContact, call, callRaw, createDeal, createDraft, makeApp, tokenFor, uniqueWorkspace, type BrandJson } from "./support";
import { callTool, finish, scriptedModel, type ModelCall, type Seen, type Turn } from "./chat-model";

/**
 * 票 #419 第二段：問品牌、商機、聯絡人。假模型走正式的 OpenKodo client；資料用畫面上同一組端點建。
 */

interface TurnJson {
  reply?: string;
  actions?: { action: string }[];
  cards?: { kind: string; id: string; dealId?: string }[];
  total?: number;
}

interface BrandList {
  readonly total: number;
  readonly noContactRecord?: number;
  readonly brands: readonly { readonly code: string; readonly name: string; readonly stage: string; readonly lastContact?: string }[];
}
interface DealList {
  readonly total: number;
  readonly deals: readonly {
    readonly code: string;
    readonly name: string;
    readonly brand: string;
    readonly stage: string;
    readonly expectedClose?: string;
    readonly closeSetBy?: string;
  }[];
}
interface ContactList {
  readonly total: number;
  readonly contacts: readonly { readonly code: string; readonly name: string; readonly title?: string; readonly brands: readonly string[] }[];
  readonly note?: string;
}

const setup = makeApp();
let sequence = 0;
const next = () => (sequence += 1);

async function account() {
  const workspace = uniqueWorkspace("ws_directory");
  return { workspace, token: await tokenFor(workspace) };
}
type Account = Awaited<ReturnType<typeof account>>;

async function brand(who: Account, name: string) {
  const result = await call<BrandJson>(setup, "POST", "/v1/brands", { token: who.token, json: { request_id: `req_dir_brand_${next()}`, display_name: name } });
  return result.body.brandId;
}

async function deal(who: Account, brandId: string, name: string, stage?: "PROPOSAL" | "NEGOTIATION" | "WON" | "LOST") {
  const created = await createDeal(setup, who.token, who.workspace, `cm_dir_deal_${next()}`, name, brandId);
  if (stage !== undefined) {
    const changed = await call(setup, "POST", `/v1/deals/${created.dealId}/stage`, {
      token: who.token,
      json: {
        mutation: { workspace_id: who.workspace, client_mutation_id: `cm_dir_stage_${next()}`, entity_id: created.dealId, base_revision: String(created.revision) },
        stage: `DEAL_STAGE_${stage}`,
      },
    });
    expect(changed.status).toBe(200);
  }
  return created.dealId;
}

async function closeOn(who: Account, dealId: string, date: string) {
  const result = await call(setup, "POST", `/v1/deals/${dealId}/expected-close`, {
    token: who.token,
    json: { mutation: { workspace_id: who.workspace, client_mutation_id: `cm_dir_close_${next()}`, entity_id: dealId, base_revision: "0" }, date },
  });
  expect(result.status).toBe(200);
}

/** 整理一場會議，模型估到這個成交日。 */
async function estimatedClose(who: Account, brandId: string, dealId: string, date: string) {
  const quote = "我們預計那時候簽。";
  const plan = { ...FIXED_DRAFT_PLAN, dealId, todos: [], expectedClose: { date, sourceRef: { startMs: 1000, endMs: 2000, excerpt: quote } } };
  const app = makeApp({ providers: createFakeProviders({ llm: { draft: () => plan } }) });
  await createDraft(app, who.token, `rec_dir_${next()}`, brandId, quote);
}

/** 直接寫日期：手動紀錄端點不收未來的日子，會議日期由轉寫工作決定。 */
async function contactDates(who: Account, brandId: string, meetings: readonly string[], notes: readonly string[]) {
  for (const day of meetings) {
    const draft = await createDraft(setup, who.token, `rec_dir_${next()}`, brandId);
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(who.workspace));
    await runInDurableObject(stub, (_instance, state) => {
      state.storage.sql.exec(
        "UPDATE draft SET started_at = ?, brand_id = ? WHERE draft_id = ?",
        `${day}T02:00:00.000Z`,
        brandId,
        draft.draftId,
      );
    });
  }
  if (notes.length === 0) return;
  const dealId = await deal(who, brandId, `紀錄用${next()}`);
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(who.workspace));
  await runInDurableObject(stub, (_instance, state) => {
    for (const day of notes) {
      state.storage.sql.exec(
        "INSERT INTO deal_note (note_id, deal_id, text, occurred_on, revision, created_at, updated_at) VALUES (?, ?, '紀錄', ?, 1, ?, ?)",
        `note_dir_${next()}`,
        dealId,
        day,
        `${day}T02:00:00.000Z`,
        `${day}T02:00:00.000Z`,
      );
    }
  });
}

const ask = (app: ReturnType<typeof makeApp>, who: Account, text: string) =>
  call<TurnJson>(app, "POST", "/v1/chat/turns", {
    token: who.token,
    json: { request_id: `req_dir_ask_${next()}`, messages: [{ role: "CHAT_ROLE_USER", text }] },
  });

const resultAt = <T>(seen: Seen, fromEnd = 1): T => seen.results.at(-fromEnd) as T;

/** 查一次，照 `pick` 拿卡片。 */
const searchThen = (query: ModelCall, reply: string, pick: (seen: Seen) => readonly string[] = () => []) =>
  scriptedModel(
    () => [query],
    (seen) => [finish(reply, { cards: pick(seen) })],
  );

const brandCodes = (seen: Seen, ...names: string[]) =>
  names.map((name) => resultAt<BrandList>(seen).brands.find((hit) => hit.name === name)?.code ?? `沒有${name}`);

describe("查品牌", () => {
  it("「哪幾家最久沒聯絡」：最久的在前、沒有紀錄的另外算，卡片就是那幾個品牌", async () => {
    const who = await account();
    const tea = await brand(who, "山嵐茶行");
    const beauty = await brand(who, "山霧美業");
    await brand(who, "晴禾選品");
    await contactDates(who, tea, ["2026-12-20"], []);
    await contactDates(who, beauty, [], ["2026-12-01"]);
    const model = searchThen(callTool("search_brands"), "最久沒聯絡的是山霧美業。", (seen) => brandCodes(seen, "山霧美業", "山嵐茶行"));

    const result = await ask(model.app, who, "哪幾家最久沒聯絡");

    expect(result.status).toBe(200);
    const list = resultAt<BrandList>(model.seen[1] as Seen);
    expect(list.total).toBe(3);
    expect(list.noContactRecord).toBe(1);
    expect(list.brands.map((hit) => [hit.name, hit.lastContact])).toEqual([
      ["山霧美業", "2026-12-01"],
      ["山嵐茶行", "2026-12-20"],
      ["晴禾選品", undefined],
    ]);
    expect(result.body.cards).toEqual([
      { kind: "CHAT_CARD_KIND_BRAND", id: beauty },
      { kind: "CHAT_CARD_KIND_BRAND", id: tea },
    ]);
    expect(result.body.total).toBe(2);
  });

  it("超過 5 家：最多拿 5 張，總數照查到的", async () => {
    const who = await account();
    for (const name of ["甲一", "乙二", "丙三", "丁四", "戊五", "己六", "庚七"]) await brand(who, name);
    const model = searchThen(callTool("search_brands"), "一共 7 家。", (seen) => resultAt<BrandList>(seen).brands.map((hit) => hit.code));

    const result = await ask(model.app, who, "哪幾家最久沒聯絡");

    expect(result.body.cards).toHaveLength(5);
    expect(result.body.total).toBe(7);
  });

  it("同一組案例：上次聯絡跟手機品牌清單一樣", async () => {
    const who = await account();
    const names = new Map<string, string>();
    for (const item of vectors.cases) {
      const brandId = await brand(who, item.brand);
      names.set(brandId, item.brand);
      await contactDates(who, brandId, item.meetings, item.notes);
    }
    const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(who.workspace));
    const brands = [...names].map(([brandId, displayName]) => ({ brandId, displayName }));
    const hits = await runInDurableObject(stub, (_instance, state) =>
      queryBrands(state.storage.sql, brands, { order: "oldest" }, Date.parse(`${vectors.today}T04:00:00Z`)),
    );

    expect(Object.fromEntries(hits.map((hit) => [hit.name, hit.lastContact]))).toEqual(
      Object.fromEntries(vectors.cases.map((item) => [item.brand, item.expected])),
    );
  });

  it("可以照階段篩：品牌走到哪一階跟手機清單同一套", async () => {
    const who = await account();
    const tea = await brand(who, "山嵐茶行");
    const beauty = await brand(who, "山霧美業");
    await deal(who, tea, "門市導入", "NEGOTIATION");
    await deal(who, tea, "舊案", "WON");
    await deal(who, beauty, "春季檔期", "WON");
    await deal(who, beauty, "舊案二", "LOST");
    const model = searchThen(callTool("search_brands", { stage: "won" }), "成交的有山霧美業。");

    await ask(model.app, who, "哪幾家成交過");

    expect(resultAt<BrandList>(model.seen[1] as Seen).brands.map((hit) => [hit.name, hit.stage])).toEqual([["山霧美業", "成交"]]);
  });
});

describe("查商機", () => {
  it("「議價中的有哪些」：只列議價的，帶預期成交日並標明是誰定的", async () => {
    const who = await account();
    const tea = await brand(who, "山嵐茶行");
    const beauty = await brand(who, "山霧美業");
    const mine = await deal(who, tea, "門市導入", "NEGOTIATION");
    const guessed = await deal(who, beauty, "春季檔期", "NEGOTIATION");
    await deal(who, beauty, "官網改版", "PROPOSAL");
    await closeOn(who, mine, "2027-03-31");
    await estimatedClose(who, beauty, guessed, "2027-01-15");
    const model = searchThen(callTool("search_deals", { stage: "negotiation" }), "議價中的有 2 個。", (seen) =>
      resultAt<DealList>(seen).deals.map((hit) => hit.code),
    );

    const result = await ask(model.app, who, "議價中的有哪些");

    const list = resultAt<DealList>(model.seen[1] as Seen);
    expect(list.total).toBe(2);
    expect(list.deals.map((hit) => [hit.name, hit.brand, hit.stage, hit.expectedClose, hit.closeSetBy])).toEqual([
      ["春季檔期", "山霧美業", "議價", "2027-01-15", "Missy 估的"],
      ["門市導入", "山嵐茶行", "議價", "2027-03-31", "你定的"],
    ]);
    expect(result.body.cards).toEqual([
      { kind: "CHAT_CARD_KIND_DEAL", id: guessed },
      { kind: "CHAT_CARD_KIND_DEAL", id: mine },
    ]);
    expect(result.body.total).toBe(2);
  });

  it("成交日範圍、只看某品牌、只看還沒結束的可以組合", async () => {
    const who = await account();
    const tea = await brand(who, "山嵐茶行");
    const near = await deal(who, tea, "快簽的", "PROPOSAL");
    const far = await deal(who, tea, "很遠的", "PROPOSAL");
    const won = await deal(who, tea, "簽好的", "WON");
    await closeOn(who, near, "2026-12-31");
    await closeOn(who, far, "2027-06-30");
    await closeOn(who, won, "2026-12-30");
    const model = searchThen(callTool("search_deals", { brandCode: "b1", status: "open", closeTo: "2026-12-31" }), "只有快簽的。");

    await ask(model.app, who, "這個月會簽的有哪些");

    expect(resultAt<DealList>(model.seen[1] as Seen).deals.map((hit) => hit.name)).toEqual(["快簽的"]);
  });

  it("參數寫錯：把錯誤告訴模型，第二輪改對就答得出來", async () => {
    const who = await account();
    const tea = await brand(who, "山嵐茶行");
    await deal(who, tea, "門市導入", "NEGOTIATION");
    const model = scriptedModel(
      () => [callTool("search_deals", { stage: "議價" })],
      () => [callTool("search_deals", { stage: "negotiation" })],
      () => [finish("議價中的是門市導入。", { replyKind: "fact" })],
    );

    const result = await ask(model.app, who, "議價中的有哪些");

    expect(result.body.reply).toBe("議價中的是門市導入。");
    expect(String((model.seen[1] as Seen).results[0])).toContain("negotiation");
    expect(resultAt<DealList>(model.seen[2] as Seen).total).toBe(1);
  });
});

describe("查聯絡人", () => {
  it("「山霧的窗口是誰」：拿出聯絡人卡，刪掉的不列、電話不送給模型", async () => {
    const who = await account();
    const tea = await brand(who, "山嵐茶行");
    const beauty = await brand(who, "山霧美業");
    const lin = await addContact(setup, who.token, who.workspace, { name: "林曉晴", title: "採購 0912-345-678", brandIds: [beauty], email: "lin@example.com" });
    const gone = await addContact(setup, who.token, who.workspace, { name: "已離職", brandIds: [beauty] });
    await addContact(setup, who.token, who.workspace, { name: "茶行的人", brandIds: [tea] });
    await call(setup, "POST", `/v1/contacts/${gone}/delete`, {
      token: who.token,
      json: { mutation: { workspace_id: who.workspace, client_mutation_id: `cm_dir_del_${next()}`, entity_id: gone, base_revision: "1" } },
    });
    const model = scriptedModel(
      (seen) => [callTool("search_contacts", { brandCode: seen.user.brands.find((entry) => entry.name === "山霧美業")?.code })],
      (seen) => [finish("山霧的窗口是林曉晴。", { cards: resultAt<ContactList>(seen).contacts.map((hit) => hit.code) })],
    );

    const result = await ask(model.app, who, "山霧的窗口是誰");

    const list = resultAt<ContactList>(model.seen[1] as Seen);
    expect(list.total).toBe(1);
    expect(list.contacts.map((hit) => [hit.name, hit.brands])).toEqual([["林曉晴", ["山霧美業"]]]);
    expect(model.requests.map((request) => request.body).join()).not.toContain("345");
    expect(result.body.cards).toEqual([{ kind: "CHAT_CARD_KIND_CONTACT", id: lin }]);
  });

  it("查不到這位：告訴模型是雲端沒有，不是沒有這個人", async () => {
    const who = await account();
    await brand(who, "山嵐茶行");
    const model = scriptedModel(
      () => [callTool("search_contacts", { keyword: "王大明" })],
      () => [finish("雲端沒有這位聯絡人。", { replyKind: "fact" })],
    );

    const result = await ask(model.app, who, "王大明是哪一家的");

    const list = resultAt<ContactList>(model.seen[1] as Seen);
    expect(list.total).toBe(0);
    expect(list.note).toContain("雲端沒有這位聯絡人");
    expect(result.body.reply).toBe("雲端沒有這位聯絡人。");
    expect(result.body.cards).toBeUndefined();
  });
});

describe("品牌沒有聯絡人", () => {
  it("沒指名哪一位：說雲端沒有這個品牌的聯絡人", async () => {
    const who = await account();
    await brand(who, "山嵐茶行");
    const model = searchThen(callTool("search_contacts", { brandCode: "b1" }), "雲端沒有山嵐茶行的聯絡人。");

    await ask(model.app, who, "山嵐的窗口是誰");

    const note = resultAt<ContactList>(model.seen[1] as Seen).note ?? "";
    expect(note).toContain("雲端沒有這個品牌的聯絡人");
    expect(note).not.toContain("這位");
  });

  it("連品牌都沒指名：不說成某個品牌沒有", async () => {
    const who = await account();
    const model = searchThen(callTool("search_contacts"), "雲端還沒有聯絡人。");

    await ask(model.app, who, "我有哪些聯絡人");

    const note = resultAt<ContactList>(model.seen[1] as Seen).note ?? "";
    expect(note).toContain("雲端沒有任何聯絡人");
    expect(note).not.toContain("這個品牌");
  });
});

describe("一句問好幾種", () => {
  it("同一輪查商機和聯絡人：卡片可以混著拿", async () => {
    const who = await account();
    const tea = await brand(who, "山嵐茶行");
    const dealId = await deal(who, tea, "門市導入", "NEGOTIATION");
    const contactId = await addContact(setup, who.token, who.workspace, { name: "林曉晴", brandIds: [tea] });
    const model = scriptedModel(
      () => [callTool("search_deals", { brandCode: "b1" }), callTool("search_contacts", { brandCode: "b1" })],
      (seen) => [
        finish("山嵐茶行議價中的是門市導入，窗口是林曉晴。", {
          cards: [resultAt<DealList>(seen, 2).deals[0]?.code ?? "", resultAt<ContactList>(seen, 1).contacts[0]?.code ?? ""],
        }),
      ],
    );

    const result = await ask(model.app, who, "山嵐的案子跟窗口");

    expect(result.body.cards).toEqual([
      { kind: "CHAT_CARD_KIND_DEAL", id: dealId },
      { kind: "CHAT_CARD_KIND_CONTACT", id: contactId },
    ]);
    expect(result.body.total).toBe(2);
  });

  it("查什麼就寫什麼在畫面上", async () => {
    const who = await account();
    await brand(who, "山嵐茶行");
    const model = scriptedModel(
      () => [callTool("search_brands"), callTool("search_deals"), callTool("search_contacts")],
      () => [finish("看一下卡片。")],
    );
    const response = await callRaw(model.app, "POST", "/v1/chat/turns", {
      token: who.token,
      headers: { accept: "text/event-stream" },
      json: { request_id: `req_dir_ask_${next()}`, messages: [{ role: "CHAT_ROLE_USER", text: "山嵐最近怎樣" }] },
    });
    const events = response.text.split("\n\n").flatMap((block) => (block.startsWith("data: ") ? [JSON.parse(block.slice(6)) as { progress?: string }] : []));

    expect(events.flatMap((event) => event.progress ?? [])).toEqual(["正在查品牌", "正在查商機", "正在查聯絡人"]);
  });

  it("兩個帳號各有資料，互相查不到", async () => {
    const mine = await account();
    const theirs = await account();
    const own = await brand(mine, "我的品牌");
    await deal(mine, own, "我的案子");
    const other = await brand(theirs, "對面帳號的品牌");
    await deal(theirs, other, "對面帳號的案子");
    await addContact(setup, theirs.token, theirs.workspace, { name: "對面帳號的窗口", brandIds: [other] });
    const model = scriptedModel(
      () => [callTool("search_brands"), callTool("search_deals"), callTool("search_contacts")],
      () => [finish("只有你的。")],
    );

    await ask(model.app, mine, "全部列出來");

    expect(model.requests.map((request) => request.body).join()).not.toContain("對面帳號");
  });
});

/** 第 4 輪查詢。 */
const everQuery: Turn = () => [callTool("search_brands")];

describe("查詢上限由程式擋", () => {
  it("第 4 輪還硬要查：不執行，直接要它收尾", async () => {
    const who = await account();
    await brand(who, "山嵐茶行");
    const model = scriptedModel(everQuery, everQuery, everQuery, everQuery, () => [finish("只查到山嵐茶行。", { replyKind: "fact" })]);

    const result = await ask(model.app, who, "一直查");

    expect(result.body.reply).toBe("只查到山嵐茶行。");
    const fourth = String((model.seen[4] as Seen).results[3]);
    expect(fourth).toContain("finish");
    expect(fourth).not.toContain("山嵐茶行");
  });
});
