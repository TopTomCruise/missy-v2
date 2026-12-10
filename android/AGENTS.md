# Android & KMP Mobile Rules (`android/`, `shared/`)

技術棧：Kotlin + Jetpack Compose（Android 原生 UI 與前景收音感官）＋ 薄 KMP（本地 SQLite 樂觀快取與離線同步佇列）。

## 設計原則

1. **UI Routing First**：新增或修改畫面與轉場前，必先載入 `ui-routing` 技能；重要新互動先以 HTML 原型與 Tom 確認手感再落 Compose。
2. **0ms Local-First Fluidity**：主執行緒嚴禁等待網路 I/O。滑卡（40% 門檻或快甩）、畫布改字、刪卡 4 秒復原佇列與選填原因膠囊，皆須 0ms 先更新本地狀態完成 120Hz 可打斷物理彈簧動畫，背景再非同步同步雲端，並完整支援系統「移除動畫」降級。
3. **Token Discipline**：嚴守霧灰底 `#E9EBEC`、深墨紫字 `#26222F` 與 Missy 淡紫專屬語義，一律引用 Design Tokens 與共用 Sheet/Dialog 元件（由靜態 `checkRules` 把關，禁止裸色碼與未封裝 `TextButton`）。
4. **Safe v0 Coexistence**：包名固定 `com.toptomcruise.missy.v2`；未獲明確切換指示前，不得開啟背景自動搶行事曆鬧鐘或攔截 `com.toptomcruise.missy.recorderhelper` 廣播。
