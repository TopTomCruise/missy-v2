import fc from "fast-check";

import { differs, oracleProperty, pass, type Observation } from "@tanstack/oracles";

import {
  areEntityNamesSimilar,
  isGenericEntityName,
  normalizeEntityCompareName,
  planAutoEntityCreation,
  projectEntityAuto,
  type AutoEntityPlan,
  type BrandAutoFact,
  type DealAutoFact,
  type EntityAutoProjection,
  type ExistingBrandInfo,
  type ExistingDealInfo,
  type ModelEntityProposal,
} from "../src/entityAutoFacts";
import { planCreateTodos, type PlanTodoInput, type PlannedTodo } from "../src/draftAutoActions";

function observed(trace: ReadonlyArray<Observation>, checkpoint: string): unknown {
  const hit = trace.find((entry) => entry.checkpoint === checkpoint);
  if (!hit) throw new Error(`缺少 ${checkpoint} 這一筆觀察`);
  return hit.value;
}

// ---------------------------------------------------------------- 建立決策：獨立參考模型

const brandArb = fc.record({
  brandId: fc.constantFrom("brand_a", "brand_b", "brand_c"),
  displayName: fc.constantFrom("山嵐茶業", "星河咖啡", "Lumi Skincare", "青禾選品", "晨光文創"),
});

const dealArb = fc.record({
  dealId: fc.constantFrom("deal_1", "deal_2", "deal_3"),
  brandId: fc.constantFrom("brand_a", "brand_b", "brand_c"),
  shortName: fc.constantFrom("五店擴點", "官網改版", "春季聯名"),
});

const nameArb = fc.constantFrom(
  "",
  "客戶",
  "新客戶",
  "未命名",
  "未命名品牌",
  "未命名商機",
  "新專案",
  "客戶A",
  "山嵐茶業",
  "山嵐茶業股份有限公司",
  "山嵐",
  "Lumi",
  "Lumi Skincare Inc.",
  "海風烘焙",
  "南極冷凍",
  "冬季禮盒",
  "雙北加盟",
  "12345",
  "   ",
);

const creationInputArb = fc.record({
  isBusiness: fc.boolean(),
  requestedBrandId: fc.option(fc.constantFrom("brand_a", "brand_b", "brand_other"), { nil: null }),
  requestedDealId: fc.option(fc.constantFrom("deal_1", "deal_2", "deal_other"), { nil: null }),
  existingBrands: fc.uniqueArray(brandArb, { selector: (b) => b.brandId, maxLength: 3 }),
  existingDeals: fc.uniqueArray(dealArb, { selector: (d) => d.dealId, maxLength: 3 }),
  model: fc.record({
    brandId: fc.constantFrom("", "brand_a", "brand_b", "brand_evil"),
    suggestedBrandName: nameArb,
    similarBrandIds: fc.array(fc.constantFrom("brand_a", "brand_b", "brand_evil"), { maxLength: 2 }),
    dealId: fc.constantFrom("", "new", "deal_1", "deal_2", "deal_evil"),
    suggestedDealShortName: nameArb,
    similarDealIds: fc.array(fc.constantFrom("deal_1", "deal_2", "deal_evil"), { maxLength: 2 }),
  }),
});

type CreationInput = {
  readonly isBusiness: boolean;
  readonly requestedBrandId: string | null;
  readonly requestedDealId: string | null;
  readonly existingBrands: readonly ExistingBrandInfo[];
  readonly existingDeals: readonly ExistingDealInfo[];
  readonly model: ModelEntityProposal;
};

