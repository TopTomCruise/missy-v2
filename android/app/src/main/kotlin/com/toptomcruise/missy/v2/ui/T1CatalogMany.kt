package com.toptomcruise.missy.v2.ui

import com.google.protobuf.Timestamp
import com.toptomcruise.missy.v2.DealPaymentMethodOption
import com.toptomcruise.missy.v2.DealPaymentTerms
import com.toptomcruise.missy.v2.DealPaymentTermsOption
import com.toptomcruise.missy.v2.DealProgressEntry
import com.toptomcruise.missy.v2.DealTermValue
import com.toptomcruise.missy.v2.DraftAutoAction
import com.toptomcruise.missy.v2.DraftAutoActionKind
import com.toptomcruise.missy.v2.DraftAutoState
import com.toptomcruise.missy.v2.ExpectedClose
import com.toptomcruise.missy.v2.ExpectedCloseOrigin
import com.toptomcruise.missy.v2.data.state.DealProgressUi
import java.time.LocalDate

/** 票 #509：三場會議直接記了很多推進、階段與成交日；商機頁只看目前最新狀態。 */
internal val catalogManyMeetingsDeal = catalogProgressDeal.copy(
    expectedClose = com.toptomcruise.missy.v2.ExpectedClose.newBuilder()
        .setDate("2027-01-30")
        .setOrigin(com.toptomcruise.missy.v2.ExpectedCloseOrigin.EXPECTED_CLOSE_ORIGIN_MISSY)
        .setRevision(2)
        .setBasis(
            com.toptomcruise.missy.v2.ExpectedCloseBasis.newBuilder()
                .setDraftId("draft_m1")
                .setQuote("一月底前把合約簽掉")
                .setOccurredAt(Timestamp.newBuilder().setSeconds(1_797_465_600L)),
        )
        .build(),
    progress = DealProgressUi(
        revision = 12,
        entries = listOf(
            "proposal_and_quote_sent" to com.toptomcruise.missy.v2.DealProgressEntry.newBuilder()
                .setItemId("proposal_and_quote_sent").setDone(true).setRevision(1).build(),
            "executive_value_restatement" to com.toptomcruise.missy.v2.DealProgressEntry.newBuilder()
                .setItemId("executive_value_restatement").setDone(true).setRevision(1).build(),
            "negotiation_outcome" to com.toptomcruise.missy.v2.DealProgressEntry.newBuilder()
                .setItemId("negotiation_outcome").setDone(true).setNote("48萬談定").setRevision(1).build(),
            "payment_terms" to com.toptomcruise.missy.v2.DealProgressEntry.newBuilder()
                .setItemId("payment_terms").setRevision(1).setValue(
                    com.toptomcruise.missy.v2.DealTermValue.newBuilder().setPaymentTerms(
                        com.toptomcruise.missy.v2.DealPaymentTerms.newBuilder()
                            .setOption(com.toptomcruise.missy.v2.DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_PREPAID),
                    ),
                ).build(),
            "payment_method" to com.toptomcruise.missy.v2.DealProgressEntry.newBuilder()
                .setItemId("payment_method").setRevision(1).setValue(
                    com.toptomcruise.missy.v2.DealTermValue.newBuilder()
                        .setPaymentMethod(com.toptomcruise.missy.v2.DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_BANK_TRANSFER),
                ).build(),
            "cooperation_and_launch_timeline" to com.toptomcruise.missy.v2.DealProgressEntry.newBuilder()
                .setItemId("cooperation_and_launch_timeline").setRevision(1).setValue(
                    com.toptomcruise.missy.v2.DealTermValue.newBuilder().setText("3月開始導入"),
                ).build(),
            "seal_process_timeline" to com.toptomcruise.missy.v2.DealProgressEntry.newBuilder()
                .setItemId("seal_process_timeline").setRevision(1).setValue(
                    com.toptomcruise.missy.v2.DealTermValue.newBuilder().setText("客戶內部用印一週"),
                ).build(),
        ).toMap(),
        done = setOf(
            "proposal_and_quote_sent",
            "executive_value_restatement",
            "negotiation_outcome",
            "payment_terms",
            "payment_method",
            "cooperation_and_launch_timeline",
            "seal_process_timeline",
            "signing_date",
        ),
        suggestion = null,
        today = LocalDate.of(2026, 12, 22),
    ),
    autoActions = listOf(
        catalogAuto("draft_m1", "signing_date", "一月底前把合約簽掉"),
        catalogAuto("draft_m1", "proposal_and_quote_sent", "方案和報價今天都送出去了"),
        catalogAuto("draft_m1", "executive_value_restatement", "今天跟總經理再講了一次價值"),
        catalogAuto("draft_m1", "close", "一月底前把合約簽掉"),
        catalogAuto("draft_m2", "payment_terms", "付款條件講定先付款"),
        catalogAuto("draft_m2", "payment_method", "付款方式講好用匯款"),
        catalogAuto("draft_m2", "stage", "今天正式進入議價階段"),
        catalogAuto("draft_m3", "negotiation_outcome", "價格今天談定了"),
        catalogAuto("draft_m3", "cooperation_and_launch_timeline", "雙方講定 3月開始導入"),
        catalogAuto("draft_m3", "seal_process_timeline", "用印大概一週"),
    ),
)

