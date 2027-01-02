import { describe, expect, it } from "vitest";

import { findSemanticKeywordPatterns, semanticKeywordProblems } from "../scripts/noKeywordSemantic.mjs";

/**
 * 票 #499：自動檢查必須抓得到舊版 chatClaims.ts / chatOptions.ts / briefPlan.ts / chatProtocol.ts
 * 的中文語意關鍵字規則，同時對白名單資料檢查（日期、電話遮蔽、Email／網址、數字出處、代碼）0 誤擋。
 * 註：Cloudflare Workers Vitest 不支援 child_process，這裡內嵌原版 `bc6c9fb8` 的關鍵片段；
 * `cloud/scripts/noKeywordSemantic.mjs` 另由 `node --test` 對真實 `git show bc6c9fb8:...` 驗證。
 */
describe("noKeywordSemantic 自動檢查（票 #499）", () => {
  it("抓得到原版 chatClaims.ts 的語意關鍵字規則", () => {
    const oldChatClaims = `
const ACTION_WORD = /新增|建|加|開始|開啟|開好|打開|錄|收音|更新|刪|移除|改|寄|記|存|弄|列入|放進|寫入|登記|設定|處理|完成|搞定|好了|在[^，,。]*清單|清單[^，,。]*了/;
const RESULT_WORD = /已|了(?!解)|完成|成功|搞定|好了|正在/;
const INVITING = /想|要|請|可以|能|如果|還是|需要|是否/;
export const DECLINING = /不能|不會|不行|不了|不到|不在|不支援|還不|無法|沒辦法|沒有辦法|自己/;
const NOTED_TODO = /記(?:成|為|進|到|下)?待辦/;
const CAPABILITY = /新增品牌(?=[、或和與及。！!]|$)/;
`;
    const hits = findSemanticKeywordPatterns(oldChatClaims);
    expect(hits.length).toBeGreaterThanOrEqual(5);
    expect(semanticKeywordProblems("src/chatClaims.ts", oldChatClaims)).toHaveLength(1);
  });

  it("抓得到原版 chatOptions.ts / briefPlan.ts / chatProtocol.ts 的語意正則", () => {
    const oldOptions = `
const WHICH_RECORD = /哪(?:一)?(?:家|位|筆|件|案|張)|哪(?:一)?個(?:品牌|商機|案|客戶|聯絡人|窗口|待辦|[？?]|$)|哪一個(?:呢)?[？?]/;
const CONFIRMING = /(?:要|確定|確認|是否)[^，。？?]{0,10}(?:寄出|寄給|寄嗎|刪除|刪掉|移除|送出)/;
const CONFIRM_LABEL = /^(?:確定|確認|立即|直接)?(?:寄出|刪除|刪掉|移除|送出)(?:吧|它|這封|這筆|信)?$/;
`;
    expect(semanticKeywordProblems("src/chatOptions.ts", oldOptions)).toHaveLength(1);

    const oldBrief = `
const NOT_REPLIED = new RegExp(
  [
    "[沒未]有?回[覆應信音訊]?(?![報診款收國購饋簽去來])",
    "[沒未無][^，。；！？、,;!?「」]{0,6}?(?:回覆|回應|回信|回音|回訊|回話|答覆|下文|消息|音訊)",
    "不回[覆應信訊]|已讀不回|音訊全無|石沉大海",
  ].join("|"),
);
const repeatsTodo = (reason, todo) => todo.overdueDays > 0 && /逾期|過期/.test(reason);
`;
    expect(findSemanticKeywordPatterns(oldBrief).length).toBeGreaterThanOrEqual(2);
    expect(semanticKeywordProblems("src/briefPlan.ts", oldBrief)).toHaveLength(1);

    const oldProtocol = `
function onlyNamed(name, asked) {
  return !(/[？?]|嗎/.test(asked) && /品牌|聯絡人|商機|待辦|名|哪一|什麼事/.test(asked));
}
`;
    expect(semanticKeywordProblems("src/chatProtocol.ts", oldProtocol)).toHaveLength(1);
  });

  it("新檔案新增中文語意關鍵字規則會被擋下", () => {
    expect(semanticKeywordProblems("src/newHelper.ts", "const RE = /已新增|已改好|搞定|完成/;")).toHaveLength(1);
    expect(semanticKeywordProblems("src/newHelper.ts", 'const RE = new RegExp(["沒回覆", "已讀不回"].join("|"));')).toHaveLength(1);
    expect(semanticKeywordProblems("src/newHelper.ts", "const ASK = /哪一家|哪一個|要不要寄出/;")).toHaveLength(1);
  });

  it("新檔案新增非正則字串語意比對（.includes / 關鍵字陣列 .some）也會被擋下", () => {
    expect(semanticKeywordProblems("src/newHelper.ts", 'if (text.includes("已讀不回")) return false;')).toHaveLength(1);
    expect(semanticKeywordProblems("src/newHelper.ts", 'if (note.includes("還沒確定")) return null;')).toHaveLength(1);
    expect(semanticKeywordProblems("src/newHelper.ts", 'if (["已寄", "完成", "搞定"].some((w) => text.includes(w))) return true;')).toHaveLength(1);
    expect(semanticKeywordProblems("src/newHelper.ts", 'if (["沒回覆", "未回覆"].includes(label)) return false;')).toHaveLength(1);
  });

  it("非正則合法資料檢查與顯示格式 0 誤擋", () => {
    const safeSamples = [
      'if (url.includes("〔電話")) return { said: "blocked" };',
      'if (url.includes("?token=")) return null;',
      'if (!digits.includes("十")) return 0;',
      'const title = watch.contactLabel.includes("回信") ? watch.contactLabel : `${watch.contactLabel}回信`;',
      'if (["上午", "下午", "晚上"].includes(period)) return period;',
    ];
    for (const sample of safeSamples) {
      expect(semanticKeywordProblems("src/newDataCheck.ts", sample), sample).toEqual([]);
    }
  });

  it("白名單資料檢查（日期、電話遮蔽、Email／網址、數字出處、代碼）0 誤擋", () => {
    const whitelistSamples = [
      "const DATE = /^\\d{4}-\\d{2}-\\d{2}$/;",
      "const PHONE_CODE = /^〔電話\\d+〕$/;",
      "const ORIG_PHONE = /〔原號碼(\\d+)〕/g;",
      "const PHONE_URL = /〔電話網址(\\d+)〕/g;",
      "const MONEY_BEFORE = /(?:\\$|NT|預算|金額|價格?)[ ]{0,2}$/;",
      "const MONEY_AFTER = /^[ ]{0,2}(?:元|萬|千|塊|%)/;",
      "const EMAIL = /[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*/g;",
      "const LINK = /https?:|www\\.|[\\w.+-]+@[\\w-]+\\.[a-z]{2,}/i;",
      "const DIGITS = /\\d+(?:\\.\\d+)?/g;",
      "const RECORD_CODE = /^[btdpx]\\d+$/;",
      "const PAGE_HEADER = /^第\\s\\d+\\s頁・/;",
      "const SPEAKER = /^講者\\s*\\d+$/;",
      "const SOURCE = /^出處：(?:[a-z0-9-]+\\.)+[a-z0-9-]{2,}/m;",
      "const PERIOD = /上午|早上|清晨|凌晨|中午|下午|傍晚|晚上|夜間|半夜/g;",
    ];
    for (const sample of whitelistSamples) {
      expect(semanticKeywordProblems("src/newDataCheck.ts", sample), sample).toEqual([]);
    }
  });
});
