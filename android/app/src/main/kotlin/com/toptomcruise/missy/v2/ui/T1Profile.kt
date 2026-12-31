package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.data.profile.MAX_PROFILE_CHARS
import com.toptomcruise.missy.v2.designsystem.MissyAlertDialog
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRecordingDialog
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.RecordingColors
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.noOrphan
import java.util.Locale

/** 票 #495：對話裡的「Missy 記得你什麼」。名字可能聽成同音字，所以卡上一定能直接改字。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatProfileCard(entryId: String, card: ChatProfileCardView, canAct: Boolean, online: Boolean, actions: T1Actions) {
    BrandCard(modifier = Modifier.testTag("chat-profile:$entryId")) {
        // 下面接著註記時，那一段自己有上下留白。
        val bottom = if (card.note == null) 16.dp else 4.dp
        Column(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = bottom),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            Text("Missy 記得你什麼", style = MissyType.titleRow, color = MissyColors.textPrimary, modifier = Modifier.semantics { heading() })
            if (card.rows.isEmpty()) Meta("還沒有記下任何事。")
            card.rows.forEach { (label, value) ->
                Column(Modifier.semantics(mergeDescendants = true) {}) {
                    Meta(label)
                    Body(value, modifier = Modifier.testTag("chat-profile-value:$entryId:$label"))
                }
            }
            card.pending.forEach { Body(it) }
            if (card.entries || card.canDiscard) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (card.entries) {
                        SmallPillButton(
                            "改內容",
                            onClick = actions::openProfileEditor,
                            enabled = canAct,
                            modifier = Modifier.testTag("profile-edit:$entryId"),
                        )
                        SmallPillButton(
                            "用說的",
                            onClick = actions::startProfileRecording,
                            enabled = canAct && online,
                            modifier = Modifier.testTag("profile-record:$entryId"),
                        )
                    }
                    if (card.canDiscard) {
                        SmallPillButton(
                            "刪掉錄音",
                            onClick = { actions.discardProfileRecording(entryId) },
                            enabled = canAct,
                            modifier = Modifier.testTag("profile-discard:$entryId"),
                        )
                    }
                }
            }
        }
        ChatCardFooter(entryId, card.note, card.canUndo, canAct, actions)
    }
}

/** 欄位上方的字；卡片用短的那一組（[PROFILE_FIELDS]）。 */
private val EDITOR_LABELS = listOf("公司", "賣什麼", "哪種客戶最適合你們", "其他")

/** 示意稿 Home_edit：四欄直接改字；有沒存的字時關閉要先問。 */
@Composable
internal fun ProfileEditorSheet(editor: ProfileEditorView, actions: T1Actions) =
    ProfileEditorSheet(editor, actions::closeProfileEditor, actions::saveProfile)

@Composable
internal fun ProfileEditorSheet(editor: ProfileEditorView, onClose: () -> Unit, onSave: (List<String>) -> Unit) {
    var company by rememberSaveable(editor.token) { mutableStateOf(editor.values[0]) }
    var sells by rememberSaveable(editor.token) { mutableStateOf(editor.values[1]) }
    var target by rememberSaveable(editor.token) { mutableStateOf(editor.values[2]) }
    var other by rememberSaveable(editor.token) { mutableStateOf(editor.values[3]) }
    var asking by rememberSaveable(editor.token) { mutableStateOf(false) }
    val values = listOf(company, sells, target, other)
    val length = values.sumOf { it.trim().codePointCount(0, it.trim().length) }
    val dirty = values != editor.values
    MissyBottomSheet(
        title = "Missy 記住的",
        onDismissRequest = onClose,
        onBlockedDismiss = if (dirty) ({ asking = true }) else null,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            Meta("名字或公司可能同音不同字，直接改。改完按儲存。")
            val set = listOf<(String) -> Unit>({ company = it }, { sells = it }, { target = it }, { other = it })
            EDITOR_LABELS.forEachIndexed { index, label ->
                Meta(label)
                T1Input(
                    value = values[index],
                    onValueChange = set[index],
                    readOnly = editor.busy,
                    modifier = Modifier.fillMaxWidth().testTag("profile-input:$index").semantics { contentDescription = label },
                )
            }
            if (length > MAX_PROFILE_CHARS) {
                Body("合計最多 2,000 字，現在 ${String.format(Locale.US, "%,d", length)} 字，請縮短。", modifier = Modifier.testTag("profile-too-long"))
            }
            editor.error?.let { Body(it, modifier = Modifier.testTag("profile-error")) }
            if (!editor.online) Meta("沒有網路，連上後再試")
            PrimaryPillButton(
                if (editor.busy) "儲存中…" else "儲存",
                onClick = { onSave(values) },
                modifier = Modifier.fillMaxWidth().testTag("profile-save"),
                enabled = editor.online && !editor.busy && dirty && length <= MAX_PROFILE_CHARS,
                fill = true,
            )
        }
    }
    if (asking) {
        MissyAlertDialog(
            title = "要放棄變更嗎？",
            confirmLabel = "放棄變更",
            onConfirm = onClose,
            onDismissRequest = { asking = false },
            dismissLabel = "繼續編輯",
        )
    }
}

