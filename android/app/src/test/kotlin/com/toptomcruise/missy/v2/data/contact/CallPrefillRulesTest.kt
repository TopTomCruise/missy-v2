package com.toptomcruise.missy.v2.data.contact

import com.toptomcruise.missy.v2.CounterpartConfidence
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.SuggestedCounterpart
import com.toptomcruise.missy.v2.data.judgement.CallJudgementOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 票 #541：逐列驗證通話草稿自動預填與復原的純規則。 */
class CallPrefillRulesTest {
    private val brandA = "brand_qinghe"
    private val brandB = "brand_shanwu"
    private val liveBrands = setOf(brandA, brandB)

    private fun draft(
        brandId: String = brandA,
        brandName: String = "晴禾選品",
        brandStatus: DraftAssignmentStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
        name: String? = null,
        confidence: CounterpartConfidence = CounterpartConfidence.COUNTERPART_CONFIDENCE_HIGH,
        options: List<String> = emptyList(),
    ): Draft = Draft.newBuilder()
        .setDraftId("draft_541")
        .setBrandId(brandId)
        .setBrandDisplayName(brandName)
        .setBrandAssignmentStatus(brandStatus)
        .apply {
            if (name != null || options.isNotEmpty()) {
                setSuggestedCounterpart(
                    SuggestedCounterpart.newBuilder()
                        .setName(name.orEmpty())
                        .setConfidence(confidence)
                        .addAllOptions(options)
                        .build(),
                )
            }
        }
        .build()

    @Test
    fun `已存聯絡人比對得到的以手機為準，模型猜的不同也不蓋過`() {
        val match = LocalCallMatchRecord(
            recordingId = "rec_1",
            source = CallSource.PHONE_CALL,
            matchedContactId = "ct_existing",
            matchedBy = CallMatchedBy.PHONE,
            candidateBrandIds = listOf(brandA),
            chosenBrandId = brandA,
        )
        val result = CallPrefillRules.plan(
            match = match,
            draft = draft(brandId = brandB, brandName = "山霧美業", name = "另一個人"),
            existingContacts = emptyList(),
            liveBrandIds = liveBrands,
        )
        assertEquals(CallPrefillRules.PrefillAction.None, result)
    }

    @Test
    fun `對不到且模型有把握既有品牌與對方姓名_直接歸品牌並建聯絡人`() {
        val match = LocalCallMatchRecord(
            recordingId = "rec_2",
            source = CallSource.LINE_CALL,
            lineNameNorm = "晴禾-陳怡君",
        )
        val action = CallPrefillRules.plan(
            match = match,
            draft = draft(brandId = brandA, brandName = "晴禾選品", name = "陳怡君"),
            existingContacts = emptyList(),
            liveBrandIds = liveBrands,
        ) as CallPrefillRules.PrefillAction.AutoCreateContact
        assertEquals("陳怡君", action.draft.name)
        assertEquals(listOf(brandA), action.draft.brandIds)
        assertEquals("晴禾-陳怡君", action.draft.lineName)
        assertEquals(ContactOrigin.LINE_REMEMBER, action.draft.origin)
        assertEquals(brandA, action.updatedMatch.chosenBrandId)
        assertTrue(action.updatedMatch.brandAutoPrefilled)
        assertEquals(CallPrefillState.AUTO_CREATED, action.updatedMatch.prefillState)
        assertNull(action.updatedMatch.lineNameNorm)
    }

    @Test
    fun `同一品牌已有同名或同稱呼的人_不新建不合併改問是不是這一位`() {
        val existing = Contact(id = "ct_lin", name = "林經理", brandIds = listOf(brandA), phone = "0911111111")
        val match = LocalCallMatchRecord(
            recordingId = "rec_3",
            source = CallSource.PHONE_CALL,
            phoneNorm = "0922222222",
        )
        val action = CallPrefillRules.plan(
            match = match,
            draft = draft(brandId = brandA, brandName = "晴禾選品", name = " 林經理 "),
            existingContacts = listOf(existing),
            liveBrandIds = liveBrands,
        ) as CallPrefillRules.PrefillAction.UpdateMatch
        assertEquals(CallPrefillState.AUTO_DISAMBIGUATE, action.updated.prefillState)
        assertEquals(listOf("ct_lin"), action.updated.candidateContactIds)
        assertEquals("林經理", action.updated.suggestedName)
        assertEquals(brandA, action.updated.chosenBrandId)
    }

