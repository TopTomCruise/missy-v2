/**
 * 票 #419：對話給模型的工具。查詢只讀；模型只看得到短代號，卡片由代號換回這次查到的那一筆。
 * 參數給得寬鬆（全部選填），看不懂的值丟錯誤訊息給模型讓它改。
 */
import type { TodoHit, TodoQuery } from "./chatLookups";
import type { ChatContext } from "./chatProtocol";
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
}

export interface ChatCardPick {
  readonly kind: "todo";
  readonly id: string;
  readonly dealId: string;
  readonly draftId: string;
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

export interface ChatLookupSession {
  readonly tools: readonly ChatQueryTool[];
  /** 有沒有真的查到過資料（查成功一次就算）。 */
  queried(): boolean;
  pick(codes: unknown): ChatPicks;
}

export const MAX_CHAT_CARDS = 5;
/** 一次查詢給模型看幾筆；總數另外寫。 */
const MAX_LISTED = 20;

const text = { type: "string" } as const;

export const FINISH_TOOL: ChatToolSpec = {
  name: "finish",
  description: "回答使用者、交出要做的動作與要拿出的卡片。不用查資料就直接呼叫這個；查完也用這個收尾。只能單獨呼叫。",
  parameters: {
    type: "object",
    properties: {
      reply: { type: "string", description: "對他說的一句話；沒有要說的給空字串" },
      actions: { type: "array", items: { type: "object" }, description: '要做的動作：[{"action":"動作名稱","fields":{}}]；沒有就空陣列' },
      cards: { type: "array", items: text, description: "要拿出的卡片：查詢結果裡的代號（例如 t1），最多 5 個；沒有就空陣列" },
    },
    // 防資料錯：不必填時真模型會整個漏掉 actions（要新增的事就沒了）或 cards。
    required: ["reply", "actions", "cards"],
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

export function chatLookupSession(context: ChatContext, lookups: ChatLookups): ChatLookupSession {
  const codes = new Map<string, string>(); // todoId → 代號
  const cards = new Map<string, ChatCardPick>(); // 代號 → 卡片
  const matches: ReadonlySet<string>[] = []; // 每次查詢符合的全部代號

  const codeOf = (hit: TodoHit): string => {
    const known = codes.get(hit.todoId);
    if (known !== undefined) return known;
    const code = `t${codes.size + 1}`;
    codes.set(hit.todoId, code);
    cards.set(code, { kind: "todo", id: hit.todoId, dealId: hit.dealId, draftId: hit.draftId });
    return code;
  };

  const searchTodos: ChatQueryTool = {
    spec: SEARCH_TODOS,
    progress: "正在查待辦",
    async run(args) {
      const wanted = given(args["brandCode"]);
      const brand = context.brands.find((_brand, index) => brandCode(index) === wanted);
      if (wanted !== "" && brand === undefined) throw new Error(`沒有「${wanted}」這個品牌代號，要用 brands 裡的 code`);
      const keyword = given(args["keyword"]);
      const dueFrom = dateArg(args, "dueFrom");
      const dueTo = dateArg(args, "dueTo");
      const hits = await lookups.todos({
        ...(brand === undefined ? {} : { brandId: brand.brandId }),
        ...(keyword === "" ? {} : { keyword }),
        ...(dueFrom === undefined ? {} : { dueFrom }),
        ...(dueTo === undefined ? {} : { dueTo }),
        status: choice(args, "status", ["open", "done"]),
        order: choice(args, "order", ["asc", "desc"]),
      });
      matches.push(new Set(hits.map(codeOf)));
      return {
        total: hits.length,
        todos: hits.slice(0, MAX_LISTED).map((hit) => ({
          code: codeOf(hit),
          text: maskPhones(hit.text),
          ...(hit.dueDate === "" ? {} : { due: hit.dueDate }),
          ...(hit.brandName === "" ? {} : { brand: hit.brandName }),
          ...(hit.dealName === "" ? {} : { deal: maskPhones(hit.dealName) }),
          ...(hit.suggested ? { suggested: true } : {}),
        })),
      };
    },
  };

  return {
    tools: [searchTodos],
    queried: () => matches.length > 0,
    pick(raw) {
      const wanted = Array.isArray(raw) ? raw.filter((code): code is string => typeof code === "string") : [];
      // 只認這次查到的代號；同一張只拿一次。
      const picked = [...new Set(wanted)].filter((code) => cards.has(code)).slice(0, MAX_CHAT_CARDS);
      // 總筆數看每張卡最後一次出現的那次查詢：模型先查寬、再縮小時以縮小的為準。
      const counted = new Set(picked.flatMap((code) => [...([...matches].reverse().find((found) => found.has(code)) ?? [])]));
      // 防資料錯：模型查全部只挑一張時，不能寫成「一共 6 件，這裡列 1 件」。
      const total = picked.length < MAX_CHAT_CARDS ? picked.length : counted.size;
      return { cards: picked.flatMap((code) => cards.get(code) ?? []), total };
    },
  };
}
