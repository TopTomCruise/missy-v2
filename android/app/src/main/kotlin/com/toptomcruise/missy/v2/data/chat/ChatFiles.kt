package com.toptomcruise.missy.v2.data.chat

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import com.toptomcruise.missy.v2.data.handoff.CallHandoffFiles
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.SecureRandom
import java.util.UUID
import kotlin.math.roundToInt
import org.json.JSONObject

/** 傳進對話的一份檔案；[name]、內容都只在這支手機。 */
data class ChatFileMeta(val id: String, val name: String, val bytes: Long, val createdAtMs: Long)

/** 要送去讀的一頁：[checkCode] 畫在圖上，雲端要讀得回來才算看到了。 */
class ChatFilePageData(val jpeg: ByteArray, val checkCode: String)

sealed interface ChatFileImport {
    data class Ready(val meta: ChatFileMeta) : ChatFileImport
    data class TooLarge(val name: String, val bytes: Long) : ChatFileImport
    data class Unreadable(val name: String, val bytes: Long) : ChatFileImport
}

/**
 * 票 #527：選好的圖檔轉成一頁 JPEG 放在 App 私有目錄，原檔不留；滿 [KEEP_MS] 就刪。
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
            val code = (SecureRandom().nextInt(1_000_000)).toString().padStart(6, '0')
            val page = page(temp, code) ?: return ChatFileImport.Unreadable(name, total)
            val meta = ChatFileMeta("file_" + UUID.randomUUID().toString().replace("-", ""), name, total, clock())
            val directory = File(root, meta.id).apply { mkdirs() }
            File(directory, PAGE).writeBytes(page)
            // 說明最後寫：寫到一半被關掉的資料夾沒有它，視同不存在。
            File(directory, META).writeText(
                JSONObject().put("name", meta.name).put("bytes", meta.bytes).put("createdAtMs", meta.createdAtMs).put("code", code).toString(),
            )
            onStored(meta.id)
            return ChatFileImport.Ready(meta)
        } finally {
            temp.delete()
        }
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
        val meta = ChatFileMeta(id, saved.optString("name"), saved.optLong("bytes"), saved.optLong("createdAtMs"))
        if (clock() >= meta.createdAtMs + KEEP_MS) {
            directory.deleteRecursively()
            return null
        }
        return meta to saved.optString("code")
    }

    private fun isId(id: String) = id.matches(Regex("file_[0-9a-f]+"))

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
        val stamped = stamp(image, code)
        image.recycle()
        var quality = 85
        var bytes: ByteArray
        do {
            bytes = ByteArrayOutputStream().also { stamped.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
            quality -= 15
        } while (bytes.size > MAX_PAGE_BYTES && quality >= 40)
        stamped.recycle()
        bytes.takeIf { it.size <= MAX_PAGE_BYTES }
    }.getOrNull()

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
