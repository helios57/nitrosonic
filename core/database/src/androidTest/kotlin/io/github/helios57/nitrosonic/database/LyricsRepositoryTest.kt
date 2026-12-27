package io.github.helios57.nitrosonic.database

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.nitrosonic.model.LyricLine
import io.github.helios57.nitrosonic.model.SongLyrics
import io.github.helios57.nitrosonic.model.SubsonicCredentials
import io.github.helios57.nitrosonic.network.SubsonicSource
import io.github.helios57.nitrosonic.network.SubsonicSourceFactory
import java.io.File
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LyricsRepositoryTest {

  private class Server(var words: Map<String, SongLyrics>) : SubsonicSource by FakeSubsonicSource() {
    val asked = mutableListOf<String>()
    var isUnreachable = false

    override suspend fun getLyrics(songId: String): SongLyrics? {
      asked += songId
      if (isUnreachable) throw IOException("offline")
      return words[songId]
    }
  }

  private fun words(text: String) = SongLyrics(listOf(LyricLine(0, text)), timed = false)

  private lateinit var file: File
  private lateinit var credentials: CredentialStore
  private val home = Server(mapOf("song" to words("home")))
  private val other = Server(mapOf("song" to words("other")))
  private lateinit var repository: LyricsRepository

  @Before
  fun setUp() = runTest {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    file = File(context.filesDir, "lyrics-test-${System.nanoTime()}.preferences_pb")
    credentials = CredentialStore(PreferenceDataStoreFactory.create { file })
    credentials.save(SubsonicCredentials("http://home:4533", "alice", "sesame"))
    repository = LyricsRepository(
      SubsonicSourceProvider(credentials, SubsonicSourceFactory { if ("home" in it.baseUrl) home else other }),
    )
  }

  @After
  fun tearDown() {
    if (::file.isInitialized) file.delete()
  }

  @Test
  fun aSongIsAskedForOnceAndSoIsOneWithoutWords() = runTest {
    repeat(2) {
      assertThat(repository.lyricsOf("song")).isEqualTo(words("home"))
      assertThat(repository.lyricsOf("none")).isNull()
    }

    assertThat(home.asked).containsExactly("song", "none")
  }

  @Test
  fun aFailureIsNotRememberedAsNoWords() = runTest {
    home.isUnreachable = true
    assertThat(runCatching { repository.lyricsOf("song") }.exceptionOrNull()).isInstanceOf(IOException::class.java)

    home.isUnreachable = false
    assertThat(repository.lyricsOf("song")).isEqualTo(words("home"))
  }

  @Test
  fun theSameIdOnAnotherServerIsAnotherSong() = runTest {
    repository.lyricsOf("song")

    credentials.save(SubsonicCredentials("http://other:4533", "alice", "sesame"))

    assertThat(repository.lyricsOf("song")).isEqualTo(words("other"))
  }
}
