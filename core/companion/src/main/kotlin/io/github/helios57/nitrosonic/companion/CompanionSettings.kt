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

  /** Whether songs are suggested when somebody asks. Not yet while the companion does not know the songs here. */
  val available: Flow<Boolean> = state.map { suggests(it) == true && Accounts.SONGS in it }.distinctUntilChanged()

  /** What the switch shows. Null while there is no companion known that could suggest anything. */
  val suggestions: Flow<Boolean?> = state.map(::suggests).distinctUntilChanged()

  /** Whether what is played is told to the companion. */
  val history: Flow<Boolean> = state.map { suggests(it) == true && it[Accounts.NO_HISTORY] != Accounts.YES }.distinctUntilChanged()

  private fun suggests(state: Map<String, String>): Boolean? = when (state[Accounts.NO_SUGGESTIONS]) {
    Accounts.YES -> false
    null -> if (Accounts.SONGS in state) true else null
    else -> true
  }
}
