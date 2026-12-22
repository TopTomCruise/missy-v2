package com.toptomcruise.missy.v2.data.handoff

import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.CallLabels
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.OCCURRED
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.WORKSPACE
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.open
import com.toptomcruise.missy.v2.data.testDatabase
import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 票 #182：只在已驗證的 AUDIO 電話交接邊界接住助手 PR #170 輸出的可選
 * verifiedCallerName；callerName、phoneNumber、CALL_STARTED 與非電話來源都不採信。
 * 缺欄、型別錯誤、空名、號碼或 Unknown number 都退成只有方向與「這通通話」，錄音照收。
 */
class VerifiedCallerNameTest {
    private val clock = FixedClock(OCCURRED + 60_000)
    private val filesDir: File = TestDatabaseDirs.newDir("verified-caller-")
    private val vault = Vault(testDatabase(), clock)
    private val ownership = HandoffFixtures.Ownership()

    companion object {
        /** PR #170 公開的合成 payload（AUDIO 來電已核實名字；名字是虛構測試值）。 */
        const val BASE_ID = "h-1820123456789abcdef0123456789ab"
        const val VERIFIED_PAYLOAD =
            """{"schemaVersion":1,"protocol":1,"kind":"AUDIO","handoffId":"h-1820123456789abcdef0123456789ab","sourceKind":"PHONE_INCOMING","occurredAt":"2025-12-18T03:33:20+08:00","durationMs":42000,"direction":"INCOMING","phoneNumber":null,"callerName":null,"verifiedCallerName":"林小雨","audioSides":"BOTH","complete":true,"channelLayout":"MONO_MIXED","segments":[{"sequence":1,"durationMs":42000,"uri":"content://com.toptomcruise.missy.recorderhelper.files/handoffs/h-1820123456789abcdef0123456789ab/1.wav"}]}"""

        /** missy-app#172 說明附的實際送出內容（公司電話）。 */
        const val HELPER_172_PAYLOAD =
            """{"schemaVersion":1,"protocol":1,"kind":"AUDIO","handoffId":"h-0123456789abcdef0123456789abcdef","sourceKind":"CLOUD_PBX","occurredAt":"2025-12-17T19:33:20Z","durationMs":30000,"direction":"UNKNOWN","phoneNumber":null,"callerName":null,"appCallerName":"王小明","audioSides":null,"complete":true,"channelLayout":"MONO_MIXED","segments":[{"sequence":1,"durationMs":30000,"uri":"content://com.toptomcruise.missy.recorderhelper.files/handoffs/h-0123456789abcdef0123456789abcdef/1.wav"}]}"""

        /** 同一筆在撤權後補送：沒有 verifiedCallerName。 */
        const val REVOKED_PAYLOAD =
            """{"schemaVersion":1,"protocol":1,"kind":"AUDIO","handoffId":"h-1820123456789abcdef0123456789ab","sourceKind":"PHONE_INCOMING","occurredAt":"2025-12-18T03:33:20+08:00","durationMs":42000,"direction":"INCOMING","phoneNumber":null,"callerName":null,"audioSides":"BOTH","complete":true,"channelLayout":"MONO_MIXED","segments":[{"sequence":1,"durationMs":42000,"uri":"content://com.toptomcruise.missy.recorderhelper.files/handoffs/h-1820123456789abcdef0123456789ab/1.wav"}]}"""
    }

    @Test
    fun `170 合成 payload 真收件到 call_label 顯示和林小雨的通話且檔名收據不帶名字`() {
        val (handoff, receivedName) = receive(VERIFIED_PAYLOAD)
        assertEquals("林小雨", receivedName, "收件邊界只讀已核實欄位")

        val stored = stored(store().accept(handoff, open(), verifiedCallerName = receivedName))

        assertFalse(stored.duplicate)
        val label = vault.callLabel(stored.recordingId)
        assertEquals("INCOMING", label?.direction)
        assertEquals("林小雨", label?.counterpart_name)
        assertEquals("和林小雨的通話", CallLabels.title(label?.counterpart_name))
        assertEquals("來電", CallLabels.directionLabel(com.toptomcruise.missy.v2.data.domain.CallDirection.INCOMING))
        assertTrue(vault.session(stored.recordingId) != null)
        assertEquals(CallHandoffStore.STATUS_STORED, vault.handoffReceipt(BASE_ID)?.status)
        assertNull(vault.handoffReceipt(BASE_ID)?.reason)
        // 姓名不進檔名、收據或收據原因，也不多出第二場。
        val names = File(filesDir, "recordings/$WORKSPACE/${stored.recordingId}").listFiles().orEmpty().map { it.name }.sorted()
        assertEquals(listOf("00000.wav"), names)
        assertTrue(names.none { it.contains("林小雨") })
        assertEquals(1, vault.allSessions().size)
    }

