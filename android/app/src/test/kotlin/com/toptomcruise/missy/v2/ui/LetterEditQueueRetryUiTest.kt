package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.net.ApiException
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException

/** 排著的改字遇到上一筆沒送成：不管那一筆怎麼收掉，排著的都要真的送到雲端。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LetterEditQueueRetryUiTest : LetterEditFixture() {

    @Test
    fun 主旨送出時斷線_按再送一次成功後_排著的內文也送出() {
        editSubjectThenBody()
        api.nextSendFailure = ApiException.network(IOException("斷線"))
        // 真的情況：4 秒到了 App 自己送、送失敗，之後才有人按「再送一次」。
        elapse()
        tapText("再送一次")
        await(what = { stored().toString() }) { stored()["email.subject"] == "新的主旨" }
        elapse()
        assertEquals("畫面顯示的內文", "新的內文", shownBody())
        assertEquals("信稿同步狀態", MutationSyncStateUi.SYNCED, presenter.ui.value.draft!!.letterSync[emailId]?.state ?: MutationSyncStateUi.SYNCED)
        assertEquals("真的存進去的內文；送出 ${api.sentMutations.size} 筆", "新的內文", stored()["email.body"])
    }

    @Test
    fun 主旨送出時斷線_按放棄後_排著的內文也送出() {
        editSubjectThenBody()
        api.nextSendFailure = ApiException.network(IOException("斷線"))
        elapse()
        tapText("放棄")
        elapse()
        assertEquals("原本的主旨", stored()["email.subject"])
        assertEquals("新的內文", stored()["email.body"])
    }

    @Test
    fun 三欄接著改_再改LINE_全部各存各的() {
        editSubjectThenBody()
        openRecipients()
        type("other@example.com")
        showMode("LINE")
        open("letter-open:BODY:$lineId")
        type("新的LINE")
        showTab(DraftTab.Summary)
        repeat(4) { flushAll() }
        assertEquals(
            mapOf("email.subject" to "新的主旨", "email.to" to "other@example.com", "email.body" to "新的內文", "line.body" to "新的LINE"),
            stored(),
        )
        assertEquals(4, api.sentMutations.size)
    }

    private fun editSubjectThenBody() {
        open("letter-open:SUBJECT:$emailId")
        type("新的主旨")
        open("letter-open:BODY:$emailId")
        type("新的內文")
        showTab(DraftTab.Summary)
        showTab(DraftTab.Mail)
    }

    private fun tapText(label: String) {
        await(what = { "找不到「$label」" }) {
            compose.onAllNodes(hasText(label) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodes(hasText(label) and hasClickAction())[0].performScrollTo().performClick()
        compose.waitForIdle()
    }

    /** 只讓時間過去、靠 App 自己排的計時送出，不由測試代叫 flush。 */
    private fun elapse() = repeat(4) {
        clock.now += 5_000
        val end = System.currentTimeMillis() + 5_000
        await(6_000) { System.currentTimeMillis() >= end }
    }

    private fun shownBody(): String = presenter.ui.value.draft!!.letters.first { it.id == emailId }
        .paragraphs.joinToString("\n") { it.text }
}
