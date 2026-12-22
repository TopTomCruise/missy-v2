package com.toptomcruise.missy.v2.ui

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 同一封信上一筆還在路上（4 秒內）時離開：第二次打的字不能從畫面上消失。 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LetterEditInFlightLeaveUiTest : LetterEditFixture() {

    @Test
    fun 改完主旨接著改內文就返回_再進來看得到新內文() {
        open("letter-open:SUBJECT:$emailId")
        type("新的主旨")
        open("letter-open:BODY:$emailId")
        type("新的內文")
        backAndReopen()
        assertShown("新的內文")
    }

    @Test
    fun 改完主旨接著改內文再點收件人_新內文還看得到() {
        open("letter-open:SUBJECT:$emailId")
        type("新的主旨")
        open("letter-open:BODY:$emailId")
        type("新的內文")
        openRecipients()
        settle()
        assertShown("新的內文")
    }

    @Test
    fun 打到一半切出去馬上回來接著打就返回_再進來看得到後面打的字() {
        open("letter-open:BODY:$emailId")
        type("前半")
        toBackgroundAndBack()
        type("前半後半")
        backAndReopen()
        assertShown("前半後半")
    }

    @Test
    fun 加完附件接著改內文就返回_再進來看得到新內文() {
        tap("letter-action:ATTACHMENT_ADD:$emailId")
        compose.activityRule.scenario.onActivity { activity ->
            val shadow = shadowOf(activity as Activity)
            val request = shadow.nextStartedActivityForResult
            shadow.receiveResult(request.intent, Activity.RESULT_OK, Intent().setData(Uri.parse("content://files/quote.pdf")))
        }
        compose.waitForIdle()
        open("letter-open:BODY:$emailId")
        type("新的內文")
        backAndReopen()
        assertShown("新的內文")
    }

    /** 對照組：上一筆已經送完，同樣的步驟就沒事。 */
    @Test
    fun 對照_主旨送完才改內文就返回_看得到新內文() {
        open("letter-open:SUBJECT:$emailId")
        type("新的主旨")
        open("letter-open:BODY:$emailId")
        flushAll()
        await { stored()["email.subject"] == "新的主旨" }
        type("新的內文")
        backAndReopen()
        assertShown("新的內文")
    }

    private fun backAndReopen() {
        compose.activityRule.scenario.onActivity { (it as ComponentActivity).onBackPressedDispatcher.onBackPressed() }
        await { compose.onAllNodesWithTag("letter-card:$emailId").fetchSemanticsNodes().isEmpty() }
        settle()
        presenter.openDraftById("draft_edit_leave", DraftTab.Mail)
        compose.waitUntilAtLeastOneExists(hasTestTag("letter-card:$emailId"), 10_000)
        settle()
    }

    /** 給足時間讓路上的都送完、補拉完。 */
    private fun settle() = repeat(3) { flushAll() }

    /** 不管是已經存進信稿，還是留在編輯框裡，只要信稿頁上看得到就算。 */
    private fun assertShown(text: String) {
        val matcher = SemanticsMatcher("畫面上有 $text") { node ->
            node.config.getOrNull(SemanticsProperties.EditableText)?.text == text ||
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                    it.text.replace("\u2060", "").contains(text)
                }
        }
        assertTrue(
            "信稿頁看不到「$text」；存的是 ${stored()}，送出 ${api.sentMutations.size} 筆",
            compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
        )
    }
}
