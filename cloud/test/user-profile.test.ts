import { describe, expect, it } from "vitest";

import { call, makeApp, tokenFor, uniqueWorkspace, type TestApp } from "./support";

/** 票 #495：自我介紹的改資料端點。所有寫入（對話、面板、錄音、復原）都走這一條。 */

interface ProfileJson {
  company?: string;
  sells?: string;
  target?: string;
  other?: string;
}

interface Change {
  readonly field: "USER_PROFILE_FIELD_COMPANY" | "USER_PROFILE_FIELD_SELLS" | "USER_PROFILE_FIELD_TARGET" | "USER_PROFILE_FIELD_OTHER";
  readonly previous?: string;
  readonly value: string;
}

const company = (value: string, previous = ""): Change => ({ field: "USER_PROFILE_FIELD_COMPANY", previous, value });
const sells = (value: string, previous = ""): Change => ({ field: "USER_PROFILE_FIELD_SELLS", previous, value });
const other = (value: string, previous = ""): Change => ({ field: "USER_PROFILE_FIELD_OTHER", previous, value });

let sequence = 0;
async function account() {
  const app = makeApp();
  const token = await tokenFor(uniqueWorkspace());
  return { app, token };
}

const read = (app: TestApp, token: string) => call<ProfileJson>(app, "GET", "/v1/profile", { token });

const update = (app: TestApp, token: string, changes: readonly Change[], id = `pf_${++sequence}`) =>
  call<{ profile?: ProfileJson; error?: { code: string; message: string } }>(app, "POST", "/v1/profile", {
    token,
    json: { client_mutation_id: id, changes },
  });

describe("自我介紹的讀寫", () => {
  it("沒寫過是空的；寫入後讀得到，只改有給的欄位", async () => {
    const { app, token } = await account();
    expect((await read(app, token)).body).toEqual({});

    const first = await update(app, token, [company("霽雲算力"), sells("租 GPU 伺服器")]);
    expect(first.status).toBe(200);
    expect(first.body.profile).toEqual({ company: "霽雲算力", sells: "租 GPU 伺服器" });

    await update(app, token, [sells("租 GPU 伺服器和代管", "租 GPU 伺服器")]);
    expect((await read(app, token)).body).toEqual({ company: "霽雲算力", sells: "租 GPU 伺服器和代管" });
  });

  it("同一個 client_mutation_id 重送回同一份結果，不會再寫一次", async () => {
    const { app, token } = await account();
    const first = await update(app, token, [company("霽雲算力")], "pf_same");
    await update(app, token, [company("霽雲科技", "霽雲算力")]);
    const again = await update(app, token, [company("霽雲算力")], "pf_same");
    expect(again.body).toEqual(first.body);
    expect((await read(app, token)).body).toEqual({ company: "霽雲科技" });
  });

  it("任何一欄在別處改過就整批不寫（復原不會蓋掉後來的改動）", async () => {
    const { app, token } = await account();
    await update(app, token, [company("霽雲算力"), sells("伺服器")]);
    await update(app, token, [company("霽雲科技", "霽雲算力")]);
    const stale = await update(app, token, [sells("代管", "伺服器"), company("", "霽雲算力")]);
    expect(stale.status).toBe(409);
    expect((await read(app, token)).body).toEqual({ company: "霽雲科技", sells: "伺服器" });
  });

  it("空字串清掉那一欄", async () => {
    const { app, token } = await account();
    await update(app, token, [company("霽雲算力"), other("十個人的公司")]);
    await update(app, token, [other("", "十個人的公司")]);
    expect((await read(app, token)).body).toEqual({ company: "霽雲算力" });
  });

  it("四欄合計 2,000 字可以存，2,001 字整批拒絕並講清楚", async () => {
    const { app, token } = await account();
    const full = await update(app, token, [company("字".repeat(1999)), sells("字")]);
    expect(full.status).toBe(200);
    const over = await update(app, token, [other("多")]);
    expect(over.status).toBe(400);
    expect(over.body.error?.message).toBe("自我介紹合計最多 2,000 字，請縮短再存。");
    expect((await read(app, token)).body.other).toBeUndefined();
  });

  it("別的帳號讀不到也改不到", async () => {
    const mine = await account();
    const theirs = { app: mine.app, token: await tokenFor(uniqueWorkspace()) };
    await update(mine.app, mine.token, [company("霽雲算力")]);
    expect((await read(theirs.app, theirs.token)).body).toEqual({});
    await update(theirs.app, theirs.token, [company("澄海食品")]);
    expect((await read(mine.app, mine.token)).body).toEqual({ company: "霽雲算力" });
  });

  it("沒登入不給讀寫", async () => {
    const { app } = await account();
    expect((await call(app, "GET", "/v1/profile")).status).toBe(401);
    expect((await call(app, "POST", "/v1/profile", { json: { client_mutation_id: "pf_anon", changes: [company("x")] } })).status).toBe(401);
  });
});
