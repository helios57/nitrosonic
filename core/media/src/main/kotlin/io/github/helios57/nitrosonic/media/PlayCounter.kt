package io.github.helios57.nitrosonic.media

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What counts as having played a song. */
object PlayCountPolicy {

  /** Long enough for any track, however long it is. */
  const val ENOUGH_MS = 4 * 60_000L

  /** Back within this much of the start is starting the song again; further in is looking for a spot. */
  const val RESTART_MS = 10_000L

  /** How much of a song has to be *heard*: half of it, or [ENOUGH_MS] if that comes first. */
  fun enoughMs(durationMs: Long?): Long =
    if (durationMs == null || durationMs <= 0) ENOUGH_MS else minOf(durationMs / 2, ENOUGH_MS)

  /** Heard for this long and then left: it was not wanted now. Less is looking for a song, more is hearing one. */
  const val SKIP_FROM_MS = 2_000L
  const val SKIP_UNTIL_MS = 30_000L

  /** Whether moving to [positionMs] inside a song that already counted begins another play of it. */
  fun isAnotherPlay(positionMs: Long): Boolean = positionMs < RESTART_MS
}

/**
 * Notices when a music track was really listened to, on whichever player the session is driving.
 *
 * It measures time spent playing and never the position, so skipping through a song, or dragging
 * the bar to its end, adds up to nothing. [onPlayed] is called once per play, the moment enough was
 * heard; [onLeft] once that song is over or left behind, which is when all of it that will be in
 * the streaming cache is there. [onHeard] is called with every play too, and with every song that was
 * left early for the next one; it says how long ago the song began. Everything runs on [scope], which must be the player's own (main)
 * thread.
 */
@OptIn(UnstableApi::class)
class PlayCounter(
  private val scope: CoroutineScope,
  private val onPlayed: (songId: String) -> Unit,
  private val onLeft: () -> Unit,
  private val onHeard: (songId: String, sinceMs: Long, skipped: Boolean) -> Unit,
) {
  private var player: Player? = null

  /** The song being timed; null for an audiobook, which has its own progress and is never counted. */
  private var songId: String? = null
  private var beganMs = 0L
  private var songBefore: String? = null
  private var enoughMs = 0L
  private var heardMs = 0L
  private var playingSinceMs: Long? = null
  private var counted = false
  private var due: Job? = null

  private val listener = object : Player.Listener {
    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
      // The same song put in its own place: a transcode re-issued to seek in it (`NitroPlayer`), or a
      // queue started again on the song that is playing.
      val replaced = reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED
      if (replaced && mediaItem?.mediaId == songId) return moved()
      if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) left(mediaItem?.mediaId)
      begin(mediaItem)
    }

    override fun onPositionDiscontinuity(
      oldPosition: Player.PositionInfo,
      newPosition: Player.PositionInfo,
      reason: Int,
    ) {
      if (reason == Player.DISCONTINUITY_REASON_SEEK) moved()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) = time(isPlaying)

    override fun onPlaybackStateChanged(playbackState: Int) {
      if (playbackState == Player.STATE_ENDED && counted) onLeft()
    }
  }

  /** Follows the session to [next]. Audio that moved to a speaker is still the same play. */
  fun attach(next: Player) {
    if (next === player) return
    player?.removeListener(listener)
    player = next
    next.addListener(listener)
    if (next.currentMediaItem?.mediaId == songId) time(next.isPlaying) else begin(next.currentMediaItem)
  }

  fun stop() {
    begin(null)
    player?.removeListener(listener)
    player = null
  }

  /** Somebody chose [next] while a song played. Going back to the one before says nothing about this one. */
  private fun left(next: String?) {
    val song = songId ?: return
    val now = SystemClock.elapsedRealtime()
    val heard = heardMs + (playingSinceMs?.let { now - it } ?: 0)
    if (counted || next == song || next == songBefore || heard !in PlayCountPolicy.SKIP_FROM_MS..PlayCountPolicy.SKIP_UNTIL_MS) return
    onHeard(song, now - beganMs, true)
  }

  private fun moved() {
    val current = player ?: return
    if (counted && PlayCountPolicy.isAnotherPlay(current.currentPosition)) begin(current.currentMediaItem)
  }

  private fun begin(item: MediaItem?) {
    if (counted) onLeft()
    val metadata = item?.mediaMetadata
    songBefore = songId
    beganMs = SystemClock.elapsedRealtime()
    songId = item?.mediaId?.takeIf { metadata?.mediaType == MediaMetadata.MEDIA_TYPE_MUSIC }
    enoughMs = PlayCountPolicy.enoughMs(metadata?.durationMs)
    heardMs = 0
    playingSinceMs = null
    counted = false
    time(item != null && player?.isPlaying == true)
  }

  private fun time(playing: Boolean) {
    due?.cancel()
    val now = SystemClock.elapsedRealtime()
    playingSinceMs?.let { heardMs += now - it }
    playingSinceMs = now.takeIf { playing }
    // A queue may stand here paused since yesterday.
    if (playing && heardMs == 0L) beganMs = now
    val song = songId
    if (!playing || counted || song == null) return
    due = scope.launch {
      delay(enoughMs - heardMs)
      counted = true
      onPlayed(song)
      onHeard(song, SystemClock.elapsedRealtime() - beganMs, false)
    }
  }
}
