package io.github.helios57.nitrosonic.companion

import androidx.room.withTransaction
import io.github.helios57.nitrosonic.database.CredentialStore
import io.github.helios57.nitrosonic.database.MirrorMapper
import io.github.helios57.nitrosonic.database.NitrosonicDatabase
import io.github.helios57.nitrosonic.database.entity.CompanionStateEntity
import io.github.helios57.nitrosonic.database.entity.MusicSongRow
import io.github.helios57.nitrosonic.database.entity.ToldSongEntity
import io.github.helios57.nitrosonic.model.Song
import io.github.helios57.nitrosonic.model.SubsonicCredentials
import java.io.IOException
import java.time.Clock
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Which way the suggestions should lean. */
enum class Direction { CALMER, LIVELIER }

/** @param because the songs asked about it is closest to, the closest first. */
data class SuggestedSong(val song: Song, val because: List<String>)

/** @param ready false while the companion is still comparing the songs, and may have more to say later. */
data class SuggestedSongs(val songs: List<SuggestedSong>, val ready: Boolean)

/**
 * Songs that go with others, as the companion sees it. It has no login at the music server, so it is told which music
 * this person has: all of it once, and what changed after that. Books are never mentioned.
 */
@Singleton
class Suggestions @Inject internal constructor(
  private val database: NitrosonicDatabase,
  private val credentials: CredentialStore,
  private val session: CompanionSession,
  private val clock: Clock,
) {

  private val dao get() = database.companionDao()
  private val telling = Mutex()

  /** The server whose companion knows nothing of suggestions yet, and when it said so. */
  @Volatile private var without: Pair<String, Long>? = null

  /**
   * Null when there is nobody to ask: no companion, one from before suggestions, nobody signed in, switched off, or
   * no music among [seeds]. A companion that is there and does not answer is an [IOException].
   *
   * @param leaveOut songs that are not wanted this time, beside the [seeds] themselves.
   */
  suspend fun suggest(
    seeds: List<String>,
    list: String?,
    direction: Direction? = null,
    count: Int = 10,
    leaveOut: List<String> = emptyList(),
  ): SuggestedSongs? =
    withContext(Dispatchers.Default) {
      val login = credentials.load() ?: return@withContext null
      if (!mayAsk(login)) return@withContext null
      val music = music()
      val here = music.mapTo(HashSet()) { it.id }
      val from = seeds.distinct().filter { it in here }.take(SEEDS)
      if (from.isEmpty()) return@withContext null
      val unwanted = (leaveOut.filter { it in here } + dao.musicRated(THUMB_DOWN)).distinct().take(LEFT_OUT)
      val request = SuggestRequest(from, list, unwanted, direction?.name?.lowercase(), count)

      var answer: SuggestResponse? = null
      val outcome = attempt(login) { client ->
        val told = tell(client, login, music, lost = null)
        answer = session.authorised(client, login, { mayAsk(login) }) { client.suggest(it, request) }
        if (answer?.state != told) {
          tell(client, login, music, lost = told)
          answer = session.authorised(client, login, { mayAsk(login) }) { client.suggest(it, request) }
        }
      }
      if (outcome != SyncOutcome.DONE) {
        if (outcome in NOBODY || told()?.isFor(login) != true) return@withContext null
        throw IOException("The companion did not answer: $outcome")
      }
      answer?.let { songsOf(it, here - from.toSet() - unwanted.toSet()) }
    }

  /** Tells the companion about the music here if it never was. From then on it is known that there is one to ask. */
  suspend fun prepare() = withContext(Dispatchers.Default) {
    val login = credentials.load() ?: return@withContext
    val told = told()
    if (told?.isFor(login) == true) return@withContext
    if (told != null) {
      database.withTransaction {
        dao.clearState(Accounts.SONGS)
        dao.untellAllSongs()
      }
    }
    if (!mayAsk(login)) return@withContext
    val music = music()
    if (music.isEmpty()) return@withContext
    val outcome = attempt(login) { tell(it, login, music, lost = null) }
    // Switched on again, but there is nobody any more: then nothing here speaks of it.
    val nobody = outcome == SyncOutcome.NO_COMPANION || outcome == SyncOutcome.DONE && told() == null
    if (nobody && dao.state(Accounts.NO_SUGGESTIONS) == Accounts.NO) dao.clearState(Accounts.NO_SUGGESTIONS)
  }

  private suspend fun attempt(login: SubsonicCredentials, block: suspend (CompanionClient) -> Unit) = session.attempt { client ->
    try {
      block(client)
    } catch (e: RefusedException) {
      if (e.status != 404) throw e
      without = login.baseUrl to clock.millis()
    }
  }

  private suspend fun music() = dao.musicSongs().filter { it.id.length <= ID_CHARS }.take(SONGS)

  private suspend fun songsOf(answer: SuggestResponse, allowed: Set<String>): SuggestedSongs {
    val found = answer.songs.filter { it.id in allowed }
    val songs = database.browseDao().songsByIds(found.map { it.id }).associateBy { it.id }
    return SuggestedSongs(found.mapNotNull { s -> songs[s.id]?.let { SuggestedSong(MirrorMapper.song(it), s.because) } }, answer.ready)
  }

  /** @param yes whether [song] belongs into [list]; null takes the last answer back. */
  suspend fun answer(list: String, song: Song, yes: Boolean?) {
    val login = credentials.load()
    val request = AnswerRequest(list, song.id, yes, song.title.take(TEXT_CHARS), song.artistName.orEmpty().take(TEXT_CHARS))
    val outcome = when {
      login == null -> SyncOutcome.SIGNED_OUT
      !mayAsk(login) -> SyncOutcome.SWITCHED_OFF
      else -> session.attempt { client -> session.authorised(client, login, { mayAsk(login) }) { client.answer(it, request) } }
    }
    if (outcome != SyncOutcome.DONE) throw IOException("The answer was not taken: $outcome")
  }

  /** Whether the companion was told about the songs of [login], and suggestions are switched on. */
  internal suspend fun areKnownFor(login: SubsonicCredentials) = mayAsk(login) && told()?.isFor(login) == true

  /** Switched off, what was played and not sent yet is of no use any more. */
  suspend fun setEnabled(enabled: Boolean) = database.withTransaction {
    dao.setState(CompanionStateEntity(Accounts.NO_SUGGESTIONS, if (enabled) Accounts.NO else Accounts.YES))
    if (!enabled) dao.clearHeard()
  }

  private suspend fun mayAsk(login: SubsonicCredentials): Boolean {
    if (dao.state(Accounts.NO_SUGGESTIONS) == Accounts.YES) return false
    // Until the last person's things are put away it is their switch that is read here.
    if (dao.state(Accounts.OWNER).let { it != null && it != Accounts.accountOf(login.username) }) return false
    return without?.let { (server, at) -> server != login.baseUrl || abs(clock.millis() - at) >= ASK_AGAIN_MS } ?: true
  }

  /**
   * Tells the companion what it does not know about the music here.
   *
   * @param lost the state it should have had and did not. It is told everything, unless somebody else just did that.
   * @return the state it has now.
   */
  private suspend fun tell(client: CompanionClient, login: SubsonicCredentials, music: List<MusicSongRow>, lost: String?): String? =
    telling.withLock {
      val last = told()?.takeIf { it.isFor(login) && it.state != lost }
      if (last == null) return@withLock send(client, login, music, null)
      try {
        send(client, login, music, last.state)
      } catch (e: RefusedException) {
        if (e.status != 409) throw e
        send(client, login, music, null)
      }
    }

  private suspend fun send(client: CompanionClient, login: SubsonicCredentials, music: List<MusicSongRow>, base: String?): String? {
    val known = if (base == null) emptyMap() else dao.toldSongs().associate { it.id to it.hash }
    val here = music.associate { it.id to it.told() }
    val songs = here.values.filter { known[it.id] != it.hashCode().toLong() }
    val removed = known.keys.filter { it !in here }
    if (base != null && songs.isEmpty() && removed.isEmpty()) return base

    val upload = UUID.randomUUID().toString().replace("-", "")
    val songParts = songs.chunked(PART)
    val removedParts = removed.chunked(PART)
    val parts = maxOf(songParts.size, removedParts.size)
    var answer = SongsResponse()
    for (i in 0 until parts) {
      // A long list takes a while, and what was not finished counts for nothing there.
      if (!mayAsk(login)) throw IOException("Switched off meanwhile")
      val part = SongsRequest(upload, base, songParts.getOrElse(i) { emptyList() }, removedParts.getOrElse(i) { emptyList() }, i == parts - 1)
      answer = session.authorised(client, login, { mayAsk(login) }) { client.songs(it, part) }
    }
    val state = answer.state ?: throw IOException("The companion did not take the songs")
    database.withTransaction {
      if (!mayAsk(login)) throw IOException("Switched off meanwhile")
      if (base == null) dao.untellAllSongs() else removedParts.forEach { ids -> ids.chunked(IDS_AT_ONCE).forEach { dao.untellSongs(it) } }
      dao.toldSongs(songs.map { ToldSongEntity(it.id, it.hashCode().toLong()) })
      dao.setState(
        CompanionStateEntity(Accounts.SONGS, Json.encodeToString(Told(Accounts.accountOf(login.username), login.baseUrl, state))),
      )
    }
    return state
  }

  private fun MusicSongRow.told() = OwnSong(
    id, title.take(TEXT_CHARS), artistName.orEmpty().take(TEXT_CHARS), albumName.orEmpty().take(TEXT_CHARS),
    durationSeconds.coerceAtLeast(0).toDouble(),
  )

  private suspend fun told(): Told? = dao.state(Accounts.SONGS)?.let { Json.decodeFromString(it) }

  @Serializable
  private data class Told(val account: String, val server: String, val state: String) {
    fun isFor(login: SubsonicCredentials) = account == Accounts.accountOf(login.username) && server == login.baseUrl
  }

  private companion object {
    const val THUMB_DOWN = 1
    const val ASK_AGAIN_MS = 60 * 60_000L

    // What the companion takes. Beyond it, it refuses all of it.
    const val PART = 1_000
    const val SONGS = 100_000
    const val SEEDS = 10_000
    const val LEFT_OUT = 20_000
    const val ID_CHARS = 300
    const val TEXT_CHARS = 500

    /** Older versions of SQLite take no more than 999 values. */
    const val IDS_AT_ONCE = 500
    val NOBODY = setOf(SyncOutcome.SIGNED_OUT, SyncOutcome.NO_COMPANION)
  }
}
