package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import com.toptomcruise.missy.v2.designsystem.MissyAlertDialog
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton

interface Actions {
    fun save()
    fun open(id: String)
}

@Composable
fun OnboardingScreen(onDone: () -> Unit) {
    Column {
        PrimaryPillButton("開始使用", onClick = onDone)
        SecondaryPillButton("先跳過", onClick = onDone) // expect: MissyDuplicateButtonAction
    }
}

@Composable
fun RefVsLambda(onDone: () -> Unit, actions: Actions) {
    Column {
        PrimaryPillButton("開始使用", onClick = onDone)
        SecondaryPillButton("先跳過", onClick = { onDone() }) // expect: MissyDuplicateButtonAction
        PrimaryPillButton("存檔", onClick = actions::save)
        SmallPillButton("完成", onClick = { actions.save() }) // expect: MissyDuplicateButtonAction
    }
}

@Composable
fun SameArgsAndWhitespace(draftId: String, actions: Actions) {
    Column {
        PrimaryPillButton("開啟", onClick = { actions.open(draftId) })
        SecondaryPillButton("查看", onClick = { /* 註解 */ actions.open(draftId) }) // expect: MissyDuplicateButtonAction
    }
}

@Composable
fun SameStateAssign(setOpen: (Boolean) -> Unit) {
    var open = true
    Column {
        PrimaryPillButton("關閉", onClick = { open = false })
        SecondaryPillButton("取消", onClick = { open = false }) // expect: MissyDuplicateButtonAction
    }
}

@Composable
fun NestedLayoutAndNonReturningIf(showHint: Boolean, onDone: () -> Unit) {
    Column {
        Box {
            PrimaryPillButton("開始", onClick = onDone)
        }
        SecondaryPillButton("跳過", onClick = onDone) // expect: MissyDuplicateButtonAction
    }
    if (showHint) {
        SecondaryPillButton("再試", onClick = onDone) // expect: MissyDuplicateButtonAction
    }
}

@Composable
fun UnrelatedIfConditions(a: Boolean, b: Boolean, onDone: () -> Unit) {
    if (a) {
        PrimaryPillButton("A", onClick = onDone)
    }
    if (!b) {
        SecondaryPillButton("B", onClick = onDone) // expect: MissyDuplicateButtonAction
    }
}

@Composable
fun SameSheetBodyAndActions(onClose: () -> Unit, onSend: () -> Unit) {
    MissyBottomSheet(
        title = "確認",
        onDismissRequest = onClose,
        actions = {
            PrimaryPillButton("送出", onClick = onSend)
        },
    ) {
        SecondaryPillButton("確認送出", onClick = onSend) // expect: MissyDuplicateButtonAction
    }
}

@Composable
fun DialogBothButtonsSame(onDismiss: () -> Unit) {
    MissyAlertDialog( // expect: MissyDuplicateButtonAction
        title = "確認",
        confirmLabel = "好",
        dismissLabel = "取消",
        onConfirm = onDismiss,
        onDismissRequest = onDismiss,
    )
}

@Composable
fun BlankAllowReason(onDone: () -> Unit) {
    Column {
        PrimaryPillButton("開始", onClick = onDone)
        // allow-duplicate-button:   
        SecondaryPillButton("跳過", onClick = onDone) // expect: MissyDuplicateButtonAction
    }
}

@Composable
fun CustomButtonsDuplicate(onBack: () -> Unit, onConnect: () -> Unit) {
    Column {
        T1BackIcon(onClick = onBack)
        T1IconButton("返回上一頁", onClick = onBack) {} // expect: MissyDuplicateButtonAction
        GmailActionButton("連接", onClick = onConnect)
        MoreRow("連接 Gmail", onClick = onConnect) // expect: MissyDuplicateButtonAction
    }
}