    @Test
    fun `無名舊版與只帶 callerName phoneNumber 的 payload 都不進標籤，錄音照收`() {
        val old = receive(REVOKED_PAYLOAD)
        val first = stored(store().accept(old.first, open(), verifiedCallerName = old.second))
        assertNull(old.second)
        assertEquals("INCOMING", vault.callLabel(first.recordingId)?.direction)
        assertNull(vault.callLabel(first.recordingId)?.counterpart_name)
        assertEquals("這通通話", CallLabels.title(vault.callLabel(first.recordingId)?.counterpart_name))
        assertTrue(vault.session(first.recordingId) != null)

        // 未核實的 callerName／phoneNumber 即使有值也不能被拿來當名字。
        val untrustedId = "h-182untrusted0000000000000000001"
        val untrustedPayload = REVOKED_PAYLOAD
            .replace(BASE_ID, untrustedId)
            .replace("\"callerName\":null", "\"callerName\":\"未核實鄰居\"")
            .replace("\"phoneNumber\":null", "\"phoneNumber\":\"+15550100000\"")
        val untrusted = receive(untrustedPayload)
        val second = stored(store().accept(untrusted.first, open(), verifiedCallerName = untrusted.second))
        assertNull(untrusted.second)
        assertEquals("INCOMING", vault.callLabel(second.recordingId)?.direction)
        assertNull(vault.callLabel(second.recordingId)?.counterpart_name)
        assertTrue(vault.session(second.recordingId) != null)
    }

    @Test
    fun `callerName 與 phoneNumber 不覆蓋或取代 verifiedCallerName`() {
        val id = "h-182mixedfield000000000000000001"
        val payload = VERIFIED_PAYLOAD
            .replace(BASE_ID, id)
            .replace("\"callerName\":null", "\"callerName\":\"未核實鄰居\"")
            .replace("\"phoneNumber\":null", "\"phoneNumber\":\"+15550100000\"")
        val (handoff, receivedName) = receive(payload)
        assertEquals("林小雨", receivedName)
        val stored = stored(store().accept(handoff, open(), verifiedCallerName = receivedName))
        assertEquals("林小雨", vault.callLabel(stored.recordingId)?.counterpart_name)
    }

    @Test
    fun `缺欄與型別錯誤都不算名字，錄音照收`() {
        val variants = listOf(
            "missing" to null,
            "null" to "\"verifiedCallerName\":null,",
            "number" to "\"verifiedCallerName\":123,",
            "boolean" to "\"verifiedCallerName\":true,",
            "object" to "\"verifiedCallerName\":{\"name\":\"林小雨\"},",
            "array" to "\"verifiedCallerName\":[\"林小雨\"],",
            "empty" to "\"verifiedCallerName\":\"\",",
            "blank" to "\"verifiedCallerName\":\"   \",",
        )
        variants.forEachIndexed { index, (label, field) ->
            val id = "h-182type${index.toString().padStart(2, '0')}0000000000000000000000"
            val payload = if (field == null) {
                REVOKED_PAYLOAD.replace(BASE_ID, id)
            } else {
                VERIFIED_PAYLOAD.replace(BASE_ID, id).replace("\"verifiedCallerName\":\"林小雨\",", field)
            }
            val (handoff, name) = receive(payload)
            assertNull(name, "$label 不得被當成名字")
            val stored = stored(store().accept(handoff, open(), verifiedCallerName = name))
            val callLabel = vault.callLabel(stored.recordingId)
            assertEquals("INCOMING", callLabel?.direction, "$label 仍保留方向")
            assertNull(callLabel?.counterpart_name, "$label 不得寫入姓名")
            assertEquals("這通通話", CallLabels.title(callLabel?.counterpart_name))
            assertTrue(vault.session(stored.recordingId) != null, "$label 錄音照收")
        }
    }

