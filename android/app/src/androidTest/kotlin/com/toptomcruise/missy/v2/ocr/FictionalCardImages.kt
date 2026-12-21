package com.toptomcruise.missy.v2.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import java.io.File
import java.io.FileOutputStream

internal data class FictionalCard(
    val fileName: String,
    val lines: List<String>,
)

internal object FictionalCardImages {
    val CARD_A = FictionalCard(
        fileName = "fictional-card-a.png",
        lines = listOf(
            "範例科技股份有限公司",
            "陳大文 David Chen",
            "業務經理 Sales Manager",
            "手機 0912 345 678",
            "電話 +886 2 5555 0101",
            "Email david.chen@xingye.example",
            "LINE david.chen",
            "統編 24567891",
            "網站 www.xingye.example",
            "地址 台北市信義區範例路 100 號",
        ),
    )

    val CARD_B = FictionalCard(
        fileName = "fictional-card-b.png",
        lines = listOf(
            "無界設計有限公司",
            "林小雨 Alice Lin",
            "品牌副總 Brand Vice President",
            "手機 0987 654 321",
            "電話 +886 2 5555 0202",
            "Email alice.lin@wujie.example",
            "網站 www.wujie.example",
            "地址 台北市大安區範例街 200 號",
        ),
    )

    fun writeFictionalCard(context: Context, card: FictionalCard): Uri {
        val bitmap = render(card.lines)
        val dir = File(context.cacheDir, "ocr-card").apply { mkdirs() }
        val file = File(dir, card.fileName)
        FileOutputStream(file).use { out ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
        }
        bitmap.recycle()
        return Uri.fromFile(file)
    }

    fun writeBlankCard(context: Context, fileName: String): Uri {
        val bitmap = Bitmap.createBitmap(1200, 800, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawColor(Color.WHITE)
        val dir = File(context.cacheDir, "ocr-card").apply { mkdirs() }
        val file = File(dir, fileName)
        FileOutputStream(file).use { out ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
        }
        bitmap.recycle()
        return Uri.fromFile(file)
    }

    private fun render(lines: List<String>): Bitmap {
        val bitmap = Bitmap.createBitmap(1800, 1250, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = Color.BLACK
            textSize = 58f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        var baseline = 140f
        for (line in lines) {
            canvas.drawText(line, 100f, baseline, paint)
            baseline += 135f
        }
        return bitmap
    }
}
