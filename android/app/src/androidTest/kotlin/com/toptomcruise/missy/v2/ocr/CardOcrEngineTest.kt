package com.toptomcruise.missy.v2.ocr

import android.content.Context
import android.content.ContextWrapper
import android.content.res.AssetManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CardOcrEngineTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        runBlocking { CardOcrEngine.release() }
    }

    @After
    fun tearDown() {
        runBlocking { CardOcrEngine.release() }
    }

    @Test
    fun fictional_card_recognizes_name_phone_and_email() = runBlocking {
        val uri = FictionalCardImages.writeFictionalCard(context, FictionalCardImages.CARD_A)

        val result = CardOcrEngine.recognize(context, uri)

        assertEquals("陳大文", result.fields.name?.value)
        assertEquals("0912345678", result.fields.mobile?.value?.filter(Char::isDigit))
        assertEquals("+886255550101", result.fields.phone?.value?.filter { it.isDigit() || it == '+' })
        assertEquals("david.chen@xingye.example", result.fields.email?.value)
        assertEquals("david.chen", result.fields.lineName?.value)
        assertEquals("24567891", result.fields.taxId?.value)
        assertTrue(result.lines.isNotEmpty())
        assertTrue(result.engineLoadMs > 0)
        assertTrue(result.elapsedMs >= result.engineLoadMs)
    }

    @Test
    fun blank_image_returns_empty_lines_and_fields_not_error() = runBlocking {
        val uri = FictionalCardImages.writeBlankCard(context, "blank-card.png")

        val result = CardOcrEngine.recognize(context, uri)

        assertTrue("blank image should not invent text: ${result.lines.map { it.text }}", result.lines.isEmpty())
        assertNull(result.fields.name)
        assertNull(result.fields.company)
        assertNull(result.fields.email)
        assertNull(result.fields.phone)
        assertNull(result.fields.mobile)
    }

    @Test
    fun cancelled_recognition_leaves_engine_usable_for_next_card() = runBlocking {
        val uriA = FictionalCardImages.writeFictionalCard(context, FictionalCardImages.CARD_A)
        val uriB = FictionalCardImages.writeFictionalCard(context, FictionalCardImages.CARD_B)
        val warm = CardOcrEngine.recognize(context, uriA)

        var cancelled = false
        val job = launch(Dispatchers.Default) {
            CardOcrEngine.recognize(context, uriA)
        }
        delay((warm.elapsedMs / 5).coerceIn(10, 50))
        if (job.isActive) {
            job.cancelAndJoin()
            cancelled = true
        } else {
            job.join()
        }
        assertTrue("recognition finished before it could be cancelled", cancelled)

        val next = CardOcrEngine.recognize(context, uriB)

        assertEquals("林小雨", next.fields.name?.value)
        assertEquals("alice.lin@wujie.example", next.fields.email?.value)
    }

    @Test
    fun two_concurrent_requests_finish_in_order_without_swapping_results() = runBlocking {
        val uriA = FictionalCardImages.writeFictionalCard(context, FictionalCardImages.CARD_A)
        val uriB = FictionalCardImages.writeFictionalCard(context, FictionalCardImages.CARD_B)

        val requestA = async(Dispatchers.Default) { CardOcrEngine.recognize(context, uriA) }
        val requestB = async(Dispatchers.Default) { CardOcrEngine.recognize(context, uriB) }
        val first = requestA.await()
        val second = requestB.await()

        assertEquals("陳大文", first.fields.name?.value)
        assertEquals("david.chen@xingye.example", first.fields.email?.value)
        assertEquals("林小雨", second.fields.name?.value)
        assertEquals("alice.lin@wujie.example", second.fields.email?.value)
        assertNotEquals(first.fields.email?.value, second.fields.email?.value)
    }

    @Test
    fun model_load_failure_then_retry_loads_again() = runBlocking {
        val uri = FictionalCardImages.writeFictionalCard(context, FictionalCardImages.CARD_A)
        val failingContext = FailingAssetsContext(context)

        val error = assertThrows(CardOcrException::class.java) {
            runBlocking { CardOcrEngine.recognize(failingContext, uri) }
        }
        assertEquals(CardOcrErrorCode.MODEL_UNAVAILABLE, error.code)
        assertNotNull(error.cause)

        failingContext.failAssets = false
        val retry = CardOcrEngine.recognize(failingContext, uri)

        assertEquals("陳大文", retry.fields.name?.value)
        assertEquals("david.chen@xingye.example", retry.fields.email?.value)
    }

    private class FailingAssetsContext(base: Context) : ContextWrapper(base) {
        var failAssets: Boolean = true

        override fun getApplicationContext(): Context = this

        override fun getAssets(): AssetManager {
            if (failAssets) throw IllegalStateException("forced model asset failure")
            return super.getAssets()
        }
    }
}