    @Test
    fun `號碼與 Unknown number 等佔位字都不是名字`() {
        val badNames = listOf(
            "+15550100000",
            "0912-345-678",
            "886912345678",
            "Unknown number",
            "unknown caller",
            "Private",
            "withheld",
            "anonymous",
            "no caller id",
            "unavailable",
            "12345",
            "---",
            "１２３４５",
        )
        badNames.forEachIndexed { index, bad ->
            val id = "h-182badname${index.toString().padStart(2, '0')}00000000000000000000"
            val payload = VERIFIED_PAYLOAD
                .replace(BASE_ID, id)
                .replace("\"林小雨\"", "\"$bad\"")
            val (handoff, name) = receive(payload)
            assertNull(name, "號碼／佔位字不得被當成名字：$bad")
            val stored = stored(store().accept(handoff, open(), verifiedCallerName = name))
            assertEquals("INCOMING", vault.callLabel(stored.recordingId)?.direction)
            assertNull(vault.callLabel(stored.recordingId)?.counterpart_name, "不能把 $bad 寫進標籤")
            assertEquals("這通通話", CallLabels.title(vault.callLabel(stored.recordingId)?.counterpart_name))
            assertTrue(vault.session(stored.recordingId) != null)
        }
        assertEquals("這通通話", CallLabels.title("Unknown number"))
        assertEquals("這通通話", CallLabels.title("unknown number"))
        assertEquals("這通通話", CallLabels.title("private"))
    }

    @Test
    fun `暫時失敗未成功的重送只採該次有效值，撤權後補送只剩方向`() {
        // 第一次帶已核實名字但來源讀不到（暫時失敗）：不寫收據、場次或標籤。
        val firstHandoff = receive(VERIFIED_PAYLOAD).first
        val failed = store().accept(firstHandoff) { null }
        assertEquals(CallHandoffResult.Rejected(CallHandoffStore.REASON_STORAGE_FAILED), failed)
        val id = HandoffProtocol.recordingIdFor(BASE_ID)
        assertNull(vault.session(id))
        assertNull(vault.handoffReceipt(BASE_ID))
        assertNull(vault.callLabel(id))

        // 撤權後補送：同一個 handoffId 在這一次沒有名字，成功收下就只記方向。
        val revoked = receive(REVOKED_PAYLOAD)
        assertNull(revoked.second)
        val stored = stored(store().accept(revoked.first, open(), verifiedCallerName = revoked.second))
        assertEquals("INCOMING", vault.callLabel(stored.recordingId)?.direction)
        assertNull(vault.callLabel(stored.recordingId)?.counterpart_name)
        assertEquals("這通通話", CallLabels.title(vault.callLabel(stored.recordingId)?.counterpart_name))
        assertTrue(vault.session(stored.recordingId) != null)
    }

    @Test
    fun `首次失敗後用該次有效值成功`() {
        val id = "h-182retry0000000000000000000002"
        val payload = VERIFIED_PAYLOAD.replace(BASE_ID, id)
        val (handoff, name) = receive(payload)
        assertEquals("林小雨", name)
        // 第一次讀不到檔（暫時失敗，無收據）。
        assertEquals(
            CallHandoffResult.Rejected(CallHandoffStore.REASON_STORAGE_FAILED),
            store().accept(handoff, open = { null }, verifiedCallerName = "舊嘗試的名字"),
        )

        val stored = stored(store().accept(handoff, open(), verifiedCallerName = name))
        assertEquals("林小雨", vault.callLabel(stored.recordingId)?.counterpart_name)
    }

    @Test
    fun `首次成功有收據後補送不更新也不覆蓋既有標籤`() {
        val (handoff, name) = receive(VERIFIED_PAYLOAD)
        val first = stored(store().accept(handoff, open(), verifiedCallerName = name))
        assertEquals("林小雨", vault.callLabel(first.recordingId)?.counterpart_name)

        // 補送帶不同名字：收據已在，直接認回同一場，不覆蓋。
        val changedPayload = VERIFIED_PAYLOAD.replace("\"林小雨\"", "\"王小明\"")
        val (changedHandoff, changedName) = receive(changedPayload)
        val second = stored(store().accept(changedHandoff, open(), verifiedCallerName = changedName))
        assertTrue(second.duplicate)
        assertEquals(first.recordingId, second.recordingId)
        assertEquals("林小雨", vault.callLabel(first.recordingId)?.counterpart_name)

        // 補送沒有名字：既有名字不被清掉。
        val revoked = receive(REVOKED_PAYLOAD)
        val third = stored(store().accept(revoked.first, open(), verifiedCallerName = revoked.second))
        assertTrue(third.duplicate)
        assertEquals("林小雨", vault.callLabel(first.recordingId)?.counterpart_name)
    }

