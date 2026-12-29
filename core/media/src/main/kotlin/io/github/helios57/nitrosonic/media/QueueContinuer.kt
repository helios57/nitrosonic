package io.github.helios57.nitrosonic.media

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import io.github.helios57.nitrosonic.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** Songs to go on with when a queue runs out. Bound by `:app`, which knows who to ask. */
interface SimilarSongs {

  /** Whether the listener wants the music to go on by itself. */
  val goesOn: Flow<Boolean>

  /**
   * Songs that go with [queue], which is in the order it was played, and are not in it.
   * None when there is nobody to ask; throws when asking failed.
   */
  suspend fun after(queue: List<String>): List<Song>
}

/**
 * Adds similar songs once the last one in the queue begins, if the listener wants that.
 *
 * Only while music is really playing towards an end: not for a book, not on repeat, and not for a queue that stands
 * still. Everything runs on [scope], which must be the player's own (main) thread.
 */
class QueueContinuer(
  private val scope: CoroutineScope,
  private val similar: SimilarSongs,
  private val itemsFor: suspend (List<Song>) -> List<MediaItem>,
) {
  private var player: Player? = null
  private var wanted = false
  private var asking: Job? = null

  /** The end of a queue that was asked about, by its song and place. Once is enough, whatever the answer was. */
  private var askedAt: Pair<String, Int>? = null

  private val listener = object : Player.Listener {
    override fun onEvents(player: Player, events: Player.Events) = look()
  }

  init {
    scope.launch {
      similar.goesOn.collect {
        wanted = it
        look()
      }
    }
  }

  fun attach(next: Player) {
    if (next === player) return
    player?.removeListener(listener)
    player = next
    forget()
    next.addListener(listener)
    look()
  }

  fun stop() {
    player?.removeListener(listener)
    player = null
    forget()
  }

  private fun forget() {
    asking?.cancel()
    asking = null
    askedAt = null
  }

  private fun look() {
    val current = player
    val end = current?.takeIf { wanted && it.runsOut() }?.let { it.currentMediaItem!!.mediaId to it.currentMediaItemIndex }
    if (end == askedAt) return
    forget()
    if (current == null || end == null) return
    askedAt = end
    asking = scope.launch { goOn(current) }
  }

  private suspend fun goOn(player: Player) {
    while (true) {
      try {
        val queue = player.playOrder().map { player.getMediaItemAt(it).mediaId }
        val songs = similar.after(queue).filter { it.id !in queue }
        val items = if (songs.isEmpty()) emptyList() else itemsFor(songs).filterNot(MediaItems::isBookFile)
        if (items.isNotEmpty()) (player as? NitroPlayer)?.addToTheEnd(items) ?: player.addMediaItems(items)
        return
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        // The song still plays for a while. Whatever it was may be over before it ends.
        delay(TRY_AGAIN_MS)
      }
    }
  }

  private fun Player.runsOut(): Boolean =
    currentMediaItem?.mediaMetadata?.mediaType == MediaMetadata.MEDIA_TYPE_MUSIC &&
      playWhenReady && (playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING) &&
      repeatMode == Player.REPEAT_MODE_OFF && nextMediaItemIndex == C.INDEX_UNSET

  companion object {
    const val TRY_AGAIN_MS = 20_000L
  }
}
