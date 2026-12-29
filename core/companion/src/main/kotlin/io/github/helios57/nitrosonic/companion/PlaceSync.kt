package io.github.helios57.nitrosonic.companion

import androidx.room.withTransaction
import io.github.helios57.nitrosonic.database.AudiobookRepository
import io.github.helios57.nitrosonic.database.CredentialStore
import io.github.helios57.nitrosonic.database.NitrosonicDatabase
import io.github.helios57.nitrosonic.database.entity.BookSettingsEntity
import io.github.helios57.nitrosonic.database.entity.BookmarkEntity
import io.github.helios57.nitrosonic.database.entity.CompanionStateEntity
import io.github.helios57.nitrosonic.database.entity.MediaProgressEntity
import io.github.helios57.nitrosonic.database.entity.PlaceOfferEntity
import io.github.helios57.nitrosonic.database.entity.PlaceSyncEntity
import io.github.helios57.nitrosonic.media.BookPlaces
import io.github.helios57.nitrosonic.media.LoadedFile
import io.github.helios57.nitrosonic.model.BookSettings
import io.github.helios57.nitrosonic.model.Song
import io.github.helios57.nitrosonic.model.SubsonicCredentials
import java.io.IOException
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * Exchanges places in books, bookmarks and book settings with the companion service.
 *
 * It first asks what is new and sends only then. So this phone always knows what it is about to overwrite, and the
 * decision between two places is made here, where it is known whether somebody really listened. See [judge].
 */
