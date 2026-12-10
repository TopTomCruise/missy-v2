# Missy App 方案 A 深度精修示意稿（雙閘門實碼核對定稿）

> **定稿核對基準**：Missy-App `TopTomCruise/card-other-core` commit `279f3930`（100% 唯讀）＋ `DESIGN.md` v4.4 ＋ `GLOSSARY.md` ＋ `docs/design/screens/`（`7.1`、`7.2`、`7.4`、`7.5`、`7.9`、`7.12`、`7.15`、`7.17`、`7.19`、`7.20`、`7.23`）＋ ADRs。  
> **雙閘門結論**：已完成 **Gate 1（刪盡舊版不該有項＋清除模擬手機內測試控制與違規文案）** 與 **Gate 2（零新增不存在後端／Core 狀態，逐元件實碼查核並移除／退回 15 項虛構畫面）**。完整實碼證據與最終定稿契約見 [`CONTRACT-RECONCILIATION.md`](./CONTRACT-RECONCILIATION.md)。

---

## 交付檔案與使用方式

| 檔案 | 用途 |
| --- | --- |
| [`mobile-mock.html`](./mobile-mock.html) | **真手機滿版互動示意稿**（無黑邊手機框、無假狀態列、無假手勢條；單排 6 分頁 `1 首頁`～`6 設定`＋右上「工具」抽屜；`@media (pointer: coarse)` 自動隱藏模擬鍵盤讓手機真鍵盤直打） |
| [`index.html`](./index.html) | **桌機／並排對比版互動示意稿**（支援 `方案 A 精修` 與 `現狀 vs 精修` 並排、`392px / 360px` 寬度、`100%–200%` 字級、`減少動態效果`、`48px 熱區`） |
| [`CONTRACT-RECONCILIATION.md`](./CONTRACT-RECONCILIATION.md) | 雙閘門實碼核對報告（Gate 1 17+10 項清零＋Gate 2 56 元件查核與 15 項移除／退回清冊＋最終定稿契約） |
| `screenshots/reconciled-mobile/`、`reconciled-interactive/`、`reconciled-desktop/` | 本次雙閘門定稿後以真實無頭瀏覽器（`shoot.mjs`）實拍並目視核對的更新截圖與報告 |

### 網址參數（兩份 HTML 通用）
- `?scene=1..6&compare=0|1&w=392|360&k=1|1.2|1.5|2&rm=0|1&hit=0|1`
- 所有模擬切換與重置按鈕皆置於**手機外工具列／手機版頂部快捷列與「工具」抽屜**，不混入模擬手機畫面內。

### 模擬與資料邊界
- 全數採用**虛構資料**（石汐咖啡 `shixi.example`、沐光茶研 `muguang.example`、晴禾選品 `qinghe.example`、澄野餅舖 `chengye.example`、松禾烘焙 `songhe.example`、霧川果物 `wuchuan.example`、`tom@missy.example`）。
- 未改動 Missy-App repo 任何檔案（`git status --short` 與 `git diff --stat` 均為空），未呼叫真實模型或外部 API。

---

## 六大場景定稿總覽（已通過 Gate 1 ＋ Gate 2）

