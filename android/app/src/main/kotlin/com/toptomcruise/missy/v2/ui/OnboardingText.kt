package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.UserProfile
import com.toptomcruise.missy.v2.UserProfileChange
import com.toptomcruise.missy.v2.data.onboarding.OnboardingState
import java.net.URI
import java.util.UUID

internal fun mutationId(op: String, changes: List<UserProfileChange>): String =
    "cm_profile_" + UUID.nameUUIDFromBytes((op + changes.joinToString()).toByteArray()).toString().replace("-", "")

internal fun profileChanges(before: UserProfile, current: OnboardingState): List<UserProfileChange> =
    PROFILE_ORDER.zip(typed(current)).mapNotNull { (field, value) ->
        val next = value.trim()
        if (next.isEmpty() || next == before.value(field)) {
            null
        } else {
            UserProfileChange.newBuilder().setField(field).setPrevious(before.value(field)).setValue(next).build()
        }
    }

internal fun partlyNote(values: List<String>, question: String): String {
    val got = OnboardingField.entries.zip(values).filter { it.second.isNotBlank() }.map { it.first.label }
    if (question.isNotBlank()) return question
    return if (got.isEmpty()) {
        "沒聽清楚。可以補上，或直接按「好了，開始」。"
    } else {
        "聽到${got.joinToString("、")}，其他還沒聽清楚。可以補上，或直接按「好了，開始」。"
    }
}

internal fun hostOf(url: String): String =
    runCatching { URI(url.trim()).host }.getOrNull() ?: url.trim()
