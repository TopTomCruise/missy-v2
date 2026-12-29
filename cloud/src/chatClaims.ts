/**
 * 對話回話的過濾（票 #374、#419、#420）：清單上沒有、或手機還沒做成的事，Missy 不可以說做了。
 */
import { CHAT_CATALOG, type ChatPlannedAction } from "./chatProtocol";

/**
 * 做完的話只能由手機依實際結果寫。模型的說法列不完，所以反著守：
 * 講到動作的一段，只有看得出是提問、做不到或邀請時才留下。
 */
const ACTION_WORD = /新增|建|加|開始|開啟|開好|打開|錄|收音|更新|刪|移除|改|寄|記|存|弄|列入|放進|寫入|登記|設定|處理|完成|搞定|好了|在[^，,。]*清單|清單[^，,。]*了/;
/** 出現這些就是在講結果，「想、要、可以」之類的字救不回來。 */
const RESULT_WORD = /已|了(?!解)|完成|成功|搞定|好了|正在/;
const INVITING = /想|要|請|可以|能|如果|還是|需要|是否/;
export const DECLINING = /不能|不會|不行|不了|不到|不在|不支援|還不|無法|沒辦法|沒有辦法|自己/;
/** 「先幫你記成待辦」：這一則真的要記待辦時是實話，手機接著就寫。 */
const NOTED_TODO = /記(?:成|為|進|到|下)?待辦/;
/** 「新增品牌」後面不接名字＝在介紹能做什麼，不是在說某一家。 */
const CAPABILITY = /新增品牌(?=[、或和與及。！!]|$)/;

/** 品牌名裡的字（建、記、清單…）不是動作：比對前先遮掉已知的名字。 */
function claimsDone(clause: string, brandNames: readonly string[], notesTodo: boolean): boolean {
  const masked = withoutNames(clause, brandNames);
  if (!ACTION_WORD.test(masked) || /[？?]$|嗎/.test(masked) || DECLINING.test(masked)) return false;
  if (notesTodo && NOTED_TODO.test(masked) && !RESULT_WORD.test(masked)) return false;
  return RESULT_WORD.test(masked) || !(INVITING.test(masked) || CAPABILITY.test(masked));
}

/** 一句裡點名三樣以上能做的事、又沒有講結果：是在介紹能力，逗號切開的每一段都不算宣稱。 */
const listsCapabilities = (sentence: string): boolean =>
  !RESULT_WORD.test(sentence) && CHAT_CATALOG.filter((entry) => sentence.includes(entry.label)).length >= 3;

/** 「建議、參加、增加、記錄、記得」裡的字不是在做事。 */
const ADD = "(?<![參增追])加";
const BUILD = "建(?!議)";
const NOTE = "記(?![得錄者])";

/** Missy 講自己：「我／幫你／替你」，中間可以夾「已經、先、把…」（「幫我記的」是在講他自己）。 */
const SELF = "(?:(?<![幫替給讓叫請跟])我|幫你|替你)(?:已經|已|先|也|都|剛剛|剛|就|正在|這邊|幫你|替你|把[^，,。]{0,12}?)*";
/** 清單上沒有任何動作做得到的那幾個字（票 #420）。 */
const NO_TOOL = "寄|刪|移除";
const NO_TOOL_WORD = new RegExp(NO_TOOL);
const SELF_NO_TOOL = new RegExp(`${SELF}(?:${NO_TOOL})`);
const SELF_DID = new RegExp(
  SELF +
    `(?:新增|${BUILD}|加|開始|開啟|開好|打開|錄|收音|更新|刪|移除|改|寄|${NOTE}|存|弄|列入|放進|寫入|登記|設定|處理|搞定|完成|送|排(?!在))`,
);
const DONE_SUFFIX = /[加建記改開弄](?:好|進去|下來)/;

/** 這一輪的動作用哪些動詞講結果。 */
const ACTION_VERBS: Readonly<Record<ChatPlannedAction["action"], string>> = {
  "todo.add": `新增|${ADD}|${NOTE}|${BUILD}|列入|放進`,
  "todo.changeDue": "改(?!版)|調|延|提前",
  "brand.create": `新增|${ADD}|${BUILD}`,
  "contact.create": `新增|${ADD}|${BUILD}`,
  "deal.create": `新增|${ADD}|${BUILD}|開(?![會始])`,
  "brand.rename": "改(?!版)",
  "recording.start": "開始|開啟|打開|開好|(?<![紀記])錄",
  "dealUpdate.submit": "更新|送出",
  "watch.create": "盯|追蹤|提醒",
  "profile.show": "列出",
  "profile.update": "改(?!版)|更新|記住|記下",
};

/** 遮掉名字裡的字再比；長的先遮，短名不會把長名切開。 */
const withoutNames = (clause: string, names: readonly string[]): string =>
  [...names]
    .sort((a, b) => b.length - a.length)
    .reduce((text, name) => (name.length < 2 ? text : text.replaceAll(name, "〇")), clause);

const clausesOf = (reply: string): string[] => reply.match(/[^，,。！!？?；;\n]+[，,。！!？?；;]*/g) ?? [];

const tidy = (clauses: readonly string[]): string => clauses.join("").replace(/[，,；;]$/, "。");

/**
 * 查過資料的那一句（票 #419）：事實照模型說，「已完成」「已寄出」是在講資料；只拿掉
 * Missy 說自己做完的、以及用這一輪動作的動詞講結果的那一小段。分不出來就留著。
 * `names` 是品牌名和這次查到的商機、待辦、聯絡人文字：裡面的字（建置、加盟）不是動作。
 */
