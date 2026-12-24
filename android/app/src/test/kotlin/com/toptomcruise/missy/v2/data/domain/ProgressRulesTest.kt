package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.DealPaymentMethodOption
import com.toptomcruise.missy.v2.DealPaymentTerms
import com.toptomcruise.missy.v2.DealPaymentTermsOption
import com.toptomcruise.missy.v2.DealProgressEntry
import com.toptomcruise.missy.v2.DealTermValue
import com.toptomcruise.missy.v2.data.deal.DealPhase
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** 票 #413：推進清單的三個純函式。狀況照票上的表寫死，通則用固定種子轟炸。 */
class ProgressRulesTest {
    private val prospect = listOf("first_sales_meeting", "identify_pain", "metrics", "champion", "cross_department_briefing")
    private val proposal = listOf("economic_buyer", "executive_value_restatement", "proposal_and_quote_sent")
    private val negotiation = listOf(
        "negotiation_outcome",
        "cooperation_and_launch_timeline",
        "payment_terms",
        "payment_method",
        "seal_process_timeline",
    )

    @Test
    fun `清單和契約那一份一模一樣`() {
        val items = JSONObject(File(System.getProperty("missy.progressCatalog")!!).readText()).getJSONArray("items")
        val contract = (0 until items.length()).map { items.getJSONObject(it) }.map { item ->
            listOf(
                item.getString("id"),
                item.getString("label"),
                item.getString("stage").removePrefix("DEAL_STAGE_"),
                item.getString("kind"),
                item.optString("facet"),
                item.optString("term"),
            )
        }

        assertEquals(
            contract,
            PROGRESS_ITEMS.map {
                listOf(it.id, it.label, it.stage.name, it.kind.name.lowercase(), it.facet.orEmpty(), it.term?.name?.lowercase().orEmpty())
            },
        )
    }

    @Test
    fun `完成的項目來自勾的_填的_會議和小蛇卡有依據的格子`() {
        val entries = listOf(
            entry("cross_department_briefing", done = true),
            entry("payment_method", value = method(DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_CHEQUE)),
            // 取消勾選、清掉值之後那一列還在。
            entry("negotiation_outcome"),
        )
        val cells = MEDDIC_KEYS.map { key ->
            val state = when (key) {
                "I" -> MeddicState.EVIDENCE
                "M" -> MeddicState.MANUAL
                "E" -> MeddicState.CONFIRMED
                "C" -> MeddicState.NEEDS_REVIEW
                else -> MeddicState.GAP
            }
            MeddicCell(key, state, emptyList())
        }

        assertEquals(
            setOf("cross_department_briefing", "payment_method", "identify_pain", "metrics", "economic_buyer"),
            completedProgress(entries, cells, hasMeeting = false),
        )
        assertTrue("first_sales_meeting" in completedProgress(emptyList(), meddicCells(emptyList()), hasMeeting = true))
    }

    @Test
    fun `這一階全部做完_建議下一個還沒做完的階段`() {
        assertEquals(
            StageSuggestion(DealPhase.PROPOSAL, prospect),
            stageSuggestion(DealPhase.PROSPECT, prospect.toSet()),
        )
        // 提案那一階早就做完了：跳到議價。
        assertEquals(
            DealPhase.NEGOTIATION,
            stageSuggestion(DealPhase.PROSPECT, (prospect + proposal).toSet())?.target,
        )
    }

    @Test
    fun `差一項就不建議`() {
        prospect.forEach { missing ->
            assertNull(stageSuggestion(DealPhase.PROSPECT, (prospect - missing).toSet()))
        }
    }

    @Test
    fun `填了簽約日_建議進入成交_未成交也提`() {
        DealPhase.entries.filterNot { it == DealPhase.WON }.forEach { stage ->
            assertEquals(StageSuggestion(DealPhase.WON, listOf("signing_date")), stageSuggestion(stage, setOf("signing_date")))
        }
    }

    @Test
    fun `未成交不建議_已成交不建議`() {
        assertNull(stageSuggestion(DealPhase.LOST, (prospect + proposal + negotiation).toSet()))
        assertNull(stageSuggestion(DealPhase.WON, PROGRESS_ITEMS.map { it.id }.toSet()))
    }

    @Test
    fun `忽略過_項目沒變就不再出現_多做完一項就再提`() {
        val done = prospect.toSet()

        assertNull(stageProgressSuggestion(DealPhase.PROSPECT, done, prospect))
        assertEquals(
            DealPhase.PROPOSAL,
            stageProgressSuggestion(DealPhase.PROSPECT, done + "negotiation_outcome", prospect)?.target,
        )
        assertEquals(DealPhase.PROPOSAL, stageProgressSuggestion(DealPhase.PROSPECT, done, emptyList())?.target)
    }

