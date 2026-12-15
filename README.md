# Missy V2

商用多租戶 B2B 業務隨身副駕與類 SaaS 結構化業務畫布（個人超級業務優先 PLG，雙手機純原生體驗）。

## 核心閉環

1. **會中即時救場（Fast/Slow Dual-Loop）**：前景收音串流結合雲端毫秒級機率門檻篩選，< 1.8 秒自租戶知識庫浮出 3 行應對提詞；背景慢迴圈同步萃取結構化商機證據並預備會後草稿。
2. **結構化業務區塊即上下文（`HumanDeltaEvent`）**：在待辦、品牌、信稿與附件等類 SaaS 區塊上，AI 先預填推進建議；人類每次改字、換附件、改期都轉為結構化差異事件餵回 Session，自動連動關聯區塊並累積個人習慣。
3. **分級隱私與零打擾刪卡校準**：原始錄音、完整逐字原話、名片原圖與私人備忘預設只留手機本地 SQLite 私密金庫；刪卡走 0ms 樂觀更新＋4 秒復原條與選填一鍵原因膠囊，累積同模式不明刪卡收進晚間日結卡一次確認。

## 倉庫結構（僅列已建目錄）

- `contract/`：跨語言唯一通訊、版本相容與樂觀同步契約（HTTP / WebSocket 訊框、`HumanDeltaEvent`、`LocalSourceRef`、`IdempotencyKey` 與雙端共用 JSON 測試向量）。
- `cloud/`：多租戶雲端大腦（Cloudflare Workers + Hono + Durable Objects，Strict TypeScript、認證/OAuth 保險箱、成本熔斷與 Property Oracles）。
- `android/`：Android 純原生感官、本地私密金庫與業務區塊 UI（Kotlin + Jetpack Compose，獨立包名 `com.toptomcruise.missy.v2`，與既有 v0 雙軌並存；Phase 2 再依定型契約擴展純原生 SwiftUI `ios/`）。

## 開發指令

- 文件防長篇檢查：`node scripts/check-docs.mjs`（push／PR 由 GitHub Actions 自動跑；`--update` 只會下調 `docs-budget.json`；放寬或新增檔案要手改該檔）。
- Android 建置與 lint：`android\gradlew.bat -p android --console=plain assembleDebug check`。

## 授權

本專案以 GNU Affero General Public License v3.0（AGPL-3.0）授權，條文全文見 [`LICENSE`](LICENSE)。
