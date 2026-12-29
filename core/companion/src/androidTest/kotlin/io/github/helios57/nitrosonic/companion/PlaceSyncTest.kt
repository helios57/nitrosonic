package io.github.helios57.nitrosonic.companion

import android.content.Context
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.SilenceMediaSource
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.helios57.nitrosonic.database.AudiobookRepository
import io.github.helios57.nitrosonic.database.CredentialStore
import io.github.helios57.nitrosonic.database.NitrosonicDatabase
import io.github.helios57.nitrosonic.database.entity.AlbumEntity
import io.github.helios57.nitrosonic.database.entity.BookSettingsEntity
import io.github.helios57.nitrosonic.database.entity.BookmarkEntity
import io.github.helios57.nitrosonic.database.entity.LibraryEntity
import io.github.helios57.nitrosonic.database.entity.MediaProgressEntity
import io.github.helios57.nitrosonic.database.entity.ParkedPlacesEntity
import io.github.helios57.nitrosonic.database.entity.SongEntity
import io.github.helios57.nitrosonic.media.AudiobookSnapshot
import io.github.helios57.nitrosonic.media.BookPlaces
import io.github.helios57.nitrosonic.media.ProgressGate
import io.github.helios57.nitrosonic.model.LibraryRole
import io.github.helios57.nitrosonic.model.SubsonicCredentials
import java.io.File
import java.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Two phones with a database each, and a companion between them: [FakeCompanion], or the real service when the
 * instrumentation argument `companionUrl` names one. That one must know admin / testpass.
 */
@RunWith(AndroidJUnit4::class)
class PlaceSyncTest {

  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val real = InstrumentationRegistry.getArguments().getString("companionUrl")
  private val fake = if (real == null) FakeCompanion() else null
  private val url = real ?: fake!!.url
  private val phones = mutableListOf<Phone>()
  private val start = System.currentTimeMillis() - 24 * 60 * MINUTE

  private inner class Phone(name: String) {
    val db = Room.inMemoryDatabaseBuilder(context, NitrosonicDatabase::class.java).build()
    val file = File(context.filesDir, "place-sync-$name-${System.nanoTime()}.preferences_pb")
    val credentials = CredentialStore(PreferenceDataStoreFactory.create { file })
    val books = AudiobookRepository(db.audiobookDao(), db.mediaProgressDao(), db.bookSettingsDao(), Clock.systemUTC())
    val snapshot = AudiobookSnapshot(books, db.mediaProgressDao(), db.bookSettingsDao())
    val places = BookPlaces(ProgressGate(), snapshot)
    val session = CompanionSession(db, credentials, Clock.systemUTC(), name) { CompanionClient(it) }
    val suggestions = Suggestions(db, credentials, session, Clock.systemUTC())
    val history = PlayHistory(db, credentials, session, suggestions, Clock.systemUTC())
    val sync = PlaceSync(db, books, credentials, Accounts(db), places, Clock.systemUTC(), session, history)
    val dao get() = db.companionDao()

    suspend fun signIn(user: String = "admin") = credentials.save(SubsonicCredentials(url, user, "testpass"))

    suspend fun fill() {
      db.libraryDao().mergeFromServer(
        listOf(LibraryEntity(1, "Music", LibraryRole.MUSIC), LibraryEntity(2, "Books", LibraryRole.AUDIOBOOKS)),
      )
      db.browseDao().replaceLibraryContents(2, emptyList(), listOf(album("book", 2)), (1..5).map { song("part-$it", "book", 2, it) })
      db.browseDao().replaceLibraryContents(1, emptyList(), listOf(album("record", 1)), listOf(song("tune", "record", 1, 1)))
    }

    suspend fun listenedTo(file: String, positionMs: Long, at: Long, finished: Boolean = false) =
      db.mediaProgressDao().upsert(MediaProgressEntity(file, positionMs, finished, at, 1f, false, 0f))

    suspend fun place() = books.resumePoint("book")?.let { it.mediaId to it.positionMs }

    suspend fun exchange() = assertThat(sync.syncNow()).isEqualTo(SyncOutcome.DONE)

    suspend fun offer() = dao.offers().singleOrNull()
  }

