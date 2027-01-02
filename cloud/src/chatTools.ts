/**
 * 票 #419：對話給模型的工具。查詢只讀；模型只看得到短代號，卡片由代號換回這次查到的那一筆。
 * 參數給得寬鬆（全部選填），看不懂的值丟錯誤訊息給模型讓它改。
 */
import { DealStage } from "../../contract/gen/ts/missy/v2/deal_pb.js";
import type { ChatHistoryBasis, ChatHistoryEntry, ChatHistoryKind } from "./chatHistory";
import type { CompanyInfoRecord } from "./companyInfo";
import type { UnassignedMeeting } from "./chatMeetings";
import type { BrandHit, BrandQuery, ChatRecord, ChatRecordKind, ChatRecordRef, ContactHit, ContactQuery, DealHit, DealQuery } from "./chatDirectory";
import type { WatchHit } from "./chatWatches";
import { fold, type TodoHit, type TodoQuery } from "./chatLookups";
import type { OptionLookup } from "./chatOptions";
import { HISTORY_KIND_LABELS } from "./chatPoints";
import type { AskedTodo, ChatAskedEntry, ChatContext, ChatPicked, ChatRecordText, ChatShownEntry, ChatTarget, ShownCard } from "./chatProtocol";
import { maskPhones } from "./phoneMask";

export interface ChatToolSpec {
  readonly name: string;
  readonly description: string;
  /** JSON Schema（object）。 */
  readonly parameters: Record<string, unknown>;
}

/** 讀取一律走已經綁好帳號的 WorkspaceDO；這裡拿不到帳號以外的東西。 */
export interface ChatLookups {
  todos(query: TodoQuery): Promise<readonly TodoHit[]>;
  brands(query: BrandQuery): Promise<readonly BrandHit[]>;
  deals(query: DealQuery): Promise<readonly DealHit[]>;
  contacts(query: ContactQuery): Promise<readonly ContactHit[]>;
  /** 照順序回每一筆現在的樣子；沒有的是 null。 */
  records(refs: readonly ChatRecordRef[]): Promise<readonly (ChatRecord | null)[]>;
  /** 這一家的全部紀錄（票 #421）。 */
  history(brandId: string): Promise<readonly ChatHistoryEntry[]>;
  /** 正在盯的規則（票 #434）。 */
  watches?(brandId?: string): Promise<readonly WatchHit[]>;
  /** 啟用中的公司與產品資料（票 #463）。 */
  companyInfo?(query: string): Promise<readonly CompanyInfoRecord[]>;
  /** 依 id 直接重讀啟用中的公司資料（超過 20 則仍取得到舊出處，票 #463）。 */
  companyInfoByIds?(ids: readonly string[]): Promise<readonly CompanyInfoRecord[]>;
  /** 還沒歸品牌的會議（票 #577）。 */
  unassigned?(asked: readonly string[]): Promise<readonly UnassignedMeeting[]>;
}

/** 看過紀錄的一家；`records` 是商機現況以外的筆數。 */
export interface ChatHistoryBrand {
  readonly brandId: string;
  readonly name: string;
  readonly records: number;
}

export interface ChatCardPick {
  readonly kind: ChatRecordKind;
  readonly id: string;
  /** 只有待辦卡帶：手機要靠它補讀那一筆。 */
  readonly dealId?: string;
  readonly draftId?: string;
  /** 給模型看到這張卡時的版號；收尾重讀時用來判斷有沒有被別台改過。 */
  readonly revision?: number;
}

export interface ChatPicks {
  readonly cards: readonly ChatCardPick[];
  /** 被卡片上限砍到：拿出的卡片所在那幾次查詢一共幾筆；否則就是拿出的張數。 */
  readonly total: number;
}

export interface ChatQueryTool {
  readonly spec: ChatToolSpec;
  /** 正在查什麼（畫面上的字）。 */
  readonly progress: string;
  run(args: Record<string, unknown>): Promise<unknown>;
}

