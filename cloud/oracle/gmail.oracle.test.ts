import fc from "fast-check";

import { differs, oracleProperty, pass, type Observation } from "@tanstack/oracles";

import { openGmailSecret, sealGmailSecret } from "../src/gmail";
import { WorkspaceId } from "../src/ids";

/**
 * `cloud/src/gmail.ts` 憑證保險箱的 oracle。
 *
 * 參考模型只用註解描述的語意：密文綁定金鑰、workspace 與用途（refresh／access 不可互換），
 * 換一個維度就必須解不開，改動密文任何一個字元也一樣。這裡不 import 實作的加解密細節。
 */

const SECRET = "oracle-gmail-encryption-key-0123456789abcdef";
const OTHER_SECRET = "oracle-other-encryption-key-0123456789abcdef";

const WORKSPACE_ARB = fc
  .stringMatching(/^[0-9a-f]{8,24}$/)
  .map((hex) => `ws_g${hex}`)
  .filter((value) => WorkspaceId.parse(value) !== null);
const TOKEN_ARB = fc.stringMatching(/^[A-Za-z0-9._~+/=-]{8,120}$/);

interface SealPlan {
  readonly token: string;
  readonly workspaceId: string;
  readonly otherWorkspaceId: string;
}

const sealPlan: fc.Arbitrary<SealPlan> = fc.record({
  token: TOKEN_ARB,
  workspaceId: WORKSPACE_ARB,
  otherWorkspaceId: WORKSPACE_ARB,
});

interface SealExpectation {
  readonly roundTrip: string;
  readonly crossWorkspace: null;
  readonly crossPurpose: null;
  readonly otherSecret: null;
  readonly tampered: null;
  readonly plaintextInCiphertext: false;
}

function observed(trace: ReadonlyArray<Observation>, checkpoint: string): unknown {
  const hit = trace.find((entry) => entry.checkpoint === checkpoint);
  if (!hit) throw new Error(`缺少 ${checkpoint} 這一筆觀察`);
  return hit.value;
}

/**
 * 改中間一個字元，模擬密文被動過。刻意不動最後幾個字元：base64 每 4 個字元一組，
 * 最後一組的尾字元帶著填充位，換掉它可能解出同樣的位元組（那不是密文被改）。
 */
function tamper(sealed: string): string {
  const index = Math.floor(sealed.length / 2);
  const original = sealed[index] ?? "A";
  return `${sealed.slice(0, index)}${original === "A" ? "B" : "A"}${sealed.slice(index + 1)}`;
}

const LAW_STATEMENT =
  "For every 權杖與 workspace，seal 後的密文只有「同一把金鑰、同一個 workspace、同一個用途」解得回原值；換 workspace、換用途、換金鑰或改動密文任何一個字元都回 null，而且密文不包含明文。";
const LAW_AUTHORITY =
  "cloud/AGENTS.md §1（第三方憑證須以租戶隔離加密存放，僅在授權閘門內解密）與 cloud/src/gmail.ts 對 GMAIL_TOKEN_ENCRYPTION_KEY、AAD 綁定的註解。";
const LAW_LIMITS =
  "只檢查加解密與綁定語意，以及密文不含明文；不檢查金鑰長度下限、HKDF 參數或密碼學強度（IV 不重用另立 gmail.nonce-fresh）。";

