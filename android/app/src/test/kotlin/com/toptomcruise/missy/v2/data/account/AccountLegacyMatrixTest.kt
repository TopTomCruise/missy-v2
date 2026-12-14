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
        // 這裡只開檔案、不開連線；盡量刪掉，留下來的下次整套測試開始前會清掉。
        dirs.forEach { TestDatabaseDirs.release(it) }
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
        val dir = TestDatabaseDirs.newDir("legacy-")
        dirs += dir
        val prefs = context.getSharedPreferences("missy_legacy_matrix", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        File(dir, "missy.db").writeBytes(byteArrayOf(1, 2, 3))

        var readable = true
        val db = AccountDatabases(prefs, dir) {
            if (!readable) throw IllegalStateException("SQLiteCantOpenDatabaseException（暫時讀不到）")
            if (content == Content.JIA) "ws_jia" else null
        }

        val states = mutableListOf<String?>()
        // 每個帳號第一次配到的檔名，以及配的那一刻這一輪讀不讀得到。
        val files = linkedMapOf<String, String>()
        val readableAtFirstFile = mutableMapOf<String, Boolean>()
        // 登入之前舊檔已經記在它名下（啟動時就判好了），配檔時不必再讀。
        val alreadyOwnerAtLogin = mutableMapOf<String, Boolean>()

        fun stateNow(): String? = prefs.getString("legacy_owner", null)

        fun login(workspace: String) {
            if (workspace !in files) {
                alreadyOwnerAtLogin[workspace] = db.ownerOf("missy.db") == workspace
                files[workspace] = db.fileFor(workspace)
                readableAtFirstFile[workspace] = readable
            } else {
                assertEquals("$where $workspace 的檔名不能變", files[workspace], db.fileFor(workspace))
            }
        }

        // 三次啟動，登入穿插在之間；重開時帶著當下登入的人，讀取結果用那一輪的。
        var signedIn = updateAccount
        for (launch in 0 until 3) {
            readable = (readableMask shr launch) and 1 == 1
            db.attributeLegacy(signedIn)
            states += stateNow()
            val loginNow = order.getOrNull(launch)
            if (loginNow != null) {
                login(loginNow)
                signedIn = loginNow
            }
        }
        val owner = stateNow()

        // 1. 定了就不變：一旦不是 unknown，後面每一步都一樣。
        val firstResolved = states.firstOrNull { it != null && it != "unknown" }
        val after = states.dropWhile { it != firstResolved }
        assertTrue("$where 主人定了之後又改：$states", after.all { it == firstResolved })

        // 2. 只會給更新當下登入的人，或舊檔內容記的那個人。
        val allowed = setOfNotNull(updateAccount, if (content == Content.JIA) "ws_jia" else null)
        if (owner != null && owner != "none" && owner != "unknown") {
            assertTrue("$where 舊檔給了不在允許名單的人：$owner", owner in allowed)
        }
        val expectedOwner = when {
            updateAccount != null -> updateAccount
            readableMask != 0 -> if (content == Content.JIA) "ws_jia" else "none"
            // 三次啟動都讀不到、登入也讀不到：還是不知道，誰都用新檔。
            else -> "unknown"
        }
        assertEquals("$where 主人應該是 $expectedOwner", expectedOwner, owner)
        assertTrue(
            "$where 舊檔同時給了兩個帳號：$files",
            files.values.count { it == "missy.db" } <= 1,
        )

        // 3. 主人第一次登入那一刻讀得到，就一定拿到舊檔；讀不到就照規則一直用新檔。
        val legacyOwner = owner?.takeIf { it != "none" && it != "unknown" }
        if (legacyOwner != null) {
            val firstFile = files[legacyOwner]
            if (firstFile != null) {
                assertEquals("$where 主人 $legacyOwner 的檔名不能再變", firstFile, db.fileFor(legacyOwner))
                if (alreadyOwnerAtLogin[legacyOwner] == true || readableAtFirstFile[legacyOwner] == true) {
                    assertEquals("$where 主人 $legacyOwner 第一次登入時讀得到，要拿到舊檔", "missy.db", firstFile)
                } else {
                    // 主人登入時讀不到，已經配了新檔：照規則一直用新檔，舊檔也不能給別人。
                    assertTrue("$where 舊檔不能給別人：$files", files.values.none { it == "missy.db" })
                }
            } else {
                assertEquals("$where 主人 $legacyOwner 之後登入要拿到舊檔", "missy.db", db.fileFor(legacyOwner))
            }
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

    /**
     * 審查者的紅燈：舊庫暫時打不開時不能永久記成沒有主人，恢復可讀後要歸給原主人。
     */
    @Test
    fun 舊庫暫時讀不到不會被永久記成沒有主人() {
        val dir = TestDatabaseDirs.newDir("legacy-")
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
