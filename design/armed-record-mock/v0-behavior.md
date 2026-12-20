# V0「待錄」實際行為（讀自 Missy-App `origin/main` 4af1b24b）

> 任務票 #195。以下只讀 V0 repo，不改任何檔；`路徑:行號` 都是 Missy-App `origin/main` 的行號。

## 1. 怎麼啟用、停用；只對今天有效嗎

- 設定「錄音」組有一列「待錄」，右側狀態只寫「今天已啟用」或「未啟用」，點列進待錄頁：`app/src/main/kotlin/com/toptomcruise/missy/ui/SettingsScreen.kt:215-216`。
- 待錄頁只有狀態標題、一顆主鈕（「停用待錄」／「啟用待錄」）和一句「今天有效，午夜自動關閉」：`app/src/main/kotlin/com/toptomcruise/missy/ui/ArmedSettingsScreen.kt:37-65`。
- 首頁在「未啟用、沒被其他提示擋住、今天還有可自動開始的會議」時，多一列「今天 N 場業務會議可以自動錄音」＋小膠囊「啟用待錄」，這列只帶去同一個啟用動作：`app/src/main/kotlin/com/toptomcruise/missy/ui/MissyScreens.kt:2222-2226`、`MissyScreens.kt:2907-2956`。
- 頂欄狀態膠囊在待錄啟用時顯示空心墨圈＋「待錄」，錄音中顯示實心紅點＋「錄音中」，點擊開啟待錄頁：`app/src/main/kotlin/com/toptomcruise/missy/ui/MissyScreens.kt:652`、`app/src/main/kotlin/com/toptomcruise/missy/ui/V2Components.kt:133-175`。
- 按「啟用待錄」時 App 先要麥克風與通知權限，麥克風給了才真的呼叫啟用：`app/src/main/kotlin/com/toptomcruise/missy/MainActivity.kt:598-619`、`MainActivity.kt:85-97`。
- Core 啟用前再核對「最新平台事實」：要有行事曆讀取權限、麥克風權限，而且至少勾了一個行事曆，否則不啟用（只寫診斷，不假裝啟用）：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3782-3792`。
- 通知權限被拒不會擋住 Core 啟用（Core 只檢查麥克風與行事曆），但重疊跳過等「待錄」通道通知會被略過：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3783-3787`、`app/src/main/kotlin/com/toptomcruise/missy/recording/RecordingNotifications.kt:213-215`。
- 啟用只到隔天台北時間 00:00（`Asia/Taipei` 的 `plusDays(1).atStartOfDay`）：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3793-3794`、`MissyCore.kt:4380`。
- 待錄狀態只放行程記憶體（`armedUntil`、`armedAttempted`、`armedAutoSessions`），不進 SQLite，新行程一律從未啟用開始：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:308-314`。
- 停用有兩個入口：App 內主鈕送 `ArmedRecordingDisabled`，或待命通知上的「停用待錄」按鈕由 `ArmedRecordingStopReceiver` 送同一個事件並關掉待命服務：`app/src/main/kotlin/com/toptomcruise/missy/MainActivity.kt:170-172`、`app/src/main/kotlin/com/toptomcruise/missy/recording/ArmedRecordingStopReceiver.kt:11-21`、`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:1531-1533`。
- 停用或到期只取消「還沒開麥（STARTING）」的自動場次；已經在錄（RECORDING）的自動場次或人工開始的場次都繼續錄：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3803-3818`、`core/src/test/kotlin/com/toptomcruise/missy/core/ArmedRecordingTest.kt:205-224`、`ArmedRecordingTest.kt:295-364`。

## 2. 午夜、App 被關、重開機、權限失效時怎樣

- 午夜（待錄期限）到：鬧鐘叫 `TimeArrived`，Core 只關待錄並退出待命，不停止已經開麥的錄音：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3833-3838`、`core/src/test/kotlin/com/toptomcruise/missy/core/ArmedRecordingTest.kt:205-224`。
- 午夜時還在 STARTING（尚未開麥）的自動場次會被取消（原因 `ARMED_DISABLED`）：`core/src/test/kotlin/com/toptomcruise/missy/core/ArmedRecordingTest.kt:320-337`。
- App 程序重建（`ProcessStarted`，含被系統殺掉後重開）直接關閉待錄，不自動恢復：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:1522-1524`、`core/src/test/kotlin/com/toptomcruise/missy/core/ArmedRecordingTest.kt:226-244`。
- 重開機（`DeviceBootCompleted`）關閉待錄，不自動恢復：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:1526-1529`、`core/src/test/kotlin/com/toptomcruise/missy/core/ArmedRecordingTest.kt:234-236`。
- 麥克風或行事曆權限失效（`DeviceAccessChecked`）時關閉待錄，不動已在錄的場次：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:1556-1560`、`core/src/test/kotlin/com/toptomcruise/missy/core/ArmedRecordingTest.kt:238-243`。
- 待命前景服務被系統 destroy、或前景啟動被拒，回報 `ArmedRecordingUnavailable` 並關閉待錄：`app/src/main/kotlin/com/toptomcruise/missy/recording/RecordingService.kt:102-128`、`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:1532-1533`。
- 資料政策頁對使用者的承諾就是「待錄在午夜自動關閉；app 被關閉、重開機或權限失效後也會關閉」：`app/src/main/kotlin/com/toptomcruise/missy/ui/DataPolicyScreen.kt:42`。

## 3. 哪些行程會自動錄（業務會議怎麼判斷、勾選的行事曆、私人或無法判定的怎樣）

- 只讀使用者明確勾選的行事曆；行事曆快照只採用「這次掃描範圍 ∩ 目前勾選」的行程：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3156-3164`。
- 行事曆只從手機已同步的行事曆讀，不再需要內部網域；沒勾任何行事曆就不預設讀：`docs/adr/0042-keyword-only-sales-meetings-without-domains.md:8-12`。
- 業務會議判定順序：手動標記「業務會議」→ 是；手動標記「不是業務會議」→ 否；否則「婉拒、取消、全天」→ 否；否則標題（轉小寫）含任一會議關鍵字→ 是；其餘（含關鍵字清單為空）→ 不是業務會議：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3470-3486`。
- 會議關鍵字清單預設只有一個「拜訪」，使用者可自行新增／刪除：`core/src/main/sqldelight/com/toptomcruise/missy/core/db/Missy.sq:917`、`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:2935-2941`。
- 外部與會者不再讓行程變成業務會議，外部 email 只拿來比對品牌與聯絡人：`docs/adr/0042-keyword-only-sales-meetings-without-domains.md:8`、`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3488-3489`。
- 自動開始的條件比業務會議更嚴：必須（甲）已是業務會議、（乙）標題仍含至少一個會議關鍵字、（丙）尚未結束、（丁）還沒超過開始後 2 分鐘寬限、（戊）這個待錄期間還沒嘗試過這場：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3833-3855`、`MissyCore.kt:4415-4416`。
- 沒有會議關鍵字的業務會議（例如人工標記的「季度檢討」）不會自動錄，只能人工開始：`core/src/test/kotlin/com/toptomcruise/missy/core/ArmedRecordingTest.kt:97-109`、`ArmedRecordingTest.kt:111-122`。
- 關鍵字清單是空的時候，不但不自動錄，首頁也不提供「可以自動錄音」提示：`core/src/test/kotlin/com/toptomcruise/missy/core/ArmedRecordingTest.kt:392-398`、`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3272-3274`。
- 私人或沒被標記、標題也沒有關鍵字的行程，V0 沒有另外的「私人／不確定」分類器：它們就不是業務會議，因此不自動錄，也不會出現在「今天會自動錄」候選裡：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3479-3485`、`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3272-3282`。
- 無法判定的情況一律不開麥：沒有行事曆讀取權限、沒有勾選行事曆、重讀失敗、沒有可用的新鮮快照，都不會自動開始：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3782-3792`、`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3156-3196`。
- 首頁的「今天 N 場業務會議可以自動錄音」只數「標題仍含關鍵字、還沒結束、還在開始後 2 分鐘寬限內」的今日業務會議，隔天的不算：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3267-3282`、`core/src/test/kotlin/com/toptomcruise/missy/core/ArmedRecordingTest.kt:377-390`。

## 4. 時間到時怎麼開錄、要不要點通知、鎖屏時怎樣

- 啟用時 Core 回三個動作：進入待命（期限隔天 00:00）、重讀行事曆、排下一個鬧鐘（下一場可自動開始的開始時間與午夜取較早者）：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3796-3800`、`MissyCore.kt:3877-3892`。
- 待命是一個「麥克風型前景服務」但不建 `AudioRecord`；它由可見的 App Activity 用 `ACTION_ARM` 啟動，鬧鐘只叫醒 Core、不會自己起前景服務：`app/src/main/kotlin/com/toptomcruise/missy/recording/RecordingService.kt:57-67`、`RecordingService.kt:102-118`、`docs/adr/0039-armed-recording-standby.md:13`、`docs/adr/0039-armed-recording-standby.md:19`。
- 鬧鐘到點由 `AlarmReceiver` 送 `TimeArrived`，Core 第一件事是回 `RefreshCalendar`，不直接開麥：`app/src/main/kotlin/com/toptomcruise/missy/AlarmReceiver.kt:13-19`、`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:1486-1490`、`core/src/test/kotlin/com/toptomcruise/missy/core/ArmedRecordingTest.kt:86-88`。
- 只有這趟「重讀後最新、完整」的快照仍包含該場，Core 才把該場記為已嘗試並產生自動開始（`StartRecordingSession(auto=true)`）：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3156-3195`、`MissyCore.kt:3848-3854`、`core/src/test/kotlin/com/toptomcruise/missy/core/ArmedRecordingTest.kt:86-95`。
- Core 建的是 `STARTING` 場次，還不算「錄音中」；shell 在已跑的待命服務內送 `ACTION_START` 開麥，真的收到 `RecordingStarted` 才變 `RECORDING`：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3861-3874`、`MissyCore.kt:3894-3907`、`app/src/main/kotlin/com/toptomcruise/missy/MissyApplication.kt:1591-1596`、`app/src/main/kotlin/com/toptomcruise/missy/recording/RecordingService.kt:325-337`。
- 不用點通知：整個自動開始流程沒有「點通知才錄」的步驟，通知只是狀態與停用／查看入口：`docs/adr/0039-armed-recording-standby.md:13-17`、`app/src/main/kotlin/com/toptomcruise/missy/recording/RecordingNotifications.kt:183-210`。
- 鎖屏時照同一條路走（待命前景服務已在跑），但 Android 14+ 的前景麥克風限制沒有被繞過；ADR 明確寫實機的鎖屏／Doze／前景限制尚未驗證：`docs/adr/0039-armed-recording-standby.md:19`、`docs/adr/0039-armed-recording-standby.md:27`。
- `startInStandby` 找不到待命服務、或 `startForeground` 被 Android 拒絕時，回報 `RecordingStartFailed`（`ARMED_STANDBY_NOT_RUNNING`／`FOREGROUND_SERVICE_NOT_ALLOWED`），場次變 `FAILED` 且待錄被關閉，不會被算成錄音中：`app/src/main/kotlin/com/toptomcruise/missy/recording/RecordingService.kt:84-97`、`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3918-3932`、`core/src/test/kotlin/com/toptomcruise/missy/core/ArmedRecordingTest.kt:257-272`。
- 開麥晚到的鬧鐘超過開始後 2 分鐘就不開，避免會議中途才開麥：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3846-3847`、`MissyCore.kt:4415-4416`。
- 舊鬧鐘到點時若會議已改時間，重讀後不在舊時間開麥，Core 會改排新開始時間的鬧鐘：`core/src/test/kotlin/com/toptomcruise/missy/core/ArmedRecordingTest.kt:138-157`。

## 5. 錄多久、怎麼停

- 三條自動停止規則：錄滿 3 小時、到達「會議結束時間後 10 分鐘」、連續靜音 5 分鐘；加上剩餘空間少於 200MB 也停，同時成立時取「空間不足 → 3 小時 → 靜音 → 結束時間」：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3957-3984`、`MissyCore.kt:4051-4060`、`MissyCore.kt:4390-4422`。
- 如果麥克風開始時已經超過會議結束時間，結束時間改為開始後 30 分鐘：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3900-3904`、`MissyCore.kt:4397-4398`。
- 到會議結束時間時發「結束時間通知」，寫「N 分鐘後停止錄音」與「{標題} · 結束時間 {結束}，{停止} 自動停止」，附「繼續錄 30 分鐘」按鈕；按了只把這場延長 30 分鐘、且只認當時顯示的那個結束時間：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:4062-4070`、`MissyCore.kt:3940-3954`、`app/src/main/kotlin/com/toptomcruise/missy/recording/RecordingNotifications.kt:261-303`。
- 手動停止：錄音中通知有「停止」動作（`RecordingStopReceiver` 送 `RecordingStopRequested`），錄音畫面也能按停止（停止前有確認面板）：`app/src/main/kotlin/com/toptomcruise/missy/recording/RecordingNotifications.kt:232-259`、`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3934-3938`。
- 資料政策頁對使用者寫的是「結束時間後 10 分鐘、連續 5 分鐘沒有聲音，或錄滿 3 小時，Missy 會自動停止」：`app/src/main/kotlin/com/toptomcruise/missy/ui/DataPolicyScreen.kt:41`。

