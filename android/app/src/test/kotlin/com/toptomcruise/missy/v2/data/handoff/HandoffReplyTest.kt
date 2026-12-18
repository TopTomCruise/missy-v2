package com.toptomcruise.missy.v2.data.handoff

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 交接收下後的每一次回覆都要能讓助手判斷「可以刪我這一份了嗎」：
 * 只有收下或重複是 stored，其他一律帶原因拒絕，助手才不會默默把音檔刪掉。
 */
class HandoffReplyTest {
    @Test
    fun `收下與重複都回 stored，助手可以刪掉自己那一份`() {
        assertEquals("STORED" to null, HandoffAck.of(CallHandoffResult.Stored("rec_x", duplicate = false)))
        assertEquals("STORED" to null, HandoffAck.of(CallHandoffResult.Stored("rec_x", duplicate = true)))
    }

    @Test
    fun `沒有音訊的那一種也回 stored，但不建立場次`() {
        assertEquals("STORED" to null, HandoffAck.of(CallHandoffResult.NoAudio))
    }

    @Test
    fun `拒收回 rejected 並帶著可以查的原因`() {
        assertEquals(
            "REJECTED" to CallHandoffStore.REASON_BAD_AUDIO,
            HandoffAck.of(CallHandoffResult.Rejected(CallHandoffStore.REASON_BAD_AUDIO)),
        )
    }

    @Test
    fun `換了帳號的那一份回 rejected，助手留著換回去再送`() {
        assertEquals(
            "REJECTED" to HandoffAck.OTHER_ACCOUNT,
            HandoffAck.of(CallHandoffResult.OtherAccount),
            "不是 STORED 助手才不會刪掉唯一的原檔；換回原帳號重送仍收得下",
        )
    }

    @Test
    fun `V2 宣告自己的簽章權限與交接接收器`() {
        val manifest = File(main, "AndroidManifest.xml").readText()

        assertTrue(
            manifest.contains("""android:name="${HandoffProtocol.PERMISSION}""""),
            "manifest 沒有宣告 V2 自己的交接權限",
        )
        assertTrue(
            Regex(
                """<permission\s+android:name="${Regex.escape(HandoffProtocol.PERMISSION)}"\s+android:protectionLevel="signature"\s*/>""",
            ).containsMatchIn(manifest),
            "交接權限必須是 signature：只有同一把 key 的小 app 送得進來",
        )
        assertTrue(
            Regex(
                """<receiver\s+android:name="\.data\.handoff\.RecorderHandoffReceiver"\s+android:exported="true"\s+android:permission="${Regex.escape(HandoffProtocol.PERMISSION)}">""",
            ).containsMatchIn(manifest),
            "交接接收器要 exported 但只給簽章權限，App 沒開著也收得到",
        )
        assertTrue(manifest.contains(HandoffProtocol.ACTION_HANDOFF), "接收器要收交接廣播")
    }

    @Test
    fun `V2 不用 v0 的權限與套件名接交接`() {
        val manifest = File(main, "AndroidManifest.xml").readText()
        val source = listOf(
            File(main, "kotlin/com/toptomcruise/missy/v2/data/handoff"),
        ).flatMap { it.walk().filter { file -> file.extension == "kt" }.toList() }
            .joinToString("\n") { it.readText() }

        assertFalse(manifest.contains("com.toptomcruise.missy.permission.RECORDER_HANDOFF"), "不能宣告 v0 的權限")
        assertFalse(
            source.contains("com.toptomcruise.missy.permission.RECORDER_HANDOFF"),
            "V2 的交接不能用 v0 的權限（簽章不同，送了也收不到）",
        )
    }

    @Test
    fun `場次識別與交接識別一一對應`() {
        val id = HandoffProtocol.recordingIdFor("hnd_20261218_test")

        assertTrue(id.startsWith("rec_"))
        assertEquals(34, id.length, "rec_ + 30 個十六進位")
        assertFalse(id.contains("hnd_20261218_test"), "檔名沿用交接識別會讓同一件事在兩處對不上")
    }

    private val main: File = sequenceOf(File("src/main"), File("app/src/main"))
        .firstOrNull { it.isDirectory } ?: File("src/main")
}
