package io.github.helios57.nitrosonic.media

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.Cache
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.helios57.nitrosonic.model.Song
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** When a queue goes on by itself and, more often, when it does not. On a real player with twenty seconds of silence. */
@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class QueueContinuerTest {

  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val scope = CoroutineScope(SupervisorJob() + Handler(Looper.getMainLooper()).asCoroutineDispatcher())
  private val dir = File(context.cacheDir, "queue-continuer-test-${System.nanoTime()}")
  private val harnesses = mutableListOf<PlayerHarness>()
  private val wanted = MutableStateFlow(true)

  /** Main thread only. */
  private val asked = mutableListOf<List<String>>()
  private var answer: () -> List<Song> = { listOf(song("x"), song("y")) }

  private lateinit var cache: Cache
  private lateinit var server: MockWebServer
  private lateinit var harness: PlayerHarness
  private lateinit var continuer: QueueContinuer

  private fun song(id: String) = Song(id, 1, "Song $id", null, null, null, null, null, null, 20, "wav", null)

  private fun item(id: String, type: Int = MediaMetadata.MEDIA_TYPE_MUSIC) = MediaItem.Builder()
    .setMediaId(id).setUri(server.url("/$id.wav").toString()).setCustomCacheKey(id)
    .setMediaMetadata(MediaMetadata.Builder().setMediaType(type).build()).build()

  @Before
  fun setUp() {
    cache = MediaCache.create(context, dir, database = StandaloneDatabaseProvider(context))
    server = MockWebServer()
    server.dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse =
        MockResponse.Builder().addHeader("Content-Type", "audio/wav").body(Buffer().write(SILENCE)).build()
    }
    server.start()
    harness = player()
    harness.onMain {
      continuer = QueueContinuer(
        scope,
        object : SimilarSongs {
          override val goesOn = wanted
          override suspend fun after(queue: List<String>): List<Song> {
            asked += queue
            return answer()
          }
        },
        itemsFor = { songs -> songs.map { item(it.id) } },
      )
      continuer.attach(harness.player)
    }
  }

  @After
  fun tearDown() {
    scope.cancel()
    harnesses.forEach { it.release() }
    if (::server.isInitialized) server.close()
    if (::cache.isInitialized) cache.release()
    dir.deleteRecursively()
  }

  /** The seam and not the bare player: it is what the service hands over. */
  private fun player(): PlayerHarness {
    val factory = NitroPlayerFactory(
      context = context,
      dataSourceFactory = NitrosonicDataSourceFactory(OkHttpClient(), cache),
      loadErrorPolicy = NavidromeLoadErrorHandlingPolicy(),
      resumePolicy = NeverResume,
    )
    lateinit var created: PlayerHarness
    InstrumentationRegistry.getInstrumentation().runOnMainSync { created = PlayerHarness(factory.create()) }
    return created.also(harnesses::add)
  }

  private fun play(vararg items: MediaItem) = harness.onMain {
    harness.player.setMediaItems(items.toList())
    harness.player.prepare()
    harness.player.play()
  }

  private fun queue() = harness.onMain { List(harness.player.mediaItemCount) { harness.player.getMediaItemAt(it).mediaId } }

  /** Long enough for anything that was going to happen: asking takes no time here. */
  private fun aWhile() = harness.onMain { harness.player.currentPosition }.let { harness.awaitPositionAtLeast(it + 700) }

  @Test
  fun similarSongsFollowOnceTheLastOneBeginsAndNotBefore() {
    play(item("a"), item("b"))
    aWhile()
    assertThat(queue()).containsExactly("a", "b")

    harness.onMain { harness.player.seekToNextMediaItem() }
    harness.await("the queue to go on") { harness.player.mediaItemCount == 4 }
    assertThat(queue()).containsExactly("a", "b", "x", "y")
    assertThat(harness.onMain { harness.player.currentMediaItem!!.mediaId }).isEqualTo("b")
    aWhile()
    assertThat(harness.onMain { asked.toList() }).containsExactly(listOf("a", "b"))
  }

  @Test
  fun itGoesOnAgainAtTheNextEndAndNeverRepeatsASong() {
    play(item("a"))
    harness.await("the queue to go on") { harness.player.mediaItemCount == 3 }
    harness.onMain {
      answer = { listOf(song("a"), song("z")) }
      harness.player.seekTo(2, 0)
    }
    harness.await("the queue to go on again") { harness.player.mediaItemCount == 4 }
    assertThat(queue()).containsExactly("a", "x", "y", "z")
  }

  /** A car or a watch switches it on, and Media3 puts what is added at places drawn by lot, most of them already behind. */
  @Test
  fun withShuffleOnTheNewSongsComeNextAndTheLastOnesPlayedAreAskedAbout() {
    val found = (1..8).map { "x$it" }
    lateinit var order: List<Int>
    harness.onMain {
      answer = { found.map(::song) }
      harness.player.shuffleModeEnabled = true
      harness.player.setMediaItems(List(8) { item("s$it") })
      order = playOrder()
      // Not wherever the lot put "s0": last in one run of eight, and then the queue is asked about twice.
      harness.player.seekTo(order.first(), 0)
      harness.player.prepare()
      harness.player.play()
    }
    harness.awaitState(Player.STATE_READY)
    harness.onMain { harness.player.seekTo(order.last(), 0) }
    harness.await("the queue to go on") { harness.player.mediaItemCount == 16 }
    assertThat(harness.onMain { asked.single() }).isEqualTo(order.map { "s$it" })
    val after = harness.onMain { playOrder().map { harness.player.getMediaItemAt(it).mediaId } }
    assertThat(after).isEqualTo(order.map { "s$it" } + found)
  }

  /** Main thread only. */
  private fun playOrder(): List<Int> = harness.player.currentTimeline.let { all ->
    generateSequence(all.getFirstWindowIndex(true)) { all.getNextWindowIndex(it, Player.REPEAT_MODE_OFF, true) }
      .takeWhile { it != C.INDEX_UNSET }.toList()
  }

  @Test
  fun switchedOffTheQueueEndsAndSwitchedOnMeanwhileItGoesOn() {
    wanted.value = false
    play(item("a"))
    aWhile()
    assertThat(queue()).containsExactly("a")

    wanted.value = true
    harness.await("the queue to go on") { harness.player.mediaItemCount == 3 }
  }

  @Test
  fun aBookEndsWhereItEnds() {
    play(item("chapter", MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER))
    aWhile()
    assertThat(harness.onMain { asked.toList() }).isEmpty()
  }

  @Test
  fun onRepeatThereIsNoEnd() {
    harness.onMain { harness.player.repeatMode = Player.REPEAT_MODE_ALL }
    play(item("a"))
    aWhile()
    assertThat(harness.onMain { asked.toList() }).isEmpty()

    harness.onMain { harness.player.repeatMode = Player.REPEAT_MODE_OFF }
    harness.await("the queue to go on") { harness.player.mediaItemCount == 3 }
  }

  @Test
  fun aQueueThatStandsStillAsksNothing() {
    harness.onMain {
      harness.player.setMediaItem(item("a"))
      harness.player.prepare()
    }
    harness.awaitState(Player.STATE_READY)
    assertThat(harness.onMain { asked.toList() }).isEmpty()

    harness.onMain { harness.player.play() }
    harness.await("the queue to go on") { harness.player.mediaItemCount == 3 }
  }

  @Test
  fun nothingSimilarIsAskedForOnceAndTheMusicEnds() {
    answer = { emptyList() }
    play(item("a"))
    aWhile()
    aWhile()
    assertThat(harness.onMain { asked.size }).isEqualTo(1)
    assertThat(queue()).containsExactly("a")
  }

  @Test
  fun aFailureDisturbsNothing() {
    answer = { throw IOException("away") }
    play(item("a"))
    aWhile()
    aWhile()
    assertThat(harness.onMain { asked.size }).isEqualTo(1)
    harness.assertNoPlaybackError()
  }

  @Test
  fun anotherPlayerIsTheOneToFollow() {
    val speaker = player()
    harness.onMain { continuer.attach(speaker.player) }
    play(item("a"))
    aWhile()
    assertThat(queue()).containsExactly("a")
    harness.onMain {
      harness.player.pause()
      continuer.attach(harness.player)
      harness.player.play()
    }
    harness.await("the queue to go on") { harness.player.mediaItemCount == 3 }
  }

  private companion object {
    const val RATE = 8_000
    val SILENCE: ByteArray = (20 * RATE).let { samples ->
      ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".toByteArray()).putInt(36 + samples * 2).put("WAVEfmt ".toByteArray())
        .putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2)
        .putShort(2).putShort(16).put("data".toByteArray()).putInt(samples * 2).array()
    }
  }
}
