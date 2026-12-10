# Architecture Invariants

本檔按端到端 8 大系統平面記錄跨層不變量（一行一決策；不設 `docs/adr/` 與長篇自然語言規格書，可機械檢查者一律落入型別、Linter 與自動化測試）：

1. **租戶與身分認證邊界**：首日起所有雲端狀態強制綁定 `WorkspaceId`（個人版即 1-user Workspace）；`WorkspaceContext` 僅能由伺服器驗證登入憑證後簽發，嚴禁信任客戶端傳入之任意租戶 ID。
   - **1 Workspace＝1 `WorkspaceDO`**：每租戶業務狀態只落單一 `WorkspaceDO`；`MeetingRelayDO` 只做會中訊框暫態中繼、不存業務狀態；D1 僅承載控制面（帳號、Workspace 目錄、配額、索引），業務實體不得落 D1。
   - **客戶來信來源**：走 Gmail OAuth 讀信（`gmail.readonly` 屬 restricted scope：Testing 狀態每 7 天重新登入、商用上架需 CASA、僅支援 Gmail）。
2. **分級隱私混合儲存（手機本地私密金庫 vs 雲端結構化狀態）**：原始通話／會議錄音檔、完整逐字原話、名片原圖與純私人備忘預設只存手機本地 SQLite／檔案沙盒；雲端租戶隔離 SQLite 僅存推進下一步必需的輕量結構化狀態（品牌、聯絡人、待辦、草稿、知識庫、偏好），並以 `LocalSourceRef` 跨端指向本地原音片段。
   - **本機保留期限**：原音 7 天、逐字稿 30 天到期自動清除，只存原錄音手機、換機不帶。
3. **跨端契約、舊版相容與衝突所有權**：手機端不會與雲端同步秒更，`contract/` 線路協定僅允許向後相容擴充（Additive-only）或明確版本協商；手機採 `UI = apply(pendingMutations, serverSnapshot)` 0ms 樂觀更新，人類修改過的區塊／欄位歸人類所有，背景 Agent 衝突時僅能提交建議 Diff，嚴禁覆蓋人類文字或在編輯器開啟時跳動畫面。
   - **契約格式**：`contract/` 一律 Protobuf 定義並在 CI 跑 `buf breaking`，讓 Additive-only 成為可執行檢查而非文件承諾。
4. **會中快慢雙迴圈與上游零留存（ZDR）**：即時提詞走有界低延遲管線（本地 VAD → 串流 STT → 毫秒級機率問句篩選 → 知識庫檢索），不串多輪自由 Tool Loop；雲端串流處理中之音訊與逐字稿屬揮發態（`Ephemeral`），上游 STT/LLM 只能由「已驗證 ZDR 的 endpoint／model／區域」型別白名單建出 client，處理完即銷毀。
   - **正式逐字稿真相在手機**：正式稿＝手機本機分段批次 STT 結果，串流 STT 只供會中 Fast Loop 暫態提詞，不當正式稿。
5. **四道硬閘門、防注入與外部冪等**：外部客戶來信、語音與名片文字一律視為不可信資料（防 Indirect Prompt Injection 越權調用工具）；Harness 嚴守租戶權限、`(entityId, revision)` 版本鎖、真實執行回執與不可逆動作人類簽章，所有對外寄送與 Webhook 處理必帶 `IdempotencyKey` 防重試重送。
   - **Gmail 寄送對帳**：Gmail send 無供應商端冪等鍵，自設 `Message-ID` 並以 `rfc822msgid:` 對帳；對帳完成前外寄狀態固定「寄送結果待查（`Hold-Unknown`）」不冒充已寄出，對帳不成立則退回收件人＋主旨＋時間窗＋正文雜湊比對。
6. **多租戶成本熔斷與零個資觀測**：每個 Workspace 強制設單輪工具步數上限與每日 Token／音訊分鐘數配額熔斷；所有結構化日誌與錯誤追蹤必帶 `traceId` 但型別級禁印逐字稿、信件正文、憑證與客戶 PII。
7. **v0 雙軌並存與逃生門**：開發期固定使用 `com.toptomcruise.missy.v2`，預設關閉自動搶行事曆鬧鐘與通話攔截並保留 `isClientSilenced` 麥克風被搶告警及音檔分享回 v0 的逃生通道。
8. **純投影卡片與抑制機制**：不建獨立卡片 CRUD 表；卡片由待決 SSOT 實體配合 `Suppression(projectionKey, entityId, revision)` 投影，單次無標籤刪卡禁止自動泛化為全域靜默規則。
