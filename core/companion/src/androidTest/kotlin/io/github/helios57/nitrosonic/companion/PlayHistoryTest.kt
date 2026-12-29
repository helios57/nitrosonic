package io.github.helios57.nitrosonic.companion

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.nitrosonic.database.CredentialStore
import io.github.helios57.nitrosonic.database.NitrosonicDatabase
import io.github.helios57.nitrosonic.database.entity.AlbumEntity
import io.github.helios57.nitrosonic.database.entity.LibraryEntity
import io.github.helios57.nitrosonic.database.entity.SongEntity
import io.github.helios57.nitrosonic.model.LibraryRole
import io.github.helios57.nitrosonic.model.SubsonicCredentials
import java.io.File
import java.io.IOException
import java.time.Clock
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** What the companion is told about the music somebody played, and when it is told nothing. */
@RunWith(AndroidJUnit4::class)
class PlayHistoryTest {

  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val fake = FakeCompanion()
  private val db = Room.inMemoryDatabaseBuilder(context, NitrosonicDatabase::class.java).build()
  private val file = File(context.filesDir, "history-${System.nanoTime()}.preferences_pb")
  private val credentials = CredentialStore(PreferenceDataStoreFactory.create { file })
  private val session = CompanionSession(db, credentials, Clock.systemUTC(), "Phone") { CompanionClient(it) }
  private val suggestions = Suggestions(db, credentials, session, Clock.systemUTC())
  private val history = PlayHistory(db, credentials, session, suggestions, Clock.systemUTC())
  private val now = System.currentTimeMillis()

  private fun song(id: String) = SongEntity(id, 1, "album", null, "Song $id", "Album", "Somebody", 1, 1, 180, "mp3", null, "Song $id")

  private suspend fun signIn(user: String = "admin", url: String = fake.url) =
    credentials.save(SubsonicCredentials(url, user, "testpass"))

  private fun sent(user: String = "admin") = fake.plays(user).map { it.song }

  @Before
  fun setUp(): Unit = runBlocking {
    db.libraryDao().mergeFromServer(listOf(LibraryEntity(1, "Music", LibraryRole.MUSIC)))
    db.browseDao().replaceLibraryContents(
      1, emptyList(), listOf(AlbumEntity("album", 1, null, "Album", null, null, 3, 540, "album")), listOf(song("a"), song("b"), song("c")),
    )
    signIn()
    suggestions.prepare()
  }

  @Test
  fun withSuggestionsSwitchedOffWhatWaitedIsGoneToo(): Unit = runBlocking {
    history.heard("a", now, skipped = false)
    suggestions.setEnabled(false)
    suggestions.setEnabled(true)
    history.send()
    assertThat(sent()).isEmpty()
  }

  @After
  fun tearDown() {
    db.close()
    file.delete()
    fake.close()
  }

  @Test
  fun itTellsWhatWasPlayedAndWhatWasSkippedOnce(): Unit = runBlocking {
    history.heard("a", now - 5_000, skipped = false)
    history.heard("b", now - 1_000, skipped = true)
    history.send()
    assertThat(fake.plays("admin")).containsExactly(
      Play("a", now - 5_000, false, "Song a", "Somebody"),
      Play("b", now - 1_000, true, "Song b", "Somebody"),
    )

    val before = fake.requests.size
    history.send()
    assertThat(fake.requests).describedAs("nothing new, nobody asked").hasSize(before)
  }

  @Test
  fun withoutANetworkItWaitsAndGoesLater(): Unit = runBlocking {
    fake.isDown = true
    repeat(1_201) { history.heard("a", now - it, skipped = false) }
    history.send()
    assertThat(sent()).isEmpty()

    fake.isDown = false
    history.send()
    assertThat(sent()).hasSize(1_201)
  }

  @Test
  fun aFewSongsAreSentWithoutWaitingForAnOccasion(): Unit = runBlocking {
    repeat(9) { history.heard("a", now - it, skipped = false) }
    assertThat(sent()).isEmpty()
    history.heard("a", now - 9, skipped = false)
    assertThat(sent()).hasSize(10)
  }

  @Test
  fun switchedOffNothingIsWrittenDownAndWhatWaitedIsGone(): Unit = runBlocking {
    val settings = CompanionSettings(db.companionDao())
    assertThat(settings.history.first()).isTrue
    history.heard("a", now, skipped = false)
    history.setEnabled(false)
    assertThat(settings.history.first()).isFalse
    history.heard("b", now, skipped = false)
    history.setEnabled(true)
    history.send()
    assertThat(sent()).isEmpty()

    suggestions.setEnabled(false)
    assertThat(settings.history.first()).describedAs("it is there for the suggestions only").isFalse
    history.heard("b", now, skipped = false)
    suggestions.setEnabled(true)
    history.send()
    assertThat(sent()).isEmpty()
  }

  @Test
  fun whereThereIsNoCompanionNothingIsWrittenDown(): Unit = runBlocking {
    signIn(url = "http://127.0.0.1:9")
    history.heard("a", now, skipped = false)
    assertThat(db.companionDao().heardCount()).isZero()
  }

  @Test
  fun whatOnePersonPlayedIsNeverSentAsAnothers(): Unit = runBlocking {
    history.heard("a", now, skipped = false)
    signIn("ben")
    suggestions.prepare()
    history.heard("b", now, skipped = false)
    history.send()
    assertThat(sent("ben")).containsExactly("b")
    assertThat(sent("admin")).isEmpty()

    signIn()
    suggestions.prepare()
    history.send()
    assertThat(sent("admin")).containsExactly("a")
  }

  @Test
  fun whatIsStoredCanBeSeenAndDeletedWithWhatStillWaited(): Unit = runBlocking {
    history.heard("a", now - 9_000, skipped = false)
    history.heard("b", now - 4_000, skipped = true)
    history.send()
    val stored = history.stored()
    assertThat(stored.plays).isEqualTo(2)
    assertThat(stored.sinceEpochMs).isEqualTo(now - 9_000)
    assertThat(stored.latest).containsExactly(
      StoredPlay("Song b", "Somebody", now - 4_000, true), StoredPlay("Song a", "Somebody", now - 9_000, false),
    )

    history.heard("c", now, skipped = false)
    history.delete()
    history.send()
    assertThat(sent()).isEmpty()

    fake.isDown = true
    assertThrows(IOException::class.java) { runBlocking { history.stored() } }
    assertThrows(IOException::class.java) { runBlocking { history.delete() } }
  }

  @Test
  fun whatTheCompanionWillNeverTakeIsNotSentForEver(): Unit = runBlocking {
    history.heard("a", now, skipped = false)
    fake.playsRefused = 400
    history.send()
    history.heard("b", now, skipped = false)
    history.send()
    assertThat(sent()).containsExactly("b")
  }

  @Test
  fun aSignOutLeavesNothingHere(): Unit = runBlocking {
    history.heard("a", now, skipped = false)
    history.beforeSignOut()
    assertThat(sent()).containsExactly("a")
    history.heard("b", now, skipped = false)
    fake.isDown = true
    history.beforeSignOut()
    assertThat(db.companionDao().heardCount()).isZero()
  }

  @Test
  fun aYearOldIsTooOldAndTooManyAreCutAtTheOldEnd(): Unit = runBlocking {
    fake.isDown = true
    history.heard("a", now - 366 * 86_400_000L, skipped = false)
    history.heard("b", now, skipped = false)
    fake.isDown = false
    history.send()
    assertThat(sent()).containsExactly("b")
  }
}
