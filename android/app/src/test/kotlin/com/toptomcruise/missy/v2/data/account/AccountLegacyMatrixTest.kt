package com.toptomcruise.missy.v2.data.account

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * 舊資料庫的主人是誰：三種結果（有主人／沒有主人／還不知道）× 更新當下誰登入 ×
 * 前三次啟動各自讀得到或讀不到 × 之後的登入順序，全部窮舉。
 *
 * 狀態很少（3×2×8×4 = 192），不補單一案例，直接全跑。
 * 每個情況都檢查：
 * 1. 舊檔最多屬於一個帳號，定了就不變。
 * 2. 舊檔只會給更新當下登入的人，或舊檔內容記的那個人。
 * 3. 主人第一次登入時只要讀得到，就一定拿到舊檔。
 * 4. 任何帳號的檔案一旦配好就不變。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class AccountLegacyMatrixTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val dirs = mutableListOf<File>()

    @After
    fun removeTemporaryDatabases() {
        // 這裡只開檔案、不開連線；刪不掉就讓測試紅，不要留在系統暫存區。
        for (dir in dirs) {
            if (dir.exists() && !dir.deleteRecursively()) org.junit.Assert.fail("暫存資料夾刪不掉：$dir")
        }
        dirs.clear()
    }

    /** 舊檔內容：甲的草稿，或什麼都沒有。 */
    private enum class Content { JIA, EMPTY }

    @Test
    fun 舊檔歸屬的所有情況() {
        val orders = listOf(
            listOf("ws_jia", "ws_yi"),
            listOf("ws_yi", "ws_jia"),
            listOf("ws_jia", "ws_jia"),
            listOf("ws_yi", "ws_yi"),
        )
        var case = 0
        for (updateAccount in listOf(null, "ws_jia", "ws_yi")) {
            for (content in Content.entries) {
                // 前三次啟動各自的讀取結果：bit0/1/2 = 讀得到
                for (readableMask in 0..7) {
                    for (order in orders) {
                        checkCase(case++, updateAccount, content, readableMask, order)
                    }
                }
            }
        }
        assertEquals("窮舉數量", 3 * 2 * 8 * 4, case)
    }

    private fun checkCase(caseId: Int, updateAccount: String?, content: Content, readableMask: Int, order: List<String>) {
        val where = "case=$caseId update=$updateAccount content=$content mask=$readableMask order=$order"
        val dir = java.nio.file.Files.createTempDirectory("missy-accounts").toFile()
        dirs += dir
        val prefs = context.getSharedPreferences("missy_legacy_matrix", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        File(dir, "missy.db").writeBytes(byteArrayOf(1, 2, 3))

        var readable = true
        val db = AccountDatabases(prefs, dir) {
            if (!readable) throw IllegalStateException("SQLiteCantOpenDatabaseException（暫時讀不到）")
            if (content == Content.JIA) "ws_jia" else null
        }

        // 三次啟動：第一次是更新當下，之後沒有「當下登入的人」可用。
        val states = mutableListOf<String?>()
        for (launch in 0 until 3) {
            readable = (readableMask shr launch) and 1 == 1
            db.attributeLegacy(if (launch == 0) updateAccount else null)
            states += prefs.getString("legacy_owner", null)
        }

        // 登入（之後都讀得到）：每個帳號第一次登入就配檔。
        readable = true
        val files = linkedMapOf<String, String>()
        for (workspace in order) {
            val first = db.fileFor(workspace)
            files[workspace] = first
            assertEquals("$workspace 的檔名第二次問不能變（$where）", first, db.fileFor(workspace))
        }
        val owner = prefs.getString("legacy_owner", null)

        // 1. 定了就不變：一旦不是 unknown，後面每一步都一樣。
        val firstResolved = states.firstOrNull { it != null && it != "unknown" }
        val after = states.dropWhile { it != firstResolved }
        assertTrue("$where 主人定了之後又改：$states", after.all { it == firstResolved })

        // 2. 只會給更新當下登入的人，或舊檔內容記的那個人。
        val allowed = setOfNotNull(updateAccount, if (content == Content.JIA) "ws_jia" else null)
        if (owner != null && owner != "none" && owner != "unknown") {
            assertTrue("$where 舊檔給了不在允許名單的人：$owner", owner in allowed)
        }
        if (updateAccount != null) {
            assertEquals("$where 更新當下有人登入，舊檔就是他的", updateAccount, owner)
        } else if (startsReadable(readableMask)) {
            assertEquals(
                "$where 更新當下沒人登入，看舊檔內容",
                if (content == Content.JIA) "ws_jia" else "none",
                owner,
            )
        } else {
            // 三次都讀不到：登入時再試，還是讀不到就照常配新檔（內容不會出現）。
            assertEquals("$where 登入時讀得到，主人應該定下來", if (content == Content.JIA) "ws_jia" else "none", owner)
        }

        // 3. 主人第一次登入時只要讀得到，就一定拿到舊檔。
        val legacyOwner = owner?.takeIf { it != "none" && it != "unknown" }
        if (legacyOwner != null) {
            if (legacyOwner in files) {
                assertEquals("$where 主人 $legacyOwner 第一次登入要拿到舊檔", "missy.db", files[legacyOwner])
            }
            assertEquals("$where 主人 $legacyOwner 之後登入仍拿到舊檔", "missy.db", db.fileFor(legacyOwner))
        } else {
            assertTrue("$where 沒有主人時誰都不該拿到舊檔", files.values.none { it == "missy.db" })
        }

        // 4. 配好的檔名不變（重開一次也一樣）。
        val reopened = AccountDatabases(prefs, dir) { error("已經判完，不該再讀舊檔（$where）") }
        reopened.attributeLegacy(updateAccount)
        for ((workspace, name) in files) {
            assertEquals("$where $workspace 重開後檔名變了", name, reopened.fileFor(workspace))
        }
    }

    private fun startsReadable(mask: Int): Boolean = mask and 1 == 1

    /**
     * 審查者的紅燈：舊庫暫時打不開時不能永久記成沒有主人，恢復可讀後要歸給原主人。
     */
    @Test
    fun 舊庫暫時讀不到不會被永久記成沒有主人() {
        val dir = java.nio.file.Files.createTempDirectory("missy-accounts").toFile()
        dirs += dir
        val prefs = context.getSharedPreferences("missy_legacy_matrix", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        File(dir, "missy.db").writeBytes(byteArrayOf(1, 2, 3))

        val firstRun = AccountDatabases(prefs, dir) {
            throw IllegalStateException("SQLiteCantOpenDatabaseException: unable to open database file")
        }
        firstRun.attributeLegacy(null)
        assertEquals("還不知道，不能記成沒有主人", "unknown", prefs.getString("legacy_owner", null))
        assertNull(firstRun.ownerOf("missy.db"))

        val secondRun = AccountDatabases(prefs, dir) { "ws_jia" }
        secondRun.attributeLegacy(null)
        assertEquals("恢復可讀後要歸給原主人", "ws_jia", secondRun.ownerOf("missy.db"))
        assertEquals("原主人應該仍拿到 missy.db", "missy.db", secondRun.fileFor("ws_jia"))
    }
}
