package com.toptomcruise.missy.v2.ui

import com.google.protobuf.Timestamp
import com.toptomcruise.missy.v2.DealTermValue
import com.toptomcruise.missy.v2.DraftAutoAction
import com.toptomcruise.missy.v2.DraftAutoActionKind
import com.toptomcruise.missy.v2.DraftAutoState

/** 票 #509：示意稿的「Missy 直接記到商機」三種欄位（推進、階段、預期成交日）。 */
internal val catalogAutoActions: List<DraftAutoAction> = listOf(
    DraftAutoAction.newBuilder()
        .setKind(DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS)
        .setDraftId("draft_catalog")
        .setItemId("signing_date")
        .setQuote("講定1月8日簽約")
        .setOccurredAt(Timestamp.newBuilder().setSeconds(1_797_465_600L))
        .setState(DraftAutoState.DRAFT_AUTO_STATE_APPLIED)
        .setDealId("deal_wudian")
        .setTerm(DealTermValue.newBuilder().setDate("2027-01-08"))
        .build(),
    DraftAutoAction.newBuilder()
        .setKind(DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_STAGE)
        .setDraftId("draft_catalog")
        .setQuote("今天已經正式送提案了")
        .setOccurredAt(Timestamp.newBuilder().setSeconds(1_797_465_600L))
        .setState(DraftAutoState.DRAFT_AUTO_STATE_APPLIED)
        .setDealId("deal_wudian")
        .setStage(2)
        .build(),
    DraftAutoAction.newBuilder()
        .setKind(DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_EXPECTED_CLOSE)
        .setDraftId("draft_catalog")
        .setQuote("一月底前把合約簽掉")
        .setOccurredAt(Timestamp.newBuilder().setSeconds(1_797_465_600L))
        .setState(DraftAutoState.DRAFT_AUTO_STATE_APPLIED)
        .setDealId("deal_wudian")
        .setText("2027-01-30")
        .build(),
)
