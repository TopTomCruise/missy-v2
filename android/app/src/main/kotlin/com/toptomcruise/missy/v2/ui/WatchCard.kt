package com.toptomcruise.missy.v2.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.UpdateWatchRequest
import com.toptomcruise.missy.v2.WatchKind
import com.toptomcruise.missy.v2.WatchRule
import com.toptomcruise.missy.v2.WatchState
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyFoldContainer
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.noOrphan
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

/** 幫我盯著卡片的純文字格式化（與核定稿 `design/watch-for-me-1225b.html` 一致）。 */
object WatchCardDisplay {
    val DAY_OPTIONS = listOf(1, 3, 5, 7, 14)
    val TIME_OPTIONS = listOf("7:30", "9:00", "12:00", "18:00")

    fun header(watch: WatchRule): String =
        if (watch.dealName.isNotBlank()) "${watch.brandName}・${watch.dealName}" else watch.brandName

    fun summary(watch: WatchRule): String = when (watch.kind) {
        WatchKind.WATCH_KIND_QUIET_DAYS -> "${numberWithUnit(watch.quietDays, "天")}沒有新往來，就提醒你"
        WatchKind.WATCH_KIND_AT_TIME -> {
            val day = formatShortDate(watch.targetDate)
            val time = watch.timeOfDay.ifBlank { "7:30" }
            val what = watch.reminderText.ifBlank { "看一下這一家" }
            "$day $time，提醒你$what"
        }
        WatchKind.WATCH_KIND_MAIL_REPLY -> if (watch.anySender) "這家任何人回信都會告訴你" else "${watch.contactLabel.ifBlank { "對方回信" }}，就馬上告訴你"
        WatchKind.WATCH_KIND_MEETING_CHANGED -> "會議改時間或取消，就馬上告訴你"
        else -> watch.reminderText.ifBlank { "追蹤中" }
    }

    fun footer(watch: WatchRule): String = when (watch.kind) {
        WatchKind.WATCH_KIND_AT_TIME -> "提醒完就結束"
        else -> if (watch.expiresOn.isNotBlank()) "盯到 ${formatMonthDay(watch.expiresOn)}" else "盯 ${numberWithUnit(30, "天")}"
    }

    fun formatMonthDay(iso: String): String {
        val date = runCatching { LocalDate.parse(iso) }.getOrNull() ?: return iso
        return "${numberWithUnit(date.monthValue, "月")} ${numberWithUnit(date.dayOfMonth, "日")}"
    }

    fun formatShortDate(iso: String): String {
        val date = runCatching { LocalDate.parse(iso) }.getOrNull() ?: return iso
        return "${date.monthValue}/${date.dayOfMonth} ${weekdayLabel(date.dayOfWeek)}"
    }

    private fun weekdayLabel(day: DayOfWeek): String = when (day) {
        DayOfWeek.MONDAY -> "週一"
        DayOfWeek.TUESDAY -> "週二"
        DayOfWeek.WEDNESDAY -> "週三"
        DayOfWeek.THURSDAY -> "週四"
        DayOfWeek.FRIDAY -> "週五"
        DayOfWeek.SATURDAY -> "週六"
        DayOfWeek.SUNDAY -> "週日"
    }

    fun endDateChoices(today: LocalDate): List<String> =
        listOf(today.plusDays(14), today.plusDays(30), today.plusDays(60)).map { it.toString() }

    fun targetDateChoices(today: LocalDate): List<String> =
        listOf(today.plusDays(1), today.plusDays(2), today.plusDays(3)).map { it.toString() }

    fun normalizeTime(raw: String): String {
        val parts = raw.split(":")
        if (parts.size != 2) return raw
        val h = parts[0].toIntOrNull() ?: return raw
        val m = parts[1].toIntOrNull() ?: return raw
        return "%02d:%02d".format(h, m)
    }

    fun displayTime(raw: String): String {
        val parts = raw.split(":")
        if (parts.size != 2) return raw
        val h = parts[0].toIntOrNull() ?: return raw
        val m = parts[1].toIntOrNull() ?: return raw
        return "%d:%02d".format(h, m)
    }
}