  private fun album(id: String, library: Int) = AlbumEntity(id, library, null, id, null, null, 5, 3_000, id)

  private fun song(id: String, album: String, library: Int, track: Int) =
    SongEntity(id, library, album, null, id, album, "Somebody", track, 1, 600, "mp3", null, id)

  private suspend fun phone(name: String, user: String = "admin") = Phone(name).also {
    phones += it
    it.fill()
    it.signIn(user)
  }

  @Before
  fun setUp(): Unit = runBlocking {
    if (real != null) assertThat(phone("cleaner").sync.deleteFromCompanion()).isEqualTo(SyncOutcome.DONE)
  }

  @After
  fun tearDown() {
    phones.forEach {
      it.db.close()
      it.file.delete()
    }
    fake?.close()
  }

  @Test
  fun aBookGoesOnWhereTheOtherPhoneStopped(): Unit = runBlocking {
    val a = phone("A")
    val b = phone("B")
    a.listenedTo("part-1", 600_000, start, finished = true)
    a.listenedTo("part-2", 200_000, start + 10 * MINUTE)
    a.exchange()
    b.exchange()
    assertThat(b.place()).isEqualTo("part-2" to 200_000L)
    assertThat(b.offer()).describedAs("nothing was lost on B").isNull()

    b.listenedTo("part-3", 90_000, start + 30 * MINUTE)
    b.exchange()
    a.exchange()
    assertThat(a.place()).isEqualTo("part-3" to 90_000L)
    val offer = a.offer()!!
    assertThat(offer.taken).isTrue
    assertThat(offer.device).isEqualTo("B")
    assertThat(offer.mediaId to offer.positionMs).isEqualTo("part-2" to 200_000L)
    assertThat(offer.bookPositionMs).isEqualTo(800_000)

    // And nothing is left to say on either side.
    assertThat(a.sync.changes()).isEmpty()
    assertThat(b.sync.changes()).isEmpty()
  }

  @Test
  fun theLaterOfTwoPlacesHeardWithoutANetworkWinsOnBoth(): Unit = runBlocking {
    val a = phone("A")
    val b = phone("B")
    a.listenedTo("part-1", 10_000, start)
    a.exchange()
    b.exchange()
    a.listenedTo("part-1", 500_000, start + 5 * MINUTE)
    b.listenedTo("part-1", 300_000, start + 9 * MINUTE)
    // The one with the older place comes last, and must not win for that.
    b.exchange()
    a.exchange()
    b.exchange()
    assertThat(a.place()).isEqualTo("part-1" to 300_000L)
    assertThat(b.place()).isEqualTo("part-1" to 300_000L)
    assertThat(a.offer()?.positionMs).isEqualTo(500_000)
  }

  @Test
  fun bookmarksAndSettingsTravelAndSoDoesTheirRemoval(): Unit = runBlocking {
    val a = phone("A")
    val b = phone("B")
    repeat(5) {
      a.db.bookmarkDao().insert(
        BookmarkEntity(bookId = "book", mediaId = "part-1", positionMs = it * 1_000L, note = "Note $it", createdAtEpochMs = start + it),
      )
    }
    a.db.bookSettingsDao().upsert(BookSettingsEntity("book", 1.5f, true))
    a.exchange()
    b.exchange()
    assertThat(b.db.bookmarkDao().findAll().map { it.note }.sorted()).isEqualTo((0..4).map { "Note $it" })
    assertThat(b.db.bookSettingsDao().find("book")).isEqualTo(BookSettingsEntity("book", 1.5f, true))

    b.dao.deleteBookmark("part-1", start + 2, 2_000)
    b.exchange()
    a.exchange()
    assertThat(a.db.bookmarkDao().findAll().map { it.note }.sorted()).isEqualTo(listOf("Note 0", "Note 1", "Note 3", "Note 4"))
    b.exchange()
    assertThat(b.db.bookmarkDao().findAll()).hasSize(4)
  }

  @Test
  fun aBookBegunAnewIsBegunAnewEverywhere(): Unit = runBlocking {
    val a = phone("A")
    val b = phone("B")
    a.listenedTo("part-2", 200_000, start)
    a.exchange()
    b.exchange()
    b.books.restart("book")
    b.exchange()
    a.exchange()
    assertThat(a.place()).isNull()
  }

