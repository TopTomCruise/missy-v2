package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.UserProfileField
import com.toptomcruise.missy.v2.data.onboarding.OnboardingState
import com.toptomcruise.missy.v2.data.state.MissyRepository

internal val PROFILE_ORDER = listOf(
    UserProfileField.USER_PROFILE_FIELD_COMPANY,
    UserProfileField.USER_PROFILE_FIELD_SELLS,
    UserProfileField.USER_PROFILE_FIELD_TARGET,
    UserProfileField.USER_PROFILE_FIELD_OTHER,
)

/** 問卷上填的四欄，順序同 [PROFILE_ORDER]。 */
internal fun typed(current: OnboardingState) = listOf(current.company, current.sells, current.target, current.other)

/** 走過問卷之後首頁多出來的幾塊，全部從手機上現有的資料算。 */
internal fun onboardingHome(
    data: MissyRepository,
    current: OnboardingState,
    today: Long,
    featuresUndo: Boolean,
    editor: ProfileEditorView?,
): OnboardingHome {
    val cached = data.profile.cached()
    val values = PROFILE_ORDER.zip(typed(current)).map { (field, value) ->
        if (!current.profileSaved && value.isNotBlank()) value.trim() else cached.value(field)
    }
    fun phrase(prefix: String, field: String): String? {
        val value = field.trim().ifEmpty { return null }
        val first = value.first()
        val gap = if (first in 'A'..'Z' || first in 'a'..'z' || first.isDigit()) " " else ""
        return prefix + gap + value
    }
    val parts = listOfNotNull(
        phrase("你在", values[0]),
        phrase("賣", values[1]),
        phrase("最適合你們的客戶是", values[2]),
    )
    val brands = data.vault.brandCache()
    val recent = current.recentBrandId?.takeIf { current.recentDay == today }
        ?.let { id -> brands.find { it.brandId == id } }
        ?.let { brand -> recentCustomer(data, brand.brandId, brand.displayName) }
    val features = if (recent == null || current.featuresDismissed) {
        emptyList()
    } else {
        listOf("幫我寫給${recent.name}的信稿", "準備下次見面要問${recent.name}什麼", "記下跟${recent.name}剛談完的內容（錄音）")
    }
    return OnboardingHome(
        summary = if (parts.isEmpty()) "還沒填公司資料，點一下可以補。" else "Missy 記住：${parts.joinToString("，")}。",
        unsaved = !current.profileSaved,
        recent = recent,
        features = features,
        featuresUndo = featuresUndo,
        emptyHint = brands.isEmpty(),
        editor = editor,
    )
}

private fun recentCustomer(data: MissyRepository, brandId: String, name: String): RecentCustomer {
    val deals = data.vault.dealsForBrand(brandId).map { it.dealId }.toSet()
    val todo = data.vault.allTodos().firstOrNull {
        it.dealId in deals && it.state != TodoState.TODO_STATE_DONE && it.state != TodoState.TODO_STATE_DISMISSED
    }
    return RecentCustomer(
        brandId = brandId,
        name = name,
        nextStep = todo?.text,
        dealId = todo?.dealId ?: deals.firstOrNull(),
        reminder = todo?.due?.dueDate?.takeIf { it.isNotBlank() }?.let { "${dueLabelOf(it)} 提醒" },
    )
}
