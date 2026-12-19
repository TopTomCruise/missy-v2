package com.toptomcruise.missy.v2.data.handoff

import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import java.io.File
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.constraints.IntRange
import net.jqwik.api.constraints.Size
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 交接音檔的落地位置（票 #181 補強）：帳號字串是雲端簽發的值，V2 只把它當 `recordings/` 底下的一段目錄名。
 *
 * 兩條規律：正常帳號的位置不變（既有交接檔讀得到、保留期清得掉）；不是一段可用目錄名的值（`.`、
 * `..`、含分隔符、空字串、超長）一律換成雜湊，所以寫檔與清理留在那個帳號自己的目錄裡，
 * 也不會因為洗掉非法字元而變成另一個帳號。審查反例：review-203-sonnet-r2 的 r5。
 */
class CallHandoffFilesTest {
    private val filesDir: File = TestDatabaseDirs.newDir("handoff-files-")
    private val recordings: File = File(filesDir, "recordings").normalized()

    /**
     * 含「洗掉一個字元就等於真帳號」的值（空白與分隔符）：那是清洗最容易把兩本帳寫到一起的形狀。
     * 只用 Windows 也收得下的字元，這一支測試在開發機直接跑。
     */
    private val abnormal = listOf(
        "..",
        ".",
        "...",
        "",
        "-",
        "_",
        "ws/a",
        "../x",
        "a/../..",
        "\\",
        "..\\..",
        "x".repeat(300),
        "${HandoffFixtures.WORKSPACE}/",
        "${HandoffFixtures.WORKSPACE} ",
        "${HandoffFixtures.WORKSPACE}/../${HandoffFixtures.OTHER_WORKSPACE}",
    )

    @Test
    fun `正常帳號的既有位置不變`() {
        for (workspace in listOf(HandoffFixtures.WORKSPACE, HandoffFixtures.OTHER_WORKSPACE)) {
            val dir = CallHandoffFiles.directory(filesDir, workspace, "rec_0123456789abcdef").normalized()

            assertEquals(
                File(recordings, "$workspace/rec_0123456789abcdef"),
                dir,
                "已有交接檔的位置不能換，否則讀不到、保留期也清不掉",
            )
        }
    }

    @Test
    fun `異常帳號值只落在 recordings 底下自己那一個目錄`() {
        for (workspace in abnormal) {
            val dir = CallHandoffFiles.directory(filesDir, workspace, "rec_1").normalized()
            val label = "帳號 ${workspace.take(24)}"

            assertTrue(
                dir.path.startsWith(recordings.path + File.separator),
                "$label 的目錄跑到 recordings 外：${dir.path}",
            )
            assertNotEquals(recordings, dir.parentFile, "$label 用了共同目錄：${dir.parentFile}")
        }
    }

    @Test
    fun `異常帳號值不會落進合法帳號的目錄也不會彼此共用`() {
        val legal = listOf(HandoffFixtures.WORKSPACE, HandoffFixtures.OTHER_WORKSPACE)
            .map { CallHandoffFiles.directory(filesDir, it, "rec_1").normalized().parentFile }
        val dirs = abnormal.map { CallHandoffFiles.directory(filesDir, it, "rec_1").normalized().parentFile }

        for ((index, workspace) in abnormal.withIndex()) {
            assertFalse(
                dirs[index] in legal,
                "帳號 ${workspace.take(24)} 被映射成合法帳號的目錄：${dirs[index]}",
            )
        }
        assertEquals(abnormal.size, dirs.toSet().size, "兩個異常帳號值共用同一個目錄：$dirs")
    }

    /** 同兩條規律對任意帳號字串成立；種子固定，紅燈可重現。 */
    @Property(tries = 120, seed = "20261219")
    fun `任意帳號字串的目錄都在 recordings 底下自己那一個而且不與另一個共用`(
        @ForAll @Size(max = 24) first: List<@IntRange(min = 0, max = 8) Integer>,
        @ForAll @Size(max = 24) second: List<@IntRange(min = 0, max = 8) Integer>,
    ) {
        val one = CallHandoffFiles.directory(filesDir, id(first), "rec_1").normalized()
        val two = CallHandoffFiles.directory(filesDir, id(second), "rec_1").normalized()

        assertTrue(
            one.path.startsWith(recordings.path + File.separator) && one.parentFile != recordings,
            "帳號 ${id(first)} 的目錄不在自己的位置：${one.path}",
        )
        if (first != second) {
            assertNotEquals(one.parentFile, two.parentFile, "兩個不同的帳號值共用同一個目錄：${one.parentFile}")
        }
    }

    /** 只做字面化簡（不算真實路徑）：`.／..` 的跳脫照樣看得出來，也不會因為奇怪的檔名去碰檔案系統。 */
    private fun File.normalized(): File = toPath().normalize().toFile()

    private fun id(codes: List<Integer>) = codes.joinToString("") { ALPHABET[it.toInt()] }

    private companion object {
        /** 合法字元、路徑分隔符、空白與雜湊前綴：跨出目錄與被洗成另一個帳號都在這幾個字元上。 */
        val ALPHABET = listOf("a", "1", ".", "_", "-", "/", "\\", " ", "~")
    }
}