  @Test
  fun whatIsHeardAsMusicStaysOnThePhone(): Unit = runBlocking {
    val a = phone("A")
    a.listenedTo("tune", 5_000, start)
    a.listenedTo("part-1", 5_000, start)
    assertThat(a.sync.changes().map { it.id }).containsExactly("part-1")
  }

  @Test
  fun aBookMissingFromTheMirrorIsNotForgotten(): Unit = runBlocking {
    val a = phone("A")
    a.listenedTo("part-1", 5_000, start)
    a.exchange()
    a.db.libraryDao().deleteAll()
    assertThat(a.sync.changes()).isEmpty()
  }

  @Test
  fun aPlayerThatStandsStillComesAlong(): Unit = runBlocking {
    val (a, _) = goneOnElsewhere()
    a.withPlayer(plays = false) { player ->
      a.exchange()
      assertThat(stands(player)).isEqualTo("part-4" to 70_000L)
    }
  }

  /** Play was pressed before the news arrived. That wrote the old place down as the newest one, and it must not win. */
  @Test
  fun aPlayerThatHasBarelyBegunJumpsToWhereTheBookWentOn(): Unit = runBlocking {
    val (a, b) = goneOnElsewhere()
    a.withPlayer(plays = true) { player ->
      a.listenedTo("part-1", 11_000, start + 60 * MINUTE)
      a.exchange()
      val (file, position) = stands(player)
      assertThat(file).isEqualTo("part-4")
      assertThat(position).isBetween(70_000L, 90_000L)
      assertThat(a.offer()?.taken).isTrue
      assertThat(a.offer()?.mediaId).isEqualTo("part-1")
    }
    b.exchange()
    assertThat(b.place()?.first).isEqualTo("part-4")
  }

  @Test
  fun aPlayerSomebodyListensToIsLeftAloneAndTheOtherPlaceIsOffered(): Unit = runBlocking {
    val (a, _) = goneOnElsewhere()
    a.withPlayer(plays = true) { player ->
      val now = SystemClock.elapsedRealtime()
      a.places.elapsedMs = { now + 10 * MINUTE }
      a.listenedTo("part-1", 300_000, start + 60 * MINUTE)
      a.exchange()
      assertThat(stands(player).first).isEqualTo("part-1")
      val offer = a.offer()!!
      assertThat(offer.taken).isFalse
      assertThat(offer.mediaId to offer.positionMs).isEqualTo("part-4" to 70_000L)
    }
    assertThat(a.place()).isEqualTo("part-1" to 300_000L)
  }

  /** Heard for an hour without a network, and play pressed again before the exchange: that hour is no less real for it. */
  @Test
  fun pressingPlayDoesNotGiveUpWhatWasHeardBeforeIt(): Unit = runBlocking {
    val (a, b) = goneOnElsewhere()
    a.listenedTo("part-2", 500_000, start + 60 * MINUTE)
    a.snapshot.refresh()
    a.withPlayer(plays = true, at = 1) { player ->
      a.listenedTo("part-2", 501_000, start + 90 * MINUTE)
      a.exchange()
      assertThat(stands(player).first).isEqualTo("part-2")
      assertThat(a.offer()).describedAs("what was heard before that is nowhere to go to").isNull()
    }
    b.exchange()
    assertThat(b.place()?.first).isEqualTo("part-2")
  }

  /** The same on a phone that never exchanged anything: its first exchange is set off by play. */
  @Test
  fun theFirstExchangeDoesNotBringBackLastMonth(): Unit = runBlocking {
    val a = phone("A")
    val b = phone("B")
    b.listenedTo("part-1", 40_000, start - 30 * 24 * 60 * MINUTE)
    b.exchange()
    a.listenedTo("part-1", 400_000, start)
    a.snapshot.refresh()
    a.withPlayer(plays = true) { player ->
      a.listenedTo("part-1", 401_000, start + 60 * MINUTE)
      a.exchange()
      assertThat(stands(player).second).describedAs("not where B was a month ago").isLessThan(39_000)
    }
    b.exchange()
    assertThat(b.place()).isEqualTo("part-1" to 401_000L)
  }

