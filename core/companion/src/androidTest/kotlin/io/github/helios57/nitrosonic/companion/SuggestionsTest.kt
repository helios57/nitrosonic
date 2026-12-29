package io.github.helios57.nitrosonic.companion

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.nitrosonic.database.CredentialStore
import io.github.helios57.nitrosonic.database.NitrosonicDatabase
import io.github.helios57.nitrosonic.database.entity.AlbumEntity
import io.github.helios57.nitrosonic.database.entity.CompanionStateEntity
import io.github.helios57.nitrosonic.database.entity.LibraryEntity
import io.github.helios57.nitrosonic.database.entity.SongEntity
import io.github.helios57.nitrosonic.model.LibraryRole
import io.github.helios57.nitrosonic.model.SubsonicCredentials
import java.io.File
import java.io.IOException
import java.time.Clock
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** What the companion is told about the songs here, and what is made of its suggestions. */
@RunWith(AndroidJUnit4::class)
class SuggestionsTest {

  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val fake = FakeCompanion()
  private val db = Room.inMemoryDatabaseBuilder(context, NitrosonicDatabase::class.java).build()
  private val file = File(context.filesDir, "suggestions-${System.nanoTime()}.preferences_pb")
  private val credentials = CredentialStore(PreferenceDataStoreFactory.create { file })
  private val session = CompanionSession(db, credentials, Clock.systemUTC(), "Phone") { CompanionClient(it) }
  private val suggestions = Suggestions(db, credentials, session, Clock.systemUTC())

  private fun song(id: String, library: Int, title: String = "Song $id") =
    SongEntity(id, library, "album-$library", null, title, "Album", "Somebody", 1, 1, 180, "mp3", null, title)

  private suspend fun library(id: Int, vararg songs: SongEntity) = db.browseDao().replaceLibraryContents(
    id, emptyList(), listOf(AlbumEntity("album-$id", id, null, "Album", null, null, songs.size, 180, "album")), songs.toList(),
  )

  private suspend fun signIn(user: String = "admin") = credentials.save(SubsonicCredentials(fake.url, user, "testpass"))

  private suspend fun suggested(vararg seeds: String) = suggestions.suggest(seeds.toList(), "list")?.songs?.map { it.song.id }

  @Before
  fun setUp(): Unit = runBlocking {
    db.libraryDao().mergeFromServer(
      listOf(LibraryEntity(1, "Music", LibraryRole.MUSIC), LibraryEntity(2, "Books", LibraryRole.AUDIOBOOKS)),
    )
    library(1, song("a", 1), song("b", 1), song("c", 1), song("d", 1))
    library(2, song("chapter", 2))
    signIn()
  }

  @After
  fun tearDown() {
    db.close()
    file.delete()
    fake.close()
  }

  @Test
  fun itToldTheCompanionAboutTheMusicOnceAndTurnsItsAnswerIntoSongs(): Unit = runBlocking {
    val answer = suggestions.suggest(listOf("a", "b"), "list", Direction.CALMER, count = 5)!!

    assertThat(answer.songs.map { it.song.title }).containsExactly("Song c", "Song d")
    assertThat(answer.songs.first().because).containsExactly("a", "b")
    assertThat(answer.ready).isTrue
    assertThat(fake.songs("admin").keys).containsExactlyInAnyOrder("a", "b", "c", "d")
    assertThat(fake.songs("admin")["a"]).isEqualTo(OwnSong("a", "Song a", "Somebody", "Album", 180.0))
    assertThat(fake.questions.single()).isEqualTo(SuggestRequest(listOf("a", "b"), "list", emptyList(), "calmer", 5))

    suggested("a")
    assertThat(fake.parts).describedAs("nothing changed, so there is nothing to tell").hasSize(1)
  }

  @Test
  fun afterwardsOnlyWhatChangedIsTold(): Unit = runBlocking {
    suggested("a")
    library(1, song("a", 1), song("b", 1, title = "Another name"), song("e", 1), song("d", 1))

    assertThat(suggested("a")).containsExactly("b", "d", "e")
    val told = fake.parts.last()
    assertThat(told.base).isNotNull
    assertThat(told.songs.map { it.id }).containsExactlyInAnyOrder("b", "e")
    assertThat(told.removed).containsExactly("c")
  }

