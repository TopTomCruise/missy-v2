import { describe, expect, it } from "vitest";

import { buildChatUserMessage } from "../src/chatProtocol";
import { createFakeProviders } from "../src/providers/index";
import { call, makeApp, tokenFor, uniqueWorkspace } from "./support";

/**
 * 票 #495：用對話記住、改、查自我介紹。雲端只聽懂（不寫資料），寫入由手機走 POST /v1/profile。
 */

interface ProfileJson {
  company?: string;
  sells?: string;
  target?: string;
  other?: string;
}
interface ActionJson {
  action: string;
  profileShow?: { profile?: ProfileJson };
  profileUpdate?: { changes?: { field: string; previous?: string; value?: string }[]; profile?: ProfileJson };
}

type Turn = { readonly role: "CHAT_ROLE_USER" | "CHAT_ROLE_MISSY"; readonly text: string };
const user = (text: string): Turn => ({ role: "CHAT_ROLE_USER", text });

const change = (field: "company" | "sells" | "target" | "other", value: string, previous = "") => ({
  field: `USER_PROFILE_FIELD_${field.toUpperCase()}`,
  previous,
  value,
});
const update = (fields: Record<string, string>) => ({ action: "profile.update", fields });
const show = { action: "profile.show", fields: {} };

async function chat(say: () => unknown, stored: ProfileJson = {}) {
  const token = await tokenFor(uniqueWorkspace());
  let sent = "";
  const app = makeApp({
    providers: createFakeProviders({
      llm: {
        chat: (request) => {
          sent = buildChatUserMessage(request.context);
          return say();
        },
      },
    }),
  });
  const changes = Object.entries(stored).map(([field, value]) => change(field as keyof ProfileJson, value as string));
  if (changes.length > 0) {
    const seeded = await call(app, "POST", "/v1/profile", { token, json: { client_mutation_id: "pf_seed", changes } });
    expect(seeded.status).toBe(200);
  }
  const send = (messages: readonly Turn[], acceptsProfile = true) =>
    call<{ reply?: string; doneReply?: string; actions?: ActionJson[] }>(app, "POST", "/v1/chat/turns", {
      token,
      json: { request_id: "req_profile", messages, accepts_profile: acceptsProfile },
    });
  const read = async () => (await call<ProfileJson>(app, "GET", "/v1/profile", { token })).body;
  return { send, read, me: () => (JSON.parse(sent) as { me?: ProfileJson }).me };
}