    @Test
    fun `首次成功無名字後補送帶名字也不回填覆蓋`() {
        val (revoked, noName) = receive(REVOKED_PAYLOAD)
        val first = stored(store().accept(revoked, open(), verifiedCallerName = noName))
        assertNull(vault.callLabel(first.recordingId)?.counterpart_name)

        val (named, name) = receive(VERIFIED_PAYLOAD)
        val second = stored(store().accept(named, open(), verifiedCallerName = name))
        assertTrue(second.duplicate)
        assertEquals("INCOMING", vault.callLabel(first.recordingId)?.direction)
        assertNull(vault.callLabel(first.recordingId)?.counterpart_name, "首次成功已收據，補送不能回填或覆蓋")
    }

    @Test
    fun `去電也收已核實名字，非電話來源與無音檔中繼都不留名字`() {
        val outgoingId = "h-182outgoing000000000000000001"
        val outgoingPayload = VERIFIED_PAYLOAD
            .replace(BASE_ID, outgoingId)
            .replace("\"PHONE_INCOMING\"", "\"PHONE_OUTGOING\"")
            .replace("\"direction\":\"INCOMING\"", "\"direction\":\"OUTGOING\"")
        val (outgoing, outgoingName) = receive(outgoingPayload)
        val outStored = stored(store().accept(outgoing, open(), verifiedCallerName = outgoingName))
        assertEquals("OUTGOING", vault.callLabel(outStored.recordingId)?.direction)
        assertEquals("林小雨", vault.callLabel(outStored.recordingId)?.counterpart_name)

        listOf("LINE_CALL", "CLOUD_PBX", "GOOGLE_MEET").forEachIndexed { index, source ->
            val id = "h-182nonphone${index}000000000000000000"
            val payload = VERIFIED_PAYLOAD
                .replace(BASE_ID, id)
                .replace("\"PHONE_INCOMING\"", "\"$source\"")
            val (handoff, name) = receive(payload)
            assertNull(name, "$source 不得取電話已核實名字")
            val stored = stored(store().accept(handoff, open(), verifiedCallerName = "林小雨"))
            assertNull(vault.callLabel(stored.recordingId), "$source 不是電話，不能建立通話標籤")
            assertTrue(vault.session(stored.recordingId) != null, "$source 錄音照收")
        }

        val noAudioId = "h-182noaudio0000000000000000001"
        val noAudioPayload =
            """{"schemaVersion":1,"protocol":1,"kind":"NO_AUDIO","handoffId":"$noAudioId","sourceKind":"PHONE_INCOMING","occurredAt":"2025-12-18T03:33:20+08:00","durationMs":42000,"direction":"INCOMING","phoneNumber":null,"callerName":null,"verifiedCallerName":"林小雨","audioSides":null,"complete":false,"segments":[]}"""
        val noAudioStep = HandoffIntake.of(noAudioPayload)
        assertTrue(noAudioStep is HandoffIntake.Step.Accept)
        val noAudioHandoff = (noAudioStep as HandoffIntake.Step.Accept).handoff
        assertNull(VerifiedCallerName.read(noAudioPayload, noAudioHandoff))
        val noAudioResult = store().accept(noAudioHandoff, open(), verifiedCallerName = "林小雨")
        assertEquals(CallHandoffResult.NoAudio, noAudioResult)
        val noAudioRecordingId = HandoffProtocol.recordingIdFor(noAudioId)
        assertNull(vault.session(noAudioRecordingId))
        assertNull(vault.callLabel(noAudioRecordingId))
        assertNull(vault.handoffReceipt(noAudioId))
    }

    @Test
    fun `CALL_STARTED 帶名字也不進收件也不建標籤`() {
        val callStarted = """{"schemaVersion":1,"protocol":1,"kind":"CALL_STARTED","handoffId":"h-182started0000000000000000001","sourceKind":"PHONE_INCOMING","occurredAt":"2025-12-18T03:33:20+08:00","verifiedCallerName":"林小雨"}"""
        val step = HandoffIntake.of(callStarted)
        assertTrue(step is HandoffIntake.Step.Bad, "CALL_STARTED 不是交接，不能走收件")
        assertTrue(vault.allSessions().isEmpty())
        assertTrue(vault.allCallLabels().isEmpty())
        // 只讀 HANDOFF 的新欄位，不讀未核實的 callerName。
        assertNull(VerifiedCallerName.read(callStarted, handoffOf(REVOKED_PAYLOAD)))
    }