## 6. 行程改時間、刪除、重疊、已經在錄別的時怎樣

- 行程改時間：舊時間的鬧鐘只觸發重讀，重讀確認同一場已移到新時間→不在舊時間開麥，改排新時間；新時間到點再重讀成功才自動開始：`core/src/test/kotlin/com/toptomcruise/missy/core/ArmedRecordingTest.kt:138-157`。
- 行程被刪除：新快照裡沒有它 → 不開麥、不推通知；原本的快照不能用來補開：`core/src/test/kotlin/com/toptomcruise/missy/core/ArmedRecordingTest.kt:160-170`、`core/src/test/kotlin/com/toptomcruise/missy/core/CalendarFreshnessTest.kt:101-110`。
- 行程改名到不再含關鍵字（或改標成不是業務會議）：不自動開始：`core/src/test/kotlin/com/toptomcruise/missy/core/ArmedRecordingTest.kt:160-170`、`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3370-3380`。
- 重讀失敗（權限被收回或讀取出錯）：不推送、不開麥，也不用舊資料；之後成功重讀且還沒超過寬限才會再判斷：`core/src/test/kotlin/com/toptomcruise/missy/core/CalendarFreshnessTest.kt:112-128`、`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3199-3206`。
- 重讀失敗不會關閉待錄本身（`calendarScanFailed` 只收回未驗證的開錄通知、不呼叫 `disarmArmed`），所以待錄會撐到午夜或下一個成功重讀的排程：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3199-3206`、`MissyCore.kt:3833-3858`。
- 兩場重疊或已經在錄（不論手動或自動）：Core 看到任何進行中的場次就跳過新場，不動原本的錄音，只回一則 `ShowArmedRecordingSkippedNotification`：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3861-3875`、`core/src/test/kotlin/com/toptomcruise/missy/core/ArmedRecordingTest.kt:172-203`。
- 同一場重疊只提示一次（`armedAttempted` 會記住已嘗試）；跳過後不會自動補錄，晚點手動停掉第一場後第二場仍可人工開始：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3852-3854`、`core/src/test/kotlin/com/toptomcruise/missy/core/ArmedRecordingTest.kt:194-202`、`docs/adr/0039-armed-recording-standby.md:26`。
- 同一場在同一次待錄中只會自動開始一次，重複的快照不會重開新場次：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3852-3854`、`core/src/test/kotlin/com/toptomcruise/missy/core/ArmedRecordingTest.kt:124-135`。

