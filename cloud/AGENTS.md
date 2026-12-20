# Cloud Backend, Auth, AI Safety & Ops Rules (`cloud/`)

技術棧：Cloudflare Workers + Hono + Durable Objects + Strict TypeScript（禁 `any`，所有實體與租戶 ID 強制使用 Branded Types）。

## 1. 認證、租戶邏輯隔離與第三方 OAuth 保險箱
- **Auth-Derived Workspace Only**：`WorkspaceContext` 僅由認證 Middleware 驗簽 Session/JWT 後建構；所有存储、RAG、佇列與 DO 存取介面必收 `WorkspaceContext`，禁止接受裸字串 `workspaceId`。
- **Logical Tenant Isolation**：租戶隔離靠每 Workspace 獨立 `WorkspaceDO` 儲存與 `WorkspaceContext` 型別邊界，不是專用主機或專用資料庫實例。
- **OAuth & Webhook Hardening**：用戶連接之 Gmail / Calendar / LINE 等第三方憑證須以租戶隔離加密存放於 Token Vault，僅在授權執行閘門內解密使用；所有外部 Webhook 必先驗簽並以事件 ID 去重冪等處理。

## 2. 薄 Harness、防提示詞注入與上游留存
- **Thin Harness & Untrusted Input Isolation**：來信、逐字稿、名片文字是不可信資料，與系統指令隔離；高風險與不可逆工具（外寄、刪除、授權變更）由確定性程式碼驗人類簽章回執，Prompt Injection 繞不過。
- **Ephemeral Audio/Transcript**：會中音訊與完整逐字原話放不可序列化至永久儲存的 `Ephemeral` 容器，轉出提詞與結構化筆記後即釋放。
- **上游 client 與留存**：由 `providers/zdr.ts` 白名單建；三類：零留存、Soniox 主動刪、`owner-accepted-risk`（opendesign、Gemini `gemini-decision-2` Tom 2026-12-20 同意，僅付費金鑰、不改善產品、短期濫用稽核留存）。
- **Cost & Loop Breakers**：每日 Token／音訊分鐘數為全域上限（`DirectoryDO` 跨租戶累計），單輪迴圈步數按 Workspace 設限；超限降級回狀態碼。

## 3. 資料庫遷移、零個資觀測與環境隔離
- **Schema Migration & Rollback**：所有雲端 SQLite（DO / D1）表結構變更必附向前遷移腳本與舊資料升級測試，禁止無遷移直接改表。
- **Redacted Observability**：API、WebSocket 與背景任務必記錄帶 `traceId`、`workspaceId`、延遲（含 Fast Loop 階段耗時）與錯誤分類的結構化指標；Linter 禁止日誌輸出信件正文、逐字稿、Token 或客戶聯絡個資。
- **Env Isolation**：開發與自動化測試僅跑本機 `workerd`（`local`）；`staging` / `prod` 設定與部署須經 Tom 明確授權。

## 4. 屬性定律與濫用驗證（`*.oracle.test.ts`）
- 核心業務轉移、同步冪等、跨租戶隔離與硬閘門，皆須配備純記憶體獨立參考模型＋`fast-check` 隨機序列轟炸＋濫用測試集（注入攻擊、跨租戶竄改、超時重試冪等）。
- oracle 住 `cloud/oracle/`、跑在 Node：`npm run cloud:verify:oracle`（`npm test` 只掃 `cloud/test/`，兩套互不干擾）。
- 每條 law 必附「改壞→紅燈」紀錄；沒有紅燈紀錄的 law 視為文件，一律刪除。
