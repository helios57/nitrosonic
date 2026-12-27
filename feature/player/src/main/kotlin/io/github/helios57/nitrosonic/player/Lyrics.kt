package io.github.helios57.nitrosonic.player

import io.github.helios57.nitrosonic.database.LyricsRepository
import io.github.helios57.nitrosonic.model.SongLyrics
import javax.inject.Inject

/** The words of a song, as this screen needs them: a seam for the same reason [Ratings] is one. */
interface Lyrics {

  /** `null` for a song without any. Throws where the server could not be asked. */
  suspend fun of(songId: String): SongLyrics?

  class Impl @Inject constructor(private val repository: LyricsRepository) : Lyrics {
    override suspend fun of(songId: String): SongLyrics? = repository.lyricsOf(songId)
  }
}