## 7. 待命通知長什麼樣、有哪些按鈕

- 待命通知走「待錄」通道（重要性 LOW，不響鈴幹擾），是常駐前景服務通知、不可滑掉，跟錄音中通知共用同一個 service 與 notification id：`app/src/main/kotlin/com/toptomcruise/missy/recording/RecordingNotifications.kt:41`、`RecordingNotifications.kt:56`、`RecordingNotifications.kt:27`、`RecordingService.kt:300-315`。
- 內容固定是：標題「待錄中」、內文「今天符合標題的會議開始時會自動錄音」，點本體開 App：`app/src/main/kotlin/com/toptomcruise/missy/recording/RecordingNotifications.kt:197-204`、`app/src/main/res/values/strings.xml:120-121`。
- 唯一動作是「停用待錄」（麥克風圖示），按了送廣播到 `ArmedRecordingStopReceiver`，關掉待錄並離開待命：`app/src/main/kotlin/com/toptomcruise/missy/recording/RecordingNotifications.kt:205-208`、`app/src/main/kotlin/com/toptomcruise/missy/recording/ArmedRecordingStopReceiver.kt:11-21`。
- 重疊被跳過時另發一則「未自動錄音」通知：標題「未自動錄音」、內文「{行程標題} · 另一場錄音進行中」，點一下開該場、點過或滑掉就消失：`app/src/main/kotlin/com/toptomcruise/missy/recording/RecordingNotifications.kt:212-230`、`app/src/main/res/values/strings.xml:123-124`。
- 自動開錄後換成或疊上「錄音中」通知：標題「錄音中」、內文是會議標題、顯示開始時間與計時器、常駐，動作是「停止」，點本體開這場錄音畫面：`app/src/main/kotlin/com/toptomcruise/missy/recording/RecordingNotifications.kt:232-259`、`app/src/main/res/values/strings.xml:143`、`app/src/main/res/values/strings.xml:155`。
- 結束時間通知是另一個「結束時間通知」通道（HIGH），標題「N 分鐘後停止錄音」、內文「{標題} · 結束時間 {hh:mm}，{hh:mm} 自動停止」，動作「繼續錄 30 分鐘」：`app/src/main/kotlin/com/toptomcruise/missy/recording/RecordingNotifications.kt:261-303`、`app/src/main/res/values/strings.xml:136-138`。
- V0 沒有「行事曆重讀失敗所以沒錄」或「系統限制背景開麥所以沒錄」的獨立通知；前者只有日曆失敗診斷，後者只有場次 `FAILED` 與待錄關閉：`core/src/main/kotlin/com/toptomcruise/missy/core/MissyCore.kt:3199-3206`、`MissyCore.kt:3918-3932`；這兩種「如實顯示沒錄」是 #195 12/19 新加的要求，示意稿有畫、實作要補。