| 場景 | 關鍵互動與實碼對齊重點 | 本次 Gate 1 / Gate 2 關鍵清理 |
| --- | --- | --- |
| **1 首頁（`下一步`）** | 時段天色＋待決數背景大字、去 kicker 頂欄、Missy 一句話、`還有 N 件` 與底部 `接著：…`、1:1 物理速度滑卡＋4 秒復原、Aha #1 清空態、下一場卡、日結右箭頭 `›`、`待辦 · 3 項 ›` 預覽。 | 移除手機內「重置 3 張卡疊」與假「看明天行事曆」，退回實碼「找 Missy 處理新事項」；補回實存「待辦 · 3 項 ›」。 |
| **2 合併卡與卡片「其他」** | 單一去巢狀 `CardBundlePager`（24px 白卡＋12px `sunken` 真相槽＋1:1 下拉關閉＋G2 錯峰）、真實種類詞（`信件／待辦／問題`）、頁尾 `稍後`＋`其他`（限 `acceptsInput`）＋待辦 `✎`＋主動作；卡片「其他」置中 `SendCircle`＋真實 `RESULT` 置頂列（Aha #3）。 | 移除卡疊內違規「快捷回覆」與無對應 API 之「上一件」；移除手機列內假「恢復網路」鈕與閒置教學字。 |
| **3 對話與單封信卡** | 真實 App 頁宿主（`nav`／`fab` 雙入口原點展開至統一純白 `MissyBottomSheet`）、標題列補上「放到桌面浮動」、對象 chip（`品牌：澄野餅舖 ✕`）回移 Composer、空對話真實起手建議（R0-3 不搶焦點）、信件卡內建「請 Missy 改」、C-07 全頁編輯（含 `副本`）、ADR-0048 逐封確認面板與 `FoldedSentEmailRow`＋「記住這次的改法？」。 | 清掉整個元教學宿主卡與工程快訊字樣；品牌 chip 自標題列移回輸入區上方；區分空對話起手建議與信件「請 Missy 改」。 |
| **4 品牌與推進** | 吸頂橫向 `BrandStageBar`（正確 7 階含 `協商`）、三同級入口、`需要你／其他`、C-01 40→52px 字標共享轉場、詳情頂欄 `編輯品牌` 筆形圖示、六片鱗（點了捲至六格亮缺口框）、`BrandStageLadder`（點開 `階段紀錄`）、`預期成交日`、`推進` 區（不含「試用」）、`往來` 小蛇時間軸＋「跳至今天」＋`>14 天` 虛線。 | 全站修正 `議價簽約` → `協商`；移除 Aha #4 假造「第 4 片 MEDDIC 鱗片亮起」與詳情頁假「看會前簡報」／「重置階段再看一次」鈕。 |
| **5 錄音、整理與會議紀錄** | 深色 `RecordingScreen`（補「延長 30 分鐘」）＋統一可拖曳停止面板（三步真實 `自動開始／等你開始` 標籤）、`ProcessingScreen`（`第 N／M 步`＋小蛇步驟＋逐字稿片段＋Aha #2 真實原話 chips）、`MeetingRecordScreen` 真實 **3 吸頂分頁（`重點`／`MEDDIC`／`原話 4`）＋底部固定「看跟進草稿」**、單句 `RecordSourcePanel`（ADR-0009）直開 `TranscriptScreen` 高亮定位。 | 刪除假「錄音示範」晶片、手機內「模擬整理完成」鈕、整理中假 `MEDDIC 4／6`／`↑ 這場 +2`、錯誤第 4 分頁、「這場新增」與 `SourcePanel` 假「展開上下 2 句語境」。 |
| **6 設定、骨架、空狀態與待辦** | 100% 本機狀態設定主頁（真實權限 `NeedsFixCard`、直列外部與 Google 連線名稱、`待錄／通話自動錄音／行事曆／LINE 匯入`、完整 7 項「代理記憶」〔內含真實「忘記這項做法？」`MissyAlertDialog`＋`SmallPillButton`〕與「進階設定」AI 五態／資料保存 6 個月與 30 天）、零 Shimmer 靜態骨架、3 種克制空狀態、就地重試、待辦 C-05（200ms／650ms／320ms＋4 秒復原）。 | 刪除「語音轉逐字稿尚未測試」頂卡、「2／3 就緒」「正常」「今天 2 場」「Gmail 已連」「LINE 1 群」「清除本機快取」、我的做法假「前往對話試試」鈕與全部工程標籤／測試鈕。 |

---

## 無頭瀏覽器驗證結果（`oil-ui/scripts/shoot.mjs`）

| 驗收批次 | 視口與涵蓋範圍 | 結果 | 截圖輸出目錄 |
| --- | --- | --- | --- |
| `mobile-mock.html` 全場景 | `412×915`（Pixel 7）＋ `360×780`，`scene=1..6` ＋ 拼接圖 | **EXIT 0｜0 控制台錯誤｜0 橫向溢出｜0 載圖失敗** | `screenshots/reconciled-mobile/` |
| `mobile-mock.html` 關鍵互動 | `412×915`，8 項實點流程（Aha #1、`CardBundlePager`、`MissyChat`、`BrandDetail`、Aha #2、`SourcePanel`、「忘記這項做法？」對話框、`工具` 抽屜） | **EXIT 0｜0 控制台錯誤｜0 橫向溢出｜0 載圖失敗** | `screenshots/reconciled-interactive/` |
| `index.html` 桌機全場景 | `1440×900`，`scene=1..6` ＋ 拼接圖 | **EXIT 0｜0 控制台錯誤｜0 橫向溢出｜0 載圖失敗** | `screenshots/reconciled-desktop/` |

- 目視檢圖同步完成 4 項最終微調：`#chatInput` 調至 `16px` 並拉高 placeholder 對比（消除 iOS 聚焦自動放大與對比告警）、場景 2 雙卡預覽嚴守同屏最多 1 顆實心墨黑主鈕、場景 1 `360px` 下一場副標單行不折斷、場景 4 `待確認：決策標準` 精準於 `·` 換行。

---

## 未驗證邊界（留待正式 Compose 實作與模擬器驗收）

1. 真實 Android 裝置／模擬器之系統狀態列切角、手勢條 insets、原生 `SharedTransitionLayout` 與真機刷新率。
2. 真實系統輸入法（Gboard／注音）動態高度推擠與 `imePadding()` 實測。
3. 真實 STT／SUMMARY／JEV 模型串接、SQLite 讀寫與 Gradle 編譯測試（本任務 repo 100% 唯讀）。
