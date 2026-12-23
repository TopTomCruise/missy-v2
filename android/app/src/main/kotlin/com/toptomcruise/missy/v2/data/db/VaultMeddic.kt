package com.toptomcruise.missy.v2.data.db

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow

/** 票 #411：任何一題有變化，商機頁的 MEDDIC 就重算。 */
fun Vault.allPendingFlow(): Flow<List<Pending_question>> =
    db.vaultQueries.selectAllPendingQuestions().asFlow().mapToList(Dispatchers.IO)