    @Test
    fun `知道人不知道品牌_先暫存姓名不建聯絡人_選好品牌後自動建立`() {
        val match = LocalCallMatchRecord(
            recordingId = "rec_4",
            source = CallSource.PHONE_CALL,
            phoneNorm = "0933333333",
        )
        val step1 = CallPrefillRules.plan(
            match = match,
            draft = draft(
                brandId = "brand_fallback",
                brandName = "未命名品牌",
                brandStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
                name = "周明德",
            ),
            existingContacts = emptyList(),
            liveBrandIds = liveBrands,
        ) as CallPrefillRules.PrefillAction.UpdateMatch
        assertNull(step1.updated.chosenBrandId)
        assertEquals("周明德", step1.updated.suggestedName)

        // 使用者選好品牌後再跑一次，不用再按第二次確認，直接建立。
        val step2 = CallPrefillRules.plan(
            match = step1.updated.copy(chosenBrandId = brandB, brandAutoPrefilled = false),
            draft = draft(brandId = brandB, brandName = "山霧美業", brandStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED),
            existingContacts = emptyList(),
            liveBrandIds = liveBrands,
        ) as CallPrefillRules.PrefillAction.AutoCreateContact
        assertEquals("周明德", step2.draft.name)
        assertEquals(listOf(brandB), step2.draft.brandIds)
        assertEquals("0933333333", step2.draft.phone)
        assertFalse(step2.updatedMatch.brandAutoPrefilled)
    }

    @Test
    fun `矛盾選項不硬填_留空並保留選項給使用者按`() {
        val match = LocalCallMatchRecord(
            recordingId = "rec_5",
            source = CallSource.LINE_CALL,
            lineNameNorm = "王大明",
        )
        val action = CallPrefillRules.plan(
            match = match,
            draft = draft(
                brandId = brandA,
                name = "",
                confidence = CounterpartConfidence.COUNTERPART_CONFIDENCE_LOW,
                options = listOf("陳怡君", "王大明"),
            ),
            existingContacts = emptyList(),
            liveBrandIds = liveBrands,
        ) as CallPrefillRules.PrefillAction.UpdateMatch
        assertEquals(listOf("陳怡君", "王大明"), action.updated.suggestedOptions)
        assertEquals(CallPrefillState.NONE, action.updated.prefillState)
    }

    @Test
    fun `模型沒回姓名或把握不夠_不自動建聯絡人_留給原本記住這支電話流程`() {
        val match = LocalCallMatchRecord(
            recordingId = "rec_6",
            source = CallSource.PHONE_CALL,
            phoneNorm = "0944444444",
        )
        val action = CallPrefillRules.plan(
            match = match,
            draft = draft(brandId = brandA, name = "小周", confidence = CounterpartConfidence.COUNTERPART_CONFIDENCE_LOW),
            existingContacts = emptyList(),
            liveBrandIds = liveBrands,
        ) as CallPrefillRules.PrefillAction.UpdateMatch
        assertEquals(brandA, action.updated.chosenBrandId)
        assertEquals(CallPrefillState.NONE, action.updated.prefillState)
        assertEquals("0944444444", action.updated.phoneNorm)
    }

    @Test
    fun `私人通話不建聯絡人也不送LINE名稱`() {
        val match = LocalCallMatchRecord(
            recordingId = "rec_7",
            source = CallSource.LINE_CALL,
            lineNameNorm = "媽媽",
        )
        assertNull(
            CallPrefillRules.lineNameForDraftRequest(
                match = match,
                judgementOutcome = CallJudgementOutcome.PERSONAL,
                draftDeleted = false,
                skipHeld = false,
            ),
        )
        assertEquals(
            CallPrefillRules.PrefillAction.None,
            CallPrefillRules.plan(match, draft(name = "媽媽"), emptyList(), liveBrands, isPersonal = true),
        )
    }