/** 獨立檢查不變量：不管輸入多怪、模型怎麼亂填，絕對不違反核心安全規則。 */
function checkCreationInvariants(input: CreationInput, plan: AutoEntityPlan): string | null {
  if (!input.isBusiness) {
    if (plan.brand.kind !== "none" || plan.deal.kind !== "none") {
      return "非業務或私人通話不准配對或建立任何品牌／商機";
    }
    if (plan.similarBrandIds.length > 0 || plan.similarDealIds.length > 0) {
      return "非業務或私人通話不准回報相近候選";
    }
    return null;
  }

  const validBrandIds = new Set(input.existingBrands.map((b) => b.brandId));
  if (plan.similarBrandIds.some((id) => !validBrandIds.has(id))) {
    return "相近品牌候選不可包含不存在或別帳號的品牌 id";
  }

  if (plan.brand.kind === "existing" && !validBrandIds.has(plan.brand.brandId)) {
    return "配對的既有品牌必須存在於本帳號";
  }

  if (plan.brand.kind === "create") {
    if (isGenericEntityName(plan.brand.displayName, "brand")) {
      return `不可建立泛稱品牌名稱：${plan.brand.displayName}`;
    }
    if (plan.similarBrandIds.length > 0) {
      return "有相近品牌候選時不可同時自動新建品牌";
    }
    for (const existing of input.existingBrands) {
      if (areEntityNamesSimilar(plan.brand.displayName, existing.displayName)) {
        return `新建品牌「${plan.brand.displayName}」與既有「${existing.displayName}」相近，不應重複建立`;
      }
    }
    if ((input.model.similarBrandIds ?? []).some((id) => validBrandIds.has(id))) {
      return "模型已指出可能相近的既有品牌時，不應自動新建品牌";
    }
  }

  if (plan.brand.kind === "none" || plan.brand.kind === "similar") {
    if (plan.deal.kind !== "none") return "品牌未確定時不可建立或配對商機";
    return null;
  }

  const brandId = plan.brand.kind === "existing" ? plan.brand.brandId : null;
  const brandDeals = brandId === null ? [] : input.existingDeals.filter((d) => d.brandId === brandId);
  const validDealIds = new Set(brandDeals.map((d) => d.dealId));

  if (plan.similarDealIds.some((id) => !validDealIds.has(id))) {
    return "相近商機候選不可包含不屬於該品牌的商機 id";
  }
  if (plan.deal.kind === "existing" && !validDealIds.has(plan.deal.dealId)) {
    return "配對的既有商機必須屬於目前品牌";
  }
  if (plan.deal.kind === "create") {
    if (isGenericEntityName(plan.deal.shortName, "deal")) {
      return `不可建立泛稱商機名稱：${plan.deal.shortName}`;
    }
    if (plan.similarDealIds.length > 0) {
      return "有相近商機候選時不可同時自動新建商機";
    }
    for (const existing of brandDeals) {
      if (areEntityNamesSimilar(plan.deal.shortName, existing.shortName)) {
        return `新建商機「${plan.deal.shortName}」與既有「${existing.shortName}」相近，不應重複建立`;
      }
    }
    if ((input.model.similarDealIds ?? []).some((id) => validDealIds.has(id))) {
      return "模型已指出可能相近的既有商機時，不應自動新建商機";
    }
  }
  return null;
}

const CREATE_LAW =
  "For every 業務或非業務草稿與任何模型建議：非業務不建不配對；泛稱或空白名稱不建；與既有品牌／商機相近（含公司尾綴、包含、短編輯距離或模型指出）不建並只列本帳號既有候選；品牌未確定時不建商機；只接受本帳號與本品牌的既有 id；整場 dealId 填 new 與留空同義。";

oracleProperty<CreationInput, null>({
  id: "brand-deal-auto.creation-safety",
  law: {
    statement: CREATE_LAW,
    authority: "票 #510 第 1、3、4 點與驗收「重複建立 0、建錯名稱 0、私人或非業務通話不建任何東西」。",
    limits: "驗純決策 planAutoEntityCreation；不驗 SQL 交易或真實模型語意。",
  },
  histories: { arbitrary: creationInputArb, runs: 300, fixedSeeds: [510, 1229] },
  model() {
    return null;
  },
  driver(input, observe) {
    observe("plan", planAutoEntityCreation(input));
    observe("blankDealId", planAutoEntityCreation(
      input.model.dealId === "new" ? { ...input, model: { ...input.model, dealId: "" } } : input,
    ));
  },
  check(input, trace) {
    const plan = observed(trace, "plan") as AutoEntityPlan;
    const blank = observed(trace, "blankDealId") as AutoEntityPlan;
    const problem = checkCreationInvariants(input, plan) ??
      (JSON.stringify(plan) === JSON.stringify(blank) ? null : "整場 dealId 填 new 時，結果要跟留空一樣");
    return problem === null ? pass : (differs("plan", CREATE_LAW, plan, null, problem) ?? pass);
  },
});

// ---------------------------------------------------------------- 隨機動作與送達順序：狀態機 Oracle

type EntityOp =
  | { readonly kind: "rename_brand" }
  | { readonly kind: "add_brand_note" }
  | { readonly kind: "add_brand_other_usage" }
  | { readonly kind: "touch_draft_fact" }
  | { readonly kind: "confirm_brand" }
  | { readonly kind: "rename_deal" }
  | { readonly kind: "add_deal_other_usage" }
  | { readonly kind: "keep_draft_content" }
  | { readonly kind: "confirm_deal" }
  | { readonly kind: "undo" };

