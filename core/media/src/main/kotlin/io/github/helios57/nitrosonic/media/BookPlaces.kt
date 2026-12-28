package io.github.helios57.nitrosonic.media

import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import androidx.media3.common.C
import androidx.media3.common.Player
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * The file of a book that is on the player. [heardMs] counts from the last time play was pressed, and
 * [heardBeforeEpochMs] is when the book was last heard before that, null when that is not known.
 */
data class LoadedFile(val mediaId: String, val isPlaying: Boolean, val heardMs: Long, val heardBeforeEpochMs: Long?) {
  /**
   * Play was pressed, but nothing worth keeping was heard yet. Pressing it writes the old place down as the newest
   * one, and that must not count against another device that really went on. What was heard before it does count.
   */
  val hasBarelyBegun: Boolean get() = isPlaying && heardMs < BARELY_MS && heardBeforeEpochMs != null

  companion object {
    const val BARELY_MS = 60_000L
  }
}

/** Changes places in books from outside the player, and takes the player along when it holds such a book. */
@Singleton
class BookPlaces @Inject constructor(
  private val gate: ProgressGate,
  private val snapshot: AudiobookSnapshot,
) {
  private var player: Player? = null
  private var playingSince = 0L
  private var playingBook: String? = null
  private var heardBefore: Long? = null

  /** For tests, which cannot listen for a minute. */
  @VisibleForTesting var elapsedMs: () -> Long = SystemClock::elapsedRealtime

  private val _playing = MutableStateFlow<String?>(null)

  /** The file of a book that plays right now. */
  val playing: StateFlow<String?> = _playing.asStateFlow()

  private val listener = object : Player.Listener {
    override fun onEvents(player: Player, events: Player.Events) = look()
  }

  /** Main thread, like everything that touches a player. */
  fun attach(next: Player?) {
    if (next === player) return
    player?.removeListener(listener)
    player = next
    next?.addListener(listener)
    look()
  }

  private fun look() {
    val file = player?.takeIf(::isRunning)?.currentMediaItem?.takeIf(MediaItems::isBookFile)?.mediaId
    val book = file?.let(snapshot::itemFor)?.bookId
    if (file != null && (_playing.value == null || book != playingBook)) {
      playingSince = elapsedMs()
      // Now, because in a moment pressing play has made this book the last one heard.
      heardBefore = if (snapshot.isLoaded) {
        snapshot.items().values.filter { it.bookId == book }.maxOfOrNull { it.lastPlayedAtEpochMs } ?: 0L
      } else {
        null
      }
    }
    playingBook = book
    _playing.value = file
  }

  /** Waiting for the network in a tunnel is not a pause, and what comes after it is not a new beginning. */
  private fun isRunning(player: Player) =
    player.playWhenReady && (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)

  suspend fun loaded(): LoadedFile? = withContext(Dispatchers.Main.immediate) {
    val item = player?.currentMediaItem?.takeIf(MediaItems::isBookFile) ?: return@withContext null
    val isPlaying = player?.let(::isRunning) == true
    LoadedFile(item.mediaId, isPlaying, if (isPlaying) elapsedMs() - playingSince else 0, heardBefore.takeIf { isPlaying })
  }

  /**
   * Runs [change], which writes places, with nobody else writing any meanwhile. [loadedFiles] are the files of the
   * book on a player that stands still: it does not write over them until it is played again.
   */
  suspend fun <T> changing(loadedFiles: Collection<String>, change: suspend () -> T): T {
    var result: Result<T>? = null
    gate.holding(loadedFiles) { result = runCatching { change() } }
    // Play may have been pressed while the decision to hold was made. Whoever is heard is written down again.
    withContext(Dispatchers.Main.immediate) {
      player?.takeIf(::isRunning)?.currentMediaItem?.mediaId?.takeIf { it in loadedFiles }?.let(gate::release)
    }
    snapshot.refresh()
    return result!!.getOrThrow()
  }

  /** Moves the player to this place, if it holds the file. Whether it plays or not stays as it is. */
  suspend fun follow(mediaId: String, positionMs: Long): Boolean = withContext(Dispatchers.Main.immediate) {
    val player = player ?: return@withContext false
    val index = (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == mediaId }
      ?: return@withContext false
    if (player.currentMediaItemIndex != index || player.currentPosition != positionMs) {
      player.seekTo(index, positionMs.takeIf { it >= 0 } ?: C.TIME_UNSET)
    }
    true
  }
}
