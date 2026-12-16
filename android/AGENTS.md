# Android Native, Local Private Vault & Sync Rules (`android/`)

技術棧：Kotlin + Jetpack Compose（Android 原生 UI 與前景收音感官）＋ 本地 SQLite（私密原始資料金庫 ＋ 0ms 樂觀同步快取）。

## 1. 本地私密金庫（Local Private Vault — 分級隱私核心）
- 原始通話／會議錄音檔、完整逐字原話、名片原圖與私人備忘預設**僅存放於手機本地應用專屬沙盒與本地 SQLite**，未經用戶單次明確分享或備份操作，嚴禁背景上傳至雲端永久儲存。
- 收到雲端結構化區塊的 `LocalSourceRef` 時，於本地 SQLite 查驗 `localDigest` 後秒開原音時間軸或原話片段；若換機後本地無該舊音檔，優雅顯示「原始音檔僅存於原錄音裝置」而不崩潰。

## 2. 0ms 本地優先流暢度與畫布防跳動（Fluidity & Sync UX）
- **UI Routing & Native Refresh Rate**：新增或修改畫面與動效前必走 `ui-routing` 技能；主執行緒零網路等待，維持裝置原生高更新率（如 Pixel 7 90Hz / 旗艦 120Hz）零掉幀可打斷物理彈簧，並支援系統「移除動畫」無障礙降級。
- **Optimistic Rebase & No Cursor Jump**：已在 `MutationKind` 清單內的動作照舊先寫本地待決佇列立即渲染；新的改資料動作預設連網（等雲端回覆再改畫面），要離線需 `offline-approved` 標籤，由清單測試與 PR 檢查擋；當用戶正開啟某區塊編輯時，雲端推來的新版建議一律以非阻斷提示條呈現，嚴禁在游標下直接替換文字或跳動捲軸。
- **Token & Lint Discipline**：互動與體驗嚴守 DESIGN.md §0 設計核心原則；完整遵循 [`../DESIGN.md`](../DESIGN.md) 之雙模式色票（日常霧灰 `#E9EBEC`／深墨紫 `#26222F` 與會中微暗收音 `#121215`）、字級圓角、動效曲線與元件紅線，並於首個 UI 切片轉為 `Theme.kt` 與靜態 `checkRules` 攔截裸色碼及未封裝 `TextButton`。

## 3. v0 雙軌安全並存與舊倉外科移植
- **Coexistence & Escape Hatch**：包名固定 `com.toptomcruise.missy.v2`；過渡期預設關閉自動搶行事曆鬧鐘與 `recorder-helper` 通話攔截，保留 `isClientSilenced` 麥克風靜音告警與將本地音檔一鍵分享回舊版 v0 的逃生入口。
- **Surgical Reuse**：實作 `recording/`、`ocr/`、`audioimport/`、`lineimport/`、`calendar/`、過場與滑卡（`ui/`：`UiMotion`、`FeedGestures`、`DecisionDeck`、`OriginItemPager`）前，唯讀檢視 v0 倉 `Missy-App` 的 `app/src/main/kotlin/com/toptomcruise/missy/` 移植，禁搬 `AgentWork.kt`。