---

## V2 現在已經有哪些對應的東西

| 對應能力 | V2 現況（檔案:行號） | 跟 V0 的落差 |
|---|---|---|
| 首頁頂欄「待錄」膠囊 | `android/app/src/main/kotlin/com/toptomcruise/missy/v2/ui/T1Components.kt:144-183`（`StatusChip(recording)` 只分「錄音中／待錄」，非錄音一律空心圈＋「待錄」、不可點）；`T1Components.kt:222`；首頁 `T1Home.kt:150-154`；其他頁各自傳 `ui.home.recording != null`（`T1Settings.kt:56-60`、`T1Processing.kt:67`、`T1Calendar.kt:47-53`） | 沒有「今天已啟用」狀態、不是入口、不反映待錄開關 |
| 設定頁「錄音」組 | `T1Settings.kt:48-160`（只有通話助手列 `T1Settings.kt:73` 與行事曆列 `T1Settings.kt:81-119`） | 沒有「待錄」列 |
| 鬧鐘／待辦提醒 | `android/app/src/main/kotlin/com/toptomcruise/missy/v2/data/reminder/ReminderAlarms.kt:12-31`（單一鬧鐘 `setAndAllowWhileIdle`，無 exact alarm 權限）、`data/reminder/ReminderReceivers.kt:13-34`、`data/reminder/DueReminderCoordinator.kt:28-77`、`data/domain/DueReminder.kt:52-136`、`data/platform/ReminderNotifier.kt:19-69`、`AndroidManifest.xml:65-78`、`data/account/AccountData.kt:62-70` | 可以沿用 receiver／reschedule 寫法，但目前是「不精確鬧鐘」可能晚幾分鐘，跟 V0 的 2 分鐘寬限硬衝突，要決定申請 exact alarm 或放寬寬限 |
| 行事曆快照與重讀 | `data/calendar/CalendarCoordinator.kt:19-35`、`CalendarCoordinator.kt:184-208`（未授權回 null）、`CalendarCoordinator.kt:341-392`（合併重讀、世代檢查）、`CalendarCoordinator.kt:427-461`（成功／失敗；失敗保留上次快照標 `readFailed`）、`data/calendar/CalendarStore.kt:25-93`（勾選＋快照同交易、未授權清除）、`data/calendar/NextEventRules.kt:20-52`、`data/state/MissyRepository.kt:1406-1437`、`ui/T1Calendar.kt:45-269` | 快照欄位夠用（title/start/end/allDay/cancelled/declined）；重讀失敗時「下一場」仍會沿用舊快照顯示，待錄必須另外擋「不用舊資料開錄」；V2 沒有會議關鍵字與手動標記 |
| 手動開始並帶入這一場（#186） | `data/recording/PendingRecordingStart.kt:1-44`、`ui/T1Presenter.kt:599-735`、`data/recording/RecordingStart.kt:16-95`、`data/domain/MeetingLabel.kt:3-12`、`data/db/Vault.kt:89-105` | 可沿用的同一條開場路；待錄自動開始要能走同一條但免權限對話框、免通知權限詢問；目前場次沒有記「自動或手動開始」 |
| 錄音中畫面與服務 | `ui/T1Recording.kt:39-193`（深色 RecordingColors、計時、波形、停止確認 `:233-249`、延長 30 分鐘 `:174-185`）、`data/recording/RecordingService.kt:28-150`、`data/recording/RecordingRuntime.kt:17-111`、`AndroidManifest.xml:59-62` | 服務目前只有 `ACTION_START/STOP/EXTEND`，沒有 `ACTION_ARM` 待命模式；目前自動停 2 小時（`RecordingService.kt:329`）、延長 30 分鐘（`:330`）、沒有 V0 的結束＋10 分鐘／3 小時／5 分鐘靜音／低空間停機 |
| 處理中卡與草稿認得這一場（#186） | `ui/T1Home.kt:1103-1170`（首頁處理中卡：圖釘 icon＋`processing.meetingTitle`＋`startedLabel`，testTag `processing-meeting-title` `:1118`）；`ui/T1Processing.kt:76-110`（處理進度頁 meetingTitle＋開始時間／時長）；`ui/T1Home.kt:557-586`（草稿卡：「會後草稿好了」＋`draft.meetingTitle`，testTag `draft-meeting-title` `:570-577`）；`ui/T1Draft.kt:409-451`（草稿頁 `meetingTitle` 大字＋日期＋時長，testTag `draft-page-meeting-title` `:423-425`）；`data/state/MissyRepository.kt:1638-1640`、`1725`、`1738-1741`、`1825`、`1980`；`data/state/UiStates.kt:125-126`、`145-146` | 已可用同一份 `meeting_label` 顯示在處理卡、草稿卡、草稿頁；示意稿直接沿用 |