export function withoutDoneTalk(reply: string, names: readonly string[], actions: readonly ChatPlannedAction[]): string {
  const verbs = actions.map((action) => ACTION_VERBS[action.action]).join("|");
  const claimed = (clause: string): boolean => {
    const masked = withoutNames(clause, names);
    if (/[？?]$|嗎/.test(masked) || DECLINING.test(masked)) return false;
    const resulted = RESULT_WORD.test(masked) || DONE_SUFFIX.test(masked);
    if (!resulted) return false;
    // 「你上週加過的」是在講他做過的事；「加到你的待辦」的你不是做事的人。
    return SELF_DID.test(masked) || (verbs !== "" && new RegExp(verbs).test(masked) && !/(?<![幫替到進])你(?!的)/.test(masked));
  };
  const clauses = clausesOf(reply);
  const kept = clauses.filter((clause) => !claimed(clause));
  return kept.length === clauses.length ? reply : tidy(kept);
}

/**
 * 每一筆都寫成功手機才顯示的那句（票 #420）：講這一輪動作的話到時候是真的，照留；
 * 只拿掉清單上這一輪沒有的動作宣稱（寄出、刪除這類）。
 */
export function withoutUnbacked(reply: string, names: readonly string[], actions: readonly ChatPlannedAction[], queried: boolean): string {
  const verbs = new RegExp(actions.map((action) => ACTION_VERBS[action.action]).join("|"));
  const notesTodo = actions.some((action) => action.action === "todo.add");
  const unbacked = (clause: string): boolean => {
    const masked = withoutNames(clause, names);
    if (verbs.test(masked)) return false;
    if (!queried) return claimsDone(clause, names, notesTodo);
    if (/[？?]$|嗎/.test(masked) || DECLINING.test(masked)) return false;
    return SELF_DID.test(masked) && (RESULT_WORD.test(masked) || DONE_SUFFIX.test(masked));
  };
  const clauses = clausesOf(reply);
  const kept = clauses.filter((clause) => !unbacked(clause));
  return kept.length === clauses.length ? reply : tidy(kept);
}

/** 照抄的內容：在引號裡，或前面先講了「記、加」而中間沒有另起一件事。「已寄合約，也記下了」不是。 */
const withoutCopies = (clause: string, copies: readonly string[]): string =>
  copies.reduce((text, copy) => {
    const unquoted = text.replaceAll(`「${copy}」`, "〇");
    const at = unquoted.indexOf(copy);
    const cited = at >= 0 && /[記加列放建開](?:[下好]了?|了)?[^已了也並又]*$/.test(unquoted.slice(0, at));
    return cited ? unquoted.replace(copy, "〇") : unquoted;
  }, clause);

/**
 * 寄出、刪除、移除清單上沒有（票 #420）：和做得到的事講在同一段也拿掉。查過資料的那一輪只拿掉
 * Missy 講自己的（「報價單 12/20 已寄出」是資料）；沒查的整段看，`copies` 是這一輪要寫進去的字。
 */
export function withoutNoTool(reply: string, brandNames: readonly string[], actions: readonly ChatPlannedAction[], queried: boolean): string {
  const copies = actions.flatMap((action) =>
    action.action === "todo.add" ? [action.text] : action.action === "deal.create" ? [action.shortName] : [],
  );
  const claimed = (clause: string): boolean => {
    const masked = withoutNames(clause, brandNames);
    if (/[？?]$|嗎/.test(masked) || DECLINING.test(masked)) return false;
    const about = SELF_NO_TOOL.test(masked) || (!queried && NO_TOOL_WORD.test(withoutCopies(masked, copies)));
    return about && (RESULT_WORD.test(masked) || !INVITING.test(masked));
  };
  const clauses = clausesOf(reply);
  const kept = clauses.filter((clause) => !claimed(clause));
  return kept.length === clauses.length ? reply : tidy(kept);
}

/** 只留提問和做不到的那幾段：陳述句裡的「好、我會注意」這類答應都不留。 */
export const askedOrDeclined = (reply: string): string =>
  tidy(clausesOf(reply).filter((clause) => /[？?]|嗎/.test(clause) || DECLINING.test(clause)));

/** 查到的答案接上手機要補的那句；要補的是提問時，原句裡的提問拿掉（整段只問一個）。 */
export function followedBy(spoken: string, added: string): string {
  const facts = /[？?]/.test(added) ? clausesOf(spoken).filter((clause) => !/[？?]|嗎/.test(clause)).join("") : spoken;
  const said = facts.replace(/[，,；;]$/, "");
  return `${said === "" || /[。！!？?]$/.test(said) ? said : `${said}。`}${added}`;
}

/** 沒有宣稱就照原句；有的話只留下提問與做不到，連「好的」這類附和也一起拿掉。 */
export function withoutClaims(reply: string, brandNames: readonly string[], notesTodo: boolean): string {
  if ((reply.match(/[^。！!？?]+/g) ?? []).every(listsCapabilities)) return reply;
  const clauses = clausesOf(reply);
  if (!clauses.some((clause) => claimsDone(clause, brandNames, notesTodo))) return reply;
  const kept = clauses.filter(
    (clause) =>
      !claimsDone(clause, brandNames, notesTodo) &&
      (/[？?]|嗎/.test(clause) || DECLINING.test(clause) || (notesTodo && NOTED_TODO.test(clause))),
  );
  return tidy(kept);
}
