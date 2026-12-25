package com.toptomcruise.missy.v2.data.state

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.ApplyDealUpdateRequest
import com.toptomcruise.missy.v2.AssignDraft
import com.toptomcruise.missy.v2.AssignDraftBrand
import com.toptomcruise.missy.v2.BrandFactAction
import com.toptomcruise.missy.v2.BrandFactMutationResult
import com.toptomcruise.missy.v2.BrandFactState
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealMutationResult
import com.toptomcruise.missy.v2.DealUpdateApplyResult
import com.toptomcruise.missy.v2.DealUpdateStatus
import com.toptomcruise.missy.v2.DealUpdateSuggestionList
import com.toptomcruise.missy.v2.DeleteContact
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.MorningBrief
import com.toptomcruise.missy.v2.MorningBriefAction
import com.toptomcruise.missy.v2.MorningBriefItem
import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.ImportOpportunity
import com.toptomcruise.missy.v2.ImportOpportunityAction
import com.toptomcruise.missy.v2.ImportOpportunityList
import com.toptomcruise.missy.v2.data.brandimport.OpportunityActionKind
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.Suggestion
import com.toptomcruise.missy.v2.SuggestionDecisionKind
import com.toptomcruise.missy.v2.SuggestionState
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.brief.BriefActionKind
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactWriteResult
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.deal.FactActionKind
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.LetterActionKind
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.ui.dealLabelDraft
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 票 #98／#105／#106 的共同規則：所有走連網送出的動作，斷網、逾時、被取消都回到可重試；
 * 連回網路不自己補送，按重試用同一個 client_mutation_id。
 * 新增連網動作要在 [actions] 加一列，否則下面兩條掃描原始碼的檢查會紅。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class OnlineActionFailureRuleTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())

    private class Action(
        /** 引擎收的那個型別名（掃原始碼對照）。 */
        val record: String,
        /** 背景工作與 App 內計時走到它的那一支；null＝自己排程（刪聯絡人）。 */
        val flush: String?,
        val start: World.() -> String?,
        val retry: suspend World.(String) -> Unit,
    )

    private val actions = listOf(
        Action(
            "OnlineTodoAction", "flushOnlineTodoActions",
            { repository.todoActionOnline("todo_a", TodoActionKind.TODO_ACTION_KIND_COMPLETE) },
            { repository.retryOnlineTodoNow(it) },
        ),
        Action(
            "OnlinePendingAnswer", "flushOnlineDecisions",
            { repository.pendingAnswerOnline("pending_a", PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED) },
            { editor.retryOnlinePendingAnswer(it) },
        ),
        Action(
            "OnlineSuggestionDecision", "flushOnlineDecisions",
            {
                repository.suggestionDecisionOnline(
                    "sug_letter",
                    SuggestionDecisionKind.SUGGESTION_DECISION_KIND_KEEP_ORIGINAL,
                )
            },
            { editor.retryOnlineSuggestionDecision(it) },
        ),
        Action(
            "OnlineLetterAction", "flushOnlineLetterActions",
            { repository.letterActionOnline("letter_a", LetterActionKind.SUBJECT, text = "新的主旨") },
            { repository.retryOnlineLetterNow(it) },
        ),
        Action(
            "OnlineDealAssignment", "flushOnlineAssignments",
            { repository.assignDraftToDealOnline("draft_a", "deal_a") },
            { repository.retryDealAssignmentNow(it) },
        ),
        Action(
            "CrossBrandAssignment", "flushCrossBrandAssignments",
            { repository.assignDraftToDealAcrossBrands("draft_a", "brand_b", "deal_b") },
            { repository.retryCrossBrandNow(it) },
        ),
        Action(
            "OnlineFactAction", "flushOnlineFactActions",
            { repository.startFactAction("fact_a", FactActionKind.PROMOTE) },
            { repository.retryFactAction(it) },
        ),
        Action(
            "StatusApplyAction", "flushStatusUpdateApplies",
            {
                runBlocking { repository.refreshDealUpdates("deal_a") }
                repository.startStatusUpdateApply("sug_status")
            },
            { repository.retryStatusUpdateApplyNow(it) },
        ),
        Action(
            "OnlineContactDelete", null,
            { repository.contactCloud.deletes.start(contact, 1) },
            { repository.contactCloud.deletes.retry(contact.id) },
        ),
        Action(
            "BriefAction", "flushBriefActions",
            {
                runBlocking { brief.refresh() }
                brief.start("brief_a", BriefActionKind.SNOOZE)
            },
            { brief.retry(it) },
        ),
        Action(
            "OpportunityAction", "flushImportOpportunityActions",
            {
                runBlocking { opportunities.refresh() }
                opportunities.start("impopp_a", OpportunityActionKind.SNOOZE)
            },
            { opportunities.retry(it) },
        ),
    )

    private val failures: Map<String, () -> Throwable> = mapOf(
        "斷網" to { ApiException.network(IOException("offline")) },
        "逾時" to { ApiException.timeout(IOException("slow")) },
        "被取消" to { CancellationException("工作被換掉") },
    )

    @Test
    fun `斷網、逾時、被取消都回到可重試，連回網路不自己補送`() {
        val problems = mutableListOf<String>()
        for (action in actions) {
            for ((name, failure) in failures) {
                val world = World()
                runCatching {
                    world.cloud.failure = failure
                    val id = requireNotNull(action.start(world)) { "沒有收下這個動作" }
                    check(action.flush == null || 4_000L in world.scheduled) { "系統排程沒有排：${world.scheduled}" }
                    clock.now += 4_000
                    world.flush()
                    check(world.cloud.sent == listOf(id)) { "4 秒到要送一次：${world.cloud.sent}" }

                    world.cloud.failure = null // 連回網路
                    clock.now += 60_000
                    world.flush()
                    check(world.cloud.sent == listOf(id)) { "不能自己補送：${world.cloud.sent}" }

                    world.cloud.failure = failures.getValue("斷網")
                    runBlocking { action.retry(world, id) }
                    check(world.cloud.sent == listOf(id, id)) { "沒有回到可重試（同一個 id 再送）：${world.cloud.sent}" }
                }.onFailure { problems += "${action.record}／$name：${it.message}" }
                world.close()
            }
        }
        assertEquals("", problems.joinToString("\n"))
    }

    @Test
    fun `離開 App 時每一種復原窗內的動作都立刻送一次，之後不再送`() {
        val problems = mutableListOf<String>()
        for (action in actions) {
            val world = World()
            runCatching {
                val id = requireNotNull(action.start(world)) { "沒有收下這個動作" }
                // 時鐘沒動：不是離開的話，復原窗還沒到。
                check(id in world.repository.leaveApp()) { "沒有算進離開時要送的" }
                var waited = 0
                while (world.cloud.sentNow().isEmpty() && waited++ < 300) Thread.sleep(10)
                check(world.cloud.sentNow() == listOf(id)) { "離開就要送一次：${world.cloud.sentNow()}" }
                world.repository.leaveApp()
                clock.now += 60_000
                world.flush()
                check(world.cloud.sentNow() == listOf(id)) { "只能送一次：${world.cloud.sentNow()}" }
            }.onFailure { problems += "${action.record}：${it.message}" }
            world.close()
        }
        assertEquals("", problems.joinToString("\n"))
    }

    @Test
    fun `每一種連網動作都列在上面那張表`() {
        val records = main.walk().filter { it.extension == "kt" }
            .flatMap { file -> Regex("""\)\s*:\s*OnlineActionRecord<(\w+)>""").findAll(file.readText()).map { it.groupValues[1] } }
            .toSortedSet()
        // 跨品牌選案是手寫的一套，不實作引擎的介面。
        assertEquals(records, actions.map { it.record }.filter { it != "CrossBrandAssignment" }.toSortedSet())
    }

    @Test
    fun `背景工作和 App 內計時共用的入口送得到每一支`() {
        val source = File(main, "data/state/MissyRepository.kt").readText()
        val declared = Regex("""suspend fun (flush\w+)\(""").findAll(source).map { it.groupValues[1] }.toSortedSet()
        declared.removeAll(setOf("flushOnlineActions", "flushContactDeletes"))
        val body = source.substringAfter("suspend fun flushOnlineActions()").substringBefore(".minOrNull()")
        val wired = Regex("""(flush\w+)\(\)""").findAll(body).map { it.groupValues[1] }.toSortedSet()
        assertEquals("新的 flush 要加進 flushOnlineActions", declared, wired)
        assertEquals("新的 flush 要在上面那張表有一列", declared, actions.mapNotNull { it.flush }.toSortedSet())
    }

    private val main = File("src/main/kotlin/com/toptomcruise/missy/v2")

    // ---------------------------------------------------------------- 一個乾淨的世界：每種動作都有得按

    private inner class World {
        val vault = testVault(clock, taipei)
        val cloud = FailingCloud()
        /** 排給系統（WorkManager）的延遲：App 內試送之外這一份要照舊排著，退到背景時靠它。 */
        val scheduled = mutableListOf<Long>()
        val editor = DraftEditor(vault, cloud, clock, schedule = { scheduled += it })
        private val deals = DealCoordinator(
            vault = vault,
            api = cloud,
            clock = clock,
            zone = { taipei },
            scheduleFlush = { scheduled += it },
        )
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private val dir = TestDatabaseDirs.newDir("online-rule-")
        val repository = MissyRepository(
            vault = vault,
            editor = editor,
            processor = ProcessingCoordinator(
                vault = vault,
                api = cloud,
                uploader = SegmentUploader(cloud) { emptyList() },
                clock = clock,
                timezone = { taipei.id },
                onDraftReady = {},
            ),
            clock = clock,
            appContext = context,
            connectivity = object : NetworkMonitor {
                override val online: Flow<Boolean> = MutableStateFlow(true)
                override fun isOnlineNow() = true
            },
            workspaceId = "ws_test",
            deviceId = { "dev_test" },
            auth = AuthRepository(
                api = FakeCloudApi(),
                session = object : SessionAccess {
                    override fun session() = SessionPair("tok", "ws_test")
                    override fun deviceId() = "dev_test"
                    override fun save(session: SessionPair) = Unit
                    override fun clear() = Unit
                },
                googleToken = { _, _ -> "id-token" },
                clientId = "client-id",
            ),
            recovery = RecordingRecovery(dir, vault),
            scope = scope,
            zone = { taipei },
            deals = deals,
            cloudApi = cloud,
        )
        val brief = deals.brief
        val opportunities = deals.opportunities
        val contact = (
            vault.createContact(
                ContactDraft(
                    name = "王小明",
                    brandIds = listOf("brand_a"),
                    phone = "0912-000-000",
                    cloudContactId = "contact_a",
                    cloudRevision = 1,
                ),
            ) as ContactWriteResult.Saved
            ).contact

        init {
            vault.saveDeal(deal("deal_a", "brand_a", "山嵐", "官網改版"))
            vault.saveDeal(deal("deal_b", "brand_b", "晴禾", "五店擴點"))
            val todo = com.toptomcruise.missy.v2.todoCard {
                workspaceId = "ws_test"
                todoId = "todo_a"
                draftId = "draft_a"
                text = "整理欄位對照表"
                state = TodoState.TODO_STATE_ADDED
                revision = 1
            }
            val fact = com.toptomcruise.missy.v2.brandFact {
                workspaceId = "ws_test"
                brandFactId = "fact_a"
                brandId = "brand_a"
                text = "希望年底前上線"
                state = BrandFactState.BRAND_FACT_STATE_CUSTOMER_HOPE
                revision = 1
            }
            val letter = Letter.newBuilder()
                .setWorkspaceId("ws_test")
                .setLetterId("letter_a")
                .setDraftId("draft_a")
                .setChannel(LetterChannel.LETTER_CHANNEL_EMAIL)
                .setSubject("原本的主旨")
                .setRevision(1)
                .addParagraphs(com.toptomcruise.missy.v2.letterParagraph { text = "原本的內文" })
                .build()
            vault.saveDraft(
                dealLabelDraft(
                    draftId = "draft_a",
                    dealId = "",
                    dealShortName = "",
                    status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
                    brandId = "brand_a",
                    brandDisplayName = "山嵐",
                    todoList = listOf(todo),
                    factList = listOf(fact),
                ).toBuilder()
                    .addPending(
                        com.toptomcruise.missy.v2.pendingQuestion {
                            workspaceId = "ws_test"
                            pendingId = "pending_a"
                            draftId = "draft_a"
                            reason = "原話沒有提到是誰核准"
                            status = PendingStatus.PENDING_STATUS_OPEN
                            revision = 1
                        },
                    )
                    .addLetters(letter)
                    .build(),
            )
            vault.saveSuggestion(
                Suggestion.newBuilder()
                    .setWorkspaceId("ws_test")
                    .setSuggestionId("sug_letter")
                    .setLetterId("letter_a")
                    .setField(LetterField.LETTER_FIELD_BODY)
                    .setProposedText("改好的內文")
                    .setState(SuggestionState.SUGGESTION_STATE_PENDING)
                    .setBaseRevision(1)
                    .build(),
            )
        }

        /** 背景工作與 App 內計時走的那一個入口，加上自己排程的刪聯絡人。 */
        fun flush() = runBlocking {
            runCatching { repository.flushOnlineActions() }
            runCatching { repository.flushContactDeletes() }
            Unit
        }

        fun close() {
            scope.cancel()
            dir.deleteRecursively()
        }

        private fun deal(dealId: String, brandId: String, brandName: String, shortName: String): Deal =
            Deal.newBuilder()
                .setWorkspaceId("ws_test")
                .setDealId(dealId)
                .setBrandId(brandId)
                .setBrandDisplayName(brandName)
                .setShortName(shortName)
                .setRevision(1)
                .build()
    }

    /** 每一個改資料的端點都記下 client_mutation_id；[failure] 是這一次要丟的錯（沒設就當斷線）。 */
    private class FailingCloud : CloudApi by FakeCloudApi() {
        val sent = mutableListOf<String>()
        var failure: (() -> Throwable)? = null

        fun sentNow(): List<String> = synchronized(sent) { sent.toList() }

        private fun reject(clientMutationId: String): Nothing {
            synchronized(sent) { sent += clientMutationId }
            throw failure?.invoke() ?: ApiException.network(IOException("offline"))
        }

        override suspend fun sendMutation(mutation: PendingMutation): Receipt = reject(mutation.clientMutationId)

        override suspend fun morningBrief(): MorningBrief = MorningBrief.newBuilder()
            .setWorkspaceId("ws_test")
            .setDay("2026-12-14")
            .addItems(MorningBriefItem.newBuilder().setItemId("brief_a").setDealId("deal_a").setBrandId("brand_a"))
            .build()

        override suspend fun morningBriefAction(itemId: String, bodyJson: String): Receipt =
            reject(MorningBriefAction.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.mutation.clientMutationId)

        override suspend fun importOpportunities(): ImportOpportunityList = ImportOpportunityList.newBuilder()
            .setWorkspaceId("ws_test")
            .addItems(
                ImportOpportunity.newBuilder()
                    .setOpportunityId("impopp_a")
                    .setDealId("deal_a")
                    .setBrandId("brand_a")
                    .setBrandName("山嵐")
                    .setSuggestedStage(DealStage.DEAL_STAGE_PROPOSAL)
                    .setNextStep("追報價")
                    .setQuote("想看報價"),
            )
            .build()

        override suspend fun importOpportunityAction(opportunityId: String, bodyJson: String): Receipt =
            reject(ImportOpportunityAction.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.mutation.clientMutationId)

        override suspend fun assignDraft(draftId: String, bodyJson: String): DealMutationResult =
            reject(AssignDraft.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.mutation.clientMutationId)

        override suspend fun assignDraftBrand(draftId: String, bodyJson: String): com.toptomcruise.missy.v2.BrandAssignmentResult =
            reject(AssignDraftBrand.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.mutation.clientMutationId)

        override suspend fun factAction(brandFactId: String, bodyJson: String): BrandFactMutationResult =
            reject(BrandFactAction.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.mutation.clientMutationId)

        override suspend fun applyDealUpdate(dealId: String, suggestionId: String, bodyJson: String): DealUpdateApplyResult =
            reject(ApplyDealUpdateRequest.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.mutation.clientMutationId)

        override suspend fun deleteContact(request: DeleteContact): com.toptomcruise.missy.v2.ContactMutationResult =
            reject(request.mutation.clientMutationId)

        override suspend fun listDealUpdates(dealId: String): DealUpdateSuggestionList =
            DealUpdateSuggestionList.newBuilder()
                .addSuggestions(
                    com.toptomcruise.missy.v2.dealUpdateSuggestion {
                        workspaceId = "ws_test"
                        suggestionId = "sug_status"
                        this.dealId = "deal_a"
                        status = DealUpdateStatus.DEAL_UPDATE_STATUS_PENDING
                        items.add(com.toptomcruise.missy.v2.dealUpdateItem { })
                    },
                )
                .build()
    }
}