    @Test
    fun `已核實名字的標籤也隨所屬場次清理刪除`() {
        val (handoff, name) = receive(VERIFIED_PAYLOAD)
        val stored = stored(store().accept(handoff, open(), verifiedCallerName = name))
        assertEquals("林小雨", vault.callLabel(stored.recordingId)?.counterpart_name)

        vault.deleteTranscript(stored.recordingId)

        assertNull(vault.callLabel(stored.recordingId))
    }

    @Test
    fun `已核實姓名夾帶完整電話即使有字母也拒用，錄音照收`() {
        val mixedNames = listOf(
            "Office 02-2345-6789",
            "林小雨 0912 345 678",
            "+886-912-345-678 林小雨",
            "林小姐(02)2345-6789",
            "王小明０９１２３４５６７８",
            "林小雨 2345-678",
            "林小雨 0800-000-123",
            "林小雨 02/2345-6789",
            "林小雨 +1 (555) 010-0000",
        )
        mixedNames.forEachIndexed { index, bad ->
            val id = "h-182embed${index.toString().padStart(2, '0')}0000000000000000000"
            val payload = VERIFIED_PAYLOAD
                .replace(BASE_ID, id)
                .replace("\"林小雨\"", "\"$bad\"")
            val (handoff, name) = receive(payload)
            assertNull(name, "夾帶完整電話的姓名不得通過清理：$bad")
            val stored = stored(store().accept(handoff, open(), verifiedCallerName = name))
            val callLabel = vault.callLabel(stored.recordingId)
            assertEquals("INCOMING", callLabel?.direction, "$bad 仍保留方向")
            assertNull(callLabel?.counterpart_name, "不能把含電話的姓名寫進標籤：$bad")
            assertEquals("這通通話", CallLabels.title(callLabel?.counterpart_name))
            assertTrue(vault.session(stored.recordingId) != null, "$bad 錄音照收")
            assertEquals("這通通話", CallLabels.title(bad))
        }
        // 即使外部直接傳坏值進來，資料層仍要獨立拒用並收下音檔。
        val id = "h-182directbad00000000000000001"
        val (handoff, _) = receive(VERIFIED_PAYLOAD.replace(BASE_ID, id))
        val stored = stored(store().accept(handoff, open(), verifiedCallerName = "Office 02-2345-6789"))
        assertEquals("INCOMING", vault.callLabel(stored.recordingId)?.direction)
        assertNull(vault.callLabel(stored.recordingId)?.counterpart_name)
        assertTrue(vault.session(stored.recordingId) != null)
    }

    @Test
    fun `合法姓名與含少量數字的稱呼照常保留`() {
        val validNames = listOf(
            "林小雨" to "和林小雨的通話",
            "Office 小美" to "和Office 小美的通話",
            "業務2" to "和業務2的通話",
            "7-ELEVEN" to "和7-ELEVEN的通話",
            "3M 台灣" to "和3M 台灣的通話",
            "101 花店" to "和101 花店的通話",
            "王小明 2026" to "和王小明 2026的通話",
            "門市 123456" to "和門市 123456的通話",
        )
        validNames.forEach { (name, expected) ->
            assertEquals(expected, CallLabels.title(name))
        }
        assertEquals("林小雨", CallLabels.cleanName("  林小雨  "))
        assertEquals("Office 小美", CallLabels.cleanName("Office   小美"))
    }

