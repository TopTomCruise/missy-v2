# Missy V2 — Root Agent Rules

1. **Code Over Prose**：本倉禁止新增 `docs/adr/`、長篇 Markdown 規格書或「請注意不要…」警告段落。新規定必須落成編譯器型別、Linter 或自動化測試；跨層特殊取捨僅在 `ARCHITECTURE.md` 記單行理由。
2. **Oracle Verification Gate**：審查與退修只認「跑出紅燈的可重現測試或 `*.oracle.test.ts` 反例」；禁止無實測依據的假設性防禦挑刺與過度設計。
3. **Scoped Principles（進子目錄必讀）**：
   - 修改 `cloud/` 時遵循 [`cloud/AGENTS.md`](cloud/AGENTS.md)。
   - 修改 `android/` 或 `shared/` 時遵循 [`android/AGENTS.md`](android/AGENTS.md)，視覺與互動變更先走 `ui-routing` 技能。
4. **Safety**：嚴禁提交任何 API Key、Token、客戶真實個資或將測試斷言改弱以求過關。
