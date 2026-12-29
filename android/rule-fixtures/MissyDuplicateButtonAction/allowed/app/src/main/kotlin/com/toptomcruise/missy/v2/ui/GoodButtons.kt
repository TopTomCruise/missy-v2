package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import com.toptomcruise.missy.v2.designsystem.MissyAlertDialog
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyChatContainer
import com.toptomcruise.missy.v2.designsystem.MissyPreviews
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton

enum class SkipAudio { TODAY, EXPIRED }
enum class Mode { A, B }

interface GoodActions {
    fun save()
    fun open(id: String, force: Boolean = false)
}

@Composable
fun DistinctButtons(onStart: () -> Unit, onSkip: () -> Unit) {
    Column {
        PrimaryPillButton("開始使用", onClick = onStart)
        SecondaryPillButton("先跳過", onClick = onSkip)
    }
}

@Composable
fun DistinctArgs(draftId: String, actions: GoodActions) {
    Column {
        PrimaryPillButton("A", onClick = { actions.open("a") })
        SecondaryPillButton("B", onClick = { actions.open("b") })
        SmallPillButton("一般", onClick = { actions.open(draftId, false) })
        SmallPillButton("強制", onClick = { actions.open(draftId, true) })
    }
}

@Composable
fun DistinctReceivers(first: GoodActions, second: GoodActions) {
    Column {
        PrimaryPillButton("第一個", onClick = first::save)
        SecondaryPillButton("第二個", onClick = second::save)
    }
}

@Composable
fun DistinctStateAssign() {
    var open = false
    Column {
        PrimaryPillButton("開", onClick = { open = true })
        SecondaryPillButton("關", onClick = { open = false })
    }
}

@Composable
fun EmptyLambdas() {
    Column {
        PrimaryPillButton("占位一", onClick = {})
        SecondaryPillButton("占位二", onClick = {})
    }
}

@Composable
fun IfElseBranches(primary: Boolean, onOpen: () -> Unit) {
    if (primary) {
        PrimaryPillButton("逐項處理", onClick = onOpen)
    } else {
        SmallPillButton("逐項處理", onClick = onOpen)
    }
}

@Composable
fun T1SkipLikeNestedIfElse(audio: SkipAudio, stack: Boolean, onAlwaysSkip: () -> Unit) {
    if (audio == SkipAudio.EXPIRED) {
        if (stack) {
            SecondaryPillButton("以後都略過", onClick = onAlwaysSkip)
        } else {
            SecondaryPillButton("以後都略過", onClick = onAlwaysSkip)
        }
    } else if (stack) {
        SecondaryPillButton("以後都略過", onClick = onAlwaysSkip)
    } else {
        SecondaryPillButton("以後都略過", onClick = onAlwaysSkip)
    }
}

@Composable
fun WhenBranches(mode: Mode, onAct: () -> Unit) {
    when (mode) {
        Mode.A -> PrimaryPillButton("A", onClick = onAct)
        Mode.B -> SecondaryPillButton("B", onClick = onAct)
    }
}

@Composable
fun EarlyReturnBranch(loading: Boolean, onBack: () -> Unit) {
    if (loading) {
        SecondaryPillButton("取消", onClick = onBack)
        return
    }
    PrimaryPillButton("離開", onClick = onBack)
}

@Composable
fun SiblingNegatedIfs(isEditing: Boolean, onSave: () -> Unit) {
    if (isEditing) {
        PrimaryPillButton("儲存", onClick = onSave)
    }
    if (!isEditing) {
        SecondaryPillButton("送出", onClick = onSave)
    }
}

@Composable
fun SiblingEnumIfs(mode: Mode, onSave: () -> Unit) {
    if (mode == Mode.A) {
        SmallPillButton("甲", onClick = onSave)
    }
    if (mode == Mode.B) {
        SmallPillButton("乙", onClick = onSave)
    }
}

@Composable
fun SiblingNullIfs(draft: String?, onSave: () -> Unit) {
    if (draft == null) {
        SmallPillButton("空", onClick = onSave)
    }
    if (draft != null) {
        SmallPillButton("有", onClick = onSave)
    }
}

@Composable
fun ScrimAndSheetButtonAllowed(onClose: () -> Unit) {
    PrimaryPillButton("關閉外頁", onClick = onClose)
    MissyBottomSheet(
        title = "離開",
        onDismissRequest = onClose,
        actions = {
            SecondaryPillButton("先不要", onClick = onClose)
        },
    ) {}
    MissyChatContainer(onDismissRequest = onClose) {
        SmallPillButton("先不要", onClick = onClose)
    }
    MissyAlertDialog(
        title = "提示",
        confirmLabel = "知道了",
        onConfirm = onClose,
        onDismissRequest = onClose,
    )
}

@Composable
fun DifferentLambdaParams(first: String?, second: String?, actions: GoodActions) {
    first?.let {
        SmallPillButton("開第一筆", onClick = { actions.open(it) })
    }
    second?.let {
        SmallPillButton("開第二筆", onClick = { actions.open(it) })
    }
}

@Composable
fun SuppressedWithReason(onDone: () -> Unit) {
    Column {
        PrimaryPillButton("開始", onClick = onDone)
        // allow-duplicate-button: 頂部與底部入口同時保留，Tom 確認過
        SecondaryPillButton("底部再放一次", onClick = onDone)
    }
}

@Composable
fun SuppressedSameLine(onDone: () -> Unit) {
    Column {
        PrimaryPillButton("開始", onClick = onDone)
        SecondaryPillButton("底部再放一次", onClick = onDone) // allow-duplicate-button: 捲動長頁底部捷徑
    }
}

@MissyPreviews
@Composable
private fun PreviewDuplicates(onDone: () -> Unit) {
    Column {
        PrimaryPillButton("一", onClick = onDone)
        SecondaryPillButton("二", onClick = onDone)
    }
}

object Phases {
    const val Failed = "FAILED"
    const val Quota = "QUOTA"
}

@Composable
fun LocalValConjunctDisjoint(phase: String, empty: Boolean, hasTranscript: Boolean, onOpen: () -> Unit) {
    val cloudFailed = phase == Phases.Failed && !empty
    if (cloudFailed) {
        SecondaryPillButton("看逐字稿", onClick = onOpen)
    }
    if (phase == Phases.Quota && hasTranscript) {
        SecondaryPillButton("看逐字稿", onClick = onOpen)
    }
}
