import { createHash } from "node:crypto";

import fc from "fast-check";

import { differs, oracleProperty, pass, type Observation } from "@tanstack/oracles";

import {
  BrandFactId,
  BrandId,
  ClientMutationId,
  DeviceId,
  DraftId,
  EvidenceId,
  LetterId,
  PendingId,
  RecordingId,
  SuggestionId,
  TodoId,
  TraceId,
  TranscriptId,
  WorkspaceId,
  brandIdFor,
  draftIdFor,
  letterIdFor,
  pendingIdFor,
  type IdKind,
} from "../src/ids";

/**
 * `cloud/src/ids.ts` 的 oracle。
 *
 * 這裡重新寫一份 id 語意（正則、上限、派生前綴），刻意不 import 任何實作細節：
 * 契約要求同一場錄音重放得到同一組 id（`contract/AGENTS.md` §2 的冪等與可續拉），
 * 一旦有人改掉前綴、長度或字元集，模型就會和實作對不上。
 */

const MAX_ID_PART = 160;
const SAFE_PART = /^[A-Za-z0-9_-]+$/;
const SAFE_PART_ARB = fc.stringMatching(/^[A-Za-z0-9_-]{1,80}$/);
const SOFT_SAFE_PART_ARB = fc.stringMatching(/^[A-Za-z0-9_-]{1,20}$/);

const KINDS = {
  workspace: WorkspaceId,
  device: DeviceId,
  trace: TraceId,
  recording: RecordingId,
  draft: DraftId,
  letter: LetterId,
  pending: PendingId,
  todo: TodoId,
  suggestion: SuggestionId,
  brand: BrandId,
  brandFact: BrandFactId,
  evidence: EvidenceId,
  clientMutation: ClientMutationId,
  transcript: TranscriptId,
} as const;

type KindName = keyof typeof KINDS;

const KIND_NAMES = [
  "workspace",
  "device",
  "trace",
  "recording",
  "draft",
  "letter",
  "pending",
  "todo",
  "suggestion",
  "brand",
  "brandFact",
  "evidence",
  "clientMutation",
  "transcript",
] as const satisfies readonly KindName[];

const KIND_ARB = fc.constantFrom(...KIND_NAMES);

function observed(trace: ReadonlyArray<Observation>, checkpoint: string): unknown {
  const hit = trace.find((entry) => entry.checkpoint === checkpoint);
  if (!hit) throw new Error(`缺少 ${checkpoint} 這一筆觀察`);
  return hit.value;
}

/** 參考模型：只依註解描述的語意重寫一次邊界。 */
function referenceParse(prefix: string, raw: unknown): string | null {
  if (typeof raw !== "string") return null;
  if (!raw.startsWith(`${prefix}_`)) return null;
  const part = raw.slice(prefix.length + 1);
  return part.length >= 1 && part.length <= MAX_ID_PART && SAFE_PART.test(part) ? raw : null;
}

type TrustOutcome =
  | { readonly status: "skipped" }
  | { readonly status: "threw" }
  | { readonly status: "returned"; readonly value: string };

function referenceTrust(kind: IdKind<string>, raw: unknown): TrustOutcome {
  if (typeof raw !== "string") return { status: "skipped" };
  const parsed = referenceParse(kind.prefix, raw);
  return parsed === null ? { status: "threw" } : { status: "returned", value: parsed };
}

function productionTrust(kind: IdKind<string>, raw: unknown): TrustOutcome {
  if (typeof raw !== "string") return { status: "skipped" };
  try {
    return { status: "returned", value: kind.trust(raw) };
  } catch {
    return { status: "threw" };
  }
}

interface ParseHistory {
  readonly kind: KindName;
  readonly raw: unknown;
}

const messyRaw = fc.oneof(fc.string(), fc.integer(), fc.boolean(), fc.constant(null), fc.constant(undefined));

const parseHistory: fc.Arbitrary<ParseHistory> = fc.oneof(
  fc.record({ kind: KIND_ARB, raw: messyRaw }),
  fc.tuple(KIND_ARB, SAFE_PART_ARB).map(([kind, part]) => ({ kind, raw: `${KINDS[kind].prefix}_${part}` })),
  fc.tuple(KIND_ARB, SAFE_PART_ARB).map(([kind, part]) => ({ kind, raw: `${KINDS[kind].prefix}_${part} ` })),
  fc
    .tuple(KIND_ARB, fc.constantFrom(":", ".", "/", " ", "é", "\n", "\t"))
    .map(([kind, bad]) => ({ kind, raw: `${KINDS[kind].prefix}_${bad}` })),
  fc
    .tuple(KIND_ARB, SAFE_PART_ARB, fc.constantFrom(":", ".", "/", " ", "é", "\n", "\t"))
    .map(([kind, part, bad]) => ({ kind, raw: `${KINDS[kind].prefix}_${part}${bad}` })),
  fc
    .tuple(KIND_ARB, fc.integer({ min: 161, max: 220 }))
    .map(([kind, length]) => ({ kind, raw: `${KINDS[kind].prefix}_${"a".repeat(length)}` })),
);

const PARSE_LAW_STATEMENT =
  "For every prefix and raw value, parse 接受的字串恰好是 `<prefix>_` 加上 1–160 個 [A-Za-z0-9_-]，且 trust 對同一集合接受並原樣回傳；非字串一律回 null。";