    @Test
    fun `LINE名稱只在非私人且未配對且使用者未處理的LINE通話送出`() {
        val unmatchedLine = LocalCallMatchRecord(recordingId = "rec_l1", source = CallSource.LINE_CALL, lineNameNorm = "晴禾-陳怡君")
        assertEquals(
            "晴禾-陳怡君",
            CallPrefillRules.lineNameForDraftRequest(unmatchedLine, CallJudgementOutcome.BUSINESS, false, false),
        )
        assertNull(
            CallPrefillRules.lineNameForDraftRequest(
                unmatchedLine.copy(matchedContactId = "ct_1", candidateBrandIds = listOf(brandA)),
                CallJudgementOutcome.BUSINESS, false, false,
            ),
        )
        assertNull(
            CallPrefillRules.lineNameForDraftRequest(
                unmatchedLine.copy(prefillState = CallPrefillState.USER_UNDONE),
                CallJudgementOutcome.BUSINESS, false, false,
            ),
        )
        val phone = LocalCallMatchRecord(recordingId = "rec_p1", source = CallSource.PHONE_CALL, phoneNorm = "0912345678")
        assertNull(CallPrefillRules.lineNameForDraftRequest(phone, CallJudgementOutcome.BUSINESS, false, false))
    }

    @Test
    fun `按復原只收回未改過的自動建立聯絡人與歸屬_使用者改過名字的留下_且重整不再填回`() {
        val created = Contact(id = "ct_auto", name = "陳怡君", brandIds = listOf(brandA), lineName = "晴禾-陳怡君", origin = ContactOrigin.LINE_REMEMBER)
        val hash = CallPrefillRules.contactSnapshotHash(created)
        val match = LocalCallMatchRecord(
            recordingId = "rec_8",
            source = CallSource.LINE_CALL,
            chosenBrandId = brandA,
            brandAutoPrefilled = true,
            rememberPrompted = true,
            rememberedContactId = created.id,
            prefillState = CallPrefillState.AUTO_CREATED,
            contactInitialName = created.name,
            contactInitialHash = hash,
        )

        val untouchedUndo = CallPrefillRules.planUndo(match, created)
        assertEquals(created.id, untouchedUndo.deleteContactId)
        assertFalse(untouchedUndo.keepContact)
        assertTrue(untouchedUndo.clearAutoBrand)
        assertNull(untouchedUndo.updatedMatch.chosenBrandId)
        assertEquals(CallPrefillState.USER_UNDONE, untouchedUndo.updatedMatch.prefillState)

        // 重整這份草稿不再填回。
        assertEquals(
            CallPrefillRules.PrefillAction.None,
            CallPrefillRules.plan(untouchedUndo.updatedMatch, draft(name = "陳怡君"), emptyList(), liveBrands),
        )

        // 使用者改過名字 → 聯絡人留下，只撤回自動品牌狀態與標記已復原。
        val edited = created.copy(name = "陳怡君（採購）")
        val editedUndo = CallPrefillRules.planUndo(match, edited)
        assertNull(editedUndo.deleteContactId)
        assertTrue(editedUndo.keepContact)
        assertTrue(editedUndo.clearAutoBrand)
        assertEquals(CallPrefillState.USER_UNDONE, editedUndo.updatedMatch.prefillState)
    }

    @Test
    fun `已有相同電話或LINE名稱的聯絡人時直接連結不建第二位`() {
        val existing = Contact(id = "ct_same_line", name = "陳怡君", brandIds = listOf(brandA), lineName = "晴禾-陳怡君")
        val match = LocalCallMatchRecord(
            recordingId = "rec_9",
            source = CallSource.LINE_CALL,
            lineNameNorm = "晴禾-陳怡君",
        )
        val action = CallPrefillRules.plan(
            match = match,
            draft = draft(brandId = brandA, name = "陳怡君"),
            existingContacts = listOf(existing),
            liveBrandIds = liveBrands,
        ) as CallPrefillRules.PrefillAction.LinkExistingContact
        assertEquals(existing.id, action.contactId)
        assertNull(action.updatedMatch.lineNameNorm)
    }
}