/** 示意稿 Q_recording：微暗收音畫面。說完按「說完了」；✕ 是不要這段。 */
@Composable
internal fun ProfileRecordingScreen(recorder: ProfileRecorderView, actions: T1Actions) =
    ProfileRecordingScreen(recorder, actions::cancelProfileRecording, actions::finishProfileRecording)

/** [hint]＝「可以說：…」那一句；問卷裡按單一題的麥克風時只提那一題。 */
@Composable
internal fun ProfileRecordingScreen(
    recorder: ProfileRecorderView,
    onCancel: () -> Unit,
    onFinish: () -> Unit,
    hint: String = "可以說：公司、賣什麼、哪種客戶最適合你們。",
) {
    MissyRecordingDialog(onDismissRequest = onCancel) {
        Column(
            Modifier.fillMaxSize().background(RecordingColors.background).systemBarsPadding().testTag("profile-recording"),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp)) {
                T1IconButton(
                    if (recorder.processing) "收起" else "取消錄音",
                    onCancel,
                    modifier = Modifier.align(Alignment.CenterStart).testTag("profile-record-cancel"),
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = null, tint = RecordingColors.textPrimary)
                }
                if (!recorder.processing) {
                    Row(
                        Modifier.align(Alignment.Center),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(Modifier.size(8.dp).background(RecordingColors.record, CircleShape))
                        T1Text("錄音中", MissyType.label, RecordingColors.textPrimary)
                    }
                }
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            ) {
                if (recorder.processing) {
                    MissyMark(64.dp, MissyMood.Idle)
                    Centered("正在聽懂…", MissyType.titleSection, RecordingColors.textPrimary)
                    Centered("把剛剛說的收進公司資料", MissyType.meta, RecordingColors.textSecondary)
                } else {
                    WaveBars(recorder.levels, silenced = false)
                    val seconds = recorder.elapsedMs / 1000
                    Centered(
                        String.format(Locale.US, "%02d:%02d", seconds / 60, seconds % 60),
                        MissyType.displayTimer,
                        RecordingColors.textPrimary,
                    )
                    Centered(hint, MissyType.body, RecordingColors.textPrimary)
                    Centered("收音中，只會用來整理這件事。", MissyType.meta, RecordingColors.textSecondary)
                }
            }
            if (!recorder.processing) {
                Column(
                    Modifier
                        .padding(bottom = 16.dp)
                        .heightIn(min = MissySizes.minTouch)
                        .clickable(role = Role.Button, onClickLabel = "說完了", onClick = onFinish)
                        .testTag("profile-record-stop"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(Modifier.size(64.dp).background(RecordingColors.stopButton, CircleShape), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(20.dp).background(RecordingColors.background, RoundedCornerShape(4.dp)))
                    }
                    T1Text("說完了", MissyType.meta, RecordingColors.textSecondary)
                }
            }
        }
    }
}

@Composable
private fun Centered(text: String, style: androidx.compose.ui.text.TextStyle, color: androidx.compose.ui.graphics.Color) {
    Text(noOrphan(text), style = style, color = color, textAlign = TextAlign.Center)
}
