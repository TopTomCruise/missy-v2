package com.toptomcruise.missy.v2.data.chat

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.os.SystemClock
import android.util.Log
import com.toptomcruise.missy.v2.data.handoff.CallHandoffFiles
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.SecureRandom
import java.util.UUID
import kotlin.math.roundToInt
import org.json.JSONObject

/** 傳進對話的一份檔案；[name]、內容都只在這支手機。[pages]＝PDF 幾頁，圖片是 0。 */
data class ChatFileMeta(val id: String, val name: String, val bytes: Long, val createdAtMs: Long, val pages: Int = 0)

/** 要送去讀的一頁：[checkCode] 畫在圖上，雲端要讀得回來才算看到了。[page]＝PDF 第幾頁，圖片是 0。 */
class ChatFilePageData(val jpeg: ByteArray, val checkCode: String, val page: Int = 0)

sealed interface ChatFileImport {
    data class Ready(val meta: ChatFileMeta) : ChatFileImport
    data class TooLarge(val name: String, val bytes: Long) : ChatFileImport
    data class Unreadable(val name: String, val bytes: Long, val pdf: Boolean = false) : ChatFileImport
    /** 要密碼的 PDF。 */
    data class Encrypted(val name: String, val bytes: Long) : ChatFileImport
}

/**
 * 票 #527：選好的圖檔轉成一頁 JPEG 放在 App 私有目錄，原檔不留。PDF 留原檔，要讀哪幾頁才當場畫出來，
 * 畫好的頁只在記憶體裡。都是滿 [KEEP_MS] 就刪。
 * 每個帳號一個資料夾；清除走 [sweep]，跟現在是誰登入無關。
 */