export interface ChatLookupSession extends OptionLookup {
  /** 查過資料或畫面上有拿出過的卡片（票 #436：問哪一個之前要先看過）。 */
  looked(): boolean;
  /** 查過、而且每次查詢最多只有一筆。 */
  onlyOne(): boolean;
  /** 他按下的那一筆現在的樣子；沒了（或不是這個帳號的）是 null。 */
  picked(card: ShownCard): Promise<ChatPicked | null>;
  /** 選項代號換回卡片定位；收尾前重讀，刪掉的不在裡面。 */
  optionCards(codes: readonly string[]): Promise<ReadonlyMap<string, ChatCardPick>>;
  readonly tools: readonly ChatQueryTool[];
  /** 有沒有真的查到過資料（查成功一次就算）。 */
  queried(): boolean;
  /** 查到與畫面上的名稱、待辦內容（模型看到的樣子），各自屬於哪幾家。 */
  records(): readonly ChatRecordText[];
  /** 把手機帶來的卡片換成代號（票 #420）；問模型之前叫。 */
  shown(cards: readonly ShownCard[]): Promise<readonly ChatShownEntry[]>;
  /** Missy 正在問的待辦換成代號（票 #543）；問模型之前叫。 */
  asked(todos: readonly AskedTodo[]): Promise<readonly ChatAskedEntry[]>;
  /** 代號指的那一筆現在的樣子；刪掉的是 null，不認得的代號不在裡面。 */
  targets(codes: readonly string[]): Promise<ReadonlyMap<string, ChatTarget | null>>;
  pick(codes: unknown): ChatPicks;
  /** 這一句看過紀錄的那幾家（票 #421）。 */
  historyBrands(): readonly ChatHistoryBrand[];
  /** 重點出處的代號換回紀錄；收尾前重讀，刪掉的不在裡面。 */
  sources(codes: readonly string[]): Promise<ReadonlyMap<string, ChatHistoryEntry>>;
  /** 最近一次查到東西的查詢裡有哪幾家（票 #436、#421）。 */
  foundBrands(): readonly string[];
  /** 是否查過公司與產品資料（票 #463）。 */
  queriedCompanyInfo(): boolean;
  /** 公司資料搜尋曾經命中的總則數（票 #463）。 */
  companyInfoHits(): number;
  /** 這輪 search_company_info 實際回傳過的代號清單（c1、c2…）（票 #463）。 */
  companyInfoCodes(): readonly string[];
  /** 依代號重讀仍存在的啟用中公司資料（票 #463）。 */
  companyInfoEntries(codes: readonly string[]): Promise<ReadonlyMap<string, CompanyInfoRecord>>;
}

export const MAX_CHAT_CARDS = 5;
/** 一次查詢給模型看幾筆；總數另外寫。 */
const MAX_LISTED = 20;
/** 一次看紀錄給模型幾筆、一筆幾個字。 */
const MAX_HISTORY = 60;
const MAX_HISTORY_CHARS = 600;

const text = { type: "string" } as const;

/** 舊版手機上的聯絡人沒有上雲：查不到不等於沒有這個人。 */
const NO_CONTACT_NOTE = "雲端沒有這位聯絡人（舊版手機上的聯絡人沒有上雲）。回答說「雲端沒有這位聯絡人」，不要說沒有這個人。";
const NO_BRAND_CONTACT_NOTE =
  "雲端沒有這個品牌的聯絡人（舊版手機上的聯絡人沒有上雲）。回答說「雲端沒有這個品牌的聯絡人」，不要說這個品牌沒有窗口。";

const NO_ANY_CONTACT_NOTE =
  "雲端沒有任何聯絡人（舊版手機上的聯絡人沒有上雲）。回答說「雲端還沒有聯絡人」，不要說他沒有聯絡人。";

export const FINISH_TOOL: ChatToolSpec = {
  name: "finish",
  description: "回答使用者、交出要做的動作與要拿出的卡片。不用查資料就直接呼叫這個；查完也用這個收尾。只能單獨呼叫。",
  parameters: {
    type: "object",
    properties: {
      reply: { type: "string", description: "對他說的一句話；沒有要說的給空字串。絕對不要寫「已新增／已改好／已記下／已完成／加好了」等完成語句（完成文案由手機依實際結果產生）" },
      replyKind: {
        type: "string",
        enum: ["none", "chat", "fact", "question", "cannot", "note_todo", "capabilities", "list_brands", "completion"],
        description: "明確標示 reply 屬於哪一類：none（空字串）、chat（招呼／閒聊）、fact（查到資料的事實或挑選理由，不可宣稱動作已完成）、question（提問）、cannot（做不到的說明）、note_todo（做不到但同時用 todo.add 先記成待辦）、capabilities（說明能做什麼）、list_brands（列出品牌清單）、completion（宣稱動作已完成，程式會忽略並交由手機依執行結果產生）",
      },
      questionKind: {
        type: "string",
        enum: ["none", "pick_brand", "pick_record", "confirm_side_effect", "choice", "open"],
        description: "明確標示這則回覆在問哪一類問題：none（不是提問）、pick_brand（問哪一家品牌）、pick_record（問哪一個商機／聯絡人／待辦／紀錄）、confirm_side_effect（確認寄出或刪除，一律不給選項按鈕）、choice（日期／要不要／哪一種等選擇題）、open（名稱／內容／金額等開放式提問）",
      },
      answeringPriorAsk: {
        type: "boolean",
        description: "使用者最後一則只打了單純名稱或內容，且確實是在回答你上一則的提問時給 true，否則 false",
      },
      actions: { type: "array", items: { type: "object" }, description: '要做的動作：[{"action":"動作名稱","fields":{}}]；沒有就空陣列' },
      cards: { type: "array", items: text, description: "要拿出的卡片：查詢結果或 shown 裡的代號（例如 t1、b2、d1、p1），最多 5 個；沒有就空陣列" },
      points: {
        type: "array",
        items: {
          type: "object",
          properties: {
            text: { type: "string", description: "一句重點，金額、日期、人名照紀錄原文" },
            from: { type: "array", items: text, description: "這句出自哪幾筆：read_history 的代號（s1、s2）" },
          },
          required: ["text", "from"],
        },
        description: "用 read_history 查到的回答寫在這裡，一句一個，最多 6 句；沒有就空陣列",
      },
      transcript: { type: "boolean", description: "他要逐字稿原話（原話怎麼說、他講了哪些字）時給 true" },
      unkept: { type: "boolean", description: "他要你以後照著做的語氣、稱呼、習慣、喜好、禁忌（你沒地方存）時給 true，否則 false" },
      progress: {
        type: "boolean",
        description: "他問某一家或某個商機的進度／現在狀況時給 true（points 最多 3 句：階段、上次談定什麼、下一步或卡在哪）；問特定細節或追問給 false",
      },
      options: {
        type: "array",
        items: text,
        description: "reply 是選擇題時讓他按的 2～4 個選項：某一筆放代號（b2、d1、p1、t1），其他放按鈕上的字（例如 週五、要、不用）；不是選擇題就空陣列",
      },
      companySources: {
        type: "array",
        items: text,
        description: "回答公司或產品問題時引用的 company_info 代號（c1、c2…），最多 2 則；查不到或不是產品問題就空陣列",
      },
      web: {
        type: "object",
        properties: {
          url: { type: "string", description: "使用者自己打過的那個網址，照抄" },
          use: { type: "string", description: "save（他明說要記成公司資料）或 answer（問這個網頁、要重點）" },
        },
        required: ["url", "use"],
        description: "要讀他貼的網頁時才給；網頁由程式讀，你看不到內容。不用讀就不要放",
      },
      file: {
        type: "object",
        properties: {
          use: { type: "string", description: "save（他明說要記成公司資料）、answer（問檔案內容、要重點）、ask（看不出要怎麼用）" },
        },
        required: ["use"],
        description: "attachment 或要重讀 earlierFile 時才給；檔案由程式讀，你看不到內容。跟檔案無關就不要放",
      },
      companyNotFound: {
        type: "boolean",
        description: "查過 search_company_info 後，公司資料裡確實沒有這題答案時設為 true；有查到答案（即使答案內容含「沒有」，如「沒有附安裝」）設為 false 並附 companySources",
      },
    },
    // 防資料錯：不必填時真模型會整個漏掉 actions（要新增的事就沒了）、cards 或明確語意欄位（票 #499）。
    required: ["reply", "replyKind", "questionKind", "actions", "cards", "options", "points"],
  },
};

