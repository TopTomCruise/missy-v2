package com.toptomcruise.missy.v2.data.chat

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #527：傳進對話的檔案只在手機上，一天後真的不見。走真的檔案系統與影像解碼。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatFilesTest {
    @get:Rule val folder = TemporaryFolder()

    private var now = 1_000_000L
    private val filesDir by lazy { folder.newFolder("files") }
    private val cacheDir by lazy { folder.newFolder("cache") }

    private fun store(workspace: String = "ws_a") = ChatFiles(filesDir, cacheDir, workspace) { now }

    private fun png(width: Int = 3000, height: Int = 1500): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.BLUE)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun ChatFiles.take(name: String, bytes: ByteArray, declared: Long? = bytes.size.toLong()) =
        import(name, declared) { ByteArrayInputStream(bytes) }

    private fun allFiles(): List<File> = (filesDir.walk() + cacheDir.walk()).filter { it.isFile }.toList()

    @Test
    fun 圖檔轉成縮到2048的JPEG_下面蓋一條核對碼_原檔不留() {
        val files = store()
        val ready = files.take("報價單.png", png()) as ChatFileImport.Ready

        val page = checkNotNull(files.page(ready.meta.id))
        assertTrue(page.checkCode.matches(Regex("\\d{6}")))
        val image = checkNotNull(BitmapFactory.decodeByteArray(page.jpeg, 0, page.jpeg.size))
        assertEquals(2048, image.width)
        // 原圖縮到 2048x1024，下面多一條白底核對碼。
        assertTrue(image.height > 1024)
        val strip = (1024 + 2 until image.height).flatMap { y -> (0 until image.width step 2).map { x -> image.getPixel(x, y) } }
        assertTrue("核對碼沒有畫上去", strip.any { Color.red(it) < 96 && Color.blue(it) < 96 })
        assertTrue("核對碼底色要是白的", strip.count { Color.red(it) > 200 } > strip.size / 2)
        assertEquals("報價單.png", ready.meta.name)
        // 手機上只剩轉好的那一頁和它的說明。
        assertEquals(setOf("page.jpg", "meta.json"), allFiles().map { it.name }.toSet())
    }

    @Test
    fun 超過50MB_說出實際大小_什麼都不留下() {
        val files = store()
        val declared = files.take("大圖.png", png(10, 10), declared = 58L * 1024 * 1024)
        assertEquals(ChatFileImport.TooLarge("大圖.png", 58L * 1024 * 1024), declared)

        // 來源沒說大小：邊收邊數。
        val counted = files.import("偷大.png", null) { Endless(ChatFiles.MAX_BYTES + 10) }
        assertEquals(ChatFileImport.TooLarge("偷大.png", ChatFiles.MAX_BYTES + 10), counted)
        assertEquals(emptyList<File>(), allFiles())
    }

    @Test
    fun 打不開的圖檔_回報壞掉_什麼都不留下() {
        val files = store()
        val broken = "這不是圖片".toByteArray()
        assertEquals(ChatFileImport.Unreadable("壞.jpg", broken.size.toLong()), files.take("壞.jpg", broken))
        assertEquals(ChatFileImport.Unreadable("沒了.jpg", 0), files.import("沒了.jpg", null) { null })
        assertEquals(emptyList<File>(), allFiles())
    }

    @Test
    fun 滿一天_查不到也掃得掉_帳號不在了一樣清() {
        val files = store()
        val ready = files.take("a.png", png(100, 100)) as ChatFileImport.Ready
        val other = store("ws_b").take("b.png", png(100, 100)) as ChatFileImport.Ready

        ChatFiles.sweep(filesDir, now + ChatFiles.KEEP_MS - 1)
        assertNotNull(files.page(ready.meta.id))

        ChatFiles.sweep(filesDir, now + ChatFiles.KEEP_MS)
        assertNull(files.meta(ready.meta.id))
        assertNull(store("ws_b").meta(other.meta.id))
        assertEquals(emptyList<File>(), allFiles())
    }

    @Test
    fun 排程還沒跑到_過了一天讀的當下就刪掉_不會再送出去() {
        val files = store()
        val ready = files.take("a.png", png(100, 100)) as ChatFileImport.Ready
        files.attach(ready.meta.id)
        now += ChatFiles.KEEP_MS

        assertNull(files.page(ready.meta.id))
        assertNull(files.attached())
        assertEquals(emptyList<File>(), allFiles().filter { it.name != "attached" })
    }

    @Test
    fun 放在輸入列的那份重開後還在_移掉就真的刪了_別的帳號看不到() {
        val files = store()
        val ready = files.take("a.png", png(100, 100)) as ChatFileImport.Ready
        files.attach(ready.meta.id)

        assertEquals(ready.meta, store().attached())
        assertNull(store("ws_b").attached())
        assertNull(store("ws_b").page(ready.meta.id))

        files.remove(ready.meta.id)
        assertNull(store().attached())
        assertNull(files.page(ready.meta.id))
    }

    @Test
    fun 拍照收音匯入到一半被關掉留下的暫存_滿一天清掉_剛拍的不碰() {
        val left = listOf("chat-camera/a.jpg", "chat-voice/b.wav", "chat-import/c").map { name ->
            File(cacheDir, name).apply { parentFile!!.mkdirs(); writeText("x"); setLastModified(now) }
        }
        ChatFiles.sweepTemp(cacheDir, now + ChatFiles.KEEP_MS - 1)
        assertTrue(left.all { it.exists() })

        ChatFiles.sweepTemp(cacheDir, now + ChatFiles.KEEP_MS)
        assertTrue(left.none { it.exists() })
    }

    @Test
    fun 相機開著時App被系統關掉_回來仍拿得到那張照片() {
        val photo = File(cacheDir, "chat-camera/shot.jpg").apply { parentFile!!.mkdirs(); writeText("x") }
        assertEquals(photo, ChatFiles.cameraPhoto(cacheDir, pending = null))
        assertEquals(photo, ChatFiles.cameraPhoto(cacheDir, pending = photo))
    }

    private class Endless(private var left: Long) : InputStream() {
        override fun read(): Int = if (left-- > 0) 0 else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val take = minOf(len.toLong(), left).toInt()
            left -= take
            return take
        }
    }

    @Test
    fun 各種圖片格式都轉得出一頁() {
        val files = store()
        val image = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        for (format in listOf(Bitmap.CompressFormat.JPEG, Bitmap.CompressFormat.WEBP_LOSSLESS, Bitmap.CompressFormat.PNG)) {
            val bytes = ByteArrayOutputStream().also { assertTrue(image.compress(format, 100, it)) }.toByteArray()
            val ready = files.take(format.name, bytes) as ChatFileImport.Ready
            assertNotNull(files.page(ready.meta.id))
        }
        val gif = java.util.Base64.getDecoder().decode("R0lGODlhAQABAIAAAAAAAP///ywAAAAAAQABAAACAUwAOw==")
        val ready = files.take("test.gif", gif) as ChatFileImport.Ready
        assertNotNull(files.page(ready.meta.id))
    }
}
