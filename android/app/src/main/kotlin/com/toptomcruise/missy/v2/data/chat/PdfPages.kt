package com.toptomcruise.missy.v2.data.chat

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.File
import kotlin.math.roundToInt

/** 票 #527：一份開著的 PDF；一次只畫一頁。 */
interface PdfPages : AutoCloseable {
    val count: Int

    /** 第 [number] 頁（從 1 起）畫成白底圖，長邊是 [longest]。用完由呼叫端回收。 */
    fun render(number: Int, longest: Int): Bitmap
}

/** 打不開就丟例外；要密碼的丟 [SecurityException]。 */
fun interface PdfOpener {
    fun open(file: File): PdfPages
}

/** 系統的 [PdfRenderer]。 */
val SystemPdf = PdfOpener { file ->
    val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    val renderer = try {
        PdfRenderer(descriptor)
    } catch (failure: Exception) {
        descriptor.close()
        throw failure
    }
    object : PdfPages {
        override val count = renderer.pageCount

        override fun render(number: Int, longest: Int): Bitmap = renderer.openPage(number - 1).use { page ->
            val scale = longest.toDouble() / maxOf(page.width, page.height)
            val bitmap = Bitmap.createBitmap(
                (page.width * scale).roundToInt().coerceAtLeast(1),
                (page.height * scale).roundToInt().coerceAtLeast(1),
                Bitmap.Config.ARGB_8888,
            )
            bitmap.eraseColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bitmap
        }

        // 連檔案描述元一起關。
        override fun close() = renderer.close()
    }
}
