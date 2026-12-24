package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.DealPaymentMethodOption
import com.toptomcruise.missy.v2.DealPaymentTerms
import com.toptomcruise.missy.v2.DealPaymentTermsOption
import com.toptomcruise.missy.v2.DealProgressEntry
import com.toptomcruise.missy.v2.DealTermValue
import com.toptomcruise.missy.v2.data.deal.DealPhase
import java.time.LocalDate

/*
 * 票 #413：推進清單，規則搬自 V0 `core/Progress.kt`。項目表和 `contract/deal-progress-catalog.json`
 * 一模一樣（`ProgressRulesTest` 比對）；V0 的「需求確認」那一階拿掉，「跨部門提報」移到潛在。
 */

enum class ProgressKind { MEETING, MEDDIC, ACTION, TERM }

enum class ProgressTerm { DATE, TEXT, PAYMENT_TERMS, PAYMENT_METHOD }

/** [facet] 只有 MEDDIC 那幾項有（小蛇卡的格子），[term] 只有填值的有。 */
data class ProgressItem(
    val id: String,
    val label: String,
    val stage: DealPhase,
    val kind: ProgressKind,
    val facet: String? = null,
    val term: ProgressTerm? = null,
)

private const val SIGNING_DATE = "signing_date"
const val TERM_TEXT_MAX = 200
const val PROGRESS_NOTE_MAX = 100
private const val DAYS_MAX = 365

/** 「看全部階段」列的四階；未成交不是一階。 */
val PROGRESS_STAGES: List<DealPhase> = listOf(DealPhase.PROSPECT, DealPhase.PROPOSAL, DealPhase.NEGOTIATION, DealPhase.WON)

private fun meeting(id: String, label: String, stage: DealPhase) = ProgressItem(id, label, stage, ProgressKind.MEETING)

private fun meddic(id: String, label: String, stage: DealPhase, facet: String) =
    ProgressItem(id, label, stage, ProgressKind.MEDDIC, facet = facet)

private fun action(id: String, label: String, stage: DealPhase) = ProgressItem(id, label, stage, ProgressKind.ACTION)

private fun term(id: String, label: String, stage: DealPhase, term: ProgressTerm) =
    ProgressItem(id, label, stage, ProgressKind.TERM, term = term)

/** 順序就是畫面順序。 */
val PROGRESS_ITEMS: List<ProgressItem> = listOf(
    meeting("first_sales_meeting", "約到第一場業務會議", DealPhase.PROSPECT),
    meddic("identify_pain", "痛點", DealPhase.PROSPECT, "I"),
    meddic("metrics", "指標", DealPhase.PROSPECT, "M"),
    meddic("champion", "支持者", DealPhase.PROSPECT, "C"),
    action("cross_department_briefing", "跨部門提報", DealPhase.PROSPECT),
    meddic("economic_buyer", "決策者", DealPhase.PROPOSAL, "E"),
    action("executive_value_restatement", "高層會議重述價值", DealPhase.PROPOSAL),
    action("proposal_and_quote_sent", "方案設計與報價送出", DealPhase.PROPOSAL),
    action("negotiation_outcome", "議價結果", DealPhase.NEGOTIATION),
    term("cooperation_and_launch_timeline", "合作與上線時程", DealPhase.NEGOTIATION, ProgressTerm.TEXT),
    term("payment_terms", "付款條件", DealPhase.NEGOTIATION, ProgressTerm.PAYMENT_TERMS),
    term("payment_method", "付款方式", DealPhase.NEGOTIATION, ProgressTerm.PAYMENT_METHOD),
    term("seal_process_timeline", "用印流程時程", DealPhase.NEGOTIATION, ProgressTerm.TEXT),
    term(SIGNING_DATE, "簽約日", DealPhase.WON, ProgressTerm.DATE),
    action("contract_signed_back", "合約與報價簽回", DealPhase.WON),
    term("launch_date", "上線日", DealPhase.WON, ProgressTerm.DATE),
    term("payment_date", "付款日", DealPhase.WON, ProgressTerm.DATE),
)

/** 建議進入哪一階，和「忽略」時要記下的已完成項目。 */
data class StageSuggestion(val target: DealPhase, val completedIds: List<String>)

/**
 * 完成的項目：勾了或填了值的、有會議、小蛇卡那一格「有依據」的。
 * 待確認的格子不算（和小蛇卡頁首的「N／6 有依據」同一個答案）。
 */
