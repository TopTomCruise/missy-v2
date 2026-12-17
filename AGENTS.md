# Missy V2 — Root Agent Rules

0. **畫面相關工作（示意稿與實作）開工前必讀 DESIGN.md 全文**：§0 設計核心原則為最高指導原則，與後文具體規格衝突時以具體規格為準。
@DESIGN.md

1. **Code Over Prose**：本倉禁止新增 `docs/adr/`、長篇自然語言規格書或「請注意不要…」警告散文。新防線必須落成編譯器型別、Linter / `checkRules` 或自動化測試；跨層取捨僅在 [`ARCHITECTURE.md`](ARCHITECTURE.md) 記單行理由。例外：各層 AGENTS.md 的「常見退修」短清單（見第 6 條）。
2. **Independent Verification Gate（實作與驗證分權）**：
   - 實作 Worker 不得靠削弱斷言或自寫同構假測試驗收；獨立驗證 Worker 須在不依賴實作內部細節下，以純記憶體參考模型（`*.oracle.test.ts`）、跨端黃金向量、安全濫用 Fixtures（Prompt Injection／跨租戶竄改／舊版簽章重放）與裝置流暢度探針驗收。
   - 退修只認「跑出紅燈的可重現測試、靜態架構/Lint 違規或實測效能超標證據」，禁止無證據的空口挑刺。
3. **Scoped Layer Rules（必讀）**：
   - 視覺、動效與元件：[`DESIGN.md`](DESIGN.md)
   - 跨端 API、同步與相容：[`contract/AGENTS.md`](contract/AGENTS.md)
   - 雲端、認證、AI 與成本：[`cloud/AGENTS.md`](cloud/AGENTS.md)
   - 手機 UI、本地金庫、v0 零件移植：[`android/AGENTS.md`](android/AGENTS.md)
4. **Environment & Secrets Safety**：預設僅操作 `local` 模擬環境；未獲 Tom 當次明確授權，嚴禁部署正式環境、觸碰真實客戶資料或提交任何金鑰／PII。
5. **分工（Tom 定，不開 fast）**：
   - Andrj：統籌、示意稿審查、合併。
   - 程式審查（過了才合併；派工時按出錯後果定級，完成後照 diff 核對，只升不降）：
     - 同步、本機資料、`contract/`、登入權限、寄送、刪除或跨層＝單一 Codex `gpt-6.3-astra` medium 依序做兩軸，經 Andrj 轉交。
     - 其餘（畫面、prompt、單一小功能）＝Antigravity Neon high（沒額度或不可用時 Claude Sonnet high 備用）：執行者直接交審、直接退修，兩輪未過交 Andrj。
     - 只改文件、純文字或測試＝CI 綠即可。
   - `deepseek-v4.1-flash` max：opencode2 做示意稿與畫面，Pi 做其餘程式與真模型驗收。
   - Antigravity Neon：medium 驗模擬器（備援 `gpt-6.1-terra`），high 做模型評測、部署。Astra 與 Neon high 互為備援。
   - Tom：選示意稿、實機、重大決定。
6. **退修教訓**：能轉成測試或 Lint 就轉。轉不了的，由統籌在合併時寫進該層 AGENTS.md 的「常見退修」清單：一行一條、附退修 PR 連結、上限 10 條；同一錯第 3 次出現就改成測試；滿 10 條先刪最久沒再犯的。示意稿的退修寫進 DESIGN.md。執行者不自己改這份清單。
7. **技能（幫你做對，不是過關條件）**：小改直接改，不用讀：改字、改樣式、審查已指出確切位置的返工。其他工作動手前用讀檔工具打開 `.agents/skills/<名稱>/SKILL.md`，它們不會自動載入；發現不適用就不硬套，回報寫一句。
   - 新增或改行為：`tdd`、`principle-test-behavior-not-implementation`，一次一個情境，先紅後綠。
   - 修原因不明的錯：`diagnosing-bugs`，先有會紅的重現。
   - 同步、佇列、背景工作、寄送：`principle-make-operations-idempotent`。
   - TypeScript 新功能或重構：`typescript-best-practices`。
   - 審查：`code-review`，需求與規範兩軸分開寫。
   - 回報完成前：`principle-prove-it-works`。
   與 `code-review`、`tdd` 衝突時以技能原文為準；無法委派時回報寫明沒做的步驟，不得聲稱已獨立審查。PR 說明寫「票：#號碼」和「技能：用過的名稱」，沒用就寫「技能：無，小改」；漏寫只提醒，擋合併的是測試、Lint 和審查。