oracleProperty<SealPlan, SealExpectation>({
  id: "gmail.credential-sealed-to-workspace",
  law: { statement: LAW_STATEMENT, authority: LAW_AUTHORITY, limits: LAW_LIMITS },
  histories: { arbitrary: sealPlan, runs: 30, fixedSeeds: [1] },
  model(plan) {
    return {
      roundTrip: plan.token,
      crossWorkspace: null,
      crossPurpose: null,
      otherSecret: null,
      tampered: null,
      plaintextInCiphertext: false,
    };
  },
  async driver(plan, observe) {
    const workspaceId = WorkspaceId.trust(plan.workspaceId);
    const otherWorkspaceId = WorkspaceId.trust(`${plan.otherWorkspaceId}${plan.workspaceId}`);
    const sealed = await sealGmailSecret({ secret: SECRET, workspaceId, purpose: "refresh", plaintext: plan.token });
    observe(
      "roundTrip",
      await openGmailSecret({ secret: SECRET, workspaceId, purpose: "refresh", sealed }),
    );
    observe(
      "crossWorkspace",
      await openGmailSecret({ secret: SECRET, workspaceId: otherWorkspaceId, purpose: "refresh", sealed }),
    );
    observe(
      "crossPurpose",
      await openGmailSecret({ secret: SECRET, workspaceId, purpose: "access", sealed }),
    );
    observe(
      "otherSecret",
      await openGmailSecret({ secret: OTHER_SECRET, workspaceId, purpose: "refresh", sealed }),
    );
    observe(
      "tampered",
      await openGmailSecret({ secret: SECRET, workspaceId, purpose: "refresh", sealed: tamper(sealed) }),
    );
    observe("plaintextInCiphertext", plan.token.length >= 8 && sealed.includes(plan.token));
  },
  check(_plan, trace, expected) {
    return (
      differs("roundTrip", LAW_STATEMENT, observed(trace, "roundTrip"), expected.roundTrip, "同一把金鑰解不回原值") ??
      differs("crossWorkspace", LAW_STATEMENT, observed(trace, "crossWorkspace"), expected.crossWorkspace, "別的 workspace 解得開") ??
      differs("crossPurpose", LAW_STATEMENT, observed(trace, "crossPurpose"), expected.crossPurpose, "refresh 密文可以當 access 用") ??
      differs("otherSecret", LAW_STATEMENT, observed(trace, "otherSecret"), expected.otherSecret, "換一把金鑰還解得開") ??
      differs("tampered", LAW_STATEMENT, observed(trace, "tampered"), expected.tampered, "改過密文還解得開") ??
      differs(
        "plaintextInCiphertext",
        LAW_STATEMENT,
        observed(trace, "plaintextInCiphertext"),
        expected.plaintextInCiphertext,
        "密文裡看得到明文",
      ) ??
      pass
    );
  },
});

// ---------------------------------------------------------------- IV 每次不同

interface NoncePlan {
  readonly token: string;
  readonly workspaceId: string;
}

interface NonceExpectation {
  readonly distinct: true;
  readonly first: string;
  readonly second: string;
}

const NONCE_STATEMENT =
  "同一把金鑰、同一個 workspace、同一個用途下，同一段權杖加密兩次的密文必須不同（每次用新的 IV），而且兩份密文都解得回原值。";
const NONCE_AUTHORITY =
  "cloud/AGENTS.md §1（第三方憑證須以租戶隔離加密存放）；AES-GCM 重用 IV 會直接破壞機密性與完整性。";
const NONCE_LIMITS =
  "只檢查 IV 不重用；不檢查 IV 是否真的來自 CSPRNG、也不檢查金鑰長度下限（那兩項在 cloud/test/gmail.test.ts 的 500 測試）。";

oracleProperty<NoncePlan, NonceExpectation>({
  id: "gmail.nonce-fresh",
  law: { statement: NONCE_STATEMENT, authority: NONCE_AUTHORITY, limits: NONCE_LIMITS },
  histories: { arbitrary: fc.record({ token: TOKEN_ARB, workspaceId: WORKSPACE_ARB }), runs: 20, fixedSeeds: [1] },
  model(plan) {
    return { distinct: true, first: plan.token, second: plan.token };
  },
  async driver(plan, observe) {
    const workspaceId = WorkspaceId.trust(plan.workspaceId);
    const first = await sealGmailSecret({ secret: SECRET, workspaceId, purpose: "refresh", plaintext: plan.token });
    const second = await sealGmailSecret({ secret: SECRET, workspaceId, purpose: "refresh", plaintext: plan.token });
    observe("distinct", first !== second);
    observe("first", await openGmailSecret({ secret: SECRET, workspaceId, purpose: "refresh", sealed: first }));
    observe("second", await openGmailSecret({ secret: SECRET, workspaceId, purpose: "refresh", sealed: second }));
  },
  check(_plan, trace, expected) {
    return (
      differs("distinct", NONCE_STATEMENT, observed(trace, "distinct"), expected.distinct, "同一明文兩次加密得到同一份密文（IV 重用）") ??
      differs("first", NONCE_STATEMENT, observed(trace, "first"), expected.first, "第一份密文解不回原值") ??
      differs("second", NONCE_STATEMENT, observed(trace, "second"), expected.second, "第二份密文解不回原值") ??
      pass
    );
  },
});