    @Test
    fun `姓名以NFKC判別副本累計十進位數字達七碼即拒用且任何間隔不重置`() {
        data class Vector(val label: String, val name: String, val accepted: Boolean, val expectedTitle: String)

        val vectors = listOf(
            Vector("dash U+2011", "Desk 02\u20112345\u20116789", accepted = false, expectedTitle = "這通通話"),
            Vector("wide U+FF0D", "Wide ０２－２３４５－６７８９", accepted = false, expectedTitle = "這通通話"),
            Vector("ascii", "Office 02-2345-6789", accepted = false, expectedTitle = "這通通話"),
            Vector("emoji gap", "門市 123🟢4567", accepted = false, expectedTitle = "這通通話"),
            Vector("letter gap", "A1B2C3D4E5F6G7", accepted = false, expectedTitle = "這通通話"),
            Vector("text gap", "門市 12 林 345 67", accepted = false, expectedTitle = "這通通話"),
            Vector("supplementary digits", "門市 𝟙𝟚𝟛𝟜𝟝𝟞𝟟", accepted = false, expectedTitle = "這通通話"),
            Vector("arabic-indic digits", "門市 ١٢٣٤٥٦٧", accepted = false, expectedTitle = "這通通話"),
            Vector("six digits allowed", "門市 123456", accepted = true, expectedTitle = "和門市 123456的通話"),
            Vector("normal name", "林小雨", accepted = true, expectedTitle = "和林小雨的通話"),
        )
        vectors.forEachIndexed { index, vector ->
            val id = "h-182vec${index.toString().padStart(2, '0')}000000000000000000000"
            val payload = VERIFIED_PAYLOAD
                .replace(BASE_ID, id)
                .replace("\"林小雨\"", "\"${vector.name}\"")
            val (handoff, received) = receive(payload)
            if (vector.accepted) {
                assertEquals(vector.name, received, vector.label)
                val stored = stored(store().accept(handoff, open(), verifiedCallerName = received))
                assertEquals(vector.name, vault.callLabel(stored.recordingId)?.counterpart_name, vector.label)
                assertEquals(vector.expectedTitle, CallLabels.title(vault.callLabel(stored.recordingId)?.counterpart_name), vector.label)
                assertTrue(vault.session(stored.recordingId) != null, vector.label)
            } else {
                assertNull(received, "${vector.label} 應在收件邊界拒用")
                // 即使跳過收件清洗把原值直接交給 Store，資料層也要獨立拒用並照收音檔。
                val stored = stored(store().accept(handoff, open(), verifiedCallerName = vector.name))
                val callLabel = vault.callLabel(stored.recordingId)
                assertEquals("INCOMING", callLabel?.direction, "${vector.label} 保留方向")
                assertNull(callLabel?.counterpart_name, "${vector.label} 不得保存姓名")
                assertEquals("這通通話", CallLabels.title(callLabel?.counterpart_name), vector.label)
                assertEquals("這通通話", CallLabels.title(vector.name), vector.label)
                assertTrue(vault.session(stored.recordingId) != null, "${vector.label} 錄音照收")
            }
        }
    }

    @Test
    fun `NFKC只用於判別不改寫合法姓名且截短前就計數`() {
        assertEquals("門市１２３４５６", CallLabels.cleanName("門市１２３４５６"))
        assertEquals("和門市１２３４５６的通話", CallLabels.title("門市１２３４５６"))
        val longAllowed = "長" + "a".repeat(70)
        assertEquals(64, CallLabels.cleanName(longAllowed)?.length)
        val digitsAfterTruncation = "長" + "a".repeat(70) + "1234567"
        assertNull(CallLabels.cleanName(digitsAfterTruncation), "截短前就要判別整串候選名")
    }

    // ---------------------------------------------------------------- helpers

    private fun handoffOf(payload: String): Handoff =
        (HandoffIntake.of(payload) as HandoffIntake.Step.Accept).handoff

    private fun receive(payload: String): Pair<Handoff, String?> {
        val step = HandoffIntake.of(payload)
        assertTrue(step is HandoffIntake.Step.Accept, "預期通過既有解析：$step")
        val handoff = (step as HandoffIntake.Step.Accept).handoff
        return handoff to VerifiedCallerName.read(payload, handoff)
    }

    private fun store(): CallHandoffStore =
        CallHandoffStore(vault, filesDir, clock, WORKSPACE, "dev_test", 3, ownership)

    private fun stored(result: CallHandoffResult): CallHandoffResult.Stored {
        assertTrue(result is CallHandoffResult.Stored, "預期收下：$result")
        return result as CallHandoffResult.Stored
    }

    // 票 #351：公司電話（M+、易喂）與 Google Meet 的 appCallerName。

    private fun appPayload(id: String, source: String, field: String?): String =
        REVOKED_PAYLOAD
            .replace(BASE_ID, id)
            .replace("\"PHONE_INCOMING\"", "\"$source\"")
            .replace("\"audioSides\"", (if (field == null) "" else "\"appCallerName\":$field,") + "\"audioSides\"")

