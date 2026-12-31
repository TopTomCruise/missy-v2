// 票 #405：請求本文只在 src/body.ts 讀與解析。解析器的例外訊息帶本文內容，丟出去會進紀錄。
//
// 各檔目前還有的直接解析都是「資料庫欄位、DO 的回傳值、上游回應、token」，不是請求本文。
// 數量只准少不准多：要解析請求本文就走 body.ts；真的是別的資料，改這張表並在 PR 說明寫是什麼。
export const PARSE_BUDGET = {
  "src/app.ts": 3, // 自己 DO 回傳的分段 JSON（不是請求本文）
  "src/asyncTranscription.ts": 1, // 自己 DO 回傳的草稿 JSON
  "src/asyncTranscriptionStore.ts": 2, // 資料庫欄位（draft_context_json、segments_json）
  "src/careItemSql.ts": 2, // 資料庫欄位（brand_fact.source_json、base_source_json）
  "src/legacySegmentUpload.ts": 2, // 自己 DO 回傳的分段 JSON（不是請求本文）
  "src/segmentSubmission.ts": 2, // 自己 DO 回傳的分段 JSON（不是請求本文）
  "src/auth.ts": 1,
  "src/companyInfo.ts": 1, // 資料庫欄位（待確認選項）
  "src/companyInfoManage.ts": 1, // 自己寫的回執（刪除滿 30 天時清掉裡面的內文）
  "src/dealExpectedClose.ts": 4, // 上一版欄位（資料庫）、自己寫的回執（寫入端點回應與清原句）
  "src/dealCloseView.ts": 1, // 資料庫欄位（deal_expected_close.previous_json）
  "src/dealProgress.ts": 4, // 資料庫欄位（忽略清單、確認前的樣子）、自己寫的回執
  "src/dealProgressCandidates.ts": 3, // 資料庫欄位（條件的值）與自己寫的回執
  "src/dealUpdateApply.ts": 1,
  "src/draftAutoActions.ts": 3, // 回執與草稿 JSON（自己寫的回應與 DO 回傳值）
  "src/dealStageAuto.ts": 1, // 自己寫的復原回執 JSON（清掉到期的階段原句）
  "src/dealUpdateProgress.ts": 3, // 資料庫欄位（已記下的值）與自己剛編碼的值；模型輸出在呼叫端就解析好了
  "src/draftEvidence.ts": 3,
  "src/draftNaming.ts": 2, // 資料庫欄位（draft.name_fixes_json、letter.ownership_json）
  "src/google.ts": 1,
  "src/gmailStore.ts": 1, // 資料庫欄位（授權範圍清單）
  "src/mailStore.ts": 1, // 資料庫欄位（候選品牌清單）
  "src/privateDeletion.ts": 1,
  "src/receiptQuotes.ts": 1, // 資料庫回執欄位（自己寫的回執，清掉到期原句）
  "src/providers/callJudgement.ts": 2,
  "src/providers/fcm.ts": 3,
  "src/providers/openkodo.ts": 2,
  "src/providers/profileAudio.ts": 2, // 上游回應本體與模型回的 JSON（不是請求本文）
  "src/rows.ts": 1,
  "src/receiptEntity.ts": 1, // 自己寫的回執
  "src/watches.ts": 1, // 資料庫欄位（合併前上一版追蹤內容，給復原只退回那一步用）
  "src/workspace-do.ts": 32,
  "src/workspaceTodos.ts": 3, // 待辦 JSON 欄位與自己寫的回執（從 workspace-do 搬出）
};

// 每條路由把 DO 回的 JSON 原樣轉出去的固定寫法，不算（解析的是自己寫出去的東西）。
const PASS_THROUGH = /jsonResponse\(JSON\.parse\((?!raw)/g;
const DIRECT_PARSE = /\b(?:JSON\.parse|fromJson|fromJsonString)\s*\(/g;
const DIRECT_READ = /\breq(?:\.raw)?\.(?:json|text|formData|blob)\s*\(/;

export function parseProblems(rel, source) {
  if (rel === "src/body.ts") return [];
  const problems = [];
  if (DIRECT_READ.test(source)) {
    problems.push(`${rel}: 直接讀請求本文；請用 src/body.ts 的 readText 與 parse／check 函式`);
  }
  const count = source.replace(PASS_THROUGH, "jsonResponse(stored(").match(DIRECT_PARSE)?.length ?? 0;
  const allowed = PARSE_BUDGET[rel] ?? 0;
  if (count > allowed) {
    problems.push(`${rel}: 直接呼叫 JSON.parse／fromJson ${count} 處，超過 ${allowed}；請求本文請走 src/body.ts`);
  }
  return problems;
}
