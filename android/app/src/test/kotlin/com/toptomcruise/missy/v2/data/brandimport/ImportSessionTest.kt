package com.toptomcruise.missy.v2.data.brandimport

import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.Test

/** 票 #442：App 被系統關掉再開，做到一半的匯入要原樣接得回來。 */
class ImportSessionTest {
    @Test
    fun `everything about a half finished import survives being saved and read back`() {
        val session = ImportSession(
            batch = "batch1",
            rows = listOf(SourceRow(3, "舊客戶", listOf("山嵐茶行", "", "0912-345-678"))),
            total = 450,
            over = true,
            stage = ImportStage.UNDOING,
            draft = ImportDraft(
                listOf(
                    ImportItem(
                        id = 2,
                        name = "山嵐茶行",
                        contacts = listOf(ImportedContact("林美華", "經理", "a@example.com", "0912-345-678", "02-2712-3456", "12", true)),
                        note = "週三送\n要先打電話",
                        unsure = true,
                        sheet = "舊客戶",
                        kind = ImportKind.EXISTING,
                        brandId = "brand_1",
                        targets = listOf("山嵐茶行", "山嵐"),
                        excluded = true,
                        heldNumbers = listOf("20261103"),
                    ),
                    ImportItem(id = 3, name = "雲朵童裝", contacts = emptyList(), note = ""),
                ),
                listOf(UnclearRow(9, "舊客戶", "下次再聊")),
            ),
            outcomes = mapOf(
                2 to ItemOutcome(
                    done = true,
                    message = "沒有成功",
                    brandId = "brand_1",
                    createdBrand = true,
                    noteWritten = "週三送",
                    noteBase = 7,
                    noteSaved = true,
                    contacts = listOf(ContactRecord(0, "ct_1", false, listOf("email"), mapOf("email" to "a@example.com"), "brand_1")),
                ),
            ),
        )
        assertEquals(session, ImportSession.read(session.toJson()))
    }

    @Test
    fun `a damaged record is treated as no record`() {
        assertNull(ImportSession.read("{\"batch\":"))
    }
}
