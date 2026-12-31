package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.DraftSimilarCandidate
import com.toptomcruise.missy.v2.data.state.DealChoiceUi
import com.toptomcruise.missy.v2.data.state.DealSummaryUi
import com.toptomcruise.missy.v2.data.state.DraftDealUi

// 票 #510：相近選項只在那一層還沒解決時顯示，跟雲端同一條規則（contract/vectors/brand-deal-auto.json）。
// 選好之後本機草稿馬上改了，不必等補拉就收掉。
internal fun openSimilarBrands(draft: Draft): List<DraftSimilarCandidate> =
    if (draft.brandAssignmentStatus == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED) {
        draft.similarBrandsList
    } else {
        emptyList()
    }

internal fun openSimilarDeals(draft: Draft): List<DraftSimilarCandidate> =
    if (draft.dealId.isBlank() && draft.assignmentStatus == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED) {
        draft.similarDealsList.filter { it.brandId == draft.brandId }
    } else {
        emptyList()
    }

// 票 #510：相近品牌／商機候選的畫面映射。
internal fun similarCandidateViews(list: List<DraftSimilarCandidate>): List<SimilarCandidateView> =
    list.map { SimilarCandidateView(it.entityId, it.displayName, it.brandId, it.brandDisplayName) }

// 票 #508/#509：草稿自動歸案與商機選項的畫面映射（由 T1Presenter 搬出，讓 T1Presenter 行數留在預算內）。
private fun dealChoiceView(choice: DealChoiceUi): DealChoiceView = DealChoiceView(
    dealId = choice.dealId,
    brandId = choice.brandId,
    shortName = choice.shortName,
    factCount = choice.factCount,
    todoCount = choice.todoCount,
)

internal fun draftDealView(
    deal: DraftDealUi,
    retries: Set<String>,
    toDealSummary: (DealSummaryUi) -> DealSummaryView,
    canRetryRejected: (String) -> Boolean,
): DraftDealView = DraftDealView(
    brandId = deal.brandId,
    brandDisplayName = deal.brandDisplayName,
    dealId = deal.dealId,
    shortName = deal.shortName,
    autoAssigned = deal.autoAssigned,
    brandByMissy = deal.brandByMissy,
    status = when (deal.status) {
        DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED -> DealAssignmentStateUi.SUGGESTED
        DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED -> DealAssignmentStateUi.CONFIRMED
        DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED -> DealAssignmentStateUi.UNASSIGNED
        else -> DealAssignmentStateUi.UNSPECIFIED
    },
    suggestedShortName = deal.suggestedShortName,
    choices = deal.choices.map(::dealChoiceView),
    allChoices = deal.allChoices.map(::dealChoiceView),
    snoozedLabel = deal.snoozedLabel,
    previousDeal = deal.previousDeal?.let { toDealSummary(it) },
    brandGroups = deal.brandGroups.map { group ->
        BrandDealGroupView(
            brandId = group.brandId,
            brandDisplayName = group.brandDisplayName,
            deals = group.deals.map { option -> DealOptionView(option.dealId, option.shortName) },
        )
    },
    // 送出中一行字、被拒一顆重試（跟待辦的連網送出同一個三態）；放棄只有跨品牌這一條有。
    crossBrand = when {
        deal.crossBrandSending -> MutationSyncView(MutationSyncStateUi.WAITING, onlineAction = true)
        deal.crossBrandRetryId != null -> MutationSyncView(
            state = MutationSyncStateUi.REJECTED,
            clientMutationId = deal.crossBrandRetryId,
            rejection = deal.crossBrandRejection?.let(::toRejection),
            retrying = deal.crossBrandRetryId in retries,
            onlineAction = true,
            retryEnabled = canRetryRejected(deal.crossBrandRetryId),
        )
        else -> null
    },
    // 確認、改選、開新案（票 #111）：同一個三態；重試與放棄都走資料層那一個答案。
    actions = deal.assignmentActions,
    assignment = when {
        deal.assignmentSending -> MutationSyncView(MutationSyncStateUi.WAITING, onlineAction = true)
        deal.assignmentRetryId != null -> MutationSyncView(
            state = MutationSyncStateUi.REJECTED,
            clientMutationId = deal.assignmentRetryId,
            rejection = deal.assignmentRejection?.let(::toRejection),
            retrying = deal.assignmentRetryId in retries,
            onlineAction = true,
            retryEnabled = canRetryRejected(deal.assignmentRetryId),
        )
        else -> null
    },
    newDealName = deal.newDealName,
    newBrandName = deal.newBrandName,
    newBrandError = deal.newBrandError,
    crossBrandError = deal.crossBrandError,
)