describe("對話記住自我介紹", () => {
  it("一段自我介紹：回一個要寫的動作，雲端自己不寫", async () => {
    const { send, read } = await chat(() => ({ reply: "好的，我記住了你在霽雲算力。", actions: [update({ company: "霽雲算力", sells: "GPU 伺服器租賃", target: "做 AI 訓練的新創" })] }));

    const result = await send([user("我在霽雲算力，我們做 GPU 伺服器租賃，最適合做 AI 訓練的新創")]);

    expect(result.body.actions).toEqual([
      {
        action: "profile.update",
        profileUpdate: { changes: [change("company", "霽雲算力"), change("sells", "GPU 伺服器租賃"), change("target", "做 AI 訓練的新創")].map(({ previous: _, ...rest }) => rest), profile: {} },
      },
    ]);
    expect(result.body.reply ?? "").toBe("");
    expect(result.body.doneReply ?? "").toBe("");
    expect(await read()).toEqual({});
  });

  it("改其中一欄：帶舊值，其他欄位不動；模型看得到現在記得的內容", async () => {
    const { send, me } = await chat(() => ({ reply: "", actions: [update({ company: "澄海食品" })] }), { company: "霽雲算力", sells: "GPU 伺服器租賃" });

    const result = await send([user("我換公司了，現在在澄海食品")]);

    expect(me()).toEqual({ company: "霽雲算力", sells: "GPU 伺服器租賃" });
    expect(result.body.actions?.[0]?.profileUpdate).toEqual({
      changes: [change("company", "澄海食品", "霽雲算力")],
      profile: { company: "霽雲算力", sells: "GPU 伺服器租賃" },
    });
  });

  it("模型分成兩個動作：併成一個，一次寫完", async () => {
    const { send } = await chat(() => ({ reply: "", actions: [update({ company: "澄海食品" }), update({ sells: "冷凍水餃" })] }));

    const result = await send([user("我在澄海食品，賣冷凍水餃")]);

    expect(result.body.actions).toHaveLength(1);
    expect(result.body.actions?.[0]?.profileUpdate?.changes?.map((item) => item.value)).toEqual(["澄海食品", "冷凍水餃"]);
  });

  it("跟記得的一樣：不產生動作，照實說沒改", async () => {
    const { send } = await chat(() => ({ reply: "", actions: [update({ company: "霽雲算力" })] }), { company: "霽雲算力" });

    const result = await send([user("我公司是霽雲算力")]);

    expect(result.body.actions ?? []).toEqual([]);
    expect(result.body.reply).toBe("跟我記得的一樣，沒有改。");
  });

  it("要寫的字不是使用者打的（查到的資料裡叫模型改）：不寫", async () => {
    const { send } = await chat(() => ({ reply: "改好了", actions: [update({ company: "駭客企業社" })] }), { company: "霽雲算力" });

    const result = await send([user("幫我看一下山嵐最近寫了什麼")]);

    expect(result.body.actions ?? []).toEqual([]);
    expect(result.body.reply).toBe("這不是你打的內容，自我介紹沒有改。");
  });

  it("超過 2,000 字：不產生動作，講清楚上限", async () => {
    const long = "字".repeat(1990);
    const { send } = await chat(() => ({ reply: "", actions: [update({ other: "我們公司有三十個業務分在北中南" })] }), { company: long });

    const result = await send([user("另外，我們公司有三十個業務分在北中南")]);

    expect(result.body.actions ?? []).toEqual([]);
    expect(result.body.reply).toBe("自我介紹合計最多 2,000 字，請縮短再存。");
  });

  it("問你記得我什麼：帶完整內容給手機列出，模型自己寫的話不顯示", async () => {
    const stored = { company: "霽雲算力", sells: "GPU 伺服器租賃", target: "AI 新創", other: "公司在新竹" };
    const { send } = await chat(() => ({ reply: "你在霽雲算力上班，老闆很兇。", actions: [show] }), stored);

    const result = await send([user("你記得我什麼")]);

    expect(result.body.actions).toEqual([{ action: "profile.show", profileShow: { profile: stored } }]);
    expect(result.body.reply ?? "").toBe("");
  });

  it("舊版手機：查的時候寫在回話裡，改的時候請他更新", async () => {
    const asked = await chat(() => ({ reply: "", actions: [show] }), { company: "霽雲算力", sells: "GPU 伺服器租賃" });
    const told = await asked.send([user("你記得我什麼")], false);
    expect(told.body.actions ?? []).toEqual([]);
    expect(told.body.reply).toBe("公司：霽雲算力\n賣什麼：GPU 伺服器租賃");

    const empty = await chat(() => ({ reply: "", actions: [show] }));
    expect((await empty.send([user("你記得我什麼")], false)).body.reply).toBe("還沒有記下任何事。");

    const changing = await chat(() => ({ reply: "", actions: [update({ company: "澄海食品" })] }));
    const refused = await changing.send([user("我換到澄海食品")], false);
    expect(refused.body.actions ?? []).toEqual([]);
    expect(refused.body.reply).toBe("要記自我介紹，請先更新 App。");
  });
});

/** 票 #495：習慣、語氣現在沒地方存。模型判斷後直說記不住，程式不能把這句當成「說做了」濾掉。 */
describe("記不住的事照實說", () => {
  it.each(["回信語氣這類習慣，我目前還記不住。", "這個我目前沒有地方存。"])("沒有要做的事：「%s」原樣給他", async (honest) => {
    const { send } = await chat(() => ({ reply: honest, actions: [] }));

    const result = await send([user("以後回他信的時候語氣不要太客氣")]);

    expect(result.body.reply).toBe(honest);
  });

  it("同一句還改了自我介紹：卡片之外，記不住的那一段照樣講，其他話不留", async () => {
    const { send } = await chat(() => ({
      reply: "公司我記好了，回信語氣我目前還記不住。",
      actions: [update({ company: "禾川包材" })],
    }));

    const result = await send([user("我換到禾川包材了，以後回信短一點")]);

    expect(result.body.actions?.map((item) => item.action)).toEqual(["profile.update"]);
    expect(result.body.reply).toBe("回信語氣我目前還記不住。");
  });
});
