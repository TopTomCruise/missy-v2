# Missy V2 — Root Agent Rules

0. **畫面相關工作（示意稿與實作）開工前必讀 DESIGN.md 全文**：§0 設計核心原則為最高指導原則，與後文具體規格衝突時以具體規格為準。
@DESIGN.md

1. **Code Over Prose**：本倉禁止新增 `docs/adr/`、長篇自然語言規格書或「請注意不要…」警告散文。新防線必須落成編譯器型別、Linter / `checkRules` 或自動化測試；跨層取捨僅在 [`ARCHITECTURE.md`](ARCHITECTURE.md) 記單行理由。例外：各層 AGENTS.md 的「常見退修」短清單（見第 6 條）。
2. **Independent Verification Gate（實作與驗證分權）**：
   - 實作 Worker 不得靠削弱斷言或自寫同構假測試驗收；獨立驗證 Worker 須在不依賴實作內部細節下，以純記憶體參考模型（`*.oracle.test.ts`）、跨端黃金向量、安全濫用 Fixtures（Prompt Injection／跨租戶竄改／舊版簽章重放）與裝置流暢度探針驗收。
   - 退修只認「跑出紅燈的可重現測試、靜態架構/Lint 違規或實測效能超標證據」，禁止無證據的空口挑刺。
3. **Scoped Layer Rules（跨層與子目錄必讀）**：
   - 跨平台視覺 Token、動效物理、元件禁令與 6 大業務區塊地圖：[`DESIGN.md`](DESIGN.md)
   - 跨端 API、WebSocket、同步衝突、向後相容與測試向量：[`contract/AGENTS.md`](contract/AGENTS.md)
   - 雲端多租戶、認證/OAuth 保險箱、AI Harness、成本熔斷與維運：[`cloud/AGENTS.md`](cloud/AGENTS.md)
   - 手機端 UI、本地私密金庫、0ms 樂觀更新、舊倉零件移植與 v0 並存：[`android/AGENTS.md`](android/AGENTS.md)
4. **Environment & Secrets Safety**：預設僅操作 `local` 模擬環境；未獲 Tom 當次明確授權，嚴禁部署正式環境、觸碰真實客戶資料或提交任何金鑰／PII。
5. **分工（Tom 定，不開 fast）**：
   - Andrj：統籌、示意稿審查、合併。
   - 程式審查（過了才合併，按改動路徑分）：動到 `contract/`、`cloud/`、手機資料層／同步／本地金庫，或跨層＝Codex `gpt-6.3-astra` medium（含架構、API、安全審查）；只動 Compose 畫面＝Antigravity Neon high。
   - `deepseek-v4.1-flash` max：opencode2 做示意稿與畫面，Pi 做其餘程式與真模型驗收。
   - Antigravity Neon：medium 驗模擬器（備援 `gpt-6.1-terra`），high 做模型評測、部署。Astra 與 Neon high 互為備援。
   - Tom：選示意稿、實機、重大決定。
6. **退修教訓**：能轉成測試或 Lint 就轉。轉不了的，由統籌在合併時寫進該層 AGENTS.md 的「常見退修」清單：一行一條、附退修 PR 連結、上限 10 條；同一錯第 3 次出現就改成測試；滿 10 條先刪最久沒再犯的。示意稿的退修寫進 DESIGN.md。執行者不自己改這份清單。
