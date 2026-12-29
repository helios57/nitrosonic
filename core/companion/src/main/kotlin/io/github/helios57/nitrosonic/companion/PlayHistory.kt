package io.github.helios57.nitrosonic.companion

import androidx.room.withTransaction
import io.github.helios57.nitrosonic.database.CredentialStore
import io.github.helios57.nitrosonic.database.NitrosonicDatabase
import io.github.helios57.nitrosonic.database.entity.CompanionStateEntity
import io.github.helios57.nitrosonic.database.entity.HeardSongEntity
import io.github.helios57.nitrosonic.model.SubsonicCredentials
import java.io.IOException
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class StoredPlay(val title: String, val artist: String, val atEpochMs: Long, val skipped: Boolean)

/** @param plays how many there are; [latest] holds only the newest of them. */
data class StoredPlays(val plays: Int, val sinceEpochMs: Long?, val latest: List<StoredPlay>)

/**
 * Tells the companion which music was played, so that its suggestions fit the person. It writes down nothing at all
 * unless there is a companion that suggests songs to whoever is signed in, and that person lets it.
 *
 * Without a network it waits in the database, next to whose it is.
 */
@Singleton
class PlayHistory @Inject internal constructor(
  private val database: NitrosonicDatabase,
  private val credentials: CredentialStore,
  private val session: CompanionSession,
  private val suggestions: Suggestions,
  private val clock: Clock,
) {

  private val dao get() = database.companionDao()

  /** Held while something is on its way, so that nothing arrives after it was deleted there. */
  private val sending = Mutex()

  suspend fun heard(songId: String, beganAtEpochMs: Long, skipped: Boolean) {
    val login = credentials.load() ?: return
    val waiting = database.withTransaction {
      if (!mayRemember(login)) return@withTransaction 0
      val song = dao.songs(listOf(songId)).firstOrNull()?.takeIf { it.id.length <= ID_CHARS } ?: return@withTransaction 0
      dao.addHeard(
        HeardSongEntity(
          account = account(login), songId = songId, atEpochMs = beganAtEpochMs, skipped = skipped,
          title = song.title.take(TEXT_CHARS), artist = song.artistName.orEmpty().take(TEXT_CHARS),
        ),
      )
      dao.heardCount()
    }
    // The app may stay in the background for a whole day of music.
    if (waiting > 0 && waiting % SEND_EVERY == 0) send()
  }

  /** Sends what has not been sent. Stays quiet when that does not work: it is tried again. */
  suspend fun send() = sending.withLock {
    val login = credentials.load() ?: return@withLock
    dao.trimHeard(clock.millis() - KEPT_MS, KEPT)
    if (dao.heard(account(login), 1).isEmpty() || !mayRemember(login)) return@withLock
    session.attempt { client ->
      while (true) {
        val part = dao.heard(account(login), AT_ONCE)
        if (part.isEmpty()) break
        val plays = part.map { Play(it.songId, it.atEpochMs, it.skipped, it.title, it.artist) }
        try {
          session.authorised(client, login) { client.plays(it, PlaysRequest(clock.millis(), plays)) }
        } catch (e: RefusedException) {
          // It will not take these another time either.
          if (e.status != 400 && e.status != 413) throw e
        }
        dao.deleteHeard(part.map { it.row })
      }
    }
  }

  /** What the companion has stored. */
  suspend fun stored(): StoredPlays {
    lateinit var answer: HistoryResponse
    ask { client, key -> answer = client.history(key) }
    return StoredPlays(answer.plays, answer.since, answer.latest.map { StoredPlay(it.title, it.artist, it.at, it.skipped) })
  }

  /** Deletes what the companion has stored, and what was still to be sent. */
  suspend fun delete(): Unit = sending.withLock {
    ask { client, key -> client.deleteHistory(key) }
    val login = credentials.load()
    if (login != null) dao.deleteHeardOf(account(login))
  }

  suspend fun setEnabled(enabled: Boolean) = database.withTransaction {
    dao.setState(CompanionStateEntity(Accounts.NO_HISTORY, if (enabled) Accounts.NO else Accounts.YES))
    if (!enabled) dao.clearHeard()
  }

  /** Sends what is left, and leaves nothing behind whether that worked or not. */
  suspend fun beforeSignOut() {
    try {
      send()
    } finally {
      withContext(NonCancellable) { dao.clearHeard() }
    }
  }

  /** Runs [block] while nothing is on its way. */
  internal suspend fun <T> whileQuiet(block: suspend () -> T): T = sending.withLock { block() }

  private suspend fun mayRemember(login: SubsonicCredentials) =
    dao.state(Accounts.NO_HISTORY) != Accounts.YES && suggestions.areKnownFor(login)

  private suspend fun ask(block: suspend (CompanionClient, String) -> Unit) {
    val login = credentials.load() ?: throw IOException("Nobody is signed in")
    val outcome = session.attempt { client -> session.authorised(client, login) { block(client, it) } }
    if (outcome != SyncOutcome.DONE) throw IOException("The companion did not answer: $outcome")
  }

  /** With the address: the same name at another server is somebody else, or at least other songs. */
  private fun account(login: SubsonicCredentials) = Accounts.accountOf(login.username) + "@" + login.baseUrl

  private companion object {
    const val SEND_EVERY = 10
    const val AT_ONCE = 500
    const val KEPT = 10_000

    /** As long as the companion keeps them. */
    const val KEPT_MS = 365 * 86_400_000L
    const val ID_CHARS = 300
    const val TEXT_CHARS = 500
  }
}
