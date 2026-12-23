package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Recipient
import com.toptomcruise.missy.v2.data.draft.LetterActionKind
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 按「復原」之後那一欄就是復原後的內容：再點開、沒打字離開，不能把復原掉的字送出去（票 #362）。 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LetterEditUndoUiTest(private val target: EditTarget) : LetterEditFixture() {

    @Test
    fun 復原後再點開_沒打字就離開_什麼都不送() = labelled {
        val before = stored()
        val original = typeAndDone(target.value)
        undo()

        openTarget()
        val reopened = typed()
        showTab(DraftTab.Summary)

        assertNothingSent()
        assertEquals("再點開看到的是復原後的內容", original, reopened)
        assertEquals(before, stored())
    }

    @Test
    fun 復原後再點開真的打了字_照常送出新打的字() = labelled {
        val before = stored()
        typeAndDone(target.value)
        undo()

        openTarget()
        val again = if (target == EditTarget.EmailTo) "third@example.com" else "復原後再打的字"
        type(again)
        showTab(DraftTab.Summary)
        flushAll()
        await(what = { stored().toString() }) { stored()[target.field] == again }
        flushAll()

        assertEquals(before + (target.field to again), stored())
        assertEquals(1, api.sentMutations.size)
    }

    @Test
    fun 按復原時編輯框已經又打開_框裡不留復原掉的字_離開也不送() = labelled {
        val before = stored()
        typeAndDone(target.value)
        openTarget()
        undo()

        assertNoEditor()
        showTab(DraftTab.Summary)
        assertNothingSent()
        assertEquals(before, stored())
    }

    private fun labelled(block: () -> Unit) = try {
        block()
    } catch (e: Throwable) {
        throw AssertionError("[$target] ${e.message}", e)
    }

    /** 打開、打字、按完成；回傳打開那一刻框裡原本的字。 */
    private fun typeAndDone(value: String): String {
        openTarget()
        val original = typed()
        type(value)
        tap("letter-action:" + action())
        return original
    }

    private fun undo() {
        compose.onAllNodes(hasText("復原") and hasClickAction())[0].performClick()
        compose.waitForIdle()
    }

    private fun assertNothingSent() {
        flushAll()
        flushAll()
        assertEquals("復原掉的字不能送出去", emptyList<String>(), api.sentMutations.map { it.bodyJson })
    }

    private fun action() = when (target) {
        EditTarget.EmailSubject -> "SUBJECT:$emailId"
        EditTarget.EmailBody -> "BODY:$emailId"
        EditTarget.EmailTo -> "TO:$emailId"
        EditTarget.LineBody -> "BODY:$lineId"
    }

    private fun openTarget() {
        when (target) {
            EditTarget.EmailSubject -> open("letter-open:SUBJECT:$emailId")
            EditTarget.EmailBody -> open("letter-open:BODY:$emailId")
            EditTarget.EmailTo -> {
                openRecipients()
                compose.waitForIdle()
            }
            EditTarget.LineBody -> {
                showMode("LINE")
                open("letter-open:BODY:$lineId")
            }
        }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> = EditTarget.entries.map { arrayOf<Any>(it) }
    }
}

/** 復原掉的那一版，之後別的動作也不能讓它復活（票 #362）。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LetterEditUndoThenPickUiTest : LetterEditFixture() {

    @Test
    fun 復原手打的收件人_改用挑人換人_再點開收件人不會把舊字送回去() {
        openRecipients()
        type("other@example.com")
        tap("letter-action:TO:$emailId")
        compose.onAllNodes(hasText("復原") and hasClickAction())[0].performClick()
        compose.waitForIdle()
        // 挑人面板選定聯絡人走的同一個入口。
        repository.letterActionOnline(
            emailId,
            LetterActionKind.TO,
            recipients = listOf(Recipient.newBuilder().setEmail("picked@example.com").build()),
        )
        compose.waitForIdle()

        openRecipients()
        showTab(DraftTab.Summary)
        repeat(3) { flushAll() }

        assertEquals(api.sentMutations.joinToString { it.bodyJson }, "picked@example.com", stored()["email.to"])
        assertEquals(1, api.sentMutations.size)
    }
}