fun completedProgress(entries: Collection<DealProgressEntry>, cells: List<MeddicCell>, hasMeeting: Boolean): Set<String> {
    val recorded = entries.filter { it.done || it.hasValue() }.mapTo(HashSet()) { it.itemId }
    val facets = cells.filter { it.state != MeddicState.GAP && it.state != MeddicState.NEEDS_REVIEW }.mapTo(HashSet()) { it.key }
    return PROGRESS_ITEMS.filter { item ->
        when (item.kind) {
            ProgressKind.MEETING -> hasMeeting
            ProgressKind.MEDDIC -> item.facet in facets
            ProgressKind.ACTION, ProgressKind.TERM -> item.id in recorded
        }
    }.mapTo(LinkedHashSet()) { it.id }
}

/**
 * V0 `stageSuggestion`：目前這一階全部做完，建議下一個還沒做完的階段（都做完就是成交）；
 * 填了簽約日就建議成交（未成交也提）；已成交、或未成交又沒填簽約日就不提。
 */
fun stageSuggestion(stage: DealPhase, done: Set<String>): StageSuggestion? {
    if (stage == DealPhase.WON) return null
    if (SIGNING_DATE in done) return suggestion(DealPhase.WON, done)
    if (stage == DealPhase.LOST || !stageDone(stage, done)) return null
    val later = PROGRESS_STAGES.drop(PROGRESS_STAGES.indexOf(stage) + 1)
    return suggestion(later.firstOrNull { !stageDone(it, done) } ?: DealPhase.WON, done)
}

private fun stageDone(stage: DealPhase, done: Set<String>): Boolean =
    PROGRESS_ITEMS.all { it.stage != stage || it.id in done }

private fun suggestion(target: DealPhase, done: Set<String>): StageSuggestion {
    val last = PROGRESS_STAGES.indexOf(target)
    return StageSuggestion(
        target,
        PROGRESS_ITEMS.filter { it.id in done && PROGRESS_STAGES.indexOf(it.stage) <= last }.map { it.id },
    )
}

/** 按過「忽略」而且沒有多做完任何一項，就不再提。 */
fun stageProgressSuggestion(stage: DealPhase, done: Set<String>, dismissed: Collection<String>): StageSuggestion? {
    if (dismissed.isNotEmpty() && dismissed.toSet().containsAll(done)) return null
    return stageSuggestion(stage, done)
}

fun paymentTermsOptionLabel(option: DealPaymentTermsOption): String = when (option) {
    DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_PREPAID -> "先付款"
    DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_INVOICE_THEN_DAYS -> "先開發票後"
    DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_ACCEPTANCE_THEN_DAYS -> "驗收後"
    DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_OTHER -> "其他"
    DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_UNSPECIFIED, DealPaymentTermsOption.UNRECOGNIZED -> ""
}

fun paymentMethodLabel(option: DealPaymentMethodOption): String = when (option) {
    DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_BANK_TRANSFER -> "匯款"
    DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_CHEQUE -> "支票"
    DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_OTHER -> "其他"
    DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_UNSPECIFIED, DealPaymentMethodOption.UNRECOGNIZED -> ""
}

fun paymentTermsNeedsDays(option: DealPaymentTermsOption): Boolean =
    option == DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_INVOICE_THEN_DAYS ||
        option == DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_ACCEPTANCE_THEN_DAYS

/** 一個填好的值怎麼寫（V0 `progressTermDisplay`）；日期照畫面的寫法由 [date] 給。 */
fun progressTermDisplay(value: DealTermValue?, date: (LocalDate) -> String): String = when (value?.valueCase) {
    null, DealTermValue.ValueCase.VALUE_NOT_SET -> "未設定"
    DealTermValue.ValueCase.DATE -> date(LocalDate.parse(value.date))
    DealTermValue.ValueCase.TEXT -> value.text
    DealTermValue.ValueCase.PAYMENT_METHOD -> paymentMethodLabel(value.paymentMethod)
    DealTermValue.ValueCase.PAYMENT_TERMS -> value.paymentTerms.let { terms ->
        when {
            terms.option == DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_OTHER -> terms.other
            paymentTermsNeedsDays(terms.option) -> "${paymentTermsOptionLabel(terms.option)} ${terms.days}\u00A0天"
            else -> paymentTermsOptionLabel(terms.option)
        }
    }
}

/** 付款條件還不能存的原因；null＝可以存。和雲端同一套範圍。 */
fun paymentTermsProblem(value: DealPaymentTerms): String? = when {
    value.option == DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_UNSPECIFIED -> "請選付款條件"
    paymentTermsNeedsDays(value.option) && (!value.hasDays() || value.days !in 0..DAYS_MAX) -> "天數要在 0 到 $DAYS_MAX 之間"
    value.option != DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_OTHER -> null
    value.other.isBlank() -> "請輸入付款條件"
    value.other.trim().length > TERM_TEXT_MAX -> "文字最多 $TERM_TEXT_MAX 字"
    else -> null
}
