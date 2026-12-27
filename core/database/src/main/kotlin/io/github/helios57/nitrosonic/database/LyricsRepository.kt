package io.github.helios57.nitrosonic.database

import io.github.helios57.nitrosonic.model.SongLyrics
import io.github.helios57.nitrosonic.network.SubsonicSource
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The words of a song, from the listener's own server: Navidrome reads them out of the `.lrc` or
 * `.txt` beside the file, or out of the file itself. Nobody else is asked.
 *
 * The last few are kept, a song without any included, so that turning the phone or coming back to
 * the player does not ask again. A failed request is not kept.
 */
@Singleton
class LyricsRepository @Inject constructor(private val sourceProvider: SubsonicSourceProvider) {

  private var askedOf: SubsonicSource? = null
  private val known = object : LinkedHashMap<String, SongLyrics?>(KEPT, LOAD_FACTOR, true) {
    override fun removeEldestEntry(eldest: Map.Entry<String, SongLyrics?>?): Boolean = size > KEPT
  }

  suspend fun lyricsOf(songId: String): SongLyrics? {
    val source = sourceProvider.current()
    synchronized(known) {
      // Another account can be another server, where the same id is another song.
      if (askedOf !== source) known.clear()
      askedOf = source
      if (songId in known) return known[songId]
    }
    val lyrics = source.getLyrics(songId)
    synchronized(known) { if (askedOf === source) known[songId] = lyrics }
    return lyrics
  }

  private companion object {
    const val KEPT = 20
    const val LOAD_FACTOR = 0.75f
  }
}
