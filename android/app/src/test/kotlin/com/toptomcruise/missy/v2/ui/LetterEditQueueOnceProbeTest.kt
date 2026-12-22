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
class LetterEditQueueOnceProbeTest : LetterEditFixture() {

    private fun bodySends() = api.sentMutations.count { "新的內文" in it.bodyJson }
    private fun log() = api.sentMutations.joinToString("\n") { it.clientMutationId + " " + it.bodyJson }

    @Test
    fun 重試仍斷線時_排著的內文不提早送_再重試成功後只送一次() {
        editSubjectThenBody()
        api.nextSendFailure = ApiException.network(IOException("斷線"))
        elapse()
        assertEquals("第一次失敗後", 0, bodySends())
        api.nextSendFailure = ApiException.network(IOException("又斷線"))
        tapText("再送一次")
        await(what = { log() }) { api.sentMutations.size == 2 }
        elapse()
        // 另外有人叫醒送出，也不能越過停住的那一筆。
        repeat(3) { flushAll() }
        assertEquals("主旨還停在失敗時：\n${log()}", 0, bodySends())
        assertEquals(2, api.sentMutations.size)
        assertEquals("原本的主旨", stored()["email.subject"])

        tapText("再送一次")
        elapse()
        assertEquals("新的主旨", stored()["email.subject"])
        assertEquals("新的內文", stored()["email.body"])
        repeat(3) { flushAll() }
        assertEquals("內文只送一次：\n${log()}", 1, bodySends())
        assertEquals("主旨三次都是同一個 id", 1, api.sentMutations.take(3).map { it.clientMutationId }.distinct().size)
        assertEquals(4, api.sentMutations.size)
    }

    @Test
    fun 版本衝突換新id重試成功_兩處都排程_內文仍只送一次() {
        editSubjectThenBody()
        api.conflictEveryThing = true
        elapse()
        assertEquals("衝突停住時：\n${log()}", 0, bodySends())
        api.conflictEveryThing = false
        tapText("再送一次")
        elapse()
        repeat(3) { flushAll() }
        assertEquals("新的主旨", stored()["email.subject"])
        assertEquals("新的內文", stored()["email.body"])
        assertEquals("內文只送一次：\n${log()}", 1, bodySends())
    }

    @Test
    fun 重試被明確拒絕而收掉_排著的內文也送出() {
        editSubjectThenBody()
        api.nextSendFailure = ApiException.network(IOException("斷線"))
        elapse()
        api.nextSendFailure = ApiException("bad_request", 400, "拒絕")
        tapText("再送一次")
        elapse()
        assertEquals("同步狀態 ${presenter.ui.value.draft!!.letterSync[emailId]}\n${log()}", "新的內文", stored()["email.body"])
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
