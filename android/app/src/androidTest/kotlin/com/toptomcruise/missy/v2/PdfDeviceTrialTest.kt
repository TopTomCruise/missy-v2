package com.toptomcruise.missy.v2

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.auth.SessionStore
import com.toptomcruise.missy.v2.data.chat.ChatFileImport
import com.toptomcruise.missy.v2.data.chat.ChatFilePageData
import com.toptomcruise.missy.v2.data.chat.ChatFiles
import com.toptomcruise.missy.v2.ui.T1Presenter
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** 票 #527 PDF：在真的 Android 上跑正式的轉頁程式（系統 PdfRenderer）。檔案全是虛構的。 */
@RunWith(AndroidJUnit4::class)
class PdfDeviceTrialTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val shots get() = File(context.filesDir, "trial").apply { mkdirs() }

    private fun files() = ChatFiles(
        File(context.cacheDir, "trial-" + UUID.randomUUID()),
        context.cacheDir,
        "ws_trial",
        clock = System::currentTimeMillis,
    )

    private fun asset(name: String): ByteArray = instrumentation.context.assets.open("pdf527/$name").use { it.readBytes() }

    private fun import(files: ChatFiles, name: String): ChatFileImport {
        val bytes = asset(name)
        return files.import(name, bytes.size.toLong()) { bytes.inputStream() }
    }

    private fun ready(result: ChatFileImport): String {
        assertTrue("應該收得下，實際是 $result", result is ChatFileImport.Ready)
        return (result as ChatFileImport.Ready).meta.id
    }

    @Test
    fun seedFictionalSession() {
        SessionStore(context).save(SessionPair("token_emulator", "ws_emulator"))
    }

    @Test
    fun chineseCatalogWithEmbeddedFontKeepsCountOrderAndText() {
        assertChineseDocument("zh-catalog.pdf", pages = 5, save = 3)
    }

    @Test
    fun chineseQuoteWithoutEmbeddedFontIsNotBlank() {
        assertChineseDocument("zh-cid.pdf", pages = 3, save = 3)
    }

    private fun assertChineseDocument(name: String, pages: Int, save: Int) {
        val files = files()
        val id = ready(import(files, name))
        assertEquals(pages, files.meta(id)!!.pages)
        val drawn = files.pages(id, (1..pages).toList())!!
        assertEquals((1..pages).toList(), drawn.map { it.page })
        File(shots, name.removeSuffix(".pdf") + "-p$save.jpg").writeBytes(drawn[save - 1].jpeg)
        drawn.forEach { assertPage(name, it) }
        assertEquals("每一頁畫出來要不一樣", pages, drawn.map { inkSignature(it) }.toSet().size)
    }

    @Test
    fun fortyScannedPagesRenderInBatchesWithoutRunningOut() {
        val bytes = asset("scan-40.pdf")
        renderForty("scan-40", bytes.size.toLong()) { bytes.inputStream() }
    }

    /** 將近 50 MB 的 40 頁；檔案由 workflow 在跑測試前放進 App 的資料夾。 */
    @Test
    fun fortyHeavyPagesNearTheSizeLimitRenderWithoutRunningOut() {
        val heavy = File(context.filesDir, "trial-in/heavy-40.pdf")
        assertTrue("workflow 沒有把大檔放進來：$heavy", heavy.isFile)
        assertTrue("大檔應該在 40～50 MB，實際 ${heavy.length()}", heavy.length() in 40L * 1024 * 1024..ChatFiles.MAX_BYTES)
        renderForty("heavy-40", heavy.length()) { heavy.inputStream() }
    }

    private fun renderForty(label: String, size: Long, open: () -> java.io.InputStream) {
        val files = files()
        val importStarted = SystemClock.elapsedRealtime()
        val id = ready(files.import("$label.pdf", size, open))
        val importMs = SystemClock.elapsedRealtime() - importStarted
        assertEquals(40, files.meta(id)!!.pages)
        val started = SystemClock.elapsedRealtime()
        var peakNative = 0L
        (1..40).chunked(8).forEach { batch ->
            val drawn = files.pages(id, batch)!!
            peakNative = maxOf(peakNative, Debug.getNativeHeapAllocatedSize())
            assertEquals(batch, drawn.map { it.page })
            drawn.forEach { page ->
                val image = decode(page)
                assertEquals("第 ${page.page} 頁的順序記號", page.page, marker(image))
                image.recycle()
            }
            if (37 in batch) File(shots, "$label-p37.jpg").writeBytes(drawn[batch.indexOf(37)].jpeg)
        }
        val line = "$label bytes=$size pages=40 importMs=$importMs renderMs=${SystemClock.elapsedRealtime() - started} " +
            "nativeHeapAfterBatchMB=${peakNative / 1024 / 1024} javaMaxMB=${Runtime.getRuntime().maxMemory() / 1024 / 1024} (emulator)"
        Log.i("MissyPdfTrial", line)
        File(shots, "$label.txt").writeText(line + "\n")
    }

    /** 被截斷的檔案：不論系統救不救得回來，都不能當掉；看到什麼就記下來。 */
    @Test
    fun truncatedFileNeverCrashes() {
        val files = files()
        val line = when (val result = import(files, "cut.pdf")) {
            is ChatFileImport.Ready -> {
                val count = result.meta.pages
                val drawn = files.pages(result.meta.id, (1..count).toList())!!
                "cut.pdf opened pages=$count drawn=${drawn.map { it.page }}"
            }
            is ChatFileImport.Unreadable -> "cut.pdf unreadable"
            else -> "cut.pdf $result"
        }
        Log.i("MissyPdfTrial", line)
        File(shots, "cut.txt").writeText(line + "\n")
    }

    @Test
    fun passwordProtectedFileShowsTheAgreedSentence() {
        assertRejectedOnScreen(
            "locked.pdf",
            "這份 PDF 有設密碼，我打不開。換一份沒有密碼的檔案，或直接拍給我看。",
            "有密碼，讀不到",
        )
    }

    @Test
    fun brokenFileShowsTheAgreedSentence() {
        assertRejectedOnScreen(
            "broken.pdf",
            "這份檔案壞掉了，打不開。換一份正常的，或直接拍給我看。",
            "檔案壞掉了",
        )
    }

    private fun assertRejectedOnScreen(name: String, sentence: String, chip: String) {
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        try {
            val app = context.applicationContext as MissyApp
            await("帳號沒有載入") { app.container.account != null }
            val presenter = MainActivity::class.java.getDeclaredField("presenter")
                .apply { isAccessible = true }
                .get(activity) as T1Presenter
            instrumentation.runOnMainSync { presenter.openMissy() }
            val bytes = asset(name)
            instrumentation.runOnMainSync {
                presenter.chatFilePlatform.take(name, bytes.size.toLong(), { bytes.inputStream() })
            }
            // 前景視窗被系統彈窗蓋住時，這裡找不到字，測試就紅。
            await("畫面上沒有這句：$sentence；看到的是 ${screenText()}") { screenText().let { sentence in it && chip in it && name in it } }
            assertNotNull(screenshot(name.removeSuffix(".pdf")))
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
        }
    }

    private fun screenshot(label: String): File? {
        instrumentation.waitForIdleSync()
        SystemClock.sleep(1_000)
        val image = instrumentation.uiAutomation.takeScreenshot() ?: return null
        return File(shots, "$label-screen.png").also { file ->
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** 目前最前面那個視窗上唸得到的字（拿掉防孤字用的看不見字元）。 */
    private fun screenText(): String {
        val found = StringBuilder()
        fun walk(node: AccessibilityNodeInfo?) {
            node ?: return
            node.text?.let { found.appendLine(it) }
            node.contentDescription?.let { found.appendLine(it) }
            for (index in 0 until node.childCount) walk(node.getChild(index))
        }
        walk(instrumentation.uiAutomation.rootInActiveWindow)
        return found.toString().replace("\u2060", "")
    }

    private fun await(message: String, condition: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 30_000
        while (SystemClock.elapsedRealtime() < until) {
            if (condition()) return
            dismissOtherAppDialog()
            SystemClock.sleep(250)
        }
        if (!condition()) fail("$message（現在：${screenText()}）")
    }

    /** 模擬器常跳「Pixel Launcher isn't responding」蓋住畫面：按掉它。Missy 自己沒回應的不按，照樣算失敗。 */
    private fun dismissOtherAppDialog() {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return
        val text = screenText()
        if ("isn't responding" !in text || "Missy" in text) return
        Log.w("MissyPdfTrial", "dismissed: ${text.lineSequence().first()}")
        root.findAccessibilityNodeInfosByText("Wait").firstOrNull()?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun decode(page: ChatFilePageData): Bitmap = checkNotNull(BitmapFactory.decodeByteArray(page.jpeg, 0, page.jpeg.size))

    /** 左上角六格黑方塊（每格 10mm、間隔 16mm）寫的頁碼。 */
    private fun marker(image: Bitmap): Int {
        val perMm = image.width / 210f
        return (0 until 6).sumOf { slot ->
            val dark = luminance(image.getPixel(((15 + slot * 16) * perMm).toInt(), (13 * perMm).toInt())) < 100
            if (dark) 1 shl slot else 0
        }
    }

    private fun assertPage(name: String, page: ChatFilePageData) {
        val image = decode(page)
        try {
            val label = "$name 第 ${page.page} 頁"
            assertEquals("$label 順序記號", page.page, marker(image))
            val perMm = image.width / 210f
            // 標題那一條與內文那一塊都要有墨，整頁仍以白底為主。
            val title = darkShare(image, perMm, 25f, 48f)
            val body = darkShare(image, perMm, 50f, 200f)
            val whole = darkShare(image, perMm, 0f, 280f)
            Log.i("MissyPdfTrial", "$label size=${image.width}x${image.height} title=$title body=$body whole=$whole")
            assertTrue("$label 標題是空的：$title", title > 0.02f)
            assertTrue("$label 內文是空的：$body", body > 0.005f)
            assertTrue("$label 大片是黑的：$whole", whole < 0.3f)
        } finally {
            image.recycle()
        }
    }

    private fun darkShare(image: Bitmap, perMm: Float, fromMm: Float, toMm: Float): Float {
        var dark = 0
        var seen = 0
        var y = (fromMm * perMm).toInt()
        val end = minOf((toMm * perMm).toInt(), image.height)
        while (y < end) {
            var x = (15 * perMm).toInt()
            val right = (195 * perMm).toInt()
            while (x < right) {
                if (luminance(image.getPixel(x, y)) < 128) dark++
                seen++
                x += 2
            }
            y += 2
        }
        return dark.toFloat() / seen
    }

    private fun inkSignature(page: ChatFilePageData): Long {
        val image = decode(page)
        var sum = 0L
        val perMm = image.width / 210f
        var y = (25 * perMm).toInt()
        while (y < (200 * perMm).toInt()) {
            var x = 0
            while (x < image.width) {
                if (luminance(image.getPixel(x, y)) < 128) sum = sum * 31 + x + y * 7L
                x += 3
            }
            y += 3
        }
        image.recycle()
        return sum
    }

    private fun luminance(color: Int) = (Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114) / 1000
}
