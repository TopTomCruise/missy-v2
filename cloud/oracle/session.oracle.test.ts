import fc from "fast-check";

import { differs, oracleProperty, pass, type Observation } from "@tanstack/oracles";

import { signSessionToken, verifySessionToken } from "../src/auth";
import { DeviceId, WorkspaceId } from "../src/ids";

/**
 * `cloud/src/auth.ts` 的 token 世代 oracle。
 *
 * 這裡重新寫一份「世代欄位怎麼解讀」的語意，刻意不 import 任何實作細節：
 * 契約（`contract/vectors/session-logout-all.json`）說舊版沒有世代欄位的登入視為 0，
 * 所以升級不會把所有登入一起登出；說不是非負整數就一律 401。
 * 一旦有人改成「缺欄位就拒絕」或「`"1"`／`1.5` 也收」，模型就跟實作對不上。
 */

const SECRET = "oracle-secret-not-used-anywhere-else-0123456789";
const WORKSPACE = WorkspaceId.parse("ws_oracle_session");
const DEVICE = DeviceId.parse("device_oracle_phone");
if (!WORKSPACE || !DEVICE) throw new Error("oracle 用了不合法的 id 字面值");

type Outcome = { readonly status: "rejected" } | { readonly status: "accepted"; readonly generation: number };

interface Plan {
  /** 簽發時、也是帳號當下的登入世代。 */
  readonly generation: number;
  /** 簽發到驗簽之間隔（可為負：手機時鐘比伺服器慢）。 */
  readonly elapsedSeconds: number;
  readonly ttlSeconds: number;
  /** 舊版 token：payload 裡沒有世代欄位。 */
  readonly legacy: boolean;
  /** 壞掉的世代值；`legacy` 為 false 時才派上用場。 */
  readonly hostileGeneration: unknown;
}

const HOSTILE_GENERATIONS = [-1, 1.5, 0.5, "0", "1", null, true, [], {}, 2 ** 53] as const;

const plan: fc.Arbitrary<Plan> = fc.record({
  generation: fc.nat(1_000_000),
  elapsedSeconds: fc.integer({ min: -3_600, max: 3_000_000 }),
  ttlSeconds: fc.integer({ min: 1, max: 2_592_000 }),
  legacy: fc.boolean(),
  hostileGeneration: fc.constantFrom(...HOSTILE_GENERATIONS),
});

const LAW_STATEMENT =
  "For every 簽發時間、有效期與時鐘偏移，簽出的 token 驗簽後回報的世代恰好是簽發時給的整數；舊版沒有世代欄位的 token 一律讀成 0；世代不是非負安全整數（含字串、小數、負數、null、陣列）一律 401。";
const LAW_AUTHORITY =
  "contract/vectors/session-logout-all.json 的 generation 段（absent_means=0）與 cloud/src/auth.ts 對 token 世代的註解；核可者為 Tom（#50 登出所有裝置）。";
const LAW_LIMITS =
  "只檢查 token 自己的編碼與驗簽，不檢查 WorkspaceDO 的世代比對、撤銷流程或簽章密鑰輪替；跨帳號隔離由 HTTP 測試守。";

function refused(): Outcome {
  return { status: "rejected" };
}

/** 參考模型：只看契約寫的規則，不看實作。 */
function reference(plan_: Plan): { readonly signed: Outcome; readonly presented: Outcome } {
  const expiresAt = plan_.elapsedSeconds; // exp = issuedAt + ttl；驗簽時間是 issuedAt + elapsed
  if (expiresAt >= plan_.ttlSeconds) {
    // 驗簽時間已到或超過到期時間：兩種 token 都拒絕。
    return { signed: refused(), presented: refused() };
  }
  const signed: Outcome = { status: "accepted", generation: plan_.generation };
  if (plan_.legacy) return { signed, presented: { status: "accepted", generation: 0 } };
  const hostile = plan_.hostileGeneration;
  const valid = typeof hostile === "number" && Number.isSafeInteger(hostile) && hostile >= 0;
  return { signed, presented: valid ? { status: "accepted", generation: hostile } : refused() };
}

function observed(trace: ReadonlyArray<Observation>, checkpoint: string): unknown {
  const hit = trace.find((entry) => entry.checkpoint === checkpoint);
  if (!hit) throw new Error(`缺少 ${checkpoint} 這一筆觀察`);
  return hit.value;
}

function base64Url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");
}

/** 自己簽一支（同一組 HMAC）：模擬別的版本簽出的 payload 形狀。 */
async function handSigned(claims: Record<string, unknown>): Promise<string> {
  const encoder = new TextEncoder();
  const body = base64Url(encoder.encode(JSON.stringify(claims)));
  const key = await crypto.subtle.importKey("raw", encoder.encode(SECRET), { name: "HMAC", hash: "SHA-256" }, false, [
    "sign",
  ]);
  const signature = new Uint8Array(await crypto.subtle.sign("HMAC", key, encoder.encode(`m1.${body}`)));
  return `m1.${body}.${base64Url(signature)}`;
}

async function outcomeOf(token: string, nowSeconds: number): Promise<Outcome> {
  try {
    const verified = await verifySessionToken(SECRET, token, nowSeconds);
    return { status: "accepted", generation: verified.generation };
  } catch {
    return refused();
  }
}

oracleProperty<Plan, ReturnType<typeof reference>>({
  id: "auth.session-generation-encoding",
  law: {
    statement: LAW_STATEMENT,
    authority: LAW_AUTHORITY,
    limits: LAW_LIMITS,
  },
  histories: {
    arbitrary: plan,
    runs: 60,
    fixedSeeds: [1],
  },
  model: reference,
  async driver(plan_, observe) {
    const nowSeconds = 1_800_000_000;
    const issuedAt = nowSeconds - plan_.elapsedSeconds;

    const signed = await signSessionToken(
      SECRET,
      { workspaceId: WORKSPACE, deviceId: DEVICE, generation: plan_.generation, ttlSeconds: plan_.ttlSeconds },
      issuedAt,
    );
    observe("signed", await outcomeOf(signed, nowSeconds));

    const claims: Record<string, unknown> = {
      wid: WORKSPACE,
      did: DEVICE,
      exp: issuedAt + plan_.ttlSeconds,
      ...(plan_.legacy ? {} : { gen: plan_.hostileGeneration }),
    };
    observe("presented", await outcomeOf(await handSigned(claims), nowSeconds));
  },
  check(_plan, trace, expected) {
    return (
      differs("signed", LAW_STATEMENT, observed(trace, "signed"), expected.signed, "簽出的世代沒有原樣驗回來") ??
      differs("presented", LAW_STATEMENT, observed(trace, "presented"), expected.presented, "舊版／壞掉的世代解讀與契約不符") ??
      pass
    );
  },
});
