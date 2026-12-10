# Architecture Invariants

本檔僅記錄單看單一原始碼檔案無法推導的跨層取捨（一行一決策；本倉不設 `docs/adr/` 與自然語言規格書，可機械驗證之規則一律寫入型別、Lint 與 `*.oracle.test.ts`）：

- **個人即單人租戶**：所有雲端資料表與儲存路徑自首日起強制帶 `WorkspaceId`（個人版即 1-user Workspace），禁止無租戶範圍之全域查詢。
- **v0 雙軌並存隔離**：Android 端開發期固定使用 `applicationId = "com.toptomcruise.missy.v2"`，且預設關閉行事曆自動搶提醒與 `recorder-helper` 通話攔截，確保與同機日常使用中的 v0（`com.toptomcruise.missy`）零麥克風與資料庫衝突。
- **權威狀態在雲端 DO，手機 SQLite 僅作 0ms 樂觀快取**：複雜 Agent 迴圈不在手機端執行；手機 UI 操作先寫本地 SQLite 立即渲染，再非同步推送 `HumanDeltaEvent` 至 Cloudflare Durable Object 對帳。
- **會中快慢路徑分離**：會中即時提詞走有界串流管線（VAD → Streaming STT → 問題偵測 → Hybrid RAG，< 1.8s），禁止在即時提詞路徑串接多輪開放式 Tool Loop。
- **純收音零留存模式（Zero-Retention Stream）**：開啟純收音模式時，原始音訊與逐字原話僅在記憶體串流轉為提詞與結構化筆記，嚴禁寫入 R2、DB 或日誌。
- **Core 只守四道硬閘門**：權限與租戶隔離、`(entityId, revision)` 版本一致性、真實工具執行回執、不可逆外部副作用（如外寄信件必有對應版次之人類核准簽章）；禁止以硬編碼字串格式限制模型正常語意輸出。
- **卡片純投影自 SSOT**：不建立獨立卡片 CRUD 表；畫面卡片 100% 由待決業務實體投影，單次無標籤刪卡禁止自動寫入全域靜默規則。
