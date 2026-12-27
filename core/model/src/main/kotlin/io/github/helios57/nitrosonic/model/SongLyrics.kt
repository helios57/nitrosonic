package io.github.helios57.nitrosonic.model

/** One line of a song's words. [startMs] is when it is sung, and means nothing in plain lyrics. */
data class LyricLine(val startMs: Long, val text: String)

/**
 * The words of a song.
 *
 * @property timed whether [LyricLine.startMs] says when a line is sung, so that the words can follow
 *   the music and a tap on a line can go there.
 */
data class SongLyrics(val lines: List<LyricLine>, val timed: Boolean) {

  /** The line being sung at [positionMs], or `null` before the first one and in plain lyrics. */
  fun lineAt(positionMs: Long): Int? =
    if (timed) lines.indexOfLast { it.startMs <= positionMs }.takeIf { it >= 0 } else null

  companion object {
    /**
     * [lines] as they came, or `null` where there are no words in them.
     *
     * **[saysTimed] is not believed on its own.** Many `.lrc` files carry `[00:00.000]` on every
     * line: plain lyrics in a timed format, and the server calls them synced. Followed, they would
     * stand on the last line from the first second on. Two lines sung together share a time, and so
     * do a line and its translation, so half the lines having a time of their own is enough.
     */
    fun of(lines: List<LyricLine>, saysTimed: Boolean): SongLyrics? {
      if (lines.none { it.text.isNotBlank() }) return null
      val timed = saysTimed && lines.size > 1 && lines.distinctBy { it.startMs }.size * 2 >= lines.size
      return if (timed) {
        SongLyrics(lines.sortedBy { it.startMs }, timed = true)
      } else {
        SongLyrics(lines.dropWhile { it.text.isBlank() }.dropLastWhile { it.text.isBlank() }, timed = false)
      }
    }
  }
}