internal val catalogPendingDeal = catalogManyMeetingsDeal.copy(
    autoActions = catalogManyMeetingsDeal.autoActions + listOf(
        catalogAuto(
            "draft_m4", "stage-won", "合約今天簽回來了",
            com.toptomcruise.missy.v2.DraftAutoState.DRAFT_AUTO_STATE_PENDING,
            atSeconds = 1_797_465_700L,
        ),
    ),
)

private fun catalogAuto(
    draftId: String,
    key: String,
    quote: String,
    state: com.toptomcruise.missy.v2.DraftAutoState = com.toptomcruise.missy.v2.DraftAutoState.DRAFT_AUTO_STATE_APPLIED,
    atSeconds: Long = 1_797_465_600L,
): com.toptomcruise.missy.v2.DraftAutoAction {
    val at = com.google.protobuf.Timestamp.newBuilder().setSeconds(atSeconds)
    val b = com.toptomcruise.missy.v2.DraftAutoAction.newBuilder()
        .setDraftId(draftId).setQuote(quote).setOccurredAt(at).setState(state).setDealId("deal_wudian")
    return when {
        key == "stage" -> b.setKind(com.toptomcruise.missy.v2.DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_STAGE).setStage(3).build()
        key == "stage-won" -> b.setKind(com.toptomcruise.missy.v2.DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_STAGE).setStage(4).build()
        key == "close" -> b.setKind(com.toptomcruise.missy.v2.DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_EXPECTED_CLOSE).setText("2027-01-30").build()
        key == "payment_terms" -> b.setKind(com.toptomcruise.missy.v2.DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS).setItemId(key).setTerm(
            com.toptomcruise.missy.v2.DealTermValue.newBuilder().setPaymentTerms(
                com.toptomcruise.missy.v2.DealPaymentTerms.newBuilder()
                    .setOption(com.toptomcruise.missy.v2.DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_PREPAID),
            ),
        ).build()
        key == "payment_method" -> b.setKind(com.toptomcruise.missy.v2.DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS).setItemId(key).setTerm(
            com.toptomcruise.missy.v2.DealTermValue.newBuilder()
                .setPaymentMethod(com.toptomcruise.missy.v2.DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_BANK_TRANSFER),
        ).build()
        key == "cooperation_and_launch_timeline" -> b.setKind(com.toptomcruise.missy.v2.DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS).setItemId(key).setTerm(
            com.toptomcruise.missy.v2.DealTermValue.newBuilder().setText("3月開始導入"),
        ).build()
        key == "seal_process_timeline" -> b.setKind(com.toptomcruise.missy.v2.DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS).setItemId(key).setTerm(
            com.toptomcruise.missy.v2.DealTermValue.newBuilder().setText("客戶內部用印一週"),
        ).build()
        key == "signing_date" -> b.setKind(com.toptomcruise.missy.v2.DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS).setItemId(key).setTerm(
            com.toptomcruise.missy.v2.DealTermValue.newBuilder().setDate("2027-01-30"),
        ).build()
        else -> b.setKind(com.toptomcruise.missy.v2.DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS).setItemId(key).setDone(true).build()
    }
}