## 實作大約多大、建議拆不拆兩張

- 粗估（含測試）約 **1,700–2,600 行**：會議判斷（關鍵字＋手動標記，V2 目前完全沒有）約 300–500 行；待錄狀態機（今天限定、午夜、process/boot/permission 失效、attempted、重讀失敗／背景受限結果、停用取消 STARTING）約 500–800 行；鬧鐘與 reschedule 整合（沿用 `DueReminderReceiver` 架構但同一個 AlarmManager slot 要排最早者，並決定 exact alarm 與 2 分鐘寬限）約 200–300 行；待命前景服務＋待命／跳過／未錄通知＋停用 receiver 約 250–350 行；設定列、待錄頁（清單、權限引導、未錄狀態）、首頁 chip／提示列等 Compose 與截圖測試約 500–700 行。
- **建議拆兩張**：
  1. **#195-A 核心與真機門檻**：業務會議判斷（關鍵字／手動標記）、待錄狀態機、鬧鐘接上既有 receiver、待命前景服務、待命／錄音中／重讀失敗／背景受限通知、待錄結果紀錄；先在同一張做 Pixel 7 鎖屏與 Android 14+ 前景麥克風限制驗證（過不了就照受限結果收尾，不繞過權限）。
  2. **#195-B 入口與畫面**：設定「待錄」列、待錄頁（未啟用／已啟用／沒有業務會議／權限引導／未錄紀錄）、首頁 chip 的待錄狀態與提示列、錄音中／處理中卡／草稿沿用 #186 的截圖測試與無障礙。
