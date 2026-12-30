package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.data.chat.PhoneMask

private const val PHONE_NOT_KEPT = "號碼沒有存進待辦，要留的話跟我說加到誰的聯絡人。"

/** [said]＝這一次打的那句。 */
internal fun unmaskPlan(response: ChatTurnResponse, mask: PhoneMask, said: String): ChatTurnResponse {
    val lost = if (numberNotKept(response, mask.mask(said))) PHONE_NOT_KEPT else ""
    val done = response.doneReply.let { if (it.isBlank()) "" else mask.unmask(it) + lost }
    val plan = response.toBuilder()
        .setReply(mask.unmask(response.reply) + lost)
        .setDoneReply(done)
        .setNotes(mask.unmask(response.notes) + lost)
    if (response.hasFile()) plan.setFile(response.file.toBuilder().setReply(mask.unmask(response.file.reply)))
    response.pointsList.forEachIndexed { index, point -> plan.setPoints(index, point.toBuilder().setText(mask.unmask(point.text))) }
    response.optionsList.forEachIndexed { index, option ->
        if (option.hasLabel()) plan.setOptions(index, option.toBuilder().setLabel(mask.unmask(option.label)))
    }
    response.actionsList.forEachIndexed { index, action ->
        if (action.hasBrandCreate()) {
            val name = mask.unmask(action.brandCreate.displayName)
            plan.setActions(index, action.toBuilder().setBrandCreate(action.brandCreate.toBuilder().setDisplayName(name)))
        }
        if (action.hasBrandRename()) {
            val name = mask.unmask(action.brandRename.displayName)
            plan.setActions(index, action.toBuilder().setBrandRename(action.brandRename.toBuilder().setDisplayName(name)))
        }
        if (action.hasDealCreate()) {
            val name = mask.unmask(action.dealCreate.shortName)
            plan.setActions(index, action.toBuilder().setDealCreate(action.dealCreate.toBuilder().setShortName(name)))
        }
        if (action.hasTodoAdd()) {
            val wanted = action.todoAdd
            // 待辦不存號碼（票 #375）：代號不換回，改寫成「電話」才送雲端。
            val restored = wanted.toBuilder().setText(PhoneMask.withoutNumbers(wanted.text)).setDealName(mask.unmask(wanted.dealName))
            plan.setActions(index, action.toBuilder().setTodoAdd(restored))
        }
        if (action.hasTodoChangeDue()) {
            val wanted = action.todoChangeDue
            plan.setActions(index, action.toBuilder().setTodoChangeDue(wanted.toBuilder().setText(PhoneMask.withoutNumbers(wanted.text))))
        }
        // 票 #495：自我介紹裡的號碼照原樣記。
        if (action.hasProfileUpdate()) {
            val wanted = action.profileUpdate.toBuilder()
            action.profileUpdate.changesList.forEachIndexed { at, change ->
                wanted.setChanges(at, change.toBuilder().setPrevious(mask.unmask(change.previous)).setValue(mask.unmask(change.value)))
            }
            plan.setActions(index, action.toBuilder().setProfileUpdate(wanted))
        }
        if (action.hasContactCreate()) {
            val said = action.contactCreate
            val restored = said.toBuilder()
                .setName(mask.unmask(said.name))
                .setEmail(mask.unmask(said.email))
                .setTitle(mask.unmask(said.title))
                .setLineName(mask.unmask(said.lineName))
                .setCompany(mask.unmask(said.company))
                .clearPhones()
                .addAllPhones(said.phonesList.map(mask::unmask))
            plan.setActions(index, action.toBuilder().setContactCreate(restored))
        }
    }
    return plan.build()
}

/** 這次要記待辦、而他打的號碼沒有一起加進某位聯絡人：要跟他說一聲。 */
private fun numberNotKept(response: ChatTurnResponse, said: String): Boolean {
    val todos = response.actionsList.filter(ChatAction::hasTodoAdd)
    if (todos.isEmpty()) return false
    val saved = response.actionsList.filter(ChatAction::hasContactCreate).flatMap { it.contactCreate.phonesList }
    return (PhoneMask.codes(said) + todos.flatMap { PhoneMask.codes(it.todoAdd.text) } - saved.toSet()).isNotEmpty()
}