@Singleton
class PlaceSync @Inject internal constructor(
  private val database: NitrosonicDatabase,
  private val books: AudiobookRepository,
  private val credentials: CredentialStore,
  private val accounts: Accounts,
  private val places: BookPlaces,
  private val clock: Clock,
  private val session: CompanionSession,
  private val history: PlayHistory,
) {

  private val dao get() = database.companionDao()
  private val lock = Mutex()

  suspend fun syncNow(): SyncOutcome = lock.withLock {
    val login = credentials.load() ?: return SyncOutcome.SIGNED_OUT
    accounts.switchTo(login.username)
    noteCleared()
    if (dao.state(Accounts.OFF) != null) return SyncOutcome.SWITCHED_OFF
    session.attempt { client -> exchange(client, login) }
  }

  /** Keeps the places of two people on one phone apart. Needs no network, so it runs as soon as somebody signs in. */
  suspend fun signedInAs(user: String) {
    session.arrived()
    lock.withLock { accounts.switchTo(user) }
  }

  /** Whether this phone has something to tell. Asks nobody. */
  suspend fun hasChanges(): Boolean = lock.withLock {
    noteCleared()
    credentials.load() != null && dao.state(Accounts.OFF) == null && changes().isNotEmpty()
  }

  suspend fun setEnabled(enabled: Boolean) = lock.withLock {
    if (enabled) dao.clearState(Accounts.OFF) else dao.setState(CompanionStateEntity(Accounts.OFF, "1"))
  }

  /** Removes everything of this person from the companion and stops sending. What is on this phone stays. */
  suspend fun deleteFromCompanion(): SyncOutcome = lock.withLock {
    val login = credentials.load() ?: return SyncOutcome.SIGNED_OUT
    history.whileQuiet { session.attempt { client -> deleteFrom(client, login) } }
  }

  private suspend fun deleteFrom(client: CompanionClient, login: SubsonicCredentials) {
    session.authorised(client, login) { key ->
      // Whatever else is on its way finds its key worthless, and by the time it asks for a new one all is switched off.
      session.ending {
        client.deleteEverything(key)
        database.withTransaction {
          dao.clearAgreed()
          dao.clearOffers()
          dao.untellAllSongs()
          dao.clearHeard()
          listOf(Accounts.EPOCH, Accounts.SINCE, Accounts.LAST, Accounts.SONGS).forEach { dao.clearState(it) }
          listOf(Accounts.OFF, Accounts.NO_SUGGESTIONS, Accounts.NO_HISTORY).forEach { dao.setState(CompanionStateEntity(it, Accounts.YES)) }
        }
      }
    }
  }

  /** Before the login goes: sends what is left and gives the key back. The next to sign in is another device to the companion. */
  suspend fun signOut() {
    val last = session.key
    try {
      // Without a companion there is nobody to wait for.
      if (dao.state(Accounts.LAST) != null) syncNow()
      session.leave(credentials.load())
      (session.key ?: last)?.let { session.giveBack(it) }
    } catch (_: IOException) {
    } finally {
      withContext(NonCancellable) {
        session.leave(credentials.load())
        session.forgetKey()
        dao.clearState(Accounts.INSTALL)
      }
    }
  }

  private suspend fun exchange(client: CompanionClient, login: SubsonicCredentials) {
    suspend fun ask(changes: List<Change>): SyncResponse {
      val request = SyncRequest(clock.millis(), dao.state(Accounts.EPOCH), dao.state(Accounts.SINCE)?.toLong() ?: 0, changes)
      return session.authorised(client, login) { client.sync(it, request) }.also { take(it) }
    }

    do { val answer = ask(emptyList()) } while (answer.more)
    val changes = changes()
    val answered = mutableSetOf<Key>()
    for (part in changes.chunked(CHANGES_AT_ONCE)) {
      var answer = ask(part)
      answered += answer.items.map { Key(it.kind, it.id) }
      while (answer.more) {
        answer = ask(emptyList())
        answered += answer.items.map { Key(it.kind, it.id) }
      }
    }
    // The companion never knew it, so there was nothing to delete there and it says nothing about it.
    changes.filter { it.deleted && Key(it.kind, it.id) !in answered }.forEach { dao.forget(it.kind, it.id) }
    dao.setState(CompanionStateEntity(Accounts.LAST, clock.millis().toString()))
  }

  /**
   * Writes down when a place was cleared, as nothing else does. It runs a few seconds after every change, with a
   * network or without, so that something another device hears later is not taken for the older of the two.
   */
  private suspend fun noteCleared() = database.withTransaction {
    val agreed = dao.agreed().filter { it.kind == PROGRESS && it.state != PlaceSyncEntity.GONE }
    val noted = dao.allState().map { it.name }.filter { it.startsWith(Accounts.CLEARED) }.toSet()
    if (agreed.isEmpty() && noted.isEmpty()) return@withTransaction
    val here = database.mediaProgressDao().findAll().map { it.mediaId }.toSet()
    val cleared = agreed.map { it.id }.filter { it !in here }.map { Accounts.CLEARED + it }.toSet()
    (noted - cleared).forEach { dao.clearState(it) }
    (cleared - noted).forEach { dao.setState(CompanionStateEntity(it, clock.millis().toString())) }
  }

  private suspend fun clearedAt(key: Key): Long? =
    if (key.kind == PROGRESS) dao.state(Accounts.CLEARED + key.id)?.toLong() else null

  /** What was changed here and the companion does not know. */
  internal suspend fun changes(): List<Change> {
    val bookOf = books.observeAudiobookItems().first()
    return database.withTransaction { changes(bookOf.keys, bookOf.values.toSet()) }
  }

  /** Only what belongs to a book here: another server may be asked under the same name, and its books are others. */
  private suspend fun changes(files: Set<String>, bookIds: Set<String>): List<Change> {
    val now = clock.millis()
    val agreed = dao.agreed().associateBy { Key(it.kind, it.id) }
    val all = locals()
    val here = all.filterKeys { key ->
      when (key.kind) {
        PROGRESS -> key.id in files
        BOOKMARK -> key.id.substringBeforeLast('|').substringBeforeLast('|') in files
        else -> key.id in bookIds
      }
    }
    val refs = refs(here.values)
    val changed = here.values.filter { changedHere(it, agreed[it.key]) }.map {
      val before = agreed[it.key]
      Change(it.key.kind, it.key.id, changedAt(it, before, now), before?.rev ?: 0, data = it.data, ref = refs[it.key])
    }
    val gone = agreed.filter { (key, entry) ->
      // Not in [all]: a book may only be missing from the mirror at the moment, and that is not a deletion.
      key !in all && changedHere(null, entry)
    }.map { (key, entry) -> Change(key.kind, key.id, changedAt(null, entry, clearedAt(key) ?: now), entry.rev, deleted = true) }
    return (changed + gone).filter { it.id.length <= MAX_ID && it.data.toString().length <= MAX_DATA }
  }

  private suspend fun locals(): Map<Key, Local> = (
    database.mediaProgressDao().findAll().map { it.toLocal() } +
      database.bookmarkDao().findAll().map { it.toLocal() } +
      database.bookSettingsDao().findAll().map { it.toLocal() }
    ).associateBy { it.key }

  /** What the file is, in words: one day the server may number its songs anew. */
  private suspend fun refs(entries: Collection<Local>): Map<Key, String> {
    val ids = entries.filter { it.key.kind == PROGRESS }.map { it.key.id }
    return ids.chunked(IDS_AT_ONCE).flatMap { dao.songs(it) }.associate { song ->
      val words = listOf(song.albumName, song.artistName, song.title).map { it?.let(::JsonPrimitive) ?: JsonNull }
      val numbers = listOf(song.discNumber, song.trackNumber, song.durationSeconds).map { it?.let(::JsonPrimitive) ?: JsonNull }
      Key(PROGRESS, song.id) to JsonArray(words + numbers).toString()
    }.filterValues { it.length <= MAX_REF }
  }

  private suspend fun take(answer: SyncResponse) {
    val bookOf = if (answer.items.none { it.kind == PROGRESS }) emptyMap() else books.observeAudiobookItems().first()
    val touched = answer.items.filter { it.kind == PROGRESS && !it.mine }.mapNotNull { bookOf[it.id] }.toSet()
    val loaded = places.loaded()
    val loadedBook = loaded?.let { bookOf[it.mediaId] }?.takeIf { it in touched }
    val agreed = dao.agreed().filter { it.kind == PROGRESS }.associateBy { it.id }
    // A phone that is new here gets hundreds of books at once, and has nothing to say about any of them.
    val before = touched.filter { it == loadedBook || books.resumePoint(it) != null }.associateWith { standing(it, agreed) }

    // A player that stands still would write its old place over the new one. One that plays writes its own, and may.
    val held = if (loadedBook != null && !loaded.isPlaying) books.fileIds(loadedBook) else emptyList()
    places.changing(held) { database.withTransaction { settle(answer, loaded) } }

    for ((book, standing) in before) {
      val newest = answer.items.filter { it.kind == PROGRESS && !it.mine && !it.deleted && bookOf[it.id] == book }
        .maxByOrNull { it.at }
      afterwards(book, standing, newest, loaded.takeIf { book == loadedBook })
    }
  }

  private suspend fun settle(answer: SyncResponse, loaded: LoadedFile?) {
    val now = clock.millis()
    val known = dao.state(Accounts.EPOCH)
    if (known != null && known != answer.epoch) dao.unsettle()
    val agreed = dao.agreed().associateBy { Key(it.kind, it.id) }
    for (sent in answer.items) {
      val item = sent.copy(at = sent.at.coerceAtMost(now))
      val state = item.state() ?: continue
      val key = Key(item.kind, item.id)
      val local = local(key, item)
      val heardBefore = loaded?.takeIf { it.hasBarelyBegun && key == Key(PROGRESS, it.mediaId) }?.heardBeforeEpochMs
      val verdict = judge(item, state, local, agreed[key], clearedAt(key) ?: now, heardBefore)
      val later = key.kind == PROGRESS && local != null && !item.mine && item.at > local.at!!
      if (verdict == Verdict.TAKE || verdict == Verdict.SAME && later) write(key, item)
      // An own entry comes back with the time the server gave it; what counts here is the one it was stored with.
      val at = if (verdict == Verdict.SAME && item.mine) maxOf(item.at, local?.at ?: 0) else item.at
      dao.agree(PlaceSyncEntity(item.kind, item.id, item.rev, at, state, if (item.mine) "" else item.device.ifEmpty { "?" }))
    }
    dao.setState(CompanionStateEntity(Accounts.EPOCH, answer.epoch))
    dao.setState(CompanionStateEntity(Accounts.SINCE, answer.rev.toString()))
  }

  private suspend fun local(key: Key, item: Item): Local? = when (key.kind) {
    PROGRESS -> database.mediaProgressDao().find(key.id)?.toLocal()
    SETTINGS -> database.bookSettingsDao().find(key.id)?.toLocal()
    else -> database.bookmarkDao().findAll().firstOrNull { it.toLocal().key == key }?.toLocal()
  }

  private suspend fun write(key: Key, item: Item) {
    val data = item.data?.takeUnless { item.deleted }
    when (key.kind) {
      PROGRESS -> if (data == null) database.mediaProgressDao().clear(listOf(key.id)) else {
        val new = data.read<ProgressData>()
        val old = database.mediaProgressDao().find(key.id)
        database.mediaProgressDao().upsert(
          MediaProgressEntity(
            mediaId = key.id,
            positionMs = new.positionMs,
            isFinished = new.finished,
            lastPlayedAtEpochMs = item.at,
            speed = old?.speed ?: BookSettings.DEFAULT_SPEED,
            skipSilence = old?.skipSilence ?: false,
            gainDb = old?.gainDb ?: 0f,
          ),
        )
      }

      BOOKMARK -> if (data == null) {
        val (created, position) = key.id.split('|').takeLast(2).map { it.toLongOrNull() ?: return }
        dao.deleteBookmark(key.id.removeSuffix("|$created|$position"), created, position)
      } else {
        val new = data.read<BookmarkData>()
        dao.deleteBookmark(new.mediaId, new.createdAt, new.positionMs)
        database.bookmarkDao().insert(
          BookmarkEntity(
            bookId = new.bookId, mediaId = new.mediaId, positionMs = new.positionMs, note = new.note,
            createdAtEpochMs = new.createdAt,
          ),
        )
      }

      SETTINGS -> data?.read<SettingsData>()?.let {
        database.bookSettingsDao().upsert(BookSettingsEntity(key.id, BookSettings.clampSpeed(it.speed), it.skipSilence))
      }
    }
  }

  /** Where a book stood before an answer was taken in. */
  private class Standing(val files: List<Song>, val place: Place?, val agreedAt: Long, val ours: Boolean)

  private data class Place(val mediaId: String, val positionMs: Long)

  private suspend fun standing(book: String, all: Map<String, PlaceSyncEntity>): Standing {
    val files = books.files(book)
    val place = books.resumePoint(book)?.let { Place(it.mediaId, it.positionMs) }
    val agreed = files.mapNotNull { all[it.id] }
    val current = place?.let { all[it.mediaId] }
    val row = place?.let { database.mediaProgressDao().find(it.mediaId)?.toLocal() }
    return Standing(files, place, agreed.maxOfOrNull { it.atEpochMs } ?: 0, current?.device.isNullOrEmpty() || changedHere(row, current))
  }

  /** Takes the player along, and offers the way back when the book went somewhere else. */
  private suspend fun afterwards(book: String, before: Standing, newest: Item?, loaded: LoadedFile?) {
    val theirs = newest?.data?.read<ProgressData>()?.takeUnless { it.finished }?.let { Place(newest.id, it.positionMs) }
    val now = books.resumePoint(book)?.let { Place(it.mediaId, it.positionMs) }
    val barely = loaded?.hasBarelyBegun == true
    val heard = maxOf(before.agreedAt, loaded?.heardBeforeEpochMs?.takeIf { barely } ?: 0)
    val wentOnThere = theirs != null && newest.at > heard
    val jumps = barely && wentOnThere
    val target = if (jumps) theirs else now
    if (loaded != null && target != null && (jumps || !loaded.isPlaying)) {
      val followed = places.follow(target.mediaId, target.positionMs)
      // Pressing play made the file this phone just left the newest one, and the other devices would go back to it.
      if (jumps && followed) places.changing(emptyList()) { books.moveTo(target.mediaId, target.positionMs) }
    }
    // Begun anew or finished elsewhere. Left where it stands, play would bring the old place back everywhere.
    if (loaded != null && !loaded.isPlaying && target == null) before.files.firstOrNull()?.let { places.follow(it.id, 0) }

    val from = before.place
    if (target == null) dao.withdraw(book)
    if (from == null || target == null || theirs == null) return
    val taken = target == theirs
    // Only a place somebody really had here. Else the way back would lead to where the other device was a minute ago.
    val other = if (taken) from.takeIf { before.ours } else theirs.takeIf { wentOnThere }
    val otherMs = before.files.timeOf(other ?: return)
    if (abs(otherMs - before.files.timeOf(target)) < WORTH_OFFERING_MS) return
    dao.offer(PlaceOfferEntity(book, newest.device, other.mediaId, other.positionMs, otherMs, taken, clock.millis()))
  }

  private fun List<Song>.timeOf(place: Place): Long =
    takeWhile { it.id != place.mediaId }.sumOf { it.durationSeconds * 1_000L } + place.positionMs

  internal companion object {
    const val WORTH_OFFERING_MS = 60_000L

    /** With the longest entries still well under the companion's limit of a megabyte. */
    private const val CHANGES_AT_ONCE = 200
    private const val IDS_AT_ONCE = 900
    private const val MAX_ID = 300
    private const val MAX_DATA = 2_000
    private const val MAX_REF = 1_000
  }
}
