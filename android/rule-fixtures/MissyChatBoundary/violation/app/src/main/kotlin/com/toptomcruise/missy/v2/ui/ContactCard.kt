package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.contact.ContactStore

/** 聯絡人卡是共用元件：寫入要走控制器。 */
fun ContactCardRow(store: ContactStore) {
    store.deleteContact("ct_1") // expect: MissyChatBoundary
}