- 拆的理由：#195 已標高風險，A 有不確定的 Android 背景限制要真機驗，B 的畫面可等示意稿核定後先做；且 A、B 邊界就是資料層與畫面的分界，merge 時互不重疊。

## 示意稿需要、但目前 V2 本機資料還沒有的欄位

- **待錄狀態**：`armed`、`armed_until`（隔天 00:00）、當次待錄的 `armed_attempted`（哪些 occurrence 已嘗試自動開始或跳過）；只存記憶體或本機設定，V2 目前沒有。
- **會議判定**：`meeting_keyword` 清單（V2 沒有這張表）、每場的 `manual_flag`（業務會議／不是業務會議／自動）與判定結果 `sales_meeting_reason`（`MEETING_KEYWORD`／`MANUAL`／非業務會議）；V2 目前連「業務會議」概念都還沒進來。
- **排程與結果**：每個 occurrence 的自動開始預定時間 `auto_start_at`（＝開始時間，供顯示「今天會自動錄」清單）、自動開始結果 `auto_start_outcome`（`started`／`stopped_by_user`／`skipped_overlap`／`unrecorded_read_failed`／`unrecorded_restricted`／`unrecorded_permission_lost`／`not_attempted`）；V2 目前沒有，`recording_session` 也沒有 `start_source`（自動／手動）與停止原因（`Vault.sq:4-18`）。
- **通知狀態**：待命通知與重疊跳過／未錄通知的 channel（`armed`）、送達結果（`POSTED`／`PERMISSION_DENIED`／`FAILED`）；V2 只有待辦提醒 channel 與錄音前景通知（`RecordingService.kt:118-150`）。
- **行事曆新鮮度給待錄用**：`CalendarSnapshot.readAtMs` 與 `CalendarSettingsUi.readFailed`／`lastSuccessAtMs` 已有（`CalendarCoordinator.kt:19-23`、`UiStates.kt` 的 `CalendarUi`），但目前沒有「這次自動開始前是否重讀成功」的每場讀取憑證，要新增（例如 `verified_at_ms` 或 `read_generation`）。
- **錄音規則對齊**：`meeting_label.end_ms` 已存（`Vault.sq:116-121`），但 `recording_session` 沒有「依會議結束＋10 分鐘／3 小時上限／靜音 5 分鐘／低空間」的 `auto_stop_at` 與 `stop_reason`；目前只有固定 `AUTO_STOP_MS = 2 小時`（`RecordingService.kt:329`），示意稿的錄音中畫面照現況畫、不假裝已經有 V0 的停止規則。
