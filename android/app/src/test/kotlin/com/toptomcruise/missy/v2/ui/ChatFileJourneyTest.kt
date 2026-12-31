package com.toptomcruise.missy.v2.ui

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatCompanyInfoSave
import com.toptomcruise.missy.v2.ChatFileOutcome
import com.toptomcruise.missy.v2.ChatFilePoint
import com.toptomcruise.missy.v2.ChatFileLaunchers
import com.toptomcruise.missy.v2.ChatFileReply
import com.toptomcruise.missy.v2.ChatFileState
import com.toptomcruise.missy.v2.ChatFileUnclear
import com.toptomcruise.missy.v2.ChatFileUse
import com.toptomcruise.missy.v2.ChatRole
import com.toptomcruise.missy.v2.ChatTurnRequest
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.CompanyInfoChoice
import com.toptomcruise.missy.v2.CompanyInfoDraft
import com.toptomcruise.missy.v2.CompanyInfoSource
import com.toptomcruise.missy.v2.CompanyInfoSourceKind
import com.toptomcruise.missy.v2.CompanyInfoState
import com.toptomcruise.missy.v2.data.chat.ChatFiles
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.profile.PcmSource
import com.toptomcruise.missy.v2.data.profile.ProfileRecorder
import com.toptomcruise.missy.v2.data.testVault
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #527：在對話傳圖檔。走「＋」→選照片→手機真的轉頁與存檔→T1Presenter→假雲端→畫面。
 * 檔案滿一天、沒送到、排隊、重開、清掉後再問，各有清楚結果。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ChatFileJourneyTest : CompanyInfoUiHarness() {
    private val cloud get() = api.base.base
    private val originalSource = ProfileRecorder.sourceFactory

    @Before
    fun files() {
        // 別的測試留下的檔案不能算在這一例。
        File(context.filesDir, "chat-files").deleteRecursively()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
    }

    @After
    fun restore() {
        ProfileRecorder.sourceFactory = originalSource
    }

    // ---------------------------------------------------------------- 問、接著問、記成公司資料

    @Test
    fun 選照片打字問_圖和核對碼一起送_出重點卡_按記成公司資料再讀一次() {
        cloud.chatModel = { request ->
            when (request.fileUse) {
                ChatFileUse.CHAT_FILE_USE_SAVE -> saved(draft("價格", "SL-240 單價 1,450 元。"))
                else -> answer("幫你整理好重點了。", "SL-240 單價 1,450 元。", "交期 14 天。")
            }
        }
        open()
        attach()
        assertTrue(count("翻拍報價單.jpg") > 0)
        assertTrue(count("想問什麼？也可直接送出") > 0)

        say("SL-240 多少錢？")
        settle { compose.onAllNodes(hasTag("chat-file-save:")).fetchSemanticsNodes().isNotEmpty() }

        val asked = cloud.chatCalls.single()
        assertEquals(1, asked.file.pagesCount)
        assertTrue(asked.file.getPages(0).checkCode.matches(Regex("\\d{6}")))
        assertEquals(0xFF.toByte(), asked.file.getPages(0).jpeg.byteAt(0))
        assertEquals(ChatFileUse.CHAT_FILE_USE_UNSPECIFIED, asked.fileUse)
        assertTrue(count("SL-240 多少錢？") > 0)
        assertTrue(count("目前是只看這次") > 0)
        assertEquals(1, count(FILE_ANSWER_NOTE))
        // 輸入列放掉了檔案。
        assertFalse(exists("chat-attached"))

        compose.onNode(hasTag("chat-file-save:")).performScrollTo().performClick()
        settle { count("已記成公司資料") > 0 }

        val again = cloud.chatCalls.last()
        assertEquals(ChatFileUse.CHAT_FILE_USE_SAVE, again.fileUse)
        assertEquals(asked.file.getPages(0).checkCode, again.file.getPages(0).checkCode)
        // 讀檔回覆只標「讀過檔」跟著送：讀出的內容不進下一句的歷史，要看就重讀。
        val fromFile = again.messagesList.filter { it.fromFile }
        assertTrue(fromFile.isNotEmpty() && fromFile.all { it.role == ChatRole.CHAT_ROLE_MISSY })
        assertFalse(again.messagesList.any { "1,450" in it.text && it.role == ChatRole.CHAT_ROLE_MISSY })
        assertEquals(1, activeCount())
        assertTrue(count("記好了，之後問產品或寫信都會用到。") > 0)
        assertEquals(1, count(FILE_ANSWER_NOTE))
        assertEquals("只說一次", 0, count(FILE_SAVE_NOTE))
        assertTrue("從檔案記的不拿去記詞（票 #578）", cloud.judgeCalls.isEmpty())
    }

    @Test
    fun 按快捷句記成公司資料_卡片列出內容_看不清楚的標出來_只說一次清掉() {
        cloud.chatModel = {
            saved(
                draft("價格", "SL-240 單價 1,450 元。"),
                draft("交期", "常備款 21 天出貨。").toBuilder().setNeedsReview(true)
                    .addReviewChoices(
                        CompanyInfoChoice.newBuilder().setLabel("交期").addOptions("21 天").addOptions("24 天")
                            .addContents("常備款 21 天出貨。").addContents("常備款 24 天出貨。"),
                    ).build(),
            )
        }
        open()
        attach()
        compose.onNodeWithTag("chat-quick-save").performClick()
        settle { count("已記成公司資料") > 0 }

        assertEquals(ChatFileUse.CHAT_FILE_USE_SAVE, cloud.chatCalls.single().fileUse)
        assertTrue(count("記成公司資料") > 0)
        assertTrue(count("點任一列可修改") > 0)
        assertTrue(count("看不太清楚") > 0)
        assertEquals(1, count(FILE_SAVE_NOTE))
        val review = api.store.single { it.item.state == CompanyInfoState.COMPANY_INFO_STATE_REVIEW }.item
        assertEquals(2, review.getReviewChoices(0).contentsCount)
        // 選另一個：整段換成雲端給的完整內容。
        assertEquals(
            "常備款 24 天出貨。",
            applyCompanyInfoPicks(review.content, review.reviewChoicesList, mapOf(0 to "24 天")),
        )
    }

    @Test
    fun 沒打字直接送_先問怎麼用不上傳_按只看這次才送() {
        cloud.chatModel = { answer("幫你整理好重點了。", "交期 14 天。") }
        open()
        attach()
        compose.onNodeWithTag("chat-send").performClick()
        settle { count("收到這份了。要記成公司資料，還是只看這次？") > 0 }
        assertEquals(0, cloud.chatCalls.size)

        compose.onNode(hasTag("chat-file-once:")).performScrollTo().performClick()
        settle { count("交期 14 天。") > 0 }
        assertEquals(ChatFileUse.CHAT_FILE_USE_ANSWER, cloud.chatCalls.single().fileUse)
        assertFalse(compose.onAllNodes(hasTag("chat-file-once:")).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun 第二題不用重傳_雲端要看才再送一次() {
        cloud.chatModel = { request ->
            when {
                request.hasFile() -> answer("幫你整理好重點了。", if (request.messagesList.last().text.contains("保固")) "保固 3 年。" else "交期 14 天。")
                request.hasFile -> needed()
                else -> ChatTurnResponse.newBuilder().setReply("沒有檔案可以看。").build()
            }
        }
        open()
        attach()
        say("交期多久？")
        settle { count("交期 14 天。") > 0 }

        say("保固呢？")
        settle { count("保固 3 年。") > 0 }
        assertEquals(3, cloud.chatCalls.size)
        assertTrue(cloud.chatCalls[1].getHasFile() && !cloud.chatCalls[1].hasFile())
        assertTrue(cloud.chatCalls[2].hasFile())
        assertEquals(cloud.chatCalls[1].requestId, cloud.chatCalls[2].requestId)
    }

    @Test
    fun 要回頭讀檔那一輪_同一句說的先不歸照樣記著() {
        cloud.chatModel = { request ->
            when {
                request.hasFile() -> answer("幫你整理好重點了。", "交期 14 天。")
                request.messagesList.last().text.contains("先不歸") -> needed().toBuilder().setSkippedDraftId("drf_skipped").build()
                else -> ChatTurnResponse.newBuilder().setReply("不客氣。").build()
            }
        }
        open()
        attach()
        say("交期多久？")
        settle { count("交期 14 天。") > 0 }

        say("那場先不歸，保固呢？")
        settle { cloud.chatCalls.size == 3 }
        settle { !exists("chat-reading") }
        say("謝謝")
        settle { count("不客氣。") > 0 }

        assertEquals(listOf("drf_skipped"), cloud.chatCalls.last().draftAsksList.filter { it.skipped }.map { it.draftId })
    }

    @Test
    fun 從檔案記的按復原_寫已取消儲存_再存一次救回來() {
        cloud.chatModel = { saved(draft("價格", "SL-240 單價 1,450 元。")) }
        open()
        attach()
        compose.onNodeWithTag("chat-quick-save").performClick()
        settle { count("已記成公司資料") > 0 }
        assertEquals(1, activeCount())

        compose.onNode(hasTag("chat-undo:")).performScrollTo().performClick()
        settle { count("已取消儲存") > 0 }
        assertEquals(0, activeCount())

        compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()
        settle { count("已記成公司資料") > 0 }
        assertEquals(1, activeCount())
        // 再存一次不必重讀檔案。
        assertEquals(1, cloud.chatCalls.size)
        // 從檔案記的是 Missy 代寫：不拿去記聽錯的字（票 #578）。
        assertTrue(cloud.judgeCalls.isEmpty())
    }

    // ---------------------------------------------------------------- 讀的時候、失敗、清掉

    @Test
    fun 讀的時候可以先聊別的事_讀完答案照樣回來() {
        val gate = CompletableDeferred<Unit>()
        cloud.fileGate = gate
        cloud.chatModel = { request ->
            if (request.hasFile()) answer("幫你整理好重點了。", "交期 14 天。") else ChatTurnResponse.newBuilder().setReply("下午有兩場。").build()
        }
        open()
        attach()
        compose.onNodeWithTag("chat-quick-answer").performClick()
        settle { exists("chat-reading") }
        assertTrue(count("讀完馬上回你，現在可以先聊別的事。") > 0)

        say("下午有幾場會？")
        settle { count("下午有兩場。") > 0 }
        assertTrue(exists("chat-reading"))

        compose.runOnUiThread { gate.complete(Unit) }
        settle { count("交期 14 天。") > 0 }
        assertFalse(exists("chat-reading"))
    }

    @Test
    fun 檔案沒送到照實說_不當成文件沒寫_再送一次用同一個編號() {
        cloud.chatModel = { answer("幫你整理好重點了。", "交期 14 天。") }
        cloud.chatFailure = ApiException.network(IOException("斷了"))
        open()
        attach()
        say("交期多久？")
        settle { count("沒送到") > 0 }
        assertTrue(count("這份檔案沒送到，我沒有看到內容，所以不能判斷裡面有沒有寫。要再送一次嗎？") > 0)

        compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()
        settle { count("交期 14 天。") > 0 }
        assertEquals(cloud.chatCalls[0].requestId, cloud.chatCalls[1].requestId)
        assertTrue(cloud.chatCalls[1].hasFile())
        assertEquals(0, count("沒送到"))
    }

    @Test
    fun 讀到一半被關掉_重開看得到沒送到_可以再送() {
        cloud.fileGate = CompletableDeferred()
        cloud.chatModel = { answer("幫你整理好重點了。", "交期 14 天。") }
        open()
        attach()
        say("交期多久？")
        settle { exists("chat-reading") }

        cloud.fileGate = null
        reopen()
        connect()
        openChat()
        settle { count("沒送到") > 0 }
        compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()
        settle { count("交期 14 天。") > 0 }
    }

    @Test
    fun 一天後檔案和讀出的內容都清掉_他打的字還在_再問照實說清掉了() {
        cloud.chatModel = { request ->
            when {
                request.hasFile() -> answer("幫你整理好重點了。", "交期 14 天。")
                request.hasFile -> needed()
                else -> ChatTurnResponse.getDefaultInstance()
            }
        }
        open()
        attach()
        say("交期多久？")
        settle { count("交期 14 天。") > 0 }
        // 不等隔天的例行清理：放進來就排好一天後清這一份。
        val fileId = storedFiles().map { checkNotNull(it.parentFile).name }.distinct().single()
        val scheduled = WorkManager.getInstance(context).getWorkInfosForUniqueWork("chat-file-$fileId").get().single()
        assertEquals(WorkInfo.State.ENQUEUED, scheduled.state)

        clock.now += ChatFiles.KEEP_MS
        compose.runOnUiThread { presenter.value.closeMissy() }
        openChat()
        assertEquals(0, count("交期 14 天。"))
        assertTrue(count("交期多久？") > 0)
        assertTrue(count("檔案已清掉") > 0)
        assertEquals(emptyList<File>(), storedFiles())

        say("那保固呢？")
        settle { count("那份檔案一天後已經清掉了，要看請再傳一次。") > 0 }
        assertTrue(cloud.chatCalls.none { it.messagesList.last().text == "那保固呢？" && it.hasFile() })
    }

    @Test
    fun 排隊中可以取消_檔案刪掉_不再讀() {
        cloud.fileStates = listOf(ChatFileState.CHAT_FILE_STATE_QUEUED)
        cloud.fileGate = CompletableDeferred()
        open()
        attach()
        say("交期多久？")
        settle { exists("chat-queued") }
        assertTrue(count("現在排在前面的人比較多") > 0)

        compose.onNodeWithTag("chat-queue-cancel").performScrollTo().performClick()
        settle { count("已移掉這份檔案") > 0 }
        assertFalse(exists("chat-queued"))
        assertEquals(0, count("交期多久？"))
        assertEquals(emptyList<File>(), storedFiles())
        assertEquals(0, cloud.chatCalls.size)
    }

    @Test
    fun 額度用完_檔案和字放回輸入列() {
        cloud.chatFailure = ApiException("quota_exceeded", 429, "今天的用量到上限了")
        open()
        attach()
        say("交期多久？")
        settle { count("今天的用量到上限了") > 0 }
        assertTrue(exists("chat-attached"))
        assertTrue(count("交期多久？") > 0)
        assertEquals(0, count("沒送到"))
    }

    @Test
    fun 供應商這陣子讀不了_說實話_晚點按再試一次() {
        val later = "現在讀不了檔案，過一陣子再試。檔案一天後會清掉，超過一天要重傳。"
        cloud.chatFailure = ApiException("reader_unavailable", 503, later)
        cloud.chatModel = { answer("交期 14 天。") }
        open()
        attach()
        say("交期多久？")
        settle { count(later) > 0 }
        assertEquals(0, count("沒送到"))
        assertEquals(0, count("現在排在前面的人比較多，這份正在排隊，輪到就開始讀。你一樣可以先聊別的事。"))
        assertEquals(1, storedFiles().count { it.name == "page.jpg" })

        assertTrue(count("再試一次") > 0)
        compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()

        settle { count("交期 14 天。") > 0 }
        assertEquals(0, count(later))
        assertTrue(cloud.chatCalls.last().hasFile())
    }

    @Test
    fun 追問失敗放回輸入列再拿掉_前一題和檔案還在() {
        cloud.chatModel = { if (it.hasFile()) answer("交期 14 天。") else needed() }
        open()
        attach()
        say("交期多久？")
        settle { count("交期 14 天。") > 0 }
        val gate = CompletableDeferred<Unit>()
        cloud.fileGate = gate
        say("保固呢？")
        settle { exists("chat-reading") }
        cloud.chatFailure = ApiException("quota_exceeded", 429, "今天的用量到上限了")
        gate.complete(Unit)
        settle { exists("chat-attached") }

        compose.onNodeWithTag("chat-attached-remove").performClick()
        settle { !exists("chat-attached") }

        assertTrue(count("交期 14 天。") > 0)
        assertEquals(1, storedFiles().count { it.name == "page.jpg" })
    }

    @Test
    fun 讀的時候正在打下一句_額度用完也不蓋掉他打的字() {
        val gate = CompletableDeferred<Unit>()
        cloud.fileGate = gate
        cloud.chatFailure = ApiException("quota_exceeded", 429, "今天的用量到上限了")
        open()
        attach()
        say("交期多久？")
        settle { exists("chat-reading") }
        compose.onNodeWithTag("chat-input").performTextInput("下午幾點開會")

        compose.runOnUiThread { gate.complete(Unit) }
        settle { count("今天的用量到上限了") > 0 }
        assertEquals(1, count("下午幾點開會"))
        // 那一句沒消失：留在對話裡標沒送到，檔案還在。
        assertTrue(count("交期多久？") > 0)
        assertTrue(count("沒送到") > 0)
        assertEquals(2, storedFiles().size)
    }

    @Test
    fun 離線時檔案留在輸入列_不能送_移掉就刪檔() {
        open()
        attach()
        compose.runOnUiThread { network.set(false) }
        settle { count("沒有網路，連上後再送") > 0 }
        compose.onNodeWithTag("chat-send").assertIsNotEnabled()

        compose.onNodeWithTag("chat-attached-remove").performClick()
        settle { !exists("chat-attached") }
        assertEquals(emptyList<File>(), storedFiles())
    }

    // ---------------------------------------------------------------- 收不下的檔案

    @Test
    fun 超過50MB和壞掉各有說法_不上傳不存檔() {
        open()
        compose.runOnUiThread {
            presenter.value.chatFilePlatform.take("大圖.png", 58L * 1024 * 1024, { ByteArrayInputStream(ByteArray(1)) })
        }
        settle { count("這份檔案有 58 MB，超過 50 MB 上限。請壓小一點或分開傳。") > 0 }
        compose.runOnUiThread { presenter.value.chatFilePlatform.take("壞.jpg", 3, { ByteArrayInputStream(byteArrayOf(1, 2, 3)) }) }
        settle { count("這份檔案壞掉了，打不開。換一份正常的，或直接拍給我看。") > 0 }
        assertTrue(count("超過 50 MB") > 0)
        assertTrue(count("改用拍照") > 0)
        assertEquals(0, cloud.chatCalls.size)
        assertEquals(emptyList<File>(), storedFiles())

        compose.onAllNodes(hasTag("chat-file-another:"))[0].performScrollTo().performClick()
        settle { exists("chat-picker") }
    }

    // ---------------------------------------------------------------- 看不清楚

    @Test
    fun 看不清楚的值要他確認_確認前不當確定_確認後重讀時帶著() {
        cloud.chatModel = { request ->
            if (request.hasFile()) {
                ChatTurnResponse.newBuilder()
                    .setReply("這張翻拍有點糊，標起來的人名、公司名和數字請確認一下，我先不當成確定。")
                    .setFile(
                        read().addUnclear(ChatFileUnclear.newBuilder().setLabel("公司名").setValue("晴禾餐飲").setHint("原圖有點糊"))
                            .addUnclear(ChatFileUnclear.newBuilder().setLabel("金額").setValue("128,000").setHint("末位像 0 也像 8")),
                    )
                    .build()
            } else if (request.messagesList.last().text.contains("金額")) {
                needed()
            } else {
                ChatTurnResponse.newBuilder().setReply("好。").build()
            }
        }
        open()
        attach()
        say("這是哪家、多少錢？")
        settle { count("2 欄需要確認") > 0 }
        assertEquals(2, count("看不太清楚"))

        compose.onNodeWithTag("chat-unclear-row:1").performScrollTo().performClick()
        settle { exists("chat-unclear-sheet") }
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("chat-unclear-input"))).performTextReplacement("128,800")
        compose.onNodeWithTag("chat-unclear-confirm").performClick()
        settle { count("1 欄需要確認") > 0 }
        compose.onNodeWithTag("chat-unclear-row:0").performScrollTo().performClick()
        settle { exists("chat-unclear-sheet") }
        compose.onNodeWithTag("chat-unclear-confirm").performClick()
        settle { count("已全部確認") > 0 }
        assertTrue(count("都確認好了，我照你核對的數字記下。") > 0)
        assertTrue(count("128,800") > 0)

        say("金額再說一次")
        settle { cloud.chatCalls.size == 3 }
        // 核對過的值只跟著檔案給讀檔的那一步；對話歷史裡沒有。
        assertEquals(setOf("金額：128,800", "公司名：晴禾餐飲"), cloud.chatCalls.last().file.checkedList.toSet())
        assertFalse(cloud.chatCalls.any { call -> call.messagesList.any { "128,800" in it.text || "晴禾" in it.text } })
    }

    // ---------------------------------------------------------------- 用說的

    @Test
    fun 夾著檔案用說的_轉成字跟檔案一起送_一字不差() {
        ProfileRecorder.sourceFactory = { OneSecondTone() }
        cloud.voiceText = "幫我記成公司資料"
        cloud.chatModel = { saved(draft("價格", "SL-240 單價 1,450 元。")) }
        open()
        attach()
        compose.onNodeWithTag("chat-mic").performClick()
        settle { exists("chat-recording") }
        assertTrue(count("這段錄音只會轉成文字，跟檔案一起送出。") > 0)

        compose.onNodeWithTag("chat-voice-stop").performClick()
        settle { count("已記成公司資料") > 0 }
        assertEquals(1, cloud.voiceCalls.size)
        assertEquals("幫我記成公司資料", cloud.chatCalls.single().messagesList.last().text)
        assertTrue(cloud.chatCalls.single().hasFile())
        assertTrue(count("幫我記成公司資料") > 0)
        assertEquals(emptyList<File>(), File(context.cacheDir, "chat-voice").listFiles().orEmpty().toList())
    }

    @Test
    fun 聽不了就照實說_檔案還在() {
        ProfileRecorder.sourceFactory = { OneSecondTone() }
        cloud.voiceFailure = ApiException("upstream_unavailable", 502, "現在聽不了，稍後再說一次，或直接打字。")
        open()
        attach()
        compose.onNodeWithTag("chat-mic").performClick()
        settle { exists("chat-recording") }
        compose.onNodeWithTag("chat-voice-stop").performClick()
        settle { count("現在聽不了") > 0 }
        assertTrue(exists("chat-attached"))
        assertEquals(0, cloud.chatCalls.size)
    }

    // ---------------------------------------------------------------- 換帳號、到期、重讀、用說的

    @Test
    fun 選照片回來時已經換帳號_照片不附到另一個帳號() {
        open()
        val other = buildRepository(testVault(clock), "ws_second")
        val image = File(context.cacheDir, "chosen.png").apply { writeBytes(png()) }
        lateinit var activity: ComponentActivity
        compose.runOnUiThread {
            val host = launcherHost()
            activity = host.get()
            presenter.value.chatFiles.pickPhoto()
            val request = checkNotNull(shadowOf(activity).nextStartedActivityForResult)
            presenter.value.bind(other)
            shadowOf(activity).receiveResult(request.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(image)))
        }
        runCatching { settle { other.chat.files.attached() != null || repository.chat.files.attached() != null } }
        assertEquals(null, other.chat.files.attached())
        assertEquals(null, repository.chat.files.attached())
    }

    @Test
    fun 相機回來時已經換帳號_照片刪掉_不附到另一個帳號() {
        open()
        val other = buildRepository(testVault(clock), "ws_second")
        lateinit var photo: File
        compose.runOnUiThread {
            shadowOf(context).grantPermissions(Manifest.permission.CAMERA)
            val activity = launcherHost().get()
            presenter.value.chatFiles.takePhoto()
            val request = checkNotNull(shadowOf(activity).nextStartedActivityForResult)
            photo = checkNotNull(presenter.value.chatFilePlatform.pendingPhoto)
            photo.writeBytes(png())
            presenter.value.bind(other)
            shadowOf(activity).receiveResult(request.intent, Activity.RESULT_OK, Intent())
        }
        settle { !photo.exists() }
        assertEquals(null, other.chat.files.attached())
    }

    @Test
    fun 選照片中途畫面重建_回來照樣附上() {
        open()
        val image = File(context.cacheDir, "chosen.png").apply { writeBytes(png()) }
        compose.runOnUiThread {
            val first = launcherHost()
            presenter.value.chatFiles.pickPhoto()
            val request = checkNotNull(shadowOf(first.get()).nextStartedActivityForResult)
            val state = Bundle()
            first.saveInstanceState(state).pause().stop().destroy()
            val second = Robolectric.buildActivity(T1TestHostActivity::class.java)
            val activity = second.get()
            ChatFileLaunchers(activity) { presenter.value.chatFilePlatform }.connect()
            second.create(state).start().resume()
            shadowOf(activity).receiveResult(request.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(image)))
        }
        settle { repository.chat.files.attached() != null }
    }

    @Test
    fun 第二題重讀中不誤報沒送到() {
        cloud.chatModel = { if (it.hasFile()) answer("交期 14 天。") else needed() }
        open()
        attach()
        say("交期多久？")
        settle { count("交期 14 天。") > 0 }
        cloud.fileGate = CompletableDeferred()
        say("保固呢？")
        settle { cloud.chatCalls.size == 2 && (exists("chat-reading") || count("沒送成功") > 0) }
        assertEquals(0, count("沒送成功"))
        assertTrue(exists("chat-reading"))
    }

    @Test
    fun 第二題排隊中可以取消_前一題和檔案還在() {
        cloud.chatModel = { if (it.hasFile()) answer("交期 14 天。") else needed() }
        open()
        attach()
        say("交期多久？")
        settle { count("交期 14 天。") > 0 }
        cloud.fileGate = CompletableDeferred()
        cloud.fileStates = listOf(ChatFileState.CHAT_FILE_STATE_QUEUED)
        say("保固呢？")
        settle { cloud.chatCalls.size == 2 && count("沒送成功") > 0 || exists("chat-queued") }
        compose.onNodeWithTag("chat-queue-cancel").performScrollTo().performClick()
        settle { !exists("chat-queued") }
        assertEquals(0, count("保固呢？"))
        assertTrue(count("交期 14 天。") > 0)
        assertEquals(1, storedFiles().count { it.name == "page.jpg" })
    }

    @Test
    fun 用說的不清掉打到一半的字() {
        ProfileRecorder.sourceFactory = { OneSecondTone() }
        cloud.voiceText = "報價多少？"
        cloud.chatModel = { answer("單價一百元。") }
        open()
        attach()
        compose.onNodeWithTag("chat-input").performTextInput("保固有幾年")
        compose.onNodeWithTag("chat-mic").performClick()
        settle { exists("chat-recording") }
        compose.onNodeWithTag("chat-voice-stop").performClick()
        settle { count("單價一百元。") > 0 }
        assertTrue(count("保固有幾年") > 0)
    }

    @Test
    fun 傳了一陣子才讀_讀出的內容跟著檔案一起到期() {
        cloud.chatModel = { if (it.hasFile()) answer("單價 516 元。") else needed() }
        open()
        attach()
        clock.now += 60_000
        say("多少錢？")
        settle { count("單價 516 元。") > 0 }
        clock.now += ChatFiles.KEEP_MS - 60_000
        compose.runOnUiThread { presenter.value.closeMissy() }
        openChat()
        assertTrue(count("檔案已清掉") > 0)
        assertEquals(0, count("單價 516 元。"))
    }

    @Test
    fun 對話一直開著過了一天_不顯示也不再送出讀到的內容() {
        cloud.chatModel = { if (it.hasFile()) answer("讀到了", "單價 516 元。") else needed() }
        open()
        attach()
        say("多少錢？")
        settle { count("單價 516 元。") > 0 }
        clock.now += ChatFiles.KEEP_MS + 1000
        say("那保固呢？")
        settle { count("那份檔案一天後已經清掉了，要看請再傳一次。") > 0 }
        assertFalse(cloud.chatCalls.last().messagesList.any { "516" in it.text })
        assertEquals(0, count("單價 516 元。"))
    }

    @Test
    fun 同一句還叫它做別的事_讀到的內容一樣一天後清掉() {
        cloud.chatModel = { request ->
            if (request.hasFile()) {
                saved(draft("公司", "我司賣茶")).toBuilder().setFile(read().setReply("單價 516 元。")).setDoneReply("已記好。").build()
            } else {
                ChatTurnResponse.newBuilder().setReply("好。").build()
            }
        }
        open()
        attach()
        say("記下我司賣茶，照片上多少錢？")
        settle { count("單價 516 元。") > 0 && count("已記好。") > 0 }
        clock.now += ChatFiles.KEEP_MS + 1000
        compose.runOnUiThread { presenter.value.closeMissy() }
        openChat()
        assertEquals(0, count("單價 516 元。"))
        say("謝謝")
        settle { count("好。") > 0 }
        assertFalse(cloud.chatCalls.last().messagesList.any { "516" in it.text })
    }

    @Test
    fun 記公司資料的回覆遺失_重開再送只存一筆也只讀一次() {
        api.loseNextBatchReply = true
        cloud.chatModel = { saved(draft("價格", "茶葉每盒 516 元。")) }
        open()
        attach()
        compose.onNodeWithTag("chat-quick-save").performClick()
        settle { count("沒記成公司資料") > 0 }
        assertEquals(1, activeCount())
        reopen()
        connect()
        openChat()
        compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()
        settle { count("已記成公司資料") > 0 }
        assertEquals(1, activeCount())
        assertEquals(1, cloud.chatCalls.size)
        assertTrue(cloud.judgeCalls.isEmpty())
    }

    // ---------------------------------------------------------------- 助手

    /** 真的系統畫面接線；選照片與相機的結果由測試送回。 */
    private fun launcherHost(): ActivityController<T1TestHostActivity> {
        val host = Robolectric.buildActivity(T1TestHostActivity::class.java)
        ChatFileLaunchers(host.get()) { presenter.value.chatFilePlatform }.connect()
        return host.create().start().resume()
    }

    private fun open() {
        show()
        connect()
        openChat()
    }

    /** 接上「選照片」與麥克風（真機是系統畫面）。 */
    private fun connect() {
        val files = presenter.value.chatFilePlatform
        val png = png()
        files.photos = { files.take("翻拍報價單.jpg", png.size.toLong(), { ByteArrayInputStream(png) }) }
        files.microphone = { files.recordVoice() }
    }

    private fun attach() {
        compose.onNodeWithTag("chat-attach").performClick()
        settle { exists("chat-pick-photo") }
        compose.onNodeWithTag("chat-pick-photo").performClick()
        settle { exists("chat-attached") }
    }

    private fun storedFiles(): List<File> =
        File(context.filesDir, "chat-files").walk().filter { it.isFile && it.name != "attached" }.toList()

    private fun png(): ByteArray {
        val bitmap = Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun read(use: ChatFileUse = ChatFileUse.CHAT_FILE_USE_ANSWER) =
        ChatFileReply.newBuilder().setOutcome(ChatFileOutcome.CHAT_FILE_OUTCOME_READ).setUse(use)

    private fun answer(reply: String, vararg points: String): ChatTurnResponse = ChatTurnResponse.newBuilder()
        .setReply(reply)
        .setFile(read().addAllPoints(points.map { ChatFilePoint.newBuilder().setText(it).build() }))
        .build()

    private fun needed(): ChatTurnResponse = ChatTurnResponse.newBuilder()
        .setFile(ChatFileReply.newBuilder().setOutcome(ChatFileOutcome.CHAT_FILE_OUTCOME_NEEDED).setUse(ChatFileUse.CHAT_FILE_USE_ANSWER))
        .build()

    private fun saved(vararg drafts: CompanyInfoDraft): ChatTurnResponse = ChatTurnResponse.newBuilder()
        .setDoneReply("記好了，之後問產品或寫信都會用到。")
        .addActions(
            ChatAction.newBuilder().setAction("companyInfo.save").setCompanyInfoSave(
                ChatCompanyInfoSave.newBuilder().addAllItems(
                    drafts.map {
                        it.toBuilder().setSource(
                            CompanyInfoSource.newBuilder().setKind(CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_FILE)
                                .setLabel("翻拍報價單.jpg").setDate("2026-12-30").setExcerpt(it.content),
                        ).build()
                    },
                ),
            ),
        )
        .setFile(read(ChatFileUse.CHAT_FILE_USE_SAVE))
        .build()

    private class OneSecondTone : PcmSource {
        private var left = 16_000

        override fun read(buffer: ShortArray): Int {
            val count = minOf(left, buffer.size)
            repeat(count) { buffer[it] = if (it % 40 < 20) 6_000 else -6_000 }
            left -= count
            return count
        }

        override fun release() = Unit
    }
}