const SEARCH_TODOS: ChatToolSpec = {
  name: "search_todos",
  description:
    "查使用者的待辦。條件全部選填、可以組合。回傳 total（符合的總筆數）與前 20 筆（代號、內容、期限、品牌、商機；suggested 是他還沒按加入的建議）。預設只列還沒完成的，移除的和稍後中的不列。",
  parameters: {
    type: "object",
    properties: {
      brandCode: { type: "string", description: "只看這個品牌（brands 裡的代號）" },
      keyword: { type: "string", description: "內容或商機名稱含這幾個字" },
      dueFrom: { type: "string", description: "期限從這天起（YYYY-MM-DD，含）" },
      dueTo: { type: "string", description: "期限到這天為止（YYYY-MM-DD，含）；要連逾期的一起看就只給 dueTo" },
      status: { type: "string", description: "open（預設，還沒完成）或 done（已完成）" },
      order: { type: "string", description: "asc（預設，期限近的在前）或 desc" },
    },
  },
};

const STAGES = {
  prospect: { stage: DealStage.PROSPECT, label: "潛在" },
  proposal: { stage: DealStage.PROPOSAL, label: "提案／報價" },
  negotiation: { stage: DealStage.NEGOTIATION, label: "議價" },
  won: { stage: DealStage.WON, label: "成交" },
  lost: { stage: DealStage.LOST, label: "未成交" },
} as const;

type StageName = keyof typeof STAGES;

const STAGE_NAMES = Object.keys(STAGES) as StageName[];

const stageLabel = (stage: DealStage): string => Object.values(STAGES).find((entry) => entry.stage === stage)?.label ?? "潛在";

const stageArg = { type: "string", description: "prospect（潛在）、proposal（提案／報價）、negotiation（議價）、won（成交）、lost（未成交）" } as const;

const SEARCH_BRANDS: ChatToolSpec = {
  name: "search_brands",
  description:
    "查使用者的品牌。條件全部選填。回傳 total、noContactRecord（其中沒有任何往來紀錄的家數）與前 20 家（代號、名稱、走到哪一階、lastContact 上次聯絡日；沒有 lastContact 是沒有紀錄）。預設最久沒聯絡的在前，沒紀錄的排最後。",
  parameters: {
    type: "object",
    properties: {
      keyword: { type: "string", description: "名稱含這幾個字" },
      stage: stageArg,
      order: { type: "string", description: "oldest（預設，最久沒聯絡在前）或 newest（最近聯絡在前）" },
    },
  },
};