    private fun acceptApp(payload: String): CallHandoffResult.Stored {
        val (handoff, name) = receive(payload)
        return stored(
            store().accept(handoff, open(), verifiedCallerName = name, appCallerName = VerifiedCallerName.readAppName(payload, handoff)),
        )
    }

    @Test
    fun `公司電話與 Meet 的 appCallerName 存成對方名稱，不當聯絡人或以後都略過的依據`() {
        // 同名的聯絡人已經存在，也不能因為名稱相同就認成是他。
        vault.createContact(ContactDraft(name = "王經理", brandIds = listOf("brand_a"), lineName = "王經理"))
        listOf("CLOUD_PBX", "GOOGLE_MEET").forEachIndexed { index, source ->
            val stored = acceptApp(appPayload("h-351app${index}0000000000000000000000", source, "\"王經理\""))

            val label = vault.callLabel(stored.recordingId)
            assertEquals("王經理", label?.counterpart_name, source)
            assertEquals("", label?.direction, "$source 沒有來電去電之分")
            val identity = vault.callIdentityFromLocalRows(stored.recordingId)
            assertFalse(identity.canBeRule, "$source 的名稱沒核實，不能當略過依據")
            assertFalse(vault.isSavedContact(identity), source)
            assertNull(vault.localCallMatch(stored.recordingId), "$source 不配聯絡人")
            val files = File(filesDir, "recordings/$WORKSPACE/${stored.recordingId}").listFiles().orEmpty()
            assertTrue(files.none { it.name.contains("王經理") })
        }
    }

    @Test
    fun `appCallerName 沒帶、空白、型別不對、過長都當沒有名稱，通話照收`() {
        val variants = listOf(
            null, "null", "123", "true", "{\"name\":\"王經理\"}", "[\"王經理\"]", "\"\"", "\"   \"",
            "\"" + "王".repeat(65) + "\"",
        )
        variants.forEachIndexed { index, field ->
            val stored = acceptApp(appPayload("h-351bad${index}0000000000000000000000", "CLOUD_PBX", field))

            assertNull(vault.callLabel(stored.recordingId), "$field 不得寫進名稱")
            assertTrue(vault.session(stored.recordingId) != null, "$field 通話照收")
        }
        val longest = acceptApp(appPayload("h-351max000000000000000000000001", "GOOGLE_MEET", "\"" + "王".repeat(64) + "\""))
        assertEquals("王".repeat(64), vault.callLabel(longest.recordingId)?.counterpart_name)
    }

    @Test
    fun `其他來源帶了 appCallerName 一律忽略`() {
        listOf("PHONE_INCOMING", "PHONE_OUTGOING", "LINE_CALL").forEachIndexed { index, source ->
            val payload = appPayload("h-351other${index}00000000000000000000", source, "\"王經理\"")
            val (handoff, _) = receive(payload)
            assertNull(VerifiedCallerName.readAppName(payload, handoff), source)

            val stored = stored(store().accept(handoff, open(), verifiedCallerName = null, appCallerName = "王經理"))

            assertNull(vault.callLabel(stored.recordingId)?.counterpart_name, source)
            assertNull(vault.callIdentityFromLocalRows(stored.recordingId).name, source)
        }
    }

    @Test
    fun `appCallerName 同一通重送不更新、不覆蓋已收下的名稱`() {
        val id = "h-351resend0000000000000000000001"
        val first = acceptApp(appPayload(id, "CLOUD_PBX", "\"王經理\""))
        assertTrue(acceptApp(appPayload(id, "CLOUD_PBX", "\"陳小姐\"")).duplicate)
        assertTrue(acceptApp(appPayload(id, "CLOUD_PBX", null)).duplicate)
        assertEquals("王經理", vault.callLabel(first.recordingId)?.counterpart_name)
    }

    @Test
    fun `小 app 實際送出的公司電話內容收得下，對方名稱是王小明`() {
        val stored = acceptApp(HELPER_172_PAYLOAD)
        val label = vault.callLabel(stored.recordingId)
        assertEquals("王小明", label?.counterpart_name)
        assertEquals("和王小明的通話", CallLabels.title(label?.counterpart_name))
        assertNull(vault.localCallMatch(stored.recordingId))
        assertFalse(vault.callIdentityFromLocalRows(stored.recordingId).canBeRule)
    }
}
