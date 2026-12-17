# Architecture Invariants

本檔按 8 大系統平面記不變量（一行一決策；不設 `docs/adr/` 與長篇規格書，可機械檢查者落型別與測試）：

1. **租戶與身分認證邊界**：雲端狀態強制綁定 `WorkspaceId`（個人版即 1-user Workspace）；`WorkspaceContext` 僅能由伺服器驗證登入憑證後簽發，禁止信任客戶端租戶 ID。
   - **1 Workspace＝1 `WorkspaceDO`**：每租戶業務狀態只落單一 `WorkspaceDO`；`MeetingRelayDO` 只做會中訊框暫態中繼、不存業務狀態；D1 僅承載控制面（帳號、Workspace 目錄、索引），業務實體不得落 D1。
   - **客戶來信來源**：走 Gmail OAuth 讀信（`gmail.readonly` 屬 restricted scope：Testing 狀態每 7 天重新登入、商用上架需 CASA、僅支援 Gmail）。
   - **背景同步叫醒（票 #152／#128）**：App 重開只接回已排的工作（KEEP），切回或換帳號一定重排；原因由 `AuthState.loginEpoch` 算出（`SyncWake`），不靠呼叫端傳旗標，登出後再登入同一帳號也不會被當成「沒事」。
2. **分級隱私混合儲存**：原音、完整逐字原話、名片原圖與私人備忘只存手機本地 SQLite／沙盒；雲端租戶隔離 SQLite 僅存推進所需輕量狀態（品牌、聯絡人、待辦、草稿、知識庫、偏好），以 `LocalSourceRef` 指回本地原音。
   - **本機保留期限**：原音 7 天、逐字稿 30 天到期自動清除，只存原錄音手機、換機不帶。
3. **跨端契約與衝突**：`contract/` 只准 Additive-only 擴充或版本協商；手機以 `UI = apply(pendingMutations, serverSnapshot)` 樂觀更新，人類改過的欄位歸人類，Agent 只提 Diff，不覆蓋人類文字或跳畫面。
   - **契約格式**：`contract/` 一律 Protobuf 定義並在 CI 跑 `buf breaking`，讓 Additive-only 成為可執行檢查而非文件承諾。
4. **會中快慢雙迴圈與上游留存**：提詞走有界低延遲管線（本地 VAD→串流 STT→問句篩選→知識庫），不串多輪 Tool Loop；音訊與逐字稿為揮發態，上游 client 只由 `providers/zdr.ts` 型別白名單的 endpoint／model／區域建。
   - **留存三類**：保證不留存、主動刪除（Soniox 取回後刪轉寫與檔案）、已接受風險（opendesign `deepseek-v4.1-flash`，Tom 2026-12-11 接受，標 `owner-accepted-risk`）。
   - **正式逐字稿真相在手機**：正式稿＝手機本機分段批次 STT 結果，串流 STT 只供會中 Fast Loop 暫態提詞，不當正式稿。
5. **四道硬閘門、防注入與外部冪等**：來信、語音與名片文字皆不可信（防 Indirect Prompt Injection）；Harness 守權限、`(entityId, revision)` 版本鎖、回執與不可逆動作人類簽章，外寄與 Webhook 必帶 `IdempotencyKey`。
   - **Gmail 寄送對帳**：Gmail send 無供應商端冪等鍵，自設 `Message-ID` 並以 `rfc822msgid:` 對帳；對帳完成前外寄狀態固定「寄送結果待查（`Hold-Unknown`）」不冒充已寄出，對帳不成立則退回收件人＋主旨＋時間窗＋正文雜湊比對。
6. **多租戶成本熔斷與零個資觀測**：單輪工具步數上限按 Workspace 設，每日 Token／音訊分鐘數則是整個服務的全域上限（跨租戶累計）；所有結構化日誌與錯誤追蹤必帶 `traceId` 但型別級禁印逐字稿、信件正文、憑證與客戶 PII。
7. **v0 雙軌並存與逃生門**：開發期固定使用 `com.toptomcruise.missy.v2`，預設關閉自動搶行事曆鬧鐘與通話攔截並保留 `isClientSilenced` 麥克風被搶告警及音檔分享回 v0 的逃生通道。
8. **純投影卡片與抑制機制**：不建獨立卡片 CRUD 表；卡片由待決 SSOT 實體配合 `Suppression(projectionKey, entityId, revision)` 投影，單次無標籤刪卡不得泛化為全域靜默規則。