const SEARCH_DEALS: ChatToolSpec = {
  name: "search_deals",
  description:
    "查使用者的商機（品牌底下的一筆生意）。條件全部選填、可以組合。回傳 total 與前 20 筆（代號、名稱、品牌、階段、expectedClose 預期成交日、closeSetBy 那一天是「你定的」還是「Missy 估的」）。預設照預期成交日近的在前。",
  parameters: {
    type: "object",
    properties: {
      brandCode: { type: "string", description: "只看這個品牌（brands 裡的代號）" },
      keyword: { type: "string", description: "商機名稱含這幾個字" },
      stage: stageArg,
      status: { type: "string", description: "all（預設）、open（還沒結束）或 closed（成交與未成交）" },
      closeFrom: { type: "string", description: "預期成交日從這天起（YYYY-MM-DD，含）" },
      closeTo: { type: "string", description: "預期成交日到這天為止（YYYY-MM-DD，含）" },
      order: { type: "string", description: "close（預設，預期成交日近的在前）或 recent（最近改過的在前）" },
    },
  },
};

const SEARCH_CONTACTS: ChatToolSpec = {
  name: "search_contacts",
  description:
    "查使用者的聯絡人（各品牌的窗口）。條件全部選填。回傳 total 與前 20 位（代號、姓名、職稱、在哪些品牌）。電話和信箱不在這裡，拿出卡片他就看得到。",
  parameters: {
    type: "object",
    properties: {
      brandCode: { type: "string", description: "只看這個品牌（brands 裡的代號）" },
      keyword: { type: "string", description: "姓名或職稱含這幾個字" },
    },
  },
};

const HISTORY_TYPES = ["all", "meeting", "note", "update", "fact", "pending", "meddic", "todo", "deal"] as const;

const BASIS_LABELS: Readonly<Record<ChatHistoryBasis, string>> = {
  plain: "",
  confirmed: "你確認過的",
  estimate: "Missy 估的",
  unconfirmed: "待確認",
  hope: "客戶希望（未確認）",
};

const READ_HISTORY: ChatToolSpec = {
  name: "read_history",
  description:
    "看某一家的來龍去脈：會議重點、往來紀錄、更新狀況、案情、待查、MEDDIC、待辦和商機現況。回傳 recordCount（這一家全部紀錄筆數）、total（符合條件的筆數）與最多 60 筆（代號 s1、s2…、date 日期、kind 哪一種、deal 商機、status 多確定、text 內容），新的在前。沒有逐字稿原話。",
  parameters: {
    type: "object",
    properties: {
      brandCode: { type: "string", description: "哪一家（brands 裡的代號）" },
      type: { type: "string", description: `只看一種：${HISTORY_TYPES.slice(1).join("、")}；不給＝全部` },
      keyword: { type: "string", description: "內容或商機名稱含這幾個字" },
      before: { type: "string", description: "只看這一天以前的（YYYY-MM-DD，不含），紀錄太多時往前翻" },
    },
    required: ["brandCode"],
  },
};

const SEARCH_WATCHES: ChatToolSpec = {
  name: "search_watches",
  description: "查使用者現在正在盯的所有提醒規則（票 #434）。條件選填。回傳 total 與 watches（代號 w1、w2…、品牌、商機、條件摘要、結束日）。",
  parameters: {
    type: "object",
    properties: {
      brandCode: { type: "string", description: "只看這個品牌（brands 裡的代號）" },
    },
  },
};

const SEARCH_COMPANY_INFO: ChatToolSpec = {
  name: "search_company_info",
  description:
    "查使用者自己存下來的公司與產品資料（報價、型號代碼、規格、交期、保固、年約、MOQ、付款、安裝等；不含客戶商機紀錄）。query 留空可列出最多 20 則最新啟用資料，讓你能判斷同義問法。回傳 total 與 items（代號 c1、c2…、category、content、sourceLabel、sourceDate）。",
  parameters: {
    type: "object",
    properties: {
      query: { type: "string", description: "要找的產品代碼或短詞（例如 SL-240、保固、交期）；不確定用詞或想瀏覽全部可留空字串" },
    },
  },
};

const brandCode = (index: number): string => `b${index + 1}`;

const given = (value: unknown): string => (typeof value === "string" ? value.trim() : "");

function dateArg(args: Record<string, unknown>, name: string): string | undefined {
  const value = given(args[name]);
  if (value === "") return undefined;
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) throw new Error(`${name} 要寫成 YYYY-MM-DD，收到的是「${value}」`);
  return value;
}

function choice<T extends string>(args: Record<string, unknown>, name: string, allowed: readonly [T, ...T[]]): T {
  const value = given(args[name]);
  if (value === "") return allowed[0];
  const match = allowed.find((candidate) => candidate === value);
  if (match === undefined) throw new Error(`${name} 只能是 ${allowed.join(" 或 ")}，收到的是「${value}」`);
  return match;
}

/** 有給才篩。 */
const stageFilter = (args: Record<string, unknown>): { readonly stage?: DealStage } =>
  given(args["stage"]) === "" ? {} : { stage: STAGES[choice(args, "stage", STAGE_NAMES as [StageName, ...StageName[]])].stage };

const keywordFilter = (args: Record<string, unknown>): { readonly keyword?: string } =>
  given(args["keyword"]) === "" ? {} : { keyword: given(args["keyword"]) };