    @Property(tries = 500, seed = "41300")
    fun `建議的階段一定往後走_帶的項目都做完了`(
        @ForAll("phases") stage: DealPhase,
        @ForAll("doneSets") done: Set<String>,
    ) {
        val suggestion = stageSuggestion(stage, done) ?: return

        assertTrue(suggestion.target != DealPhase.LOST && suggestion.target != stage)
        assertTrue(stage == DealPhase.LOST || suggestion.target.ordinal > stage.ordinal)
        assertTrue(done.containsAll(suggestion.completedIds))
        assertTrue(
            "signing_date" in done ||
                PROGRESS_ITEMS.filter { it.stage == stage }.all { it.id in done },
        )
    }

    @Property(tries = 300, seed = "41301")
    fun `忽略當下完成的那些_之後少了項目也不再提`(
        @ForAll("phases") stage: DealPhase,
        @ForAll("doneSets") done: Set<String>,
        @ForAll("doneSets") removed: Set<String>,
    ) {
        if (done.isEmpty()) return

        assertNull(stageProgressSuggestion(stage, done - removed, done.toList()))
    }

    @Test
    fun `填的值照 V0 的說法顯示`() {
        val date = { day: java.time.LocalDate -> "${day.monthValue}月${day.dayOfMonth}日" }

        assertEquals("未設定", progressTermDisplay(null, date))
        assertEquals("1月5日", progressTermDisplay(DealTermValue.newBuilder().setDate("2027-01-05").build(), date))
        assertEquals("第一季上線", progressTermDisplay(DealTermValue.newBuilder().setText("第一季上線").build(), date))
        assertEquals("匯款", progressTermDisplay(method(DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_BANK_TRANSFER), date))
        assertEquals("支票", progressTermDisplay(method(DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_CHEQUE), date))
        assertEquals("其他", progressTermDisplay(method(DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_OTHER), date))
        assertEquals("先付款", progressTermDisplay(terms(PREPAID), date))
        assertEquals("先開發票後 30\u00A0天", progressTermDisplay(terms(INVOICE, days = 30), date))
        assertEquals("驗收後 0\u00A0天", progressTermDisplay(terms(ACCEPTANCE, days = 0), date))
        assertEquals("分三期", progressTermDisplay(terms(OTHER, other = "分三期"), date))
    }

    @Test
    fun `付款條件填不完整或超出範圍_照 V0 那幾句說`() {
        assertNull(paymentTermsProblem(payment(PREPAID)))
        assertNull(paymentTermsProblem(payment(INVOICE, days = 0)))
        assertNull(paymentTermsProblem(payment(ACCEPTANCE, days = 365)))
        assertNull(paymentTermsProblem(payment(OTHER, other = "分三期")))

        assertEquals("請選付款條件", paymentTermsProblem(payment(DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_UNSPECIFIED)))
        assertEquals("天數要在 0 到 365 之間", paymentTermsProblem(payment(INVOICE)))
        assertEquals("天數要在 0 到 365 之間", paymentTermsProblem(payment(INVOICE, days = -1)))
        assertEquals("天數要在 0 到 365 之間", paymentTermsProblem(payment(ACCEPTANCE, days = 366)))
        assertEquals("請輸入付款條件", paymentTermsProblem(payment(OTHER, other = "  ")))
        assertEquals("文字最多 200 字", paymentTermsProblem(payment(OTHER, other = "字".repeat(201))))
    }

    @Property(tries = 300, seed = "41302")
    fun `後幾天的兩種_只有 0 到 365 過`(@ForAll days: Int) {
        listOf(INVOICE, ACCEPTANCE).forEach { option ->
            assertEquals(days in 0..365, paymentTermsProblem(payment(option, days = days)) == null)
        }
    }

    @Provide
    fun phases(): Arbitrary<DealPhase> = Arbitraries.of(*DealPhase.entries.toTypedArray())

    /** 整階整階地塞，建議才碰得到。 */
    @Provide
    fun doneSets(): Arbitrary<Set<String>> {
        val stages = Arbitraries.of(prospect, proposal, negotiation).set().ofMaxSize(3)
        val extra = Arbitraries.of(PROGRESS_ITEMS.map { it.id }).set().ofMaxSize(4)
        return net.jqwik.api.Combinators.combine(stages, extra).`as` { whole, some -> whole.flatten().toSet() + some }
    }

    private fun entry(id: String, done: Boolean = false, value: DealTermValue? = null): DealProgressEntry =
        DealProgressEntry.newBuilder()
            .setItemId(id)
            .setDone(done)
            .apply { value?.let(::setValue) }
            .build()

    private fun method(option: DealPaymentMethodOption) = DealTermValue.newBuilder().setPaymentMethod(option).build()

    private fun payment(option: DealPaymentTermsOption, days: Int? = null, other: String = ""): DealPaymentTerms =
        DealPaymentTerms.newBuilder().setOption(option).setOther(other).apply { days?.let(::setDays) }.build()

    private fun terms(option: DealPaymentTermsOption, days: Int? = null, other: String = "") =
        DealTermValue.newBuilder().setPaymentTerms(payment(option, days, other)).build()

    private companion object {
        val PREPAID = DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_PREPAID
        val INVOICE = DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_INVOICE_THEN_DAYS
        val ACCEPTANCE = DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_ACCEPTANCE_THEN_DAYS
        val OTHER = DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_OTHER
    }
}