  @Test
  fun begunAnewWithoutANetworkGivesWayToWhatWasHeardLater(): Unit = runBlocking {
    assumeTrue(fake != null)
    val a = phone("A")
    val b = phone("B")
    a.listenedTo("part-1", 10_000, System.currentTimeMillis() - 2_000)
    a.exchange()
    b.exchange()
    fake!!.isDown = true
    a.books.restart("book")
    a.sync.syncNow()
    Thread.sleep(50)
    fake.isDown = false
    b.listenedTo("part-1", 90_000, System.currentTimeMillis())
    b.exchange()
    Thread.sleep(50)
    a.exchange()
    b.exchange()
    assertThat(a.place()).isEqualTo("part-1" to 90_000L)
    assertThat(b.place()).isEqualTo("part-1" to 90_000L)
  }

  /** Neither says how old its settings are, and the phone that was there first must not be overruled by a new one. */
  @Test
  fun theSettingsOfTheFirstPhoneStay(): Unit = runBlocking {
    val a = phone("A")
    val b = phone("B")
    a.db.bookSettingsDao().upsert(BookSettingsEntity("book", 1.5f, true))
    b.db.bookSettingsDao().upsert(BookSettingsEntity("book", 0.8f, false))
    a.exchange()
    b.exchange()
    a.exchange()
    for (phone in listOf(a, b)) assertThat(phone.db.bookSettingsDao().find("book")).isEqualTo(BookSettingsEntity("book", 1.5f, true))
  }

  /** What the way back does while the player stands still: nothing else would write that place down. */
  @Test
  fun goingBackIsKnownEverywhereBeforeAnythingIsPlayed(): Unit = runBlocking {
    val (a, b) = goneOnElsewhere()
    a.withPlayer(plays = false) { player ->
      a.exchange()
      val offer = a.offer()!!
      a.places.follow(offer.mediaId, offer.positionMs)
      a.places.changing(a.books.fileIds("book")) { a.books.moveTo(offer.mediaId, offer.positionMs) }
      assertThat(stands(player)).isEqualTo("part-1" to 10_000L)
      assertThat(a.place()).isEqualTo("part-1" to 10_000L)
    }
    a.exchange()
    b.exchange()
    assertThat(b.place()).isEqualTo("part-1" to 10_000L)
  }

  @Test
  fun aBookBegunAnewElsewhereTakesTheStandingPlayerToTheStart(): Unit = runBlocking {
    val a = phone("A")
    val b = phone("B")
    a.listenedTo("part-1", 10_000, start)
    a.exchange()
    b.exchange()
    b.books.restart("book")
    b.exchange()
    a.withPlayer(plays = false) { player ->
      a.exchange()
      assertThat(stands(player)).isEqualTo("part-1" to 0L)
    }
  }

  /** The service came later than the second person on this phone. */
  @Test
  fun placesFromBeforeThereWasAServiceStayWithWhoHeardThem(): Unit = runBlocking {
    assumeTrue(fake != null)
    val a = phone("A", user = "Anna")
    a.sync.signedInAs("Anna")
    a.listenedTo("part-1", 10_000, start)
    a.sync.signOut()
    a.signIn("ben")
    a.sync.signedInAs("ben")
    a.exchange()
    assertThat(fake!!.entries("ben")).isEmpty()
    a.signIn("anna")
    a.exchange()
    assertThat(fake.entries("anna").keys.map { it.id }).containsExactly("part-1")
  }

  /** Signed in to another server under the same name: its books are others, and it is not told of these. */
  @Test
  fun whatBelongsToNoBookHereIsNotSent(): Unit = runBlocking {
    val a = phone("A")
    a.db.bookmarkDao().insert(
      BookmarkEntity(bookId = "elsewhere", mediaId = "x", positionMs = 1, note = "Private", createdAtEpochMs = start),
    )
    a.db.bookSettingsDao().upsert(BookSettingsEntity("elsewhere", 1.5f, true))
    assertThat(a.sync.changes()).isEmpty()
  }