const opArb: fc.Arbitrary<EntityOp> = fc.oneof(
  fc.constant({ kind: "rename_brand" as const }),
  fc.constant({ kind: "add_brand_note" as const }),
  fc.constant({ kind: "add_brand_other_usage" as const }),
  fc.constant({ kind: "touch_draft_fact" as const }),
  fc.constant({ kind: "confirm_brand" as const }),
  fc.constant({ kind: "rename_deal" as const }),
  fc.constant({ kind: "add_deal_other_usage" as const }),
  fc.constant({ kind: "keep_draft_content" as const }),
  fc.constant({ kind: "confirm_deal" as const }),
  fc.constant({ kind: "undo" as const }),
);

interface SeqInput {
  readonly hasAutoBrand: boolean;
  readonly hasAutoDeal: boolean;
  readonly ops: readonly EntityOp[];
}

const seqArb: fc.Arbitrary<SeqInput> = fc.record({
  hasAutoBrand: fc.boolean(),
  hasAutoDeal: fc.boolean(),
  ops: fc.array(opArb, { minLength: 1, maxLength: 12 }),
});

interface MachineState {
  brand: BrandAutoFact | null;
  deal: DealAutoFact | null;
  lastUndo: EntityAutoProjection | null;
  everTouchedDeal: boolean;
  everTouchedBrand: boolean;
}

function runSequence(input: SeqInput): MachineState {
  let brand: BrandAutoFact | null = input.hasAutoBrand
    ? {
        draftId: "draft_seq",
        brandId: "brand_new",
        initialName: "星河咖啡",
        fallbackBrandId: "brand_fallback",
        initialRevision: 1,
        currentExists: true,
        currentName: "星河咖啡",
        currentRevision: 1,
        currentNote: "",
        draftSuperseded: false,
        undone: false,
        hasOtherUsage: false,
        hasUserTouchedDraftFact: false,
      }
    : null;
  let deal: DealAutoFact | null = input.hasAutoDeal
    ? {
        draftId: "draft_seq",
        dealId: "deal_new",
        brandId: input.hasAutoBrand ? "brand_new" : "brand_existing",
        initialName: "雙北加盟",
        initialRevision: 1,
        currentExists: true,
        currentName: "雙北加盟",
        currentRevision: 1,
        draftSuperseded: false,
        undone: false,
        hasOtherUsage: false,
        hasKeptDraftContent: false,
      }
    : null;

  let lastUndo: EntityAutoProjection | null = null;
  let everTouchedDeal = false;
  let everTouchedBrand = false;

  for (const op of input.ops) {
    switch (op.kind) {
      case "rename_brand":
        if (brand && brand.currentExists) {
          brand = { ...brand, currentName: "星河精品咖啡", currentRevision: brand.currentRevision + 1 };
          everTouchedBrand = true;
        }
        break;
      case "add_brand_note":
        if (brand && brand.currentExists) {
          brand = { ...brand, currentNote: "總部在信義區" };
          everTouchedBrand = true;
        }
        break;
      case "add_brand_other_usage":
        if (brand && brand.currentExists) {
          brand = { ...brand, hasOtherUsage: true };
          everTouchedBrand = true;
        }
        break;
      case "touch_draft_fact":
        if (brand && brand.currentExists) {
          brand = { ...brand, hasUserTouchedDraftFact: true };
          everTouchedBrand = true;
        }
        break;
      case "confirm_brand":
        if (brand && brand.currentExists && !brand.undone) {
          brand = { ...brand, draftSuperseded: true };
          everTouchedBrand = true;
        }
        break;
      case "rename_deal":
        if (deal && deal.currentExists) {
          deal = { ...deal, currentName: "雙北三店加盟", currentRevision: deal.currentRevision + 1 };
          everTouchedDeal = true;
        }
        break;
      case "add_deal_other_usage":
        if (deal && deal.currentExists) {
          deal = { ...deal, hasOtherUsage: true };
          everTouchedDeal = true;
        }
        break;
      case "keep_draft_content":
        if (deal && deal.currentExists) {
          deal = { ...deal, hasKeptDraftContent: true };
          everTouchedDeal = true;
        }
        break;
      case "confirm_deal":
        if (deal && deal.currentExists && !deal.undone) {
          deal = { ...deal, draftSuperseded: true };
          everTouchedDeal = true;
        }
        break;
      case "undo": {
        const res = projectEntityAuto({ brand, deal, undoRequested: true });
        if (deal) {
          deal = {
            ...deal,
            currentExists: res.deleteDeal ? false : deal.currentExists,
            undone: res.markDealUndone ? true : deal.undone,
          };
        }
        if (brand) {
          brand = {
            ...brand,
            currentExists: res.deleteBrand ? false : brand.currentExists,
            undone: res.markBrandUndone ? true : brand.undone,
          };
        }
        lastUndo = res;
        break;
      }
    }
  }
  return { brand, deal, lastUndo, everTouchedDeal, everTouchedBrand };
}