class ChatFiles(
    private val filesDir: File,
    private val cacheDir: File,
    workspaceId: String,
    /** 收下一份就排好滿一天時清它，不等隔天的例行清理。 */
    private val onStored: (fileId: String) -> Unit = {},
    private val clock: () -> Long,
) {
    private val root = File(File(filesDir, DIRECTORY), CallHandoffFiles.accountToken(workspaceId))

    /** 怎麼開 PDF；測試換成假的（Robolectric 開不了系統的）。 */
    var pdf: PdfOpener = SystemPdf

    /** [declaredBytes]＝來源說的大小（沒說就邊收邊數）。會讀檔與解圖，別在主執行緒叫。 */
    fun import(name: String, declaredBytes: Long?, open: () -> InputStream?): ChatFileImport {
        if (declaredBytes != null && declaredBytes > MAX_BYTES) return ChatFileImport.TooLarge(name, declaredBytes)
        val temp = File(File(cacheDir, IMPORT_TEMP).apply { mkdirs() }, UUID.randomUUID().toString())
        try {
            var total = 0L
            val source = runCatching(open).getOrNull() ?: return ChatFileImport.Unreadable(name, declaredBytes ?: 0)
            val copied = runCatching {
                source.use { input ->
                    temp.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            // 超過上限只繼續數大小，不再寫進手機。
                            if (total <= MAX_BYTES) output.write(buffer, 0, read)
                        }
                    }
                }
            }
            if (total > MAX_BYTES) return ChatFileImport.TooLarge(name, total)
            if (copied.isFailure) return ChatFileImport.Unreadable(name, total)
            if (isPdf(temp)) return importPdf(temp, name, total)
            val code = checkCode()
            val page = page(temp, code) ?: return ChatFileImport.Unreadable(name, total)
            val meta = ChatFileMeta(newId(), name, total, clock())
            val directory = File(root, meta.id).apply { mkdirs() }
            File(directory, PAGE).writeBytes(page)
            store(directory, meta, code)
            return ChatFileImport.Ready(meta)
        } finally {
            temp.delete()
        }
    }

    private fun importPdf(source: File, name: String, bytes: Long): ChatFileImport {
        val count = try {
            pdf.open(source).use { it.count }
        } catch (_: SecurityException) {
            return ChatFileImport.Encrypted(name, bytes)
        } catch (_: Exception) {
            0
        }
        if (count <= 0) return ChatFileImport.Unreadable(name, bytes, pdf = true)
        val meta = ChatFileMeta(newId(), name, bytes, clock(), count)
        val directory = File(root, meta.id).apply { mkdirs() }
        if (!source.renameTo(File(directory, ORIGINAL))) source.copyTo(File(directory, ORIGINAL), overwrite = true)
        store(directory, meta, "")
        return ChatFileImport.Ready(meta)
    }

    /** 說明最後寫：寫到一半被關掉的資料夾沒有它，視同不存在。 */
    private fun store(directory: File, meta: ChatFileMeta, code: String) {
        File(directory, META).writeText(
            JSONObject().put("name", meta.name).put("bytes", meta.bytes).put("createdAtMs", meta.createdAtMs).put("code", code).put("pages", meta.pages).toString(),
        )
        onStored(meta.id)
    }

    /**
     * PDF 的這幾頁，一頁一頁畫，同時只有一張點陣圖。畫不出來的那一頁不放進去（呼叫端照沒讀到算）；
     * 檔案不在了回 null。會讀檔與畫圖，別在主執行緒叫。
     */
    fun pages(id: String, numbers: List<Int>): List<ChatFilePageData>? {
        stored(id) ?: return null
        val codes = mutableSetOf<String>()
        val started = SystemClock.elapsedRealtime()
        return runCatching {
            pdf.open(File(File(root, id), ORIGINAL)).use { document ->
                numbers.mapNotNull { number ->
                    var code = checkCode()
                    while (!codes.add(code)) code = checkCode()
                    runCatching { encode(document.render(number, MAX_DIMENSION), code) }.getOrNull()
                        ?.let { ChatFilePageData(it, code, number) }
                }
            }
        }.getOrDefault(emptyList()).also {
            // 實機量轉頁耗時用；只有頁數和時間，沒有檔名與內容。
            Log.i("MissyPdf", "pages=${it.size}/${numbers.size} elapsedMs=${SystemClock.elapsedRealtime() - started}")
        }
    }

    /** 點「第 N 頁」看的那一張（不加核對碼）。 */
    fun preview(id: String, number: Int): Bitmap? {
        stored(id) ?: return null
        return runCatching { pdf.open(File(File(root, id), ORIGINAL)).use { it.render(number, PREVIEW_DIMENSION) } }.getOrNull()
    }

    /** 「用說的」那一段錄音放哪；轉成字就刪。 */
    fun voiceFile(): File = File(File(cacheDir, VOICE_TEMP), UUID.randomUUID().toString() + ".wav")

    /** 還在的那一份；過了一天就當場刪掉。 */
    fun meta(id: String): ChatFileMeta? = stored(id)?.first

    fun page(id: String): ChatFilePageData? {
        val (_, code) = stored(id) ?: return null
        val jpeg = runCatching { File(File(root, id), PAGE).readBytes() }.getOrNull() ?: return null
        return ChatFilePageData(jpeg, code)
    }

    /** 輸入列上夾著的那一份（重開 App 還在）。 */
    fun attach(id: String?) {
        val marker = File(root, ATTACHED)
        if (id == null) {
            marker.delete()
        } else {
            root.mkdirs()
            marker.writeText(id)
        }
    }

    fun attached(): ChatFileMeta? = runCatching { File(root, ATTACHED).readText() }.getOrNull()?.let(::meta)

    fun remove(id: String) {
        if (!isId(id)) return
        if (runCatching { File(root, ATTACHED).readText() }.getOrNull() == id) attach(null)
        File(root, id).deleteRecursively()
    }

    private fun stored(id: String): Pair<ChatFileMeta, String>? {
        if (!isId(id)) return null
        val directory = File(root, id)
        val saved = read(directory) ?: return null
        val meta = ChatFileMeta(id, saved.optString("name"), saved.optLong("bytes"), saved.optLong("createdAtMs"), saved.optInt("pages"))
        if (clock() >= meta.createdAtMs + KEEP_MS) {
            directory.deleteRecursively()
            return null
        }
        return meta to saved.optString("code")
    }

    private fun isId(id: String) = id.matches(Regex("file_[0-9a-f]+"))

    private fun newId() = "file_" + UUID.randomUUID().toString().replace("-", "")

    private fun checkCode() = SecureRandom().nextInt(1_000_000).toString().padStart(6, '0')

    private fun isPdf(file: File): Boolean = file.inputStream().use { input ->
        val head = ByteArray(1024)
        val read = input.read(head)
        read > 0 && String(head, 0, read, Charsets.ISO_8859_1).contains("%PDF-")
    }

    private fun page(source: File, code: String): ByteArray? = runCatching {
        val image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = maxOf(info.size.width, info.size.height)
            if (longest > MAX_DIMENSION) {
                val scale = MAX_DIMENSION.toDouble() / longest
                decoder.setTargetSize(
                    (info.size.width * scale).roundToInt().coerceAtLeast(1),
                    (info.size.height * scale).roundToInt().coerceAtLeast(1),
                )
            }
        }
        encode(image, code)
    }.getOrNull()

    /** 加上核對碼、壓成不超過上限的 JPEG；[image] 用完就回收。 */
    private fun encode(image: Bitmap, code: String): ByteArray? {
        val stamped = stamp(image, code)
        image.recycle()
        var quality = 85
        var bytes: ByteArray
        do {
            bytes = ByteArrayOutputStream().also { stamped.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
            quality -= 15
        } while (bytes.size > MAX_PAGE_BYTES && quality >= 40)
        stamped.recycle()
        return bytes.takeIf { it.size <= MAX_PAGE_BYTES }
    }

    /** 原圖放上面（透明的墊白），下面加一條白底寫核對碼；不蓋住原本的內容。 */
    private fun stamp(image: Bitmap, code: String): Bitmap {
        val width = maxOf(image.width, MIN_PAGE_WIDTH)
        val strip = maxOf(MIN_STRIP, width / 20)
        val page = Bitmap.createBitmap(width, image.height + strip, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(page)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(image, 0f, 0f, null)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = strip * 0.6f
        }
        canvas.drawText("核對碼 $code", strip * 0.3f, image.height + strip * 0.72f, paint)
        return page
    }

    companion object {
        const val MAX_BYTES = 50L * 1024 * 1024
        const val KEEP_MS = 24L * 60 * 60 * 1000
        /** 與雲端 `MAX_CHAT_FILE_PAGE_BYTES` 相同。 */
        const val MAX_PAGE_BYTES = 4 * 1024 * 1024
        private const val MAX_DIMENSION = 2048
        private const val PREVIEW_DIMENSION = 1600
        private const val ORIGINAL = "original.pdf"
        private const val MIN_PAGE_WIDTH = 480
        private const val MIN_STRIP = 56
        private const val DIRECTORY = "chat-files"
        private const val CAMERA_TEMP = "chat-camera"
        private const val VOICE_TEMP = "chat-voice"
        private const val IMPORT_TEMP = "chat-import"
        private const val ATTACHED = "attached"
        private const val PAGE = "page.jpg"
        private const val META = "meta.json"

        private fun read(directory: File): JSONObject? = runCatching { JSONObject(File(directory, META).readText()) }.getOrNull()

        /** 相機寫原圖的資料夾（快取）。 */
        fun cameraDirectory(cacheDir: File): File = File(cacheDir, CAMERA_TEMP)

        /**
         * 相機拍回來的那張。相機開著時程序可能被系統關掉，記著的路徑就沒了；
         * 開相機前會清空資料夾，所以裡面剩的那一張就是它。
         */
        fun cameraPhoto(cacheDir: File, pending: File?): File? = pending ?: cameraDirectory(cacheDir).listFiles()?.singleOrNull()

        /** 拍照、收音、匯入到一半被關掉留下的暫存，一樣一天就清。 */
        fun sweepTemp(cacheDir: File, nowMs: Long) {
            listOf(CAMERA_TEMP, VOICE_TEMP, IMPORT_TEMP).forEach { name ->
                File(cacheDir, name).listFiles().orEmpty().filter { nowMs >= it.lastModified() + KEEP_MS }.forEach { it.delete() }
            }
        }

        /**
         * App 啟動時叫：上次匯入到一半被關掉留下的半份檔案當場刪掉，不等滿一天。
         * [startedAtMs] 之後寫的不碰（系統挑檔回來時程序可能剛重開，那一次匯入正在跑）。
         */
        fun sweepHalf(filesDir: File, cacheDir: File, startedAtMs: Long) {
            File(cacheDir, IMPORT_TEMP).listFiles().orEmpty().filter { it.lastModified() < startedAtMs }.forEach { it.delete() }
            File(filesDir, DIRECTORY).listFiles().orEmpty().forEach { account ->
                account.listFiles().orEmpty()
                    .filter { it.isDirectory && !File(it, META).exists() && it.lastModified() < startedAtMs }
                    .forEach { it.deleteRecursively() }
            }
        }

        /** 所有帳號裡滿一天的（和寫到一半留下的舊資料夾）一起刪。 */
        fun sweep(filesDir: File, nowMs: Long) {
            File(filesDir, DIRECTORY).listFiles().orEmpty().forEach { account ->
                account.listFiles().orEmpty().filter { it.isDirectory }.forEach { directory ->
                    val created = read(directory)?.optLong("createdAtMs") ?: directory.lastModified()
                    if (nowMs >= created + KEEP_MS) directory.deleteRecursively()
                }
            }
        }
    }
}
