# Cloud Backend Rules (`cloud/`)

技術棧：Cloudflare Workers + Hono + Durable Objects + Strict TypeScript（禁 `any`，ID 一律使用 Branded Types 如 `WorkspaceId`、`BrandId`、`EntityRevision`）。

## 設計原則

1. **Multi-Tenant by Construction**：所有 DB / RAG / R2 / DO 存取函式簽章必收經驗證的 `WorkspaceContext`，由型別系統阻絕跨租戶查詢，不靠呼叫端記得加 `WHERE`。
2. **Thin Harness, Semantic Tools**：模型透過正交、語意化的領域工具直接讀寫 SSOT 並取得結構化回執（含新 `revision` 與連動影響清單）；Harness 只攔截越權、版本衝突與不可逆外部動作（如外寄信件），不替模型硬編碼業務流程分支。
3. **Human Action = Agent Context**：前端送來的畫布編修、換附件與刪卡一律正規化為帶 diff 的 `HumanDeltaEvent`，可透過 `steer` / `followUp` 注入對應工作的 Durable Object Session。
4. **Property Oracles (`*.oracle.test.ts`)**：核心狀態轉移必須配備獨立純記憶體參考模型（Independent Reference Model）與 `fast-check` 隨機事件序列測試（驗證跨租戶零外洩、外寄未核准零呼叫、品牌掉件零幽靈卡、單次無標籤刪卡零全域泛化）。