export function chatLookupSession(context: ChatContext, lookups: ChatLookups): ChatLookupSession {
  const codes = new Map<string, string>(); // 種類＋id → 代號
  const cards = new Map<string, ChatCardPick>(); // 代號 → 卡片
  const matches: ReadonlySet<string>[] = []; // 每次查詢符合的全部代號
  const records = new Map<string, ChatRecordText>();
  /** 查到或拿出過的品牌代號（查待辦、商機帶出來的也算）。 */
  const seenBrands = new Set<string>();
  /** 查到的名稱（待辦內容）→ 代號。 */
  const named = new Map<string, string>();
  let showed = false;
  /** 紀錄代號 → 那一筆；種類＋id → 代號。 */
  const entries = new Map<string, ChatHistoryEntry>();
  const entryCodes = new Map<string, string>();
  const read = new Map<string, ChatHistoryBrand>();
  /** 公司資料代號 → 那一筆（票 #463）。 */
  const companyMap = new Map<string, CompanyInfoRecord>();
  const companyCodes = new Map<string, string>();
  let companyQueried = false;
  let companyHitTotal = 0;
  let latestBrands: readonly string[] = [];
  const sawBrands = (brandIds: readonly string[]): void => {
    for (const brandId of brandIds) {
      const index = context.brands.findIndex((brand) => brand.brandId === brandId);
      if (index >= 0) seenBrands.add(brandCode(index));
    }
  };
  const bare = (words: string): string => words.replace(/\s/g, "");
  const keep = (text: unknown, brandIds: readonly string[]): void => {
    if (typeof text === "string" && text !== "") records.set(`${brandIds.join()}\n${text}`, { brandIds, text });
  };

  /** 品牌的代號就是 brands 裡那一個；其他種類照查到的先後編號。 */
  const codeOf = (prefix: "t" | "d" | "p" | "w", card: ChatCardPick): string => {
    const key = `${card.kind}:${card.id}`;
    const known = codes.get(key);
    if (known !== undefined) return known;
    const code = `${prefix}${[...cards.values()].filter((other) => other.kind === card.kind).length + 1}`;
    codes.set(key, code);
    cards.set(code, card);
    return code;
  };
  const brandHitCode = (hit: BrandHit): string => {
    const code = brandCode(context.brands.findIndex((brand) => brand.brandId === hit.brandId));
    cards.set(code, { kind: "brand", id: hit.brandId });
    return code;
  };

  /** 記下這次符合的全部，回傳給模型看的前幾筆。 */
  function found<T>(hits: readonly T[], brandsOf: (hit: T) => readonly string[], code: (hit: T) => string, row: (hit: T) => Record<string, unknown>) {
    const all = hits.map((hit) => ({ hit, code: code(hit) }));
    matches.push(new Set(all.map((entry) => entry.code)));
    if (hits.length > 0) latestBrands = [...new Set(hits.flatMap((hit) => [...brandsOf(hit)]).filter((id) => id !== ""))];
    const listed = all.slice(0, MAX_LISTED).map((entry) => {
      const shown = row(entry.hit);
      const seen = (entry.hit as { readonly revision?: unknown }).revision;
      const card = cards.get(entry.code);
      if (typeof seen === "number" && card?.kind === "todo") cards.set(entry.code, { ...card, revision: seen });
      sawBrands(brandsOf(entry.hit));
      const words = shown["name"] ?? shown["text"];
      if (typeof words === "string") named.set(bare(words), entry.code);
      for (const value of [shown["name"], shown["text"], shown["deal"], shown["title"]]) keep(value, brandsOf(entry.hit));
      return { code: entry.code, ...shown };
    });
    return { total: hits.length, listed };
  }

  /** 指名的那一筆換代號；品牌清單裡沒有的當沒有。 */
  const recordCode = (record: ChatRecord): string | null => {
    switch (record.kind) {
      case "brand": {
        const index = context.brands.findIndex((brand) => brand.brandId === record.id);
        if (index < 0) return null;
        cards.set(brandCode(index), { kind: "brand", id: record.id });
        return brandCode(index);
      }
      case "todo": {
        const code = codeOf("t", { kind: "todo", id: record.id, dealId: record.dealId, draftId: record.draftId, revision: record.revision });
        const card = cards.get(code);
        if (card !== undefined) cards.set(code, { ...card, revision: record.revision });
        return code;
      }
      case "deal":
        return codeOf("d", { kind: "deal", id: record.id });
      case "contact":
        return codeOf("p", { kind: "contact", id: record.id });
      case "watch":
        return codeOf("w", { kind: "watch", id: record.id });
    }
  };

  const brandFilter = (args: Record<string, unknown>): { readonly brandId?: string } => {
    const wanted = given(args["brandCode"]);
    if (wanted === "") return {};
    const brand = context.brands.find((_brand, index) => brandCode(index) === wanted);
    if (brand === undefined) throw new Error(`沒有「${wanted}」這個品牌代號，要用 brands 裡的 code`);
    return { brandId: brand.brandId };
  };

  const searchTodos: ChatQueryTool = {
    spec: SEARCH_TODOS,
    progress: "正在查待辦",
    async run(args) {
      const brand = brandFilter(args);
      const dueFrom = dateArg(args, "dueFrom");
      const dueTo = dateArg(args, "dueTo");
      const hits = await lookups.todos({
        ...brand,
        ...keywordFilter(args),
        ...(dueFrom === undefined ? {} : { dueFrom }),
        ...(dueTo === undefined ? {} : { dueTo }),
        status: choice(args, "status", ["open", "done"]),
        order: choice(args, "order", ["asc", "desc"]),
      });
      const { total, listed } = found(
        hits,
        (hit) => [hit.brandId],
        (hit) => codeOf("t", { kind: "todo", id: hit.todoId, dealId: hit.dealId, draftId: hit.draftId, revision: hit.revision }),
        (hit) => ({
          text: maskPhones(hit.text),
          ...(hit.dueDate === "" ? {} : { due: hit.dueDate }),
          ...(hit.brandName === "" ? {} : { brand: hit.brandName }),
          ...(hit.dealName === "" ? {} : { deal: maskPhones(hit.dealName) }),
          ...(hit.suggested ? { suggested: true } : {}),
        }),
      );
      return { total, todos: listed };
    },
  };

  const searchBrands: ChatQueryTool = {
    spec: SEARCH_BRANDS,
    progress: "正在查品牌",
    async run(args) {
      const hits = await lookups.brands({
        ...keywordFilter(args),
        ...stageFilter(args),
        order: choice(args, "order", ["oldest", "newest"]),
      });
      const { total, listed } = found(hits, (hit) => [hit.brandId], brandHitCode, (hit) => ({
        name: hit.name,
        stage: stageLabel(hit.stage),
        ...(hit.lastContact === "" ? {} : { lastContact: hit.lastContact }),
      }));
      return { total, noContactRecord: hits.filter((hit) => hit.lastContact === "").length, brands: listed };
    },
  };

  const searchDeals: ChatQueryTool = {
    spec: SEARCH_DEALS,
    progress: "正在查商機",
    async run(args) {
      const closeFrom = dateArg(args, "closeFrom");
      const closeTo = dateArg(args, "closeTo");
      const hits = await lookups.deals({
        ...brandFilter(args),
        ...keywordFilter(args),
        ...stageFilter(args),
        ...(closeFrom === undefined ? {} : { closeFrom }),
        ...(closeTo === undefined ? {} : { closeTo }),
        status: choice(args, "status", ["all", "open", "closed"]),
        order: choice(args, "order", ["close", "recent"]),
      });
      const { total, listed } = found(
        hits,
        (hit) => [hit.brandId],
        (hit) => codeOf("d", { kind: "deal", id: hit.dealId }),
        (hit) => ({
          name: maskPhones(hit.name),
          brand: hit.brandName,
          stage: stageLabel(hit.stage),
          ...(hit.closeDate === "" ? {} : { expectedClose: hit.closeDate, closeSetBy: hit.closeByHand ? "你定的" : "Missy 估的" }),
        }),
      );
      return { total, deals: listed };
    },
  };

  const searchContacts: ChatQueryTool = {
    spec: SEARCH_CONTACTS,
    progress: "正在查聯絡人",
    async run(args) {
      const hits = await lookups.contacts({ ...brandFilter(args), ...keywordFilter(args) });
      const { total, listed } = found(
        hits,
        (hit) => hit.brandIds,
        (hit) => codeOf("p", { kind: "contact", id: hit.contactId }),
        (hit) => ({
          name: maskPhones(hit.name),
          ...(hit.title === "" ? {} : { title: maskPhones(hit.title) }),
          brands: hit.brandNames,
        }),
      );
      const unnamed = given(args["brandCode"]) === "" ? NO_ANY_CONTACT_NOTE : NO_BRAND_CONTACT_NOTE;
      const note = given(args["keyword"]) === "" ? unnamed : NO_CONTACT_NOTE;
      return { total, contacts: listed, ...(total === 0 ? { note } : {}) };
    },
  };

  const entryKey = (entry: ChatHistoryEntry): string => `${entry.kind}:${entry.id}`;

  const readHistory: ChatQueryTool = {
    spec: READ_HISTORY,
    progress: "正在查往來紀錄",
    async run(args) {
      const { brandId } = brandFilter(args);
      if (brandId === undefined) throw new Error("brandCode 要給 brands 裡的 code");
      const type = choice(args, "type", HISTORY_TYPES);
      const keyword = fold(given(args["keyword"]));
      const before = dateArg(args, "before");
      const all = await lookups.history(brandId);
      const name = context.brands.find((brand) => brand.brandId === brandId)?.displayName ?? "";
      const records = all.filter((entry) => entry.kind !== "deal").length;
      read.set(brandId, { brandId, name, records });
      sawBrands([brandId]);
      const hits = all
        .filter((entry) => type === "all" || entry.kind === (type as ChatHistoryKind))
        .filter((entry) => keyword === "" || fold(`${entry.text}\n${entry.dealName}`).includes(keyword))
        .filter((entry) => before === undefined || (entry.date !== "" && entry.date < before));
      const listed = hits.slice(0, MAX_HISTORY).map((entry) => {
        const key = entryKey(entry);
        const code = entryCodes.get(key) ?? `s${entryCodes.size + 1}`;
        entryCodes.set(key, code);
        entries.set(code, entry);
        return {
          code,
          ...(entry.date === "" ? {} : { date: entry.date }),
          kind: HISTORY_KIND_LABELS[entry.kind],
          ...(entry.dealName === "" ? {} : { deal: maskPhones(entry.dealName) }),
          ...(BASIS_LABELS[entry.basis] === "" ? {} : { status: BASIS_LABELS[entry.basis] }),
          text: [...maskPhones(entry.text)].slice(0, MAX_HISTORY_CHARS).join(""),
        };
      });
      return { brand: name, recordCount: records, total: hits.length, entries: listed };
    },
  };

  const searchWatches: ChatQueryTool = {
    spec: SEARCH_WATCHES,
    progress: "正在查目前在盯什麼",
    async run(args) {
      const { brandId } = brandFilter(args);
      const hits = lookups.watches === undefined ? [] : await lookups.watches(brandId);
      const { total, listed } = found(
        hits,
        (hit) => [hit.brandId],
        (hit) => codeOf("w", { kind: "watch", id: hit.watchId }),
        (hit) => ({
          brand: hit.brandName,
          ...(hit.dealName === "" ? {} : { deal: maskPhones(hit.dealName) }),
          summary: hit.summary,
          expiresOn: hit.expiresOn,
        }),
      );
      return { total, watches: listed };
    },
  };

  const searchCompanyInfoTool: ChatQueryTool = {
    spec: SEARCH_COMPANY_INFO,
    progress: "正在查公司資料",
    async run(args) {
      companyQueried = true;
      const query = given(args["query"]);
      const hits = lookups.companyInfo === undefined ? [] : await lookups.companyInfo(query);
      if (hits.length > companyHitTotal) companyHitTotal = hits.length;
      const items = hits.map((entry) => {
        const code = companyCodes.get(entry.infoId) ?? `c${companyCodes.size + 1}`;
        companyCodes.set(entry.infoId, code);
        companyMap.set(code, entry);
        return {
          code,
          category: entry.category,
          content: maskPhones(entry.content),
          sourceLabel: entry.source.label,
          sourceDate: entry.source.date,
        };
      });
      return { total: items.length, items };
    },
  };

  const current = async (codes: readonly string[]) => {
    const wanted = [...new Set(codes)].flatMap((code) => {
      const brand = context.brands.find((_brand, index) => brandCode(index) === code);
      const card: ChatCardPick | undefined = brand === undefined ? cards.get(code) : { kind: "brand", id: brand.brandId };
      return card === undefined ? [] : [{ code, card }];
    });
    // 收尾前重讀一次：查到之後被改的用最新的，刪掉的就是沒了。
    const found = wanted.length === 0 ? [] : await lookups.records(wanted.map(({ card }) => ({ kind: card.kind, id: card.id })));
    return wanted.map((entry, index) => ({ ...entry, record: found[index] ?? null }));
  };
  const toTarget = (record: ChatRecord, card?: ChatCardPick): ChatTarget => ({
    brandIds: record.brandIds,
    dealId: record.dealId,
    dealName: record.dealName,
    name: record.name,
    todoId: record.kind === "todo" ? record.id : "",
    draftId: record.draftId,
    dueDate: record.due,
    dueAt: record.dueAt,
    revision: record.revision,
    done: record.done,
    changed: card?.kind === "todo" && card.revision !== undefined && card.revision !== record.revision,
  });

  return {
    tools: [searchTodos, searchBrands, searchDeals, searchContacts, readHistory, searchWatches, searchCompanyInfoTool],
    looked: () => matches.length > 0 || read.size > 0 || showed,
    // 品牌清單連代號本來就在給模型的資料裡，不用查也指得到。
    known: (code) => cards.has(code) || seenBrands.has(code) || context.brands.some((_brand, index) => brandCode(index) === code),
    onlyOne: () => matches.some((match) => match.size === 1) && matches.every((match) => match.size <= 1),
    codeNamed(name) {
      const wanted = bare(name);
      const index = context.brands.findIndex((brand) => bare(brand.displayName) === wanted);
      return index >= 0 ? brandCode(index) : (named.get(wanted) ?? null);
    },
    async picked(card) {
      const [record] = await lookups.records([card]);
      const code = record === null || record === undefined ? null : recordCode(record);
      if (record === null || record === undefined || code === null) return null;
      sawBrands(record.brandIds);
      keep(maskPhones(record.name), record.brandIds);
      showed = true;
      return { code, kind: card.kind, id: card.id, target: toTarget(record, cards.get(code)) };
    },
    async optionCards(codes) {
      return new Map((await current(codes)).flatMap(({ code, card, record }) => (record === null ? [] : [[code, card] as const])));
    },
    queried: () => matches.length > 0 || read.size > 0 || companyQueried,
    records: () => [...records.values()],
    async shown(wanted) {
      if (wanted.length === 0) return [];
      showed = true;
      const current = await lookups.records(wanted);
      const counts = new Map<number, number>();
      return wanted.map((card, index): ChatShownEntry => {
        const order = (counts.get(card.turnsAgo) ?? 0) + 1;
        counts.set(card.turnsAgo, order);
        const at = { message: card.turnsAgo, order, kind: card.kind };
        const record = current[index] ?? null;
        const code = record === null ? null : recordCode(record);
        // 刪掉的也給代號、但解不回任何東西：模型照常指它，回話由程式寫。
        if (record === null || code === null) return { ...at, code: `x${index + 1}`, deleted: true };
        sawBrands(record.brandIds);
        const name = maskPhones(record.name);
        const deal = record.kind === "todo" ? maskPhones(record.dealName) : "";
        keep(name, record.brandIds);
        keep(deal, record.brandIds);
        return {
          ...at,
          code,
          name,
          ...(record.kind === "brand" || record.brandNames.length === 0 ? {} : { brand: record.brandNames.join("、") }),
          ...(deal === "" ? {} : { deal }),
          ...(record.kind === "todo" && record.due !== "" ? { due: record.due } : {}),
          ...(record.done ? { done: true } : {}),
        };
      });
    },
    async asked(todos) {
      if (todos.length === 0) return [];
      const found = await lookups.records(todos.map((todo) => ({ kind: "todo" as const, id: todo.todoId })));
      return todos.flatMap((todo, index): ChatAskedEntry[] => {
        const record = found[index] ?? null;
        const code = record === null ? null : recordCode(record);
        if (record === null || code === null) return [];
        sawBrands(record.brandIds);
        const name = maskPhones(record.name);
        const deal = maskPhones(record.dealName);
        keep(name, record.brandIds);
        keep(deal, record.brandIds);
        return [{
          code,
          name,
          ...(record.brandNames.length === 0 ? {} : { brand: record.brandNames.join("、") }),
          ...(deal === "" ? {} : { deal }),
          ...(record.due === "" ? {} : { due: record.due }),
          why: maskPhones(todo.why),
          buttons: todo.buttons,
        }];
      });
    },
    async targets(codes) {
      return new Map((await current(codes)).map(({ code, card, record }): [string, ChatTarget | null] => [code, record === null ? null : toTarget(record, card)]));
    },
    pick(raw) {
      const wanted = Array.isArray(raw) ? raw.filter((code): code is string => typeof code === "string") : [];
      // 只認這次查到或畫面上拿出過的代號；同一張只拿一次。
      const picked = [...new Set(wanted)].filter((code) => cards.has(code)).slice(0, MAX_CHAT_CARDS);
      // 總筆數看每張卡最後一次出現的那次查詢：模型先查寬、再縮小時以縮小的為準。
      const counted = new Set(picked.flatMap((code) => [...([...matches].reverse().find((set) => set.has(code)) ?? [])]));
      // 防資料錯：模型查全部只挑一張時，不能寫成「一共 6 件，這裡列 1 件」。
      const total = picked.length < MAX_CHAT_CARDS ? picked.length : Math.max(picked.length, counted.size);
      return { cards: picked.flatMap((code) => cards.get(code) ?? []), total };
    },
    historyBrands: () => [...read.values()],
    async sources(codes) {
      const wanted = codes.flatMap((code) => {
        const entry = entries.get(code);
        return entry === undefined ? [] : [{ code, entry }];
      });
      const brandIds = [...new Set(wanted.map(({ entry }) => entry.brandId))];
      const now = new Set((await Promise.all(brandIds.map((brandId) => lookups.history(brandId)))).flat().map(entryKey));
      return new Map(wanted.filter(({ entry }) => now.has(entryKey(entry))).map(({ code, entry }) => [code, entry] as const));
    },
    foundBrands: () => latestBrands,
    queriedCompanyInfo: () => companyQueried,
    companyInfoHits: () => companyHitTotal,
    companyInfoCodes: () => [...companyMap.keys()],
    async companyInfoEntries(codes) {
      if (codes.length === 0) return new Map();
      const wanted = [...new Set(codes.map((code) => code.trim()).filter((code) => code !== ""))];
      const wantedIds = wanted.flatMap((code) => {
        const seen = companyMap.get(code);
        return seen === undefined ? [] : [seen.infoId];
      });
      if (wantedIds.length === 0) return new Map();
      const liveList =
        lookups.companyInfoByIds !== undefined
          ? await lookups.companyInfoByIds(wantedIds)
          : lookups.companyInfo !== undefined
            ? await lookups.companyInfo("")
            : [];
      const byId = new Map(liveList.map((entry) => [entry.infoId, entry]));
      const result = new Map<string, CompanyInfoRecord>();
      for (const code of wanted) {
        const seen = companyMap.get(code);
        const live = seen === undefined ? undefined : byId.get(seen.infoId);
        if (live !== undefined) result.set(code, live);
      }
      return result;
    },
  };
}
