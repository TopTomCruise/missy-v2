package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.ExpectedClose
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.constraints.IntRange
import net.jqwik.api.constraints.Size
import org.junit.jupiter.api.Assertions.assertEquals

/** 票 #412：快照到的順序怎麼亂，手機留的都是版本最大的那一份預期成交日。 */
class SnapshotMergeTest {
    private fun snapshot(revision: Int): DealSnapshot {
        val builder = DealSnapshot.newBuilder()
        // 0＝舊雲端或沒填過：整個欄位不帶。
        if (revision > 0) builder.expectedClose = ExpectedClose.newBuilder().setRevision(revision.toLong()).setDate("v$revision").build()
        return builder.build()
    }

    @Property(seed = "412001", tries = 300)
    fun `晚到的舊快照蓋不掉新的預期成交日`(@ForAll @Size(min = 1, max = 8) revisions: List<@IntRange(min = 0, max = 6) Int>) {
        var held: DealSnapshot? = null
        for (revision in revisions) held = keepNewerParts(held, snapshot(revision))

        val newest = revisions.max()
        assertEquals(if (newest == 0) "" else "v$newest", held!!.expectedClose.date)
    }
}
