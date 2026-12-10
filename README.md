# Missy V2

商用多租戶 B2B 業務隨身副駕與空間化共同畫布（個人超級業務優先 PLG，雙手機純原生體驗）。

## 核心閉環

1. **會中即時救場（Fast / Slow Dual-Loop）**：會議現場開啟前景收音串流（支援零音檔落盤合規模式），< 1.8 秒自租戶知識庫浮出 3 行極簡應對提詞；背景同步累積商機證據並預備會後草稿。
2. **共同畫布即上下文（`HumanDeltaEvent`）**：信稿、附件架與跟進待辦同處一張綁定 SSOT `(workspaceId, entityId, revision)` 的畫布；人類在畫布上的改字與換附件直接成為 AI 的新上下文並自動連動待辦。
3. **零打擾刪卡校準**：移除建議卡走 0ms 本地樂觀更新＋4 秒復原條與選填一鍵原因膠囊；單次刪卡不亂泛化，累積同模式不明刪卡收進晚間日結卡一次確認。

## 倉庫結構

- `cloud/`：多租戶雲端大腦（Cloudflare Workers + Hono + Durable Objects，Strict TypeScript + Property Oracles）。
- `shared/`：Kotlin Multiplatform（KMP）薄本地同步層（本地 SQLite 0ms 樂觀快取、離線事件佇列、WebSocket 重連）。
- `android/`：Android 純原生感官與畫布端（Jetpack Compose，獨立包名 `com.toptomcruise.missy.v2`，與手機既有 v0 並存零干擾）。
- `ios/`：（Phase 2）iOS 純原生端（Swift + SwiftUI，對照 Android 定型契約與畫面生成）。
