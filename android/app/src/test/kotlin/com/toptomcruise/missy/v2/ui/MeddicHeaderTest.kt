package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.domain.MEDDIC_KEYS
import com.toptomcruise.missy.v2.data.domain.MeddicCell
import com.toptomcruise.missy.v2.data.domain.MeddicState
import com.toptomcruise.missy.v2.data.domain.meddicCells
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** V0 `R1BrandUiTest` 的 S-100 兩條搬過來；唯一改的數值：只有待查不算有依據（票 #411），4／6 變 3／6。 */
class MeddicHeaderTest {
    private fun cells(vararg states: MeddicState): List<MeddicCell> =
        MEDDIC_KEYS.zip(states).map { (key, state) -> MeddicCell(key, state, emptyList()) }

    @Test
    fun S100_頁首核對例_缺兩類一類待確認() {
        val header = meddicHeader(
            cells(
                MeddicState.GAP,
                MeddicState.EVIDENCE,
                MeddicState.NEEDS_REVIEW,
                MeddicState.GAP,
                MeddicState.MANUAL,
                MeddicState.CONFIRMED,
            ),
        )

        assertEquals("MEDDIC 3／6 有依據", header.headline)
        assertEquals("缺：量化指標、決策流程", header.missing)
        assertEquals("待確認：決策標準", header.pending)
        assertEquals("MEDDIC 3／6 有依據，缺量化指標、決策流程，待確認決策標準", header.spoken)
    }

    @Test
    fun S100_沒有任何證據_零有依據六類全缺_沒有待確認段() {
        val header = meddicHeader(meddicCells(emptyList()))

        assertEquals("MEDDIC 0／6 有依據", header.headline)
        assertEquals("缺：量化指標、預算決策者、決策標準、決策流程、痛點、內部支持者", header.missing)
        assertEquals(null, header.pending)
    }
}
