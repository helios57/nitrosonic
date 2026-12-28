package io.github.helios57.nitrosonic.database

import io.github.helios57.nitrosonic.database.dao.CompanionDao
import io.github.helios57.nitrosonic.database.entity.PlaceOfferEntity
import java.time.Clock
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Another place in a book, from the last time two devices were at different ones. */
class PlaceOffers @Inject constructor(private val dao: CompanionDao, private val clock: Clock) {

  fun forBook(bookId: String): Flow<PlaceOfferEntity?> =
    dao.observeOffer(bookId).map { offer -> offer?.takeIf { clock.millis() - it.atEpochMs < KEPT_MS } }

  suspend fun withdraw(bookId: String) = dao.withdraw(bookId)

  private companion object {
    const val KEPT_MS = 7 * 24 * 60 * 60_000L
  }
}