  /** A row the database cannot hand out again would have cost the phone everything, at every start. */
  @Test
  fun yearsOfListeningCanBePutAwayAndBroughtBack(): Unit = runBlocking {
    val a = phone("A", user = "Anna")
    a.sync.signedInAs("anna")
    a.db.withTransaction { repeat(25_000) { a.listenedTo("a-song-with-an-id-as-long-as-they-are-$it", 1_000, start) } }
    a.sync.signedInAs("ben")
    assertThat(a.db.mediaProgressDao().findAll()).isEmpty()
    a.sync.signedInAs("anna")
    assertThat(a.db.mediaProgressDao().findAll()).hasSize(25_000)
  }

  @Test
  fun aRefusedLoginIsNotTriedOverAndOver(): Unit = runBlocking {
    assumeTrue(fake != null)
    val a = phone("A")
    a.credentials.save(SubsonicCredentials(url, "admin", "old password"))
    repeat(5) { assertThat(a.sync.syncNow()).isEqualTo(SyncOutcome.REFUSED) }
    assertThat(fake!!.logins).isEqualTo(1)
    a.signIn()
    a.exchange()
  }

  /** Both know part 1, then B went on to part 4 and A has not heard of it. */
  private suspend fun goneOnElsewhere(): Pair<Phone, Phone> {
    val a = phone("A")
    val b = phone("B")
    a.listenedTo("part-1", 10_000, start)
    a.exchange()
    b.exchange()
    b.listenedTo("part-4", 70_000, start + MINUTE)
    b.exchange()
    return a to b
  }

  private suspend fun stands(player: Player) =
    withContext(Dispatchers.Main) { player.currentMediaItem?.mediaId to player.currentPosition }

  @OptIn(UnstableApi::class) // SilenceMediaSource
  private suspend fun Phone.withPlayer(plays: Boolean, at: Int = 0, block: suspend (Player) -> Unit) {
    val player = withContext(Dispatchers.Main) {
      ExoPlayer.Builder(context).build().apply {
        val files = (1..5).map { part ->
          SilenceMediaSource.Factory().setDurationUs(600_000_000).createMediaSource().apply { updateMediaItem(bookFile("part-$part")) }
        }
        setMediaSources(files, at, 10_000)
        prepare()
        playWhenReady = plays
        places.attach(this)
      }
    }
    try {
      if (plays) withTimeout(10_000) { places.playing.first { it != null } }
      block(player)
    } finally {
      withContext(Dispatchers.Main) {
        places.attach(null)
        player.release()
      }
    }
  }

  @Test
  fun offIsOffAndDeletedIsDeleted(): Unit = runBlocking {
    val a = phone("A")
    a.listenedTo("part-1", 10_000, start)
    a.exchange()
    assertThat(a.sync.deleteFromCompanion()).isEqualTo(SyncOutcome.DONE)
    assertThat(a.place()).describedAs("the phone keeps its own").isEqualTo("part-1" to 10_000L)
    assertThat(a.sync.syncNow()).isEqualTo(SyncOutcome.SWITCHED_OFF)
    val b = phone("B")
    b.exchange()
    assertThat(b.place()).isNull()

    a.sync.setEnabled(true)
    a.exchange()
    b.exchange()
    assertThat(b.place()).isEqualTo("part-1" to 10_000L)
  }

  @Test
  fun aKeyThatOnlySuggestionsUsedIsGivenBackToo(): Unit = runBlocking {
    assumeTrue(fake != null)
    val a = phone("A")
    a.sync.setEnabled(false)
    assertThat(a.suggestions.suggest(listOf("tune"), null)).isNotNull
    a.sync.signOut()
    assertThat(fake!!.requests.last()).contains("logout")
  }

  @Test
  fun afterDeletingNothingIsAskedAndNothingTold(): Unit = runBlocking {
    assumeTrue(fake != null)
    val a = phone("A")
    assertThat(a.suggestions.suggest(listOf("tune"), null)).isNotNull
    assertThat(a.sync.deleteFromCompanion()).isEqualTo(SyncOutcome.DONE)
    assertThat(a.dao.toldSongs()).isEmpty()
    assertThat(a.suggestions.suggest(listOf("tune"), null)).isNull()
    assertThat(fake!!.songs("admin")).isEmpty()

    a.suggestions.setEnabled(true)
    assertThat(a.suggestions.suggest(listOf("tune"), null)).isNotNull
    assertThat(fake.songs("admin").keys).containsExactly("tune")
  }