  @Test
  fun aLongListGoesInPartsAndCountsWhenAllOfThemAreThere(): Unit = runBlocking {
    library(1, *Array(2_300) { song("s%04d".format(it), 1) })

    assertThat(suggested("s0000")).hasSize(10)
    assertThat(fake.parts.map { it.songs.size }).containsExactly(1_000, 1_000, 300)
    assertThat(fake.parts.map { it.last }).containsExactly(false, false, true)
    assertThat(fake.parts.map { it.upload }.toSet()).hasSize(1)

    library(1, song("s0000", 1), song("x", 1))
    assertThat(suggested("s0000")).containsExactly("x")
    assertThat(fake.songs("admin").keys).containsExactlyInAnyOrder("s0000", "x")
  }

  @Test
  fun aCompanionThatLostTheListIsToldAllOfItAgain(): Unit = runBlocking {
    suggested("a")
    fake.forgetSongs()
    assertThat(suggested("a")).containsExactly("b", "c", "d")

    fake.forgetSongs()
    library(1, song("a", 1), song("b", 1))
    assertThat(suggested("a")).containsExactly("b")
    assertThat(fake.parts.last().base).isNull()
  }

  @Test
  fun whatIsAlreadyInTheQueueIsNotSuggested(): Unit = runBlocking {
    val songs = suggestions.suggest(listOf("a"), null, leaveOut = listOf("b", "c"))!!.songs
    assertThat(songs.map { it.song.id }).containsExactly("d")
    assertThat(fake.questions.last().leaveOut).containsExactlyInAnyOrder("b", "c")
  }

  @Test
  fun theSettingsKnowOfItOnceTheCompanionWasToldAndNotBefore(): Unit = runBlocking {
    val settings = CompanionSettings(db.companionDao())
    assertThat(settings.suggestions.first()).isNull()
    suggestions.prepare()
    assertThat(settings.suggestions.first()).isTrue
    assertThat(fake.songs("admin")).hasSize(4)

    suggestions.setEnabled(false)
    assertThat(settings.suggestions.first()).isFalse
    suggestions.setEnabled(true)
    assertThat(settings.suggestions.first()).isTrue

    suggestions.prepare()
    assertThat(fake.parts).describedAs("told once").hasSize(1)
  }

  /** Switched off and on again, and then the same name on a server that has no companion. */
  @Test
  fun switchedOnAgainItIsOnlyThereOnceTheCompanionKnowsTheSongs(): Unit = runBlocking {
    val settings = CompanionSettings(db.companionDao())
    suggestions.setEnabled(false)
    suggestions.setEnabled(true)
    assertThat(settings.available.first()).isFalse
    assertThat(settings.suggestions.first()).describedAs("the switch stays where it was just used").isTrue

    fake.suggests = false
    suggestions.prepare()
    assertThat(settings.suggestions.first()).describedAs("there is nobody").isNull()

    val other = Suggestions(db, credentials, session, Clock.systemUTC())
    fake.suggests = true
    other.prepare()
    assertThat(settings.available.first()).isTrue
    other.setEnabled(false)
    assertThat(settings.available.first()).isFalse
  }

  @Test
  fun aServerWithoutSuggestionsDoesNotInheritThoseOfTheLastOne(): Unit = runBlocking {
    suggestions.prepare()
    credentials.save(SubsonicCredentials("http://127.0.0.1:9", "admin", "testpass"))
    suggestions.prepare()
    assertThat(CompanionSettings(db.companionDao()).suggestions.first()).isNull()
    assertThat(db.companionDao().toldSongs()).isEmpty()
  }

  @Test
  fun anotherPersonsListIsTheirOwn(): Unit = runBlocking {
    suggested("a")
    signIn("ben")
    library(1, song("a", 1), song("b", 1))
    assertThat(suggested("a")).containsExactly("b")
    assertThat(fake.songs("ben").keys).containsExactlyInAnyOrder("a", "b")
    assertThat(fake.songs("admin")).hasSize(4)
  }