/**
 * 幫我盯著共用卡片（票 #434）：對話與商機頁同一張。
 * [solo] = true 時省略字標與品牌／商機列（商機頁「Missy 在盯」用）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WatchCard(
    watch: WatchRule,
    solo: Boolean = false,
    initiallyExpanded: Boolean = false,
    enabled: Boolean = true,
    onUpdate: (UpdateWatchRequest) -> Unit,
    onStop: () -> Unit,
    onResume: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (watch.state == WatchState.WATCH_STATE_STOPPED) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.row))
                .background(MissyColors.raised.copy(alpha = 0.85f))
                .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x8)
                .testTag("watch-stopped:${watch.watchId}"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(noOrphan("不盯了"), style = MissyType.body, color = MissyColors.textPrimary)
            SmallPillButton(
                text = "復原",
                onClick = onResume,
                enabled = enabled,
                modifier = Modifier.testTag("watch-resume:${watch.watchId}"),
            )
        }
        return
    }
    if (watch.state == WatchState.WATCH_STATE_UNDONE) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.row))
                .background(MissyColors.raised.copy(alpha = 0.85f))
                .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x12)
                .testTag("watch-undone:${watch.watchId}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(noOrphan("不盯了"), style = MissyType.body, color = MissyColors.textSecondary)
        }
        return
    }

    var expanded by remember(watch.watchId) { mutableStateOf(initiallyExpanded) }
    val today = remember { LocalDate.now() }
    val context = LocalContext.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
            .padding(MissySpacing.x16)
            .testTag("watch-card:${watch.watchId}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MissySizes.minTouch)
                .clickable(role = Role.Button) { expanded = !expanded }
                .semantics { stateDescription = if (expanded) "已展開" else "可點開修改" }
                .testTag("watch-hit:${watch.watchId}"),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            if (!solo) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                ) {
                    BrandMonogram(watch.brandName.take(1).ifBlank { "?" }, 40)
                    Text(
                        noOrphan(WatchCardDisplay.header(watch)),
                        style = MissyType.meta,
                        color = MissyColors.textSecondary,
                    )
                }
            }
            Text(
                noOrphan(WatchCardDisplay.summary(watch)),
                style = MissyType.titleSection,
                color = MissyColors.textPrimary,
            )
        }

        MissyFoldContainer(expanded = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = MissySpacing.x12)
                    .testTag("watch-edit:${watch.watchId}"),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                when (watch.kind) {
                    WatchKind.WATCH_KIND_QUIET_DAYS -> {
                        WatchOptionGroup("幾天沒動靜") {
                            WatchCardDisplay.DAY_OPTIONS.forEach { days ->
                                WatchChoiceChip(
                                    label = numberWithUnit(days, "天"),
                                    selected = watch.quietDays == days,
                                    enabled = enabled,
                                    onClick = {
                                        onUpdate(
                                            UpdateWatchRequest.newBuilder()
                                                .setBaseRevision(watch.revision)
                                                .setKind(WatchKind.WATCH_KIND_QUIET_DAYS)
                                                .setQuietDays(days)
                                                .setExpiresOn(watch.expiresOn)
                                                .build(),
                                        )
                                    },
                                )
                            }
                        }
                        WatchEndDateGroup(watch, today, enabled, context, onUpdate)
                    }
                    WatchKind.WATCH_KIND_AT_TIME -> {
                        val dateChoices = (listOf(watch.targetDate) + WatchCardDisplay.targetDateChoices(today))
                            .filter { it.isNotBlank() }.distinct().take(3).sorted()
                        WatchOptionGroup("哪一天") {
                            dateChoices.forEach { iso ->
                                WatchChoiceChip(
                                    label = WatchCardDisplay.formatShortDate(iso),
                                    selected = watch.targetDate == iso,
                                    enabled = enabled,
                                    onClick = {
                                        onUpdate(
                                            UpdateWatchRequest.newBuilder()
                                                .setBaseRevision(watch.revision)
                                                .setKind(WatchKind.WATCH_KIND_AT_TIME)
                                                .setTargetDate(iso)
                                                .setTimeOfDay(watch.timeOfDay)
                                                .build(),
                                        )
                                    },
                                )
                            }
                            WatchChoiceChip(
                                label = "選日期",
                                selected = false,
                                enabled = enabled,
                                onClick = {
                                    val base = runCatching { LocalDate.parse(watch.targetDate) }.getOrDefault(today.plusDays(1))
                                    DatePickerDialog(context, { _, y, m, d ->
                                        val picked = LocalDate.of(y, m + 1, d).toString()
                                        onUpdate(
                                            UpdateWatchRequest.newBuilder()
                                                .setBaseRevision(watch.revision)
                                                .setKind(WatchKind.WATCH_KIND_AT_TIME)
                                                .setTargetDate(picked)
                                                .setTimeOfDay(watch.timeOfDay)
                                                .build(),
                                        )
                                    }, base.year, base.monthValue - 1, base.dayOfMonth).show()
                                },
                            )
                        }
                        WatchOptionGroup("幾點") {
                            val currentTime = WatchCardDisplay.displayTime(watch.timeOfDay.ifBlank { "7:30" })
                            WatchCardDisplay.TIME_OPTIONS.forEach { time ->
                                WatchChoiceChip(
                                    label = time,
                                    selected = currentTime == time,
                                    enabled = enabled,
                                    onClick = {
                                        onUpdate(
                                            UpdateWatchRequest.newBuilder()
                                                .setBaseRevision(watch.revision)
                                                .setKind(WatchKind.WATCH_KIND_AT_TIME)
                                                .setTargetDate(watch.targetDate)
                                                .setTimeOfDay(WatchCardDisplay.normalizeTime(time))
                                                .build(),
                                        )
                                    },
                                )
                            }
                            WatchChoiceChip(
                                label = "選時間",
                                selected = false,
                                enabled = enabled,
                                onClick = {
                                    val base = runCatching { LocalTime.parse(WatchCardDisplay.normalizeTime(watch.timeOfDay.ifBlank { "7:30" })) }
                                        .getOrDefault(LocalTime.of(9, 0))
                                    TimePickerDialog(context, { _, h, m ->
                                        onUpdate(
                                            UpdateWatchRequest.newBuilder()
                                                .setBaseRevision(watch.revision)
                                                .setKind(WatchKind.WATCH_KIND_AT_TIME)
                                                .setTargetDate(watch.targetDate)
                                                .setTimeOfDay("%02d:%02d".format(h, m))
                                                .build(),
                                        )
                                    }, base.hour, base.minute, true).show()
                                },
                            )
                        }
                    }
                    WatchKind.WATCH_KIND_MAIL_REPLY, WatchKind.WATCH_KIND_MEETING_CHANGED -> {
                        val replyLabel = if (watch.anySender) "這家任何人回信" else watch.contactLabel.ifBlank { "對方回信" }
                        WatchOptionGroup("發生什麼") {
                            WatchChoiceChip(
                                label = replyLabel,
                                selected = watch.kind == WatchKind.WATCH_KIND_MAIL_REPLY,
                                enabled = enabled,
                                onClick = {
                                    onUpdate(
                                        UpdateWatchRequest.newBuilder()
                                            .setBaseRevision(watch.revision)
                                            .setKind(WatchKind.WATCH_KIND_MAIL_REPLY)
                                            .setContactLabel(replyLabel)
                                            .setExpiresOn(watch.expiresOn)
                                            .build(),
                                    )
                                },
                            )
                            WatchChoiceChip(
                                label = "會議改時間或取消",
                                selected = watch.kind == WatchKind.WATCH_KIND_MEETING_CHANGED,
                                enabled = enabled,
                                onClick = {
                                    onUpdate(
                                        UpdateWatchRequest.newBuilder()
                                            .setBaseRevision(watch.revision)
                                            .setKind(WatchKind.WATCH_KIND_MEETING_CHANGED)
                                            .setExpiresOn(watch.expiresOn)
                                            .build(),
                                    )
                                },
                            )
                        }
                        WatchEndDateGroup(watch, today, enabled, context, onUpdate)
                    }
                    else -> Unit
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = MissySpacing.x12),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                noOrphan(WatchCardDisplay.footer(watch)),
                style = MissyType.meta,
                color = MissyColors.textSecondary,
            )
            SmallPillButton(
                text = "停掉",
                onClick = onStop,
                enabled = enabled,
                modifier = Modifier.testTag("watch-stop:${watch.watchId}"),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WatchEndDateGroup(
    watch: WatchRule,
    today: LocalDate,
    enabled: Boolean,
    context: android.content.Context,
    onUpdate: (UpdateWatchRequest) -> Unit,
) {
    WatchOptionGroup("盯到哪天") {
        val endChoices = (listOf(watch.expiresOn) + WatchCardDisplay.endDateChoices(today))
            .filter { it.isNotBlank() }.distinct().take(3).sorted()
        endChoices.forEach { iso ->
            WatchChoiceChip(
                label = WatchCardDisplay.formatMonthDay(iso),
                selected = watch.expiresOn == iso,
                enabled = enabled,
                onClick = {
                    onUpdate(
                        UpdateWatchRequest.newBuilder()
                            .setBaseRevision(watch.revision)
                            .setKind(watch.kind)
                            .setQuietDays(watch.quietDays)
                            .setContactLabel(watch.contactLabel)
                            .setExpiresOn(iso)
                            .build(),
                    )
                },
            )
        }
        WatchChoiceChip(
            label = "選日期",
            selected = false,
            enabled = enabled,
            onClick = {
                val base = runCatching { LocalDate.parse(watch.expiresOn) }.getOrDefault(today.plusDays(30))
                DatePickerDialog(context, { _, y, m, d ->
                    onUpdate(
                        UpdateWatchRequest.newBuilder()
                            .setBaseRevision(watch.revision)
                            .setKind(watch.kind)
                            .setQuietDays(watch.quietDays)
                            .setContactLabel(watch.contactLabel)
                            .setExpiresOn(LocalDate.of(y, m + 1, d).toString())
                            .build(),
                    )
                }, base.year, base.monthValue - 1, base.dayOfMonth).show()
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WatchOptionGroup(label: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        Text(label, style = MissyType.meta, color = MissyColors.textSecondary)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            content()
        }
    }
}

@Composable
private fun WatchChoiceChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val bg = if (selected) MissyColors.textPrimary else MissyColors.raised
    val fg = if (selected) MissyColors.textInverse else MissyColors.textPrimary
    val borderColor = if (selected) MissyColors.textPrimary else MissyColors.borderStrong
    Row(
        modifier = Modifier
            .heightIn(min = MissySizes.minTouch)
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .border(1.5.dp, borderColor, RoundedCornerShape(999.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MissyType.meta, color = if (enabled) fg else MissyColors.textSecondary)
    }
}

/** 商機頁的「Missy 在盯」區段：沒有在盯就不出現（照核定稿 §3）。 */
@Composable
fun DealWatchSection(
    dealId: String,
    watches: List<WatchRule>,
    online: Boolean,
    onUpdate: (String, UpdateWatchRequest) -> Unit,
    onStop: (String) -> Unit,
    onResume: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val items = watches.filter {
        it.dealId == dealId && (it.state == WatchState.WATCH_STATE_ACTIVE || it.state == WatchState.WATCH_STATE_STOPPED)
    }
    if (items.isEmpty()) return
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = MissySpacing.x16)
            .testTag("deal-watch-section"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Text("Missy 在盯", style = MissyType.titleSection, color = MissyColors.textPrimary)
        items.forEach { watch ->
            WatchCard(
                watch = watch,
                solo = true,
                enabled = online,
                onUpdate = { req -> onUpdate(watch.watchId, req) },
                onStop = { onStop(watch.watchId) },
                onResume = { onResume(watch.watchId) },
            )
        }
    }
}