  @Test
  fun whatWasPlayedGoesWithEverythingElseAndIsNotKeptAgain(): Unit = runBlocking {
    assumeTrue(fake != null)
    val a = phone("A")
    a.suggestions.prepare()
    a.history.heard("tune", start, skipped = false)
    a.history.send()
    a.history.heard("tune", start + 1, skipped = false)
    assertThat(a.sync.deleteFromCompanion()).isEqualTo(SyncOutcome.DONE)
    assertThat(fake!!.plays("admin")).isEmpty()

    a.suggestions.setEnabled(true)
    a.suggestions.prepare()
    a.history.heard("tune", start + 2, skipped = false)
    a.history.send()
    assertThat(fake.plays("admin")).describedAs("until it is switched on again").isEmpty()
  }

  @Test
  fun aKeyThatRanOutIsReplacedWithoutAWord(): Unit = runBlocking {
    assumeTrue(fake != null)
    val a = phone("A")
    a.exchange()
    fake!!.forgetKeys()
    a.listenedTo("part-1", 10_000, start)
    a.exchange()
    assertThat(fake.entries("admin")).hasSize(1)
  }

  @Test
  fun aCompanionThatIsDownCostsNothing(): Unit = runBlocking {
    assumeTrue(fake != null)
    val a = phone("A")
    a.exchange()
    a.listenedTo("part-1", 10_000, start)
    fake!!.isDown = true
    assertThat(a.sync.syncNow()).isEqualTo(SyncOutcome.UNREACHABLE)
    fake.isDown = false
    a.exchange()
    assertThat(fake.entries("admin")).hasSize(1)
  }

  @Test
  fun aRestoredBackupTakesNothingAwayFromAnybody(): Unit = runBlocking {
    assumeTrue(fake != null)
    val a = phone("A")
    val b = phone("B")
    a.listenedTo("part-1", 10_000, start)
    a.db.bookmarkDao().insert(
      BookmarkEntity(bookId = "book", mediaId = "part-1", positionMs = 7, note = "Gone", createdAtEpochMs = start),
    )
    a.exchange()
    b.exchange()
    val backup = fake!!.entries("admin")

    a.dao.deleteBookmark("part-1", start, 7)
    a.listenedTo("part-3", 30_000, start + 5 * MINUTE)
    a.exchange()
    b.exchange()
    fake.restore("admin", backup)

    b.exchange()
    a.exchange()
    b.exchange()
    for (phone in listOf(a, b)) {
      assertThat(phone.place()).isEqualTo("part-3" to 30_000L)
      assertThat(phone.db.bookmarkDao().findAll()).isEmpty()
      assertThat(phone.sync.changes()).isEmpty()
    }
  }

  @Test
  fun twoPeopleOnOnePhoneKeepTheirOwnPlaces(): Unit = runBlocking {
    assumeTrue(fake != null)
    val a = phone("A", user = "Anna")
    a.listenedTo("part-1", 10_000, start)
    a.exchange()
    a.sync.signOut()

    a.signIn("ben")
    a.sync.signedInAs("ben")
    assertThat(a.place()).describedAs("before anything was exchanged").isNull()
    a.listenedTo("part-5", 50_000, start + MINUTE)
    a.exchange()
    assertThat(fake!!.entries("anna").keys.map { it.id }).containsExactly("part-1")
    assertThat(fake.entries("ben").keys.map { it.id }).containsExactly("part-5")

    a.sync.signOut()
    a.signIn("anna")
    a.sync.signedInAs("anna")
    assertThat(a.place()).isEqualTo("part-1" to 10_000L)
    assertThat(a.sync.changes()).isEmpty()
  }

  private suspend fun manySongs(): Phone = phone("A").also {
    assumeTrue(fake != null)
    val songs = (1..2_500).map { n -> song("tune-$n", "record", 1, n) }
    it.db.browseDao().replaceLibraryContents(1, emptyList(), listOf(album("record", 1)), songs)
  }

