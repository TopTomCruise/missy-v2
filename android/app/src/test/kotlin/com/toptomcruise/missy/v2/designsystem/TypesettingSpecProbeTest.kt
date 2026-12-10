package com.toptomcruise.missy.v2.designsystem

import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

class TypesettingSpecProbeTest {
    @Test
    fun bindsEachParagraphTail() {
        assertEquals("先回\u2060覆\u2060。\n再報\u2060價\u2060。", noOrphan("先回覆。\n再報價。"))
    }

    @Test
    fun preservesProtectedSlash() {
        assertEquals("提案\u2060／報\u2060價", noOrphan("提案\u2060／報價"))
    }
}
