package com.toptomcruise.missy.v2.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.account.TestWorkApp
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.OTHER_WORKSPACE
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.WORKSPACE
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.handoff
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.open
import com.toptomcruise.missy.v2.data.handoff.HandoffSource
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.draft
import com.toptomcruise.missy.v2.summary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #182 真的路：本機交接 → Vault call_label → repository 投影 → T1Presenter → T1AccountHost 畫面；
 * 重開同一帳號標籤還在，換帳號看不到別人的標籤。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = TestWorkApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class CallLabelEndToEndTest : AccountSwitchTestBase() {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @After
    fun `tearDown`() {
        presenterScope.cancel()
    }

    @Test
    fun `來電從本機交接一路顯示到處理中草稿與逐字稿，換帳號消失`() {
        val app = launchApp()
        app.signIn(WORKSPACE)
        val account = app.currentAccount()
        val stored = account.repository.acceptCallHandoff(handoff(source = HandoffSource.PHONE_INCOMING), open(com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.wavBytes(com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.LONG_CALL_BYTES))) as com.toptomcruise.missy.v2.data.handoff.CallHandoffResult.Stored
        val presenter = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(app.accounts, presenter) } }

        compose.waitUntilAtLeastOneExists(hasText("這通通話"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("來電"), 10_000)
        // 票 #339（示意稿 A5）：背景工作還沒開始的助手通話先寫正在判斷。
        compose.waitUntilAtLeastOneExists(hasText("正在判斷"), 10_000)
        awaitIdle { presenter.ui.value.home.processings.any { it.callLabel?.title == "這通通話" } }

        // 草稿同步落地後，首頁草稿卡顯示「通話草稿好了」、方向與「這通通話」。
        account.vault.saveDraft(draft {
            workspaceId = WORKSPACE
            draftId = "draft_call"
            recordingId = stored.recordingId
            revision = 1
            state = DraftState.DRAFT_STATE_READY
            summary = summary { conclusion = "想先試兩家門市。" }
        })
        compose.waitUntilAtLeastOneExists(hasText("通話草稿好了"), 10_000)
        assertEquals("這通通話", presenter.ui.value.home.drafts.single().callLabel?.title)
        assertEquals("來電", presenter.ui.value.home.drafts.single().callLabel?.directionLabel)

        // 草稿頁：頂欄「通話草稿」、頁首「這通通話」＋來電 chip，不再叫會議。
        presenter.openDraftById("draft_call", DraftTab.Summary)
        compose.waitUntilAtLeastOneExists(hasText("通話草稿"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("這通通話"), 10_000)
        compose.onAllNodes(hasText("會後草稿")).assertCountEquals(0)
        assertTrue(presenter.ui.value.draft?.remoteOnly == false)
        assertTrue(presenter.ui.value.draft?.callLabel != null)

        // 換帳號：乙看不到甲的標籤、場次、草稿與逐字稿。
        app.signIn(OTHER_WORKSPACE)
        awaitIdle {
            presenter.ui.value.home.loaded &&
                presenter.ui.value.home.drafts.isEmpty() &&
                presenter.ui.value.home.processings.isEmpty() &&
                presenter.ui.value.draft == null
        }
        compose.waitForIdle()
        compose.onAllNodes(hasText("這通通話")).assertCountEquals(0)
        compose.onAllNodes(hasText("通話草稿好了")).assertCountEquals(0)
        compose.onAllNodes(hasText("來電")).assertCountEquals(0)
        assertNull(presenter.ui.value.draft)
    }

    @Test
    fun `170 合成 payload 的已核實名字從收件一路顯示到草稿，撤權後補送不會改掉首次成功`() {
        val app = launchApp()
        app.signIn(WORKSPACE)
        val account = app.currentAccount()
        val payload = com.toptomcruise.missy.v2.data.handoff.VerifiedCallerNameTest.VERIFIED_PAYLOAD
        val step = com.toptomcruise.missy.v2.data.handoff.HandoffIntake.of(payload) as com.toptomcruise.missy.v2.data.handoff.HandoffIntake.Step.Accept
        val name = com.toptomcruise.missy.v2.data.handoff.VerifiedCallerName.read(payload, step.handoff)
        val stored = account.repository.acceptCallHandoff(
            step.handoff,
            com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.open(com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.wavBytes(com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.LONG_CALL_BYTES)),
            verifiedCallerName = name,
        ) as com.toptomcruise.missy.v2.data.handoff.CallHandoffResult.Stored
        account.vault.saveDraft(draft {
            workspaceId = WORKSPACE
            draftId = "draft_verified_e2e"
            recordingId = stored.recordingId
            revision = 1
            state = DraftState.DRAFT_STATE_READY
            summary = summary { conclusion = "想先試兩家門市。" }
        })
        val presenter = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(app.accounts, presenter) } }

        compose.waitUntilAtLeastOneExists(hasText("和林小雨的通話"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("來電"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("通話草稿好了"), 10_000)
        assertEquals("和林小雨的通話", presenter.ui.value.home.drafts.single().callLabel?.title)
        assertEquals("來電", presenter.ui.value.home.drafts.single().callLabel?.directionLabel)

        presenter.openDraftById("draft_verified_e2e", DraftTab.Summary)
        compose.waitUntilAtLeastOneExists(hasText("通話草稿"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("和林小雨的通話"), 10_000)
        compose.onAllNodes(hasText("這通通話")).assertCountEquals(0)
    }

    @Test
    fun `合成姓名夾完整電話從收件到 Vault Presenter Compose 都只顯示這通通話且補送不覆蓋`() {
        val app = launchApp()
        app.signIn(WORKSPACE)
        val account = app.currentAccount()
        val badName = "Office 02-2345-6789"
        val basePayload = com.toptomcruise.missy.v2.data.handoff.VerifiedCallerNameTest.VERIFIED_PAYLOAD
        val mixedPayload = basePayload
            .replace("\"林小雨\"", "\"$badName\"")
            .replace("\"callerName\":null", "\"callerName\":\"未核實鄰居\"")
            .replace("\"phoneNumber\":null", "\"phoneNumber\":\"+15550100000\"")
        val step = com.toptomcruise.missy.v2.data.handoff.HandoffIntake.of(mixedPayload) as com.toptomcruise.missy.v2.data.handoff.HandoffIntake.Step.Accept
        assertNull(
            "解析邊界就要拒用夾帶完整電話的 verifiedCallerName",
            com.toptomcruise.missy.v2.data.handoff.VerifiedCallerName.read(mixedPayload, step.handoff),
        )
        // 即使外部把 badName 當成 verifiedCallerName 直接傳進 repository，V2 也要獨立拒用且照收音檔。
        val stored = account.repository.acceptCallHandoff(
            step.handoff,
            com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.open(com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.wavBytes(com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.LONG_CALL_BYTES)),
            verifiedCallerName = badName,
        ) as com.toptomcruise.missy.v2.data.handoff.CallHandoffResult.Stored
        assertFalse(stored.duplicate)
        assertNull(account.vault.callLabel(stored.recordingId)?.counterpart_name)
        assertEquals("INCOMING", account.vault.callLabel(stored.recordingId)?.direction)
        assertTrue(account.vault.session(stored.recordingId) != null)

        // 同一份 handoff 補送帶合法名字：首次成功已收據，不能回填或覆蓋。
        val goodStep = com.toptomcruise.missy.v2.data.handoff.HandoffIntake.of(basePayload) as com.toptomcruise.missy.v2.data.handoff.HandoffIntake.Step.Accept
        val resend = account.repository.acceptCallHandoff(
            goodStep.handoff,
            com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.open(com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.wavBytes(com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.LONG_CALL_BYTES)),
            verifiedCallerName = com.toptomcruise.missy.v2.data.handoff.VerifiedCallerName.read(basePayload, goodStep.handoff),
        ) as com.toptomcruise.missy.v2.data.handoff.CallHandoffResult.Stored
        assertTrue(resend.duplicate)
        assertNull(account.vault.callLabel(stored.recordingId)?.counterpart_name)

        account.vault.saveDraft(draft {
            workspaceId = WORKSPACE
            draftId = "draft_mixed_e2e"
            recordingId = stored.recordingId
            revision = 1
            state = DraftState.DRAFT_STATE_READY
            summary = summary { conclusion = "想先試兩家門市。" }
        })
        val presenter = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(app.accounts, presenter) } }

        compose.waitUntilAtLeastOneExists(hasText("這通通話"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("來電"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("通話草稿好了"), 10_000)
        compose.onAllNodes(hasText(badName)).assertCountEquals(0)
        compose.onAllNodes(hasText("和${badName}的通話")).assertCountEquals(0)
        assertEquals("這通通話", presenter.ui.value.home.drafts.single().callLabel?.title)
        assertEquals("來電", presenter.ui.value.home.drafts.single().callLabel?.directionLabel)

        presenter.openDraftById("draft_mixed_e2e", DraftTab.Summary)
        compose.waitUntilAtLeastOneExists(hasText("通話草稿"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("這通通話"), 10_000)
        compose.onAllNodes(hasText(badName)).assertCountEquals(0)
        compose.onAllNodes(hasText("和${badName}的通話")).assertCountEquals(0)
        assertEquals("這通通話", presenter.ui.value.draft?.callLabel?.title)
        assertEquals("來電", presenter.ui.value.draft?.callLabel?.directionLabel)

        // 換帳號看不到甲的場次、草稿或壞姓名。
        app.signIn(OTHER_WORKSPACE)
        awaitIdle {
            presenter.ui.value.home.loaded &&
                presenter.ui.value.home.drafts.isEmpty() &&
                presenter.ui.value.home.processings.isEmpty() &&
                presenter.ui.value.draft == null
        }
        compose.waitForIdle()
        compose.onAllNodes(hasText("這通通話")).assertCountEquals(0)
        compose.onAllNodes(hasText(badName)).assertCountEquals(0)
        assertNull(app.currentAccount().vault.callLabel(stored.recordingId))
    }

    @Test
    fun `dash 與 wide 未處理合成 payload 直入收件後 Vault Presenter Compose 都只顯示這通通話`() {
        val app = launchApp()
        app.signIn(WORKSPACE)
        val account = app.currentAccount()
        val basePayload = com.toptomcruise.missy.v2.data.handoff.VerifiedCallerNameTest.VERIFIED_PAYLOAD
        val badNames = listOf(
            "Desk 02\u20112345\u20116789" to "h-182dash000000000000000000001",
            "Wide ０２－２３４５－６７８９" to "h-182wide000000000000000000001",
        )
        val storedIds = mutableListOf<String>()
        badNames.forEachIndexed { index, (badName, handoffId) ->
            val payload = basePayload
                .replace(com.toptomcruise.missy.v2.data.handoff.VerifiedCallerNameTest.BASE_ID, handoffId)
                .replace("\"林小雨\"", "\"$badName\"")
            val step = com.toptomcruise.missy.v2.data.handoff.HandoffIntake.of(payload) as com.toptomcruise.missy.v2.data.handoff.HandoffIntake.Step.Accept
            assertNull(
                "未經新版助手處理的合成 payload 仍要在收件邊界拒用：$badName",
                com.toptomcruise.missy.v2.data.handoff.VerifiedCallerName.read(payload, step.handoff),
            )
            val stored = account.repository.acceptCallHandoff(
                step.handoff,
                com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.open(com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.wavBytes(com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.LONG_CALL_BYTES)),
                verifiedCallerName = badName,
            ) as com.toptomcruise.missy.v2.data.handoff.CallHandoffResult.Stored
            assertFalse(stored.duplicate)
            storedIds += stored.recordingId
            val label = account.vault.callLabel(stored.recordingId)
            assertEquals("INCOMING", label?.direction)
            assertNull("Vault 不得保存含電話姓名：$badName", label?.counterpart_name)
            assertTrue(account.vault.session(stored.recordingId) != null)
            val segment = account.vault.segments(stored.recordingId).single()
            assertTrue("音檔要真的收下", java.io.File(segment.file_path).length() > 44)
            account.vault.saveDraft(draft {
                workspaceId = WORKSPACE
                draftId = "draft_vec_$index"
                recordingId = stored.recordingId
                revision = 1
                state = DraftState.DRAFT_STATE_READY
                summary = summary { conclusion = "合成測試 $index" }
            })
        }
        // 再以無名版重送第一份：首次成功已收據，不新增場次也不更新姓名。
        val revoked = basePayload
            .replace(com.toptomcruise.missy.v2.data.handoff.VerifiedCallerNameTest.BASE_ID, badNames[0].second)
            .replace("\"verifiedCallerName\":\"林小雨\",", "")
        val revokedStep = com.toptomcruise.missy.v2.data.handoff.HandoffIntake.of(revoked) as com.toptomcruise.missy.v2.data.handoff.HandoffIntake.Step.Accept
        val resend = account.repository.acceptCallHandoff(
            revokedStep.handoff,
            com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.open(com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.wavBytes(com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.LONG_CALL_BYTES)),
            verifiedCallerName = null,
        ) as com.toptomcruise.missy.v2.data.handoff.CallHandoffResult.Stored
        assertTrue(resend.duplicate)
        assertEquals(storedIds[0], resend.recordingId)
        assertNull(account.vault.callLabel(storedIds[0])?.counterpart_name)
        assertEquals(2, account.vault.allSessions().size)

        val presenter = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(app.accounts, presenter) } }
        compose.waitUntilAtLeastOneExists(hasText("這通通話"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("來電"), 10_000)
        comboAssertNoBadNames(badNames.map { it.first })
        assertEquals(2, presenter.ui.value.home.drafts.size)
        presenter.ui.value.home.drafts.forEach { card ->
            assertEquals("這通通話", card.callLabel?.title)
            assertEquals("來電", card.callLabel?.directionLabel)
        }

        presenter.openDraftById("draft_vec_0", DraftTab.Summary)
        compose.waitUntilAtLeastOneExists(hasText("通話草稿"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("這通通話"), 10_000)
        comboAssertNoBadNames(badNames.map { it.first })
        assertEquals("這通通話", presenter.ui.value.draft?.callLabel?.title)
        assertEquals("來電", presenter.ui.value.draft?.callLabel?.directionLabel)
    }

    @Test
    fun `舊庫既有的含號標籤列不遷移不刪舊資料，投影與 Compose 只顯示這通通話`() {
        val app = launchApp()
        app.signIn(WORKSPACE)
        val account = app.currentAccount()
        val legacyRecordingId = "rec_legacy_bad_label"
        val legacyBad = "Desk 02\u20112345\u20116789"
        val started = 1_766_000_000_000L
        account.vault.saveSession(
            com.toptomcruise.missy.v2.data.db.Recording_session(
                recording_id = legacyRecordingId,
                workspace_id = WORKSPACE,
                device_id = "device_test",
                meeting_id = "",
                brand_id = "",
                started_at = started,
                ended_at = started + 42_000,
                duration_ms = 42_000,
                segment_count = 1,
                consent_version = 3L,
                audio_expires_at = started + 7L * 86_400_000,
                transcript_expires_at = started + 30L * 86_400_000,
                interrupted_at = null,
            ),
        )
        account.vault.insertCallLabelIfAbsent(legacyRecordingId, "INCOMING", legacyBad)
        account.vault.saveDraft(draft {
            workspaceId = WORKSPACE
            draftId = "draft_legacy_bad"
            recordingId = legacyRecordingId
            revision = 1
            state = DraftState.DRAFT_STATE_READY
            summary = summary { conclusion = "舊場次" }
        })
        val presenter = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(app.accounts, presenter) } }

        compose.waitUntilAtLeastOneExists(hasText("這通通話"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("來電"), 10_000)
        comboAssertNoBadNames(listOf(legacyBad))
        assertEquals("這通通話", presenter.ui.value.home.drafts.single().callLabel?.title)
        assertEquals("來電", presenter.ui.value.home.drafts.single().callLabel?.directionLabel)
        assertEquals("舊資料不遷移、不刪除", legacyBad, account.vault.callLabel(legacyRecordingId)?.counterpart_name)

        presenter.openDraftById("draft_legacy_bad", DraftTab.Summary)
        compose.waitUntilAtLeastOneExists(hasText("通話草稿"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("這通通話"), 10_000)
        comboAssertNoBadNames(listOf(legacyBad))
        assertEquals("這通通話", presenter.ui.value.draft?.callLabel?.title)
        assertEquals("來電", presenter.ui.value.draft?.callLabel?.directionLabel)
        assertEquals("舊資料不遷移、不刪除", legacyBad, account.vault.callLabel(legacyRecordingId)?.counterpart_name)
    }

    private fun comboAssertNoBadNames(badNames: List<String>) {
        badNames.forEach { bad ->
            compose.onAllNodes(hasText(bad)).assertCountEquals(0)
            compose.onAllNodes(hasText("和${bad}的通話")).assertCountEquals(0)
        }
    }

    private fun awaitIdle(condition: () -> Boolean) {
        repeat(500) {
            compose.waitForIdle()
            if (condition()) return
            Thread.sleep(20)
        }
        error("畫面狀態沒有到")
    }

    private fun hasText(text: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $text") { node ->
            val values = node.config.getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text } +
                listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
            values.any { it.replace("\u2060", "").replace("\u00A0", " ").contains(text) }
        }

    @Test
    fun `公司電話的 appCallerName 從收件顯示到首頁與草稿，沒有來電去電，私人提示不能勾以後都略過`() {
        val app = launchApp()
        app.signIn(WORKSPACE)
        val account = app.currentAccount()
        val payload = com.toptomcruise.missy.v2.data.handoff.VerifiedCallerNameTest.VERIFIED_PAYLOAD
            .replace("\"PHONE_INCOMING\"", "\"CLOUD_PBX\"")
            .replace("\"verifiedCallerName\":\"林小雨\"", "\"appCallerName\":\"王經理\"")
        val step = com.toptomcruise.missy.v2.data.handoff.HandoffIntake.of(payload) as com.toptomcruise.missy.v2.data.handoff.HandoffIntake.Step.Accept
        val stored = account.repository.acceptCallHandoff(
            step.handoff,
            com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.open(com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.wavBytes(com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.LONG_CALL_BYTES)),
            verifiedCallerName = null,
            appCallerName = com.toptomcruise.missy.v2.data.handoff.VerifiedCallerName.readAppName(payload, step.handoff),
        ) as com.toptomcruise.missy.v2.data.handoff.CallHandoffResult.Stored
        account.vault.saveDraft(draft {
            workspaceId = WORKSPACE
            draftId = "draft_app_name"
            recordingId = stored.recordingId
            revision = 1
            state = DraftState.DRAFT_STATE_READY
            summary = summary { conclusion = "想先試兩家門市。" }
        })
        val presenter = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(app.accounts, presenter) } }

        compose.waitUntilAtLeastOneExists(hasText("和王經理的通話"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("通話草稿好了"), 10_000)
        compose.onAllNodes(hasText("來電")).assertCountEquals(0)
        compose.onAllNodes(hasText("去電")).assertCountEquals(0)

        presenter.openDraftById("draft_app_name", DraftTab.Summary)
        compose.waitUntilAtLeastOneExists(hasText("通話草稿"), 10_000)
        compose.waitUntilAtLeastOneExists(hasText("和王經理的通話"), 10_000)
        compose.onAllNodes(hasText("來電")).assertCountEquals(0)

        presenter.askDeleteDraft("draft_app_name")
        compose.waitUntilAtLeastOneExists(hasText("刪除這份草稿？"), 10_000)
        compose.onAllNodes(hasText("以後都略過這個對象")).assertCountEquals(0)
        compose.waitUntilAtLeastOneExists(hasText("王經理"), 10_000)
    }
}