  @Test
  fun aListOfSongsOnItsWayStopsWhenEverythingIsDeleted(): Unit = runBlocking {
    val a = manySongs()
    fake!!.beforePart = { if (it == 2) runBlocking { assertThat(a.sync.deleteFromCompanion()).isEqualTo(SyncOutcome.DONE) } }
    a.suggestions.prepare()
    assertThat(fake.logins).describedAs("nobody signs in again after that").isEqualTo(1)
    assertThat(fake.songs("admin")).isEmpty()
    assertThat(a.dao.state(Accounts.SONGS)).isNull()
    assertThat(a.dao.toldSongs()).isEmpty()
  }

  @Test
  fun aListOfSongsThatJustArrivedIsForgottenWhenEverythingIsDeleted(): Unit = runBlocking {
    val a = manySongs()
    fake!!.afterPart = { if (it == 3) runBlocking { assertThat(a.sync.deleteFromCompanion()).isEqualTo(SyncOutcome.DONE) } }
    a.suggestions.prepare()
    assertThat(fake.songs("admin")).isEmpty()
    assertThat(a.dao.state(Accounts.SONGS)).isNull()
    assertThat(a.dao.toldSongs()).isEmpty()
  }

  @Test
  fun aListOfSongsOnItsWayStopsWhenSuggestionsAreSwitchedOff(): Unit = runBlocking {
    val a = manySongs()
    fake!!.beforePart = { if (it == 1) runBlocking { a.suggestions.setEnabled(false) } }
    a.suggestions.prepare()
    assertThat(fake.parts).hasSize(1)
    assertThat(fake.songs("admin")).isEmpty()
  }

  @Test
  fun aListOfSongsOnItsWayDoesNotSignInAgainAfterSigningOut(): Unit = runBlocking {
    val a = manySongs()
    fake!!.beforePart = { if (it == 2) runBlocking { a.sync.signOut() } }
    a.suggestions.prepare()
    assertThat(fake.logins).isEqualTo(1)
    assertThat(a.dao.state(Accounts.INSTALL)).describedAs("the next person's phone is another device").isNull()

    fake.beforePart = {}
    a.credentials.clear()
    a.signIn()
    a.sync.signedInAs("admin")
    a.suggestions.prepare()
    assertThat(fake.songs("admin")).hasSize(2_500)
  }

  /** They were asked about their books when there was nothing else, and their answer was no. */
  @Test
  fun whoWasPutAwaySwitchedOffBeforeSuggestionsExistedIsNotAskedToGiveMore(): Unit = runBlocking {
    val a = phone("A")
    a.sync.signedInAs("admin")
    val before = """{"progress":[],"bookmarks":[],"settings":[],"agreed":[],"offers":[],"state":{"off":"1"}}"""
    a.dao.park(ParkedPlacesEntity("ben", 0, before))
    a.signIn("ben")
    a.sync.signedInAs("ben")
    assertThat(a.dao.state(Accounts.NO_SUGGESTIONS)).isEqualTo(Accounts.YES)
    assertThat(a.dao.state(Accounts.NO_HISTORY)).isEqualTo(Accounts.YES)
  }

  @Test
  fun whoSwitchedOffOnlyTheBooksStillHasSuggestionsAfterSomebodyElse(): Unit = runBlocking {
    val a = phone("A")
    a.sync.signedInAs("admin")
    a.sync.setEnabled(false)
    a.sync.signedInAs("ben")
    a.sync.signedInAs("admin")
    assertThat(a.dao.state(Accounts.OFF)).isNotNull
    assertThat(a.dao.state(Accounts.NO_SUGGESTIONS)).isNull()
  }

  /** The privacy page says so. */
  @Test
  fun theNameOfThePhoneGoesWithTheLoginWhateverItIsFor(): Unit = runBlocking {
    assumeTrue(fake != null)
    val a = phone("A")
    a.sync.setEnabled(false)
    a.suggestions.prepare()
    assertThat(fake!!.devices).containsExactly("A")
  }

  private fun bookFile(id: String) = MediaItem.Builder().setMediaId(id).setUri("http://localhost/$id").setMediaMetadata(
    MediaMetadata.Builder().setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER).build(),
  ).build()

  private companion object {
    const val MINUTE = 60_000L
  }
}
