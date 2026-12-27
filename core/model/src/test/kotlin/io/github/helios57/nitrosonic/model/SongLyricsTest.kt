package io.github.helios57.nitrosonic.model

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SongLyricsTest {

  private fun lines(vararg lines: Pair<Long, String>) = lines.map { (start, text) -> LyricLine(start, text) }

  private val timed = checkNotNull(
    SongLyrics.of(lines(1_000L to "one", 5_000L to "two", 9_000L to "", 12_000L to "three"), saysTimed = true),
  )

  @Test
  fun `the line follows the position and stays until the next one`() {
    assertThat(timed.lineAt(999)).isNull()
    assertThat(timed.lineAt(1_000)).isEqualTo(0)
    assertThat(timed.lineAt(4_999)).isEqualTo(0)
    assertThat(timed.lineAt(5_000)).isEqualTo(1)
    assertThat(timed.lineAt(1_000_000)).isEqualTo(3)
  }

  @Test
  fun `a file with zero on every line is plain lyrics whatever it calls itself`() {
    val zeros = checkNotNull(SongLyrics.of(lines(0L to "one", 0L to "two", 0L to "three"), saysTimed = true))

    assertThat(zeros.timed).isFalse()
    assertThat(zeros.lineAt(60_000)).isNull()
    assertThat(zeros.lines.map { it.text }).containsExactly("one", "two", "three")
  }

  @Test
  fun `a line and its translation may share a time`() {
    val pairs = lines(1_000L to "one", 1_000L to "eins", 2_000L to "two", 2_000L to "zwei")

    assertThat(SongLyrics.of(pairs, saysTimed = true)?.timed).isTrue()
  }

  @Test
  fun `lines out of order are put in order`() {
    val lyrics = checkNotNull(SongLyrics.of(lines(9_000L to "late", 1_000L to "early"), saysTimed = true))

    assertThat(lyrics.lines.map { it.text }).containsExactly("early", "late")
  }

  @Test
  fun `times nobody promised are not used, and blank lines around the words go`() {
    val plain = checkNotNull(SongLyrics.of(lines(0L to "", 1L to "one", 2L to "", 3L to "two", 4L to " "), saysTimed = false))

    assertThat(plain.timed).isFalse()
    assertThat(plain.lines.map { it.text }).containsExactly("one", "", "two")
  }

  @Test
  fun `no words are no lyrics`() {
    assertThat(SongLyrics.of(emptyList(), saysTimed = true)).isNull()
    assertThat(SongLyrics.of(lines(0L to "", 1_000L to "  "), saysTimed = true)).isNull()
  }

  @Test
  fun `one line alone is not timed`() {
    assertThat(SongLyrics.of(lines(0L to "Instrumental"), saysTimed = true)?.timed).isFalse()
  }
}
