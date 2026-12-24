import { env, runInDurableObject } from "cloudflare:test";
import { expect, it } from "vitest";

import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import vectors from "../../contract/vectors/brand-stage.json";
import { queryBrands } from "../src/chatDirectory";
import { call, createDeal, makeApp, tokenFor, uniqueWorkspace } from "./support";

it("同一組案例：品牌階段跟手機品牌清單一樣", async () => {
  const workspace = uniqueWorkspace("ws_stage");
  const token = await tokenFor(workspace);
  const app = makeApp();
  const brands: { brandId: string; displayName: string }[] = [];
  const stub = env.WORKSPACE.get(env.WORKSPACE.idFromName(workspace));
  for (const [index, item] of vectors.cases.entries()) {
    const made = await call<{ brandId: string }>(app, "POST", "/v1/brands", { token, json: { request_id: `req_stage_${index}`, display_name: item.brand } });
    brands.push({ brandId: made.body.brandId, displayName: item.brand });
    for (const [at, stage] of item.deals.entries()) {
      const deal = await createDeal(app, token, workspace, `cm_stage_${index}_${at}`, `案${index}${at}`, made.body.brandId);
      await runInDurableObject(stub, (_instance, state) => {
        state.storage.sql.exec("UPDATE deal SET stage = ? WHERE deal_id = ?", DealStage[stage as keyof typeof DealStage], deal.dealId);
      });
    }
  }
  const hits = await runInDurableObject(stub, (_instance, state) => queryBrands(state.storage.sql, brands, { order: "oldest" }, Date.now()));
  expect(Object.fromEntries(hits.map((hit) => [hit.name, DealStage[hit.stage]]))).toEqual(
    Object.fromEntries(vectors.cases.map((item) => [item.brand, item.expected])),
  );
});
