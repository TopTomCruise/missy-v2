package com.toptomcruise.missy.v2.ocr

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardImageLoaderTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun cardFile(name: String, bytes: ByteArray): File {
        val dir = File(context.cacheDir, "ocr-card").apply { mkdirs() }
        return File(dir, name).apply { writeBytes(bytes) }
    }

    private fun encode(bitmap: Bitmap, format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG): ByteArray {
        val out = ByteArrayOutputStream()
        bitmap.compress(format, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private fun decode(uri: Uri): Bitmap = CardImageLoader.decode(context, uri)

    @Test
    fun `corrupt image file is rejected as unreadable`() {
        val file = cardFile("corrupt.jpg", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x12, 0x34, 0x00))

        val error = assertFailsWith<CardOcrException> { decode(Uri.fromFile(file)) }

        assertEquals(CardOcrErrorCode.IMAGE_UNREADABLE, error.code)
    }

    @Test
    fun `non image file is rejected as unreadable`() {
        val file = cardFile("notes.txt", "這不是圖片".toByteArray())

        val error = assertFailsWith<CardOcrException> { decode(Uri.fromFile(file)) }

        assertEquals(CardOcrErrorCode.IMAGE_UNREADABLE, error.code)
    }

    @Test
    fun `non local uri is rejected without opening it`() {
        val error = assertFailsWith<CardOcrException> {
            decode(Uri.parse("https://example.invalid/card.jpg"))
        }

        assertEquals(CardOcrErrorCode.IMAGE_UNREADABLE, error.code)
    }

    @Test
    fun `file outside the ocr cache is rejected`() {
        val file = File(context.filesDir, "outside.png")
        file.writeBytes(encode(Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)))

        val error = assertFailsWith<CardOcrException> { decode(Uri.fromFile(file)) }

        assertEquals(CardOcrErrorCode.IMAGE_UNREADABLE, error.code)
    }

    @Test
    fun `oversized photo is bounded to max dimension without losing aspect ratio`() {
        val source = Bitmap.createBitmap(4096, 2730, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(240, 240, 240))
        }
        val file = cardFile("huge.png", encode(source))

        val decoded = try {
            decode(Uri.fromFile(file))
        } catch (t: Throwable) {
            throw AssertionError("oversized image should decode with bounded dimensions", t)
        }

        try {
            assertEquals(CardImageLoader.MAX_DIMENSION, maxOf(decoded.width, decoded.height))
            assertEquals(2048, decoded.width)
            assertTrue(decoded.height in 1363..1367, "got ${decoded.width}x${decoded.height}")
        } finally {
            decoded.recycle()
        }
    }

    @Test
    fun `exif rotated photo is decoded upright with swapped dimensions`() {
        val source = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
        }
        val file = cardFile("rotated.jpg", jpegWithOrientation(source, 6))
        source.recycle()

        val decoded = decode(Uri.fromFile(file))

        try {
            assertEquals(200, decoded.width)
            assertEquals(400, decoded.height)
        } finally {
            decoded.recycle()
        }
    }

    private fun jpegWithOrientation(bitmap: Bitmap, orientation: Int): ByteArray {
        val out = ByteArrayOutputStream()
        assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out))
        val jpeg = out.toByteArray()
        assertTrue(jpeg.size > 2 && jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte())

        val tiff = ByteArrayOutputStream().apply {
            write(byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 0x2A, 0x00, 0x08, 0x00, 0x00, 0x00))
            write(byteArrayOf(0x01, 0x00))
            write(byteArrayOf(0x12, 0x01))
            write(byteArrayOf(0x03, 0x00))
            write(byteArrayOf(0x01, 0x00, 0x00, 0x00))
            write(byteArrayOf(orientation.toByte(), 0x00, 0x00, 0x00))
            write(byteArrayOf(0x00, 0x00, 0x00, 0x00))
        }.toByteArray()
        val payload = byteArrayOf(
            'E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0x00, 0x00,
        ) + tiff
        val segmentLength = payload.size + 2
        return ByteArrayOutputStream().apply {
            write(0xFF)
            write(0xD8)
            write(0xFF)
            write(0xE1)
            write((segmentLength shr 8) and 0xFF)
            write(segmentLength and 0xFF)
            write(payload)
            write(jpeg, 2, jpeg.size - 2)
        }.toByteArray()
    }
}
