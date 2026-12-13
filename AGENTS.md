# Missy V2 — Root Agent Rules

0. **畫面相關工作（示意稿與實作）開工前必讀 DESIGN.md 全文**：§0 設計核心原則為最高指導原則，與後文具體規格衝突時以具體規格為準。
@DESIGN.md

1. **Code Over Prose**：本倉禁止新增 `docs/adr/`、長篇自然語言規格書或「請注意不要…」警告散文。新防線必須落成編譯器型別、Linter / `checkRules` 或自動化測試；跨層取捨僅在 [`ARCHITECTURE.md`](ARCHITECTURE.md) 記單行理由。
2. **Independent Verification Gate（實作與驗證分權）**：
   - 實作 Worker 不得靠削弱斷言或自寫同構假測試驗收；獨立驗證 Worker 須在不依賴實作內部細節下，以純記憶體參考模型（`*.oracle.test.ts`）、跨端黃金向量、安全濫用 Fixtures（Prompt Injection／跨租戶竄改／舊版簽章重放）與裝置流暢度探針驗收。
   - 退修只認「跑出紅燈的可重現測試、靜態架構/Lint 違規或實測效能超標證據」，禁止無證據的空口挑刺。
3. **Scoped Layer Rules（跨層與子目錄必讀）**：
   - 跨平台視覺 Token、動效物理、元件禁令與 6 大業務區塊地圖：[`DESIGN.md`](DESIGN.md)
   - 跨端 API、WebSocket、同步衝突、向後相容與測試向量：[`contract/AGENTS.md`](contract/AGENTS.md)
   - 雲端多租戶、認證/OAuth 保險箱、AI Harness、成本熔斷與維運：[`cloud/AGENTS.md`](cloud/AGENTS.md)
   - 手機端 UI、本地私密金庫、0ms 樂觀更新、舊倉零件移植與 v0 並存：[`android/AGENTS.md`](android/AGENTS.md)
4. **Environment & Secrets Safety**：預設僅操作 `local` 模擬環境；未獲 Tom 當次明確授權，嚴禁部署正式環境、觸碰真實客戶資料或提交任何金鑰／PII。
5. **分工（Tom 2026-12-13 定；全部不開 fast，表上沒有的角色先問 Tom）**：

| 工作 | 負責 |
|---|---|
| 統籌、架構、派工、合併 main | Andrj |
| 示意稿審查 | Andrj |
| 程式審查（不分大小，合併前必過） | Codex `gpt-6.2-sol` high；剩 1% 額度改 Antigravity Neon high |
| 示意稿、Android 畫面 | opencode2 `deepseek-v4.1-flash` max |
| 非畫面程式、真模型驗收 | Pi `deepseek-v4.1-flash` max |
| 模擬器驗收 | Antigravity Neon medium；沒額度改 Codex `gpt-6.1-terra` |
| 安全審查、模型評測、部署 | Antigravity Neon high；沒額度改 Codex `gpt-6.2-sol` high |
| 選示意稿、Pixel 7 實測、重大決定 | Tom |