const SEQ_LAW =
  "For every 隨機操作序列（改名、加備註、加其他資料、確認、重複復原）：使用者碰過或確認過的商機／品牌絕不被復原刪掉；只要商機還在，新建品牌絕不被刪掉（無孤兒商機）；未碰過且無其他使用時，復原後必刪乾淨（不留空品牌或空商機）；重複復原不改變結果。";

oracleProperty<SeqInput, null>({
  id: "brand-deal-auto.undo-sequence-safety",
  law: {
    statement: SEQ_LAW,
    authority: "票 #510 驗收「建立→復原→回到原樣；使用者已在新商機加了東西才復原時，不刪掉使用者的內容」與「復原後不留空的品牌或商機」。",
    limits: "驗純狀態機 projectEntityAuto 與操作序列；SQL 交易與跨端快取另由 workerd / Compose 測試驗。",
  },
  histories: { arbitrary: seqArb, runs: 300, fixedSeeds: [510, 2026] },
  model() {
    return null;
  },
  driver(input, observe) {
    observe("state", runSequence(input));
  },
  check(input, trace) {
    const state = observed(trace, "state") as MachineState;
    // 1. 使用者碰過的商機絕不能被刪
    if (state.everTouchedDeal && state.deal !== null && !state.deal.currentExists) {
      return differs("state", SEQ_LAW, state, null, "使用者碰過的商機被刪除了") ?? pass;
    }
    // 2. 使用者碰過的品牌絕不能被刪
    if (state.everTouchedBrand && state.brand !== null && !state.brand.currentExists) {
      return differs("state", SEQ_LAW, state, null, "使用者碰過的品牌被刪除了") ?? pass;
    }
    // 3. 只要新建商機還在，所屬新建品牌不能被刪（不能有孤兒商機）
    if (
      state.brand !== null &&
      state.deal !== null &&
      state.deal.brandId === state.brand.brandId &&
      state.deal.currentExists &&
      !state.brand.currentExists
    ) {
      return differs("state", SEQ_LAW, state, null, "新建商機仍存在但所屬新建品牌被刪除了") ?? pass;
    }
    // 4. 若有執行過復原且完全沒碰過，必刪乾淨
    const hadUndo = input.ops.some((op) => op.kind === "undo");
    if (hadUndo && !state.everTouchedDeal && state.deal !== null && state.deal.currentExists) {
      return differs("state", SEQ_LAW, state, null, "未碰過的新建商機在復原後仍殘留") ?? pass;
    }
    if (
      hadUndo &&
      !state.everTouchedBrand &&
      !(state.deal !== null && state.deal.brandId === state.brand?.brandId && state.deal.currentExists) &&
      state.brand !== null &&
      state.brand.currentExists
    ) {
      return differs("state", SEQ_LAW, state, null, "未碰過的新建品牌在復原後仍殘留") ?? pass;
    }
    // 5. 復原冪等：再呼叫一次 undo，changed 必為 false 且不刪任何東西
    if (hadUndo) {
      const replay = projectEntityAuto({ brand: state.brand, deal: state.deal, undoRequested: true });
      if (replay.deleteBrand || replay.deleteDeal || replay.changed) {
        return differs("state", SEQ_LAW, replay, null, "已復原後再次復原不是冪等") ?? pass;
      }
    }
    return pass;
  },
});

// ---------------------------------------------------------------- 送達順序：併發兩場談同一新客戶

const suffixOrderArb = fc.record({
  firstName: fc.constantFrom("星河咖啡", "星河咖啡有限公司", "Star River"),
  secondName: fc.constantFrom("星河咖啡", "星河咖啡股份有限公司", "Star River Inc."),
  reverseOrder: fc.boolean(),
});

const DELIVERY_LAW =
  "For every 兩場獨立談同一個新客戶的草稿，不論哪一場先到達，最後只會建立一個新品牌，第二場只會列出第一場剛建好的品牌作為相近選項。";

