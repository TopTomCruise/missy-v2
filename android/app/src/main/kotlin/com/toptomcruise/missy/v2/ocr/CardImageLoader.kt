package com.toptomcruise.missy.v2.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.File
import kotlin.math.roundToInt

/** Decodes one card image with bounded dimensions; EXIF rotation is applied by ImageDecoder. */
internal object CardImageLoader {
    const val MAX_DIMENSION = 2048

    fun decode(context: Context, uri: Uri): Bitmap {
        val scheme = uri.scheme
        if (scheme != "content" && scheme != "file") {
            throw CardOcrException(CardOcrErrorCode.IMAGE_UNREADABLE, "Card image URI is not local")
        }
        val source = try {
            if (scheme == "file") {
                val path = uri.path ?: throw IllegalArgumentException("Missing file path")
                val file = File(path).canonicalFile
                val root = File(context.cacheDir, "ocr-card").canonicalFile
                if (!file.path.startsWith(root.path + File.separator)) {
                    throw IllegalArgumentException("Card file is outside the OCR cache")
                }
                ImageDecoder.createSource(file)
            } else {
                ImageDecoder.createSource(context.contentResolver, uri)
            }
        } catch (t: Exception) {
            throw CardOcrException(CardOcrErrorCode.IMAGE_UNREADABLE, "Card image could not be opened", t)
        }

        val bitmap = try {
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
                val longest = maxOf(info.size.width, info.size.height)
                if (longest > MAX_DIMENSION) {
                    val scale = MAX_DIMENSION.toDouble() / longest
                    decoder.setTargetSize(
                        (info.size.width * scale).roundToInt().coerceAtLeast(1),
                        (info.size.height * scale).roundToInt().coerceAtLeast(1),
                    )
                }
            }
        } catch (t: Exception) {
            throw CardOcrException(CardOcrErrorCode.IMAGE_UNREADABLE, "Card image could not be decoded", t)
        }

        if (bitmap.width <= 0 || bitmap.height <= 0) {
            bitmap.recycle()
            throw CardOcrException(CardOcrErrorCode.IMAGE_UNREADABLE, "Card image is empty")
        }
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= MAX_DIMENSION) return bitmap

        return try {
            val scale = MAX_DIMENSION.toDouble() / longest
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).roundToInt().coerceAtLeast(1),
                (bitmap.height * scale).roundToInt().coerceAtLeast(1),
                true,
            ).also { bitmap.recycle() }
        } catch (t: Exception) {
            bitmap.recycle()
            throw CardOcrException(CardOcrErrorCode.IMAGE_UNREADABLE, "Card image could not be bounded", t)
        }
    }
}

/** Camera temp files live only under cacheDir/ocr-card and are never CRM attachments. */
object CardOcrFiles {
    private const val DIRECTORY = "ocr-card"
    const val AUTHORITY_SUFFIX = ".ocr.fileprovider"

    fun createTempCardFile(context: Context): File {
        val directory = File(context.cacheDir, DIRECTORY)
        if (!directory.exists() && !directory.mkdirs()) {
            throw IllegalStateException("Cannot create card temp directory")
        }
        return File.createTempFile("card-", ".jpg", directory)
    }

    fun uriFor(context: Context, file: File): Uri {
        return androidx.core.content.FileProvider.getUriForFile(
            context,
            context.packageName + AUTHORITY_SUFFIX,
            file,
        )
    }

    fun delete(file: File) {
        if (!file.exists()) return
        if (file.delete()) return
        // 影像解碼剛結束時，少數平台仍短暫持有檔案；再試幾次，不把錯誤吞成暫存孤兒。
        repeat(8) {
            Thread.sleep(10)
            if (!file.exists() || file.delete()) return
        }
    }

    /** 票 #192：App 被系統關掉後留下的名片暫存照，下次開始時一次清掉；只在 App cache 裡。 */
    fun deleteAll(context: Context) {
        val directory = File(context.cacheDir, DIRECTORY)
        directory.listFiles()?.forEach { file -> if (file.isFile) file.delete() }
    }
}