  @Test
  fun aSongWithAThumbDownIsNotSuggestedAnywhere(): Unit = runBlocking {
    db.browseDao().setUserRating("c", 1)
    assertThat(suggested("a")).containsExactly("b", "d")
    assertThat(fake.questions.last().leaveOut).containsExactly("c")
  }

  @Test
  fun aSongThatIsNotHereAnyMoreIsNotShown(): Unit = runBlocking {
    suggested("a")
    val answer = suggestions.suggest(listOf("a", "gone", "chapter", "a"), null)!!
    assertThat(fake.questions.last().seeds).describedAs("only music that is here, and once").containsExactly("a")
    assertThat(answer.songs).hasSize(3)
  }

  @Test
  fun forAListOfBooksNobodyIsAsked(): Unit = runBlocking {
    assertThat(suggested("chapter")).isNull()
    assertThat(fake.requests).isEmpty()
  }

  @Test
  fun aCompanionFromBeforeSuggestionsIsLikeNone(): Unit = runBlocking {
    fake.suggests = false
    assertThat(suggested("a")).isNull()
    val asked = fake.requests.size
    assertThat(suggested("a")).isNull()
    assertThat(fake.requests).describedAs("it is not asked again each time").hasSize(asked)
  }

  @Test
  fun aServerThatWasNeverKnownToHaveACompanionIsLikeNoneWhileItIsAway(): Unit = runBlocking {
    fake.isDown = true
    assertThat(suggested("a")).isNull()
  }

  @Test
  fun aCompanionThatIsAwayIsAFailureAndNotAnEmptyAnswer(): Unit = runBlocking {
    suggested("a")
    fake.isDown = true
    assertThat(runCatching { suggested("a") }.exceptionOrNull()).isInstanceOf(IOException::class.java)
  }

  @Test
  fun switchedOffItSaysNothingAtAll(): Unit = runBlocking {
    suggestions.setEnabled(false)
    assertThat(suggested("a")).isNull()
    assertThat(fake.requests).isEmpty()
    suggestions.setEnabled(true)
    assertThat(suggested("a")).isNotEmpty
  }

  /** Between signing in and putting the last person's things away, the switch that is stored is the other person's. */
  @Test
  fun nobodyIsAskedWhileTheThingsHereAreStillSomebodyElses(): Unit = runBlocking {
    db.companionDao().setState(CompanionStateEntity(Accounts.OWNER, "ben"))
    assertThat(suggested("a")).isNull()
    assertThat(fake.requests).isEmpty()
  }

  @Test
  fun signedOutThereIsNobodyToAsk(): Unit = runBlocking {
    credentials.clear()
    assertThat(suggested("a")).isNull()
  }

  @Test
  fun itSaysWhenTheSongsAreStillBeingCompared(): Unit = runBlocking {
    fake.isReady = false
    assertThat(suggestions.suggest(listOf("a"), "list")!!.ready).isFalse
  }

  @Test
  fun anAnswerIsPassedOnAndCanBeTakenBack(): Unit = runBlocking {
    val song = suggestions.suggest(listOf("a"), "list")!!.songs.first().song
    suggestions.answer("list", song, false)
    suggestions.answer("list", song, null)
    assertThat(fake.answers).containsExactly(
      AnswerRequest("list", "b", false, "Song b", "Somebody"),
      AnswerRequest("list", "b", null, "Song b", "Somebody"),
    )
  }

  @Test
  fun twoQuestionsAtOnceSignInOnceAndTellTheListOnce(): Unit = runBlocking {
    List(4) { async { suggested("a") } }.awaitAll()
    assertThat(fake.logins).isEqualTo(1)
    assertThat(fake.parts).hasSize(1)

    fake.forgetKeys()
    List(4) { async { suggested("a") } }.awaitAll()
    assertThat(fake.logins).describedAs("each sign-in would take the key of the one before").isEqualTo(2)
  }
}