oracleProperty<{ firstName: string; secondName: string; reverseOrder: boolean }, null>({
  id: "brand-deal-auto.delivery-order-no-duplicate",
  law: {
    statement: DELIVERY_LAW,
    authority: "票 #510 驗收「重送、重跑不會建出兩個」「名稱相近就不建」。",
    limits: "驗同一個交易序列下的兩次 planAutoEntityCreation 呼叫。",
  },
  histories: { arbitrary: suffixOrderArb, runs: 80, fixedSeeds: [7, 99] },
  model() {
    return null;
  },
  driver(input, observe) {
    const pair = input.reverseOrder
      ? [input.secondName, input.firstName]
      : [input.firstName, input.secondName];
    const existing: ExistingBrandInfo[] = [];
    let createdCount = 0;
    const plans: AutoEntityPlan[] = [];
    for (const [index, name] of pair.entries()) {
      const plan = planAutoEntityCreation({
        isBusiness: true,
        requestedBrandId: null,
        requestedDealId: null,
        existingBrands: existing,
        existingDeals: [],
        model: { suggestedBrandName: name },
      });
      plans.push(plan);
      if (plan.brand.kind === "create") {
        createdCount += 1;
        existing.push({ brandId: `brand_${index}`, displayName: plan.brand.displayName });
      }
    }
    observe("result", { createdCount, plans, pair, normalized: pair.map(normalizeEntityCompareName) });
  },
  check(_input, trace) {
    const result = observed(trace, "result") as {
      createdCount: number;
      plans: AutoEntityPlan[];
      normalized: string[];
    };
    const sameNormalized = result.normalized[0] === result.normalized[1];
    if (sameNormalized && result.createdCount !== 1) {
      return differs("result", DELIVERY_LAW, result, null, "同客戶兩場到達順序不同竟建出超過一個品牌") ?? pass;
    }
    if (sameNormalized && result.plans[1]?.brand.kind !== "similar") {
      return differs("result", DELIVERY_LAW, result, null, "第二場應列出第一場的品牌作為相近選項") ?? pass;
    }
    return pass;
  },
});

// ---------------------------------------------------------------- 新建商機時，每件待辦歸誰

/** 模型對每件待辦能給的全部寫法。 */
const todoRefArb = fc.constantFrom(undefined, "", "new", "deal_new", "deal_old", "deal_foreign");

const todoRoutingArb = fc.record({
  multipleDeals: fc.boolean(),
  hasOldDeal: fc.boolean(),
  refs: fc.array(todoRefArb, { minLength: 1, maxLength: 5 }),
});

type TodoRouting = { multipleDeals: boolean; hasOldDeal: boolean; refs: (string | undefined)[] };

const TODO_LAW =
  "For every 剛新建一件商機的會議：標 new 或指到新商機的待辦歸新商機；指到同品牌既有商機的歸既有；留空或沒填欄位的只在整場只談這一件時歸新商機（模型沒說不只一件，也沒有任何待辦指到別案）；其餘不歸任何商機。";

/** 照票 #510 的句子獨立寫，不呼叫正式決策。 */
function expectedTargets(input: TodoRouting): (string | null)[] {
  const talksAboutOld = input.hasOldDeal && input.refs.includes("deal_old");
  return input.refs.map((ref) => {
    if (ref === "new" || ref === "deal_new") return "deal_new";
    if (ref === "deal_old" && input.hasOldDeal) return "deal_old";
    if ((ref === "" || ref === undefined) && !input.multipleDeals && !talksAboutOld) return "deal_new";
    return null;
  });
}

oracleProperty<TodoRouting, (string | null)[]>({
  id: "brand-deal-auto.new-deal-todo-routing",
  law: {
    statement: TODO_LAW,
    authority: "票 #510 審查後結果第 1 點：整場只談一個新商機時待辦全部歸進新商機；同場談到好幾個、真的分不出來的才問。",
    limits: "驗純決策 planCreateTodos；模型有沒有正確標 new 與 multipleDeals 由真模型評測看。",
  },
  histories: { arbitrary: todoRoutingArb, runs: 300, fixedSeeds: [510, 554] },
  model(input) {
    return expectedTargets(input);
  },
  driver(input, observe) {
    const validDeals = [{ dealId: "deal_new" }, ...(input.hasOldDeal ? [{ dealId: "deal_old" }] : [])];
    const todos: PlanTodoInput[] = input.refs.map((ref, index) => ({
      text: `待辦 ${index}`,
      ...(ref === undefined ? {} : { dealId: ref }),
    }));
    observe("todos", planCreateTodos("deal_new", validDeals, () => [], todos, null, { multipleDeals: input.multipleDeals }));
  },
  check(_input, trace, expected) {
    const todos = observed(trace, "todos") as PlannedTodo[];
    const actual = todos.map((todo) => todo.dealId);
    if (JSON.stringify(actual) !== JSON.stringify(expected)) {
      return differs("todos", TODO_LAW, actual, expected, "待辦歸屬不對") ?? pass;
    }
    return pass;
  },
});
