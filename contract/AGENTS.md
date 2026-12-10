# Cross-Platform Contract & Sync Rules (`contract/`)

本目錄管轄 `cloud/`（TypeScript）與 `android/` / 未來 `ios/`（Kotlin / Swift）之間的**所有中間通訊、離線同步、跨版本相容與本地引用契約**。

## 1. 線路協定與手機跨版本相容（Wire & Versioning）
- **Single Schema Truth**：所有 HTTP 端點、會中收音/提詞 WebSocket 訊框、認證錯誤碼與同步封包一律先在此定義機器可讀 Schema，禁止單端私自增刪欄位。
- **Mobile Backward Compatibility**：因手機用戶不會與雲端同步更新 APK/IPA，線上契約變更預設只能 **Additive-only（新增可選欄位、保留舊欄位語義）**；破壞性變更必須升協定版號並提供雙版本相容期與測試。

## 2. 離線樂觀同步、衝突所有權與冪等（Sync, Conflict & Idempotency）
- **Idempotent Mutations**：每筆客戶端變更（改信稿、換附件、改期、刪卡、核准外寄）必帶唯一 `clientMutationId` 與基底 `(entityId, baseRevision)`；雲端重放同一 `clientMutationId` 必須冪等回傳相同回執。
- **Resumable Pull**：同步補拉以 Workspace 已提交游標＋權威快照＋刪除標記重建，回執（receipt）與變更寫入同一交易。
- **Human Ownership on Conflict**：若人類修改某欄位／區段時雲端背景 Agent 已推進 `revision`，人類碰過的內容永遠優先保留，雲端 Agent 變更退化為附加建議 Diff，絕不靜默覆蓋人類輸入。
- **Field-Level Draft Merge**：信稿主旨／正文人改過即整欄歸人，AI 新版只成建議膠囊（diff、一鍵套用）；收件者／副本／密件副本 AI 永遠只能建議；附件以附件 ID 集合合併，人移除的有 tombstone 不復活、AI 新增的成建議；只看或核准不算人改過。
- **External Side-Effect Gate**：核准外寄等不可逆指令只准線上、針對凍結稿，必綁定精確 `(entityId, approvedRevision, payloadHash, idempotencyKey)`，任何相關欄位或附件變動即令舊核准失效。

## 3. 分級隱私跨端指標（`LocalSourceRef`）
- 雲端結構化筆記引用原始音訊或原話時，僅傳遞不含敏感正文的 `LocalSourceRef(deviceId, recordingId, startMs, endMs, localDigest)`；手機端比對自身 `deviceId` 後向本地 SQLite 私密金庫定位播放或展開原話。
- **`LocalSourceFetch`**：手機在線時才可依 `LocalSourceRef` 暫態上傳指定片段供 Agent 引用（用完即釋放）；手機離線時 Agent 明說看不到原話，不得以摘要冒充客戶原話。

## 4. 雙端黃金測試向量（`contract/vectors/*.json`）
- 樂觀更新重放（Rebase）、衝突收斂、卡片投影與 `Suppression` 抑制規則，皆須在此提供語言中立的 JSON 測試向量，`cloud/`（Vitest）與 `android/`（JUnit）必須讀取同一份檔案斷言結果逐位元一致。
