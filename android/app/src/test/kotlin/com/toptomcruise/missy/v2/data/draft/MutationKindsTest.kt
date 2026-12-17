package com.toptomcruise.missy.v2.data.draft

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * 離線佇列的動作清單凍結（票 #85，Tom 2026-12-16 定）。
 *
 * 新增會改資料的動作預設要連網送出：等雲端回覆再改畫面，沒網路照實說、留住輸入、可重試，不進離線佇列。
 * 所以 [MutationRoute] 多一種或少一種就紅，這份清單與 `scripts/check-pr.mjs` 的 `offline-approved` 標籤一起守。
 * 確定要離線改，在 PR 貼 `offline-approved` 標籤並更新下面這份清單。
 */
class MutationRoutesTest {
    /** 已核准走離線佇列的六種：主幹五種＋票 #57 的 DRAFT_ASSIGN（PR 已貼 offline-approved）。 */
    private val offlineKinds = listOf(
        "LETTER_EDIT",
        "LETTER_ATTACHMENT",
        "PENDING_ANSWER",
        "TODO_ACTION",
        "SUGGESTION_DECISION",
        "DRAFT_ASSIGN",
    )

    @Test
    fun `離線佇列的動作只有已核准的六種`() {
        assertEquals(
            offlineKinds,
            MutationRoute.entries.map { it.name },
            "離線佇列的動作變了：新動作請走連網送出；確定要離線，要在 PR 貼 `offline-approved` 標籤並更新這份清單。",
        )
    }
}
