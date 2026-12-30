package io.github.helios57.nitrosonic.model

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The same cases as `series.test.mjs` of the page for the browser. */
class BookSeriesTest {

  private fun shelf(vararg rows: Pair<String, String>) = rows.mapIndexed { i, (author, title) ->
    BookSummary(
      bookId = "b$i", libraryId = 2, title = title, author = author, coverArtId = null, fileCount = 1,
      durationMs = 1_000, positionMs = 0, isFinished = false, lastPlayedAtEpochMs = 0,
    )
  }

  private fun named(vararg rows: Pair<String, String>) =
    BookSeriesRules.of(shelf(*rows)).map { series -> listOf(series.name) + series.books.map { it.bookId } }

  @Test
  fun `a series is what carries one name, whether the artist says it or the title`() {
    assertThat(
      named(
        "Moon Foxes" to "Moon Foxes 002 – The Lamp", "Moon Foxes" to "Folge 10- Snow",
        "Moon Foxes" to "Folge 1- Hello", "Anna Berg" to "A Lone Book", "Unknown Artist" to "Moon Foxes Party",
      ),
    ).containsExactly(listOf("Moon Foxes", "b2", "b0", "b1", "b4"), listOf("A Lone Book", "b3"))
  }

  @Test
  fun `nobody is no series, and one book alone is a book`() {
    assertThat(named("Various Artists" to "One", "Various Artists" to "Two", "" to "Folge 1", "" to "Folge 2"))
      .containsExactly(listOf("One", "b0"), listOf("Two", "b1"), listOf("Folge 1", "b2"), listOf("Folge 2", "b3"))
  }

  @Test
  fun `the name most books share is taken, however the artist is written`() {
    assertThat(
      named("Berg, Anna" to "First", "Anna Berg" to "Second", "Anna Berg & Tom Tal" to "Third", "Tom Tal" to "Alone"),
    ).containsExactly(listOf("Anna Berg", "b0", "b1", "b2"), listOf("Alone", "b3"))
    assertThat(named("Zoo Gang - Folge 1" to "Zoo Gang - Folge 1", "Zoo Gang - Folge 2" to "Zoo Gang - Folge 2"))
      .containsExactly(listOf("Zoo Gang", "b0", "b1"))
  }

  @Test
  fun `every book is in exactly one place, also when two are called the same`() {
    val books = shelf("A" to "Same", "B" to "Same", "C" to "", "C" to "7", "" to "")

    assertThat(BookSeriesRules.of(books).flatMap { it.books }).containsExactlyInAnyOrderElementsOf(books)
    assertThat(BookSeriesRules.of(emptyList())).isEmpty()
  }

  @Test
  fun `the number and the title of a book in its series`() {
    fun at(title: String) = BookSeriesRules.place(title, "moonfoxes")

    assertThat(at("Moon Foxes 014 – The Newcomer / Behind it (Das Original-Hörspiel zur TV-Serie)"))
      .isEqualTo(PlaceInSeries(14, "14", "The Newcomer / Behind it"))
    assertThat(at("Folge 9- Snow")).isEqualTo(PlaceInSeries(9, "9", "Snow"))
    assertThat(at("05- Snow - Ice")).isEqualTo(PlaceInSeries(5, "5", "Snow - Ice"))
    assertThat(at("Folgen 4-6- The Lion")).isEqualTo(PlaceInSeries(4, "4–6", "The Lion"))
    assertThat(at("Moon Foxes – Lamp and Snow [Moon Foxes, Band 5]"))
      .isEqualTo(PlaceInSeries(5, "5", "Lamp and Snow"))
    assertThat(at("Moon Foxes – Lamp [live]")).isEqualTo(PlaceInSeries(null, null, "Lamp [live]"))
    // The name is part of the sentence.
    assertThat(at("Moon Foxes celebrate")).isEqualTo(PlaceInSeries(null, null, "Moon Foxes celebrate"))
    // Nothing else is left to say.
    assertThat(at("Moon Foxes 3")).isEqualTo(PlaceInSeries(3, null, "Moon Foxes 3"))
    assertThat(at("Moon Foxes -")).isEqualTo(PlaceInSeries(null, null, "Moon Foxes -"))
    assertThat(at("1984")).isEqualTo(PlaceInSeries(1984, null, "1984"))
    assertThat(at("")).isEqualTo(PlaceInSeries(null, null, ""))
  }

  @Test
  fun `the full title has the number in front, when there is one`() {
    assertThat(PlaceInSeries(14, "14", "The Newcomer").fullTitle).isEqualTo("14 · The Newcomer")
    assertThat(PlaceInSeries(null, null, "The Newcomer").fullTitle).isEqualTo("The Newcomer")
  }

  @Test
  fun `names are sorted as a person does`() {
    assertThat(listOf("part 10", "Zebra", "Äpfel", "Part 2", "Part", "Birne", "4 Birds").sortedWith(BookSeriesRules.ByName))
      .containsExactly("4 Birds", "Äpfel", "Birne", "Part", "Part 2", "part 10", "Zebra")
  }

  @Test
  fun `the finder reads the names again only when one of them changed, and always hands out the newest places`() {
    val finder = BookSeriesFinder()
    val books = shelf("Moon Foxes" to "Folge 2- Snow", "Moon Foxes" to "Folge 1- Hello")
    val before = finder.of(books)
    val heard = books.map { it.copy(positionMs = 500) }.reversed()

    assertThat(before.single().books.map { it.bookId }).containsExactly("b1", "b0")
    assertThat(finder.of(heard).single().books).containsExactly(heard[0], heard[1])
    assertThat(finder.of(heard + shelf("Anna Berg" to "Alone").map { it.copy(bookId = "z") })).hasSize(2)
    assertThat(finder.of(heard.map { it.copy(title = "Folge 3- Rain") }).single().books.map { it.title })
      .containsExactly("Folge 3- Rain", "Folge 3- Rain")
  }

  /** A real list lies outside the repository, with what the page makes of it. See `run.mjs` there. */
  @Test
  fun `a real shelf is grouped as on the page`() {
    val folder = System.getenv("BOOK_SERIES_CHECK") ?: return
    val out = java.io.File(folder, "kotlin.txt")
    val books = java.io.File(folder, "in.tsv").readLines().map { line ->
      val (id, artist, name) = line.split('\t')
      shelf(artist to name).single().copy(bookId = id)
    }
    out.writeText(
      BookSeriesRules.of(books).joinToString("\n") { series ->
        (listOf(series.key, series.name) + series.books.map { book ->
          BookSeriesRules.place(book.title, series.key).let { "${book.bookId}|${it.number}|${it.label}|${it.title}" }
        }).joinToString("\t")
      },
    )
  }
}