const PARSE_LAW_AUTHORITY =
  "cloud/src/ids.ts 對 BrandedId 的註解（外部輸入只能經 parse、自寫值才能 trust）與 contract/AGENTS.md §2 的 clientMutationId 契約。";
const PARSE_LAW_LIMITS =
  "只檢查格式邊界與 parse／trust 的一致性；不檢查 mintId 的隨機性、碰撞機率或各 id 的語意歸屬。";

oracleProperty<ParseHistory, { readonly parsed: string | null; readonly trust: TrustOutcome }>({
  id: "ids.parse-boundary",
  law: {
    statement: PARSE_LAW_STATEMENT,
    authority: PARSE_LAW_AUTHORITY,
    limits: PARSE_LAW_LIMITS,
  },
  histories: {
    arbitrary: parseHistory,
    runs: 60,
    fixedSeeds: [1],
  },
  model(plan) {
    const kind = KINDS[plan.kind];
    return { parsed: referenceParse(kind.prefix, plan.raw), trust: referenceTrust(kind, plan.raw) };
  },
  driver(plan, observe) {
    const kind = KINDS[plan.kind];
    observe("parse", kind.parse(plan.raw));
    observe("trust", productionTrust(kind, plan.raw));
  },
  check(_plan, trace, expected) {
    return (
      differs("parse", PARSE_LAW_STATEMENT, observed(trace, "parse"), expected.parsed, "parse 與 id 文法不一致") ??
      differs("trust", PARSE_LAW_STATEMENT, observed(trace, "trust"), expected.trust, "trust 與 parse 接受的集合不一致") ??
      pass
    );
  },
});

interface DeriveHistory {
  readonly suffix: string;
  readonly otherSuffix: string;
  readonly questionKey: string;
  readonly channel: "email" | "line";
}

const deriveHistory: fc.Arbitrary<DeriveHistory> = fc.record({
  suffix: SAFE_PART_ARB,
  otherSuffix: SAFE_PART_ARB,
  questionKey: SOFT_SAFE_PART_ARB,
  channel: fc.constantFrom("email" as const, "line" as const),
});

const DERIVE_LAW_STATEMENT =
  "For every 錄音 id，draft／pending／letter／brand id 恰好是 `<kind>_<recording 後綴>[_<channel｜key 的 SHA-256 前 16 碼>]`（pending 的尾段不含 key 本身），重算逐位元相同，能被自己的 parse 讀回，且不同錄音不會得到同一個 draft 或 brand id。";
const DERIVE_LAW_AUTHORITY =
  "cloud/src/ids.ts `draftIdFor`／`pendingIdFor`／`letterIdFor`／`brandIdFor` 的穩定派生註解（重放同一場錄音不得生出第二份草稿；未指定品牌時每場錄音各自一個鍵）與 contract/AGENTS.md §2 Resumable Pull。";
const DERIVE_LAW_LIMITS =
  "只檢查派生字串、可比對的前綴與單射性；不檢查資料庫唯一鍵、跨租戶授權，也不涵蓋 evidence id 的 facet 組合。";

oracleProperty<DeriveHistory, { readonly ids: Record<string, string>; readonly distinct: boolean }>({
  id: "ids.derived-stability",
  law: {
    statement: DERIVE_LAW_STATEMENT,
    authority: DERIVE_LAW_AUTHORITY,
    limits: DERIVE_LAW_LIMITS,
  },
  histories: {
    arbitrary: deriveHistory,
    runs: 60,
    fixedSeeds: [1],
  },
  model(plan) {
    return {
      ids: {
        draftId: `draft_${plan.suffix}`,
        pendingId: `pending_${plan.suffix}_${createHash("sha256").update(plan.questionKey, "utf8").digest("hex").slice(0, 16)}`,
        letterId: `letter_${plan.suffix}_${plan.channel}`,
        brandId: `brand_${plan.suffix}`,
      },
      distinct: plan.suffix !== plan.otherSuffix,
    };
  },
  async driver(plan, observe) {
    const recordingId = RecordingId.trust(`rec_${plan.suffix}`);
    const otherRecordingId = RecordingId.trust(`rec_${plan.otherSuffix}`);
    const draftId = draftIdFor(recordingId);
    const pendingId = await pendingIdFor(draftId, plan.questionKey);
    const letterId = letterIdFor(draftId, plan.channel);
    const brandId = brandIdFor(recordingId);
    observe("ids", { draftId, pendingId, letterId, brandId });
    observe("reparsed", {
      draftId: DraftId.parse(draftId),
      pendingId: PendingId.parse(pendingId),
      letterId: LetterId.parse(letterId),
      brandId: BrandId.parse(brandId),
    });
    observe("distinct", draftIdFor(otherRecordingId) !== draftId && brandIdFor(otherRecordingId) !== brandId);
  },
  check(_plan, trace, expected) {
    return (
      differs("ids", DERIVE_LAW_STATEMENT, observed(trace, "ids"), expected.ids, "派生 id 與契約前綴不一致") ??
      differs(
        "reparsed",
        DERIVE_LAW_STATEMENT,
        observed(trace, "reparsed"),
        expected.ids,
        "派生 id 沒有通過自己的 parse",
      ) ??
      differs("distinct", DERIVE_LAW_STATEMENT, observed(trace, "distinct"), expected.distinct, "不同錄音得到同一個 draft id") ??
      pass
    );
  },
});
