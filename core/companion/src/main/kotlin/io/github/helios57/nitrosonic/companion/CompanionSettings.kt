package io.github.helios57.nitrosonic.companion

import io.github.helios57.nitrosonic.database.dao.CompanionDao
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** What the settings screen may know about the companion. */
class CompanionSettings @Inject constructor(dao: CompanionDao) {

  private val state: Flow<Map<String, String>> = dao.observeState().map { rows -> rows.associate { it.name to it.value } }

  val enabled: Flow<Boolean> = state.map { Accounts.OFF !in it }.distinctUntilChanged()

  val lastExchangeMs: Flow<Long?> = state.map { it[Accounts.LAST]?.toLongOrNull() }.distinctUntilChanged()

  /** Whether songs are suggested. Null while there is no companion known that could. */
  val suggestions: Flow<Boolean?> = state.map {
    when (it[Accounts.NO_SUGGESTIONS]) {
      Accounts.YES -> false
      null -> if (Accounts.SONGS in it) true else null
      else -> true
    }
  }.distinctUntilChanged()
}
