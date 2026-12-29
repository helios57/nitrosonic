package io.github.helios57.nitrosonic.companion

import androidx.room.withTransaction
import io.github.helios57.nitrosonic.database.NitrosonicDatabase
import io.github.helios57.nitrosonic.database.entity.BookSettingsEntity
import io.github.helios57.nitrosonic.database.entity.BookmarkEntity
import io.github.helios57.nitrosonic.database.entity.CompanionStateEntity
import io.github.helios57.nitrosonic.database.entity.MediaProgressEntity
import io.github.helios57.nitrosonic.database.entity.ParkedPlacesEntity
import io.github.helios57.nitrosonic.database.entity.PlaceOfferEntity
import io.github.helios57.nitrosonic.database.entity.PlaceSyncEntity
import javax.inject.Inject
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Whose places are on this phone. They belong to whoever is signed in, whether there is a companion or not: it may
 * come later, and the places of one account must never be sent as those of another.
 */
class Accounts @Inject constructor(private val database: NitrosonicDatabase) {

  private val dao get() = database.companionDao()

  /** From now on the places here are [user]'s, if they were nobody's. */
  private suspend fun claim(account: String) = dao.setState(CompanionStateEntity(OWNER, account))

  /** Puts somebody else's places away and brings back [user]'s. */
  internal suspend fun switchTo(user: String) = database.withTransaction {
    val account = accountOf(user)
    val owner = dao.state(OWNER)
    if (owner == account) return@withTransaction
    if (owner != null) {
      dao.unpark(owner)
      Json.encodeToString(collect()).chunked(PART_CHARS).forEachIndexed { part, payload ->
        dao.park(ParkedPlacesEntity(owner, part, payload))
      }
      clear()
      dao.parked(account).takeIf { it.isNotEmpty() }?.let { restore(Json.decodeFromString(it.joinToString(""))) }
      dao.unpark(account)
    }
    claim(account)
  }

  private suspend fun collect() = Parked(
    progress = database.mediaProgressDao().findAll().map {
      Parked.Progress(it.mediaId, it.positionMs, it.isFinished, it.lastPlayedAtEpochMs, it.speed, it.skipSilence, it.gainDb)
    },
    bookmarks = database.bookmarkDao().findAll().map {
      Parked.Mark(it.bookId, it.mediaId, it.positionMs, it.note, it.createdAtEpochMs)
    },
    settings = database.bookSettingsDao().findAll().map { Parked.Settings(it.bookId, it.speed, it.skipSilence) },
    agreed = dao.agreed().map { Parked.Agreed(it.kind, it.id, it.rev, it.atEpochMs, it.state, it.device) },
    offers = dao.offers().map { Parked.Offer(it.bookId, it.device, it.mediaId, it.positionMs, it.bookPositionMs, it.taken, it.atEpochMs) },
    state = dao.allState().filter { it.name in PERSONAL || it.name.startsWith(CLEARED) }.associate { it.name to it.value },
    version = Parked.WITH_SUGGESTIONS,
  )

  private suspend fun clear() {
    dao.clearPlaces()
    dao.clearBookmarks()
    dao.clearSettings()
    dao.clearAgreed()
    dao.clearOffers()
    dao.allState().map { it.name }.filter { it in PERSONAL || it.startsWith(CLEARED) }.forEach { dao.clearState(it) }
  }

  private suspend fun restore(parked: Parked) {
    parked.progress.forEach {
      database.mediaProgressDao().upsert(
        MediaProgressEntity(it.mediaId, it.positionMs, it.finished, it.at, it.speed, it.skipSilence, it.gainDb),
      )
    }
    parked.bookmarks.forEach {
      database.bookmarkDao().insert(
        BookmarkEntity(bookId = it.bookId, mediaId = it.mediaId, positionMs = it.positionMs, note = it.note, createdAtEpochMs = it.createdAt),
      )
    }
    parked.settings.forEach { database.bookSettingsDao().upsert(BookSettingsEntity(it.bookId, it.speed, it.skipSilence)) }
    parked.agreed.forEach { dao.agree(PlaceSyncEntity(it.kind, it.id, it.rev, it.at, it.state, it.device)) }
    parked.offers.forEach { dao.offer(PlaceOfferEntity(it.bookId, it.device, it.mediaId, it.positionMs, it.bookPositionMs, it.taken, it.at)) }
    parked.state.forEach { (name, value) -> dao.setState(CompanionStateEntity(name, value)) }
    // Books were all there was to say no to. It is not taken for a yes to what came later, as in MIGRATION_15_16.
    if (parked.version < Parked.WITH_SUGGESTIONS && OFF in parked.state) {
      listOf(NO_SUGGESTIONS, NO_HISTORY).forEach { dao.setState(CompanionStateEntity(it, YES)) }
    }
  }

  @Serializable
  internal data class Parked(
    val progress: List<Progress>,
    val bookmarks: List<Mark>,
    val settings: List<Settings>,
    val agreed: List<Agreed>,
    val offers: List<Offer>,
    val state: Map<String, String>,
    val version: Int = 1,
  ) {
    companion object {
      const val WITH_SUGGESTIONS = 2
    }

    @Serializable
    data class Progress(
      val mediaId: String,
      val positionMs: Long,
      val finished: Boolean,
      val at: Long,
      val speed: Float,
      val skipSilence: Boolean,
      val gainDb: Float,
    )

    @Serializable data class Mark(val bookId: String, val mediaId: String, val positionMs: Long, val note: String, val createdAt: Long)

    @Serializable data class Settings(val bookId: String, val speed: Float, val skipSilence: Boolean)

    @Serializable data class Agreed(val kind: String, val id: String, val rev: Long, val at: Long, val state: String, val device: String)

    @Serializable
    data class Offer(
      val bookId: String,
      val device: String,
      val mediaId: String,
      val positionMs: Long,
      val bookPositionMs: Long,
      val taken: Boolean,
      val at: Long,
    )
  }

  internal companion object {
    const val OWNER = "owner"
    const val EPOCH = "epoch"
    const val SINCE = "since"
    const val OFF = "off"
    const val LAST = "last"
    const val INSTALL = "install"

    /** [YES] for neither suggestions nor what they need, [NO] once they were switched on again. */
    const val NO_SUGGESTIONS = "no suggestions"

    /** The same for what was played. */
    const val NO_HISTORY = "no history"
    const val YES = "1"
    const val NO = "0"

    /** Whose list of songs the companion was told, at which address, and the state it gave that. */
    const val SONGS = "songs"

    /** Followed by a file: when its place was cleared here. The row that could say so is gone. */
    const val CLEARED = "cleared:"

    /** Android cannot read a row of more than two megabytes. */
    private const val PART_CHARS = 250_000
    private val PERSONAL = setOf(EPOCH, SINCE, OFF, LAST, NO_SUGGESTIONS, NO_HISTORY)

    /** Names mean the same person however they are written: the music server does not tell them apart either. */
    fun accountOf(user: String) = user.trim().lowercase()
  }
}
