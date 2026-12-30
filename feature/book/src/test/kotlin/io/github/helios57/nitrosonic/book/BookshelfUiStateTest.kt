package io.github.helios57.nitrosonic.book

import io.github.helios57.nitrosonic.model.BookSeries
import io.github.helios57.nitrosonic.model.BookSeriesRules
import io.github.helios57.nitrosonic.model.BookSummary
import io.github.helios57.nitrosonic.model.ShelfSort
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class BookshelfUiStateTest {

  private fun book(id: String, started: Boolean, finished: Boolean = false) = BookSummary(
    bookId = id, libraryId = 2, title = id, author = "$id Author", coverArtId = null, fileCount = 1,
    durationMs = 1_000, positionMs = if (started) 500 else 0, isFinished = finished,
    lastPlayedAtEpochMs = if (started) 1L else 0L,
  )

  private fun shelf(
    books: List<BookSummary>?,
    speeds: Map<String, Float> = emptyMap(),
    sort: ShelfSort = ShelfSort.RECENT,
    filter: ShelfFilter = ShelfFilter.ALL,
  ) = bookshelfUiState(books, speeds, sort, filter, BookSeriesRules::of)

  private fun content(
    books: List<BookSummary>,
    speeds: Map<String, Float> = emptyMap(),
    sort: ShelfSort = ShelfSort.RECENT,
    filter: ShelfFilter = ShelfFilter.ALL,
  ) = shelf(books, speeds, sort, filter) as BookshelfUiState.Content

  private fun List<ShelfEntry>.ids() = map { it.key }

  private fun List<ShelfEntry>.books() = map { it as ShelfRow }

  @Test
  fun `nothing loaded yet is loading, and no books is empty`() {
    // Three distinct states from three inputs. Collapsing "not loaded" and "none" shows a listener
    // "you have no audiobooks" for the second before the first query returns, which reads as a
    // broken app rather than as a slow one.
    assertThat(shelf(null)).isEqualTo(BookshelfUiState.Loading)
    assertThat(shelf(emptyList())).isEqualTo(BookshelfUiState.Empty)
    assertThat(shelf(listOf(book("a", started = false))))
      .isInstanceOf(BookshelfUiState.Content::class.java)
  }

  @Test
  fun `most recent first puts what is finished last, and the rest by name`() {
    val books = listOf(
      book("new z", started = false),
      book("old", started = true, finished = true).copy(lastPlayedAtEpochMs = 5L),
      book("just done", started = true, finished = true).copy(lastPlayedAtEpochMs = 9L),
      book("new a", started = false),
    )

    assertThat(content(books).rest.ids()).containsExactly("new a", "new z", "just done", "old")
  }

  @Test
  fun `asked for what is in progress, the one heard last is first`() {
    val books = listOf(
      book("a", started = true).copy(lastPlayedAtEpochMs = 3L),
      book("b", started = true).copy(lastPlayedAtEpochMs = 7L),
    )

    assertThat(content(books, filter = ShelfFilter.IN_PROGRESS).rest.ids()).containsExactly("b", "a")
    assertThat(content(books, sort = ShelfSort.TITLE, filter = ShelfFilter.IN_PROGRESS).rest.ids())
      .containsExactly("a", "b")
  }

  @Test
  fun `by title and by author, whatever the case, and the same way every time`() {
    val books = listOf(
      book("1", started = false).copy(title = "beta", author = "Zola"),
      book("3", started = false).copy(title = "alphabet", author = "adams a"),
      book("2", started = false).copy(title = "Alpha", author = "Adams B"),
      book("4", started = false).copy(title = "Gamma", author = "adams c"),
    )

    assertThat(content(books, sort = ShelfSort.TITLE).rest.ids()).containsExactly("2", "3", "1", "4")
    assertThat(content(books, sort = ShelfSort.AUTHOR).rest.ids()).containsExactly("3", "2", "4", "1")
  }

  @Test
  fun `two rows of one name stand the same way every time`() {
    val books = listOf("2", "1").map { book(it, started = false).copy(title = "Same") }
    val each = { list: List<BookSummary> -> list.map { BookSeries(it.bookId, it.title, listOf(it)) } }

    val content = bookshelfUiState(books, emptyMap(), ShelfSort.TITLE, ShelfFilter.ALL, each)
    assertThat((content as BookshelfUiState.Content).rest.ids()).containsExactly("1", "2")
  }

  @Test
  fun `an order moves the shelf and never what is being listened to`() {
    val books = listOf(
      book("zed", started = true), book("alpha", started = true), book("beta", started = false),
    )

    assertThat(content(books, sort = ShelfSort.TITLE).continueListening.ids())
      .containsExactly("zed", "alpha")
  }

  @Test
  fun `the fast-scroll index is made of what the shelf is ordered by`() {
    val books = listOf(
      book("1", started = false).copy(title = "Beta", author = "Adams"),
      book("2", started = false).copy(title = "Alpha", author = "Zola"),
    )

    assertThat(content(books, sort = ShelfSort.TITLE).indexLabels).containsExactly("Alpha", "Beta")
    assertThat(content(books, sort = ShelfSort.AUTHOR).indexLabels).containsExactly("Adams", "Zola")
  }

  @Test
  fun `each filter shows its own books, in one list`() {
    val books = listOf(
      book("open", started = true),
      book("done", started = true, finished = true),
      // Marked finished by hand, so there is no position in it.
      book("ticked", started = false, finished = true),
      book("new", started = false),
    )

    val inProgress = content(books, filter = ShelfFilter.IN_PROGRESS)
    assertThat(inProgress.continueListening).isEmpty()
    assertThat(inProgress.rest.ids()).containsExactly("open")
    assertThat(content(books, filter = ShelfFilter.NOT_STARTED).rest.ids()).containsExactly("new")
    assertThat(content(books, filter = ShelfFilter.FINISHED).rest.ids())
      .containsExactly("done", "ticked")
  }

  @Test
  fun `a filter nothing passes is an empty list on a shelf with books, not an empty shelf`() {
    val content = content(
      listOf(book("a", started = false), book("b", started = false)),
      filter = ShelfFilter.FINISHED,
    )

    assertThat(content.rest).isEmpty()
    assertThat(content.filter).isEqualTo(ShelfFilter.FINISHED)
    assertThat(content.offersFilter).isTrue
  }

  @Test
  fun `one book is not offered a filter, and two are`() {
    assertThat(content(listOf(book("a", started = true))).offersFilter).isFalse
    assertThat(content(listOf(book("a", started = true), book("b", started = true))).offersFilter)
      .isTrue
  }

  @Test
  fun `a book in progress says how far and how long, at the speed it is heard at`() {
    val book = book("a", started = true).copy(durationMs = 10_800_000L, positionMs = 3_600_000L)

    val normal = content(listOf(book)).continueListening.single()
    assertThat(normal.percentLabel).isEqualTo("33%")
    assertThat(normal.remainingLabel).isEqualTo("2 h 0 m left")

    val double = content(listOf(book), speeds = mapOf("a" to 2f, "b" to 3f)).continueListening.single()
    assertThat(double.percentLabel).isEqualTo("33%")
    assertThat(double.remainingLabel).isEqualTo("1 h 0 m left")
  }

  @Test
  fun `a finished book says so, and one never opened says nothing`() {
    val content =
      content(listOf(book("done", started = true, finished = true), book("new", started = false)))

    assertThat(content.rest.books().map { it.remainingLabel }).containsExactly(null, FINISHED_LABEL)
    assertThat(content.rest.books().map { it.percentLabel }).containsExactly(null, null)
  }

  @Test
  fun `the continue-listening group is what has been started`() {
    val books = listOf(book("zed", started = true), book("alpha", started = false))

    val content = content(books)

    assertThat(content.continueListening.ids()).containsExactly("zed")
    assertThat(content.rest.ids()).containsExactly("alpha")
  }

  @Test
  fun `a book heard to the end leaves the continue-listening group without leaving the shelf`() {
    // The second half of `hasStarted && !isFinished`, and the only case that can tell that
    // conjunction from `hasStarted` alone: a finished book still has a position, so a shelf that
    // grouped on position keeps offering to resume a book the listener has finished. It stays on
    // the shelf -- deleting it from the shelf is a different, wrong answer.
    val books = listOf(book("done", started = true, finished = true), book("open", started = true))

    val content = content(books)

    assertThat(content.continueListening.ids()).containsExactly("open")
    assertThat(content.rest.ids()).containsExactly("done")
  }

  @Test
  fun `the two groups always partition the shelf`() {
    // One `partition`, so the pair cannot drop a book or show one twice -- which a hand-written
    // second predicate can, and which is invisible on a shelf of two.
    val books = listOf(
      book("zed", started = true),
      book("alpha", started = false),
      book("done", started = true, finished = true),
    )

    val content = content(books)

    assertThat((content.continueListening + content.rest.books()).map { it.book })
      .containsExactlyInAnyOrderElementsOf(books)
  }

  /** Episode 1 is finished, 2 is being heard, 10 is new. Handed over in no order. */
  private val foxes = listOf(
    book("f10", started = false).copy(title = "Moon Foxes 10 - Snow", author = "Moon Foxes"),
    book("f2", started = true).copy(title = "Folge 2: The Lamp", author = "Moon Foxes", coverArtId = "c2"),
    book("f1", started = true, finished = true).copy(title = "Moon Foxes 1 - Hello", author = "Moon Foxes"),
  )

  private val alone = book("z", started = false).copy(title = "A Lone Book", author = "Zoe Berg")

  @Test
  fun `a series is one row with its count, and what is being heard is at the top as well`() {
    val content = content(foxes + alone)

    assertThat(content.continueListening.ids()).containsExactly("f2")
    assertThat(content.rest).hasSize(2)
    assertThat(content.rest[0].key).isEqualTo("z")
    val series = content.rest[1] as SeriesRow
    assertThat(series.name).isEqualTo("Moon Foxes")
    assertThat(series.countLabel).isEqualTo("3 books · 1 finished")
    // The first of its books that has one.
    assertThat(series.coverArtId).isEqualTo("c2")
  }

  @Test
  fun `nothing finished or everything finished is not said in numbers`() {
    val none = foxes.map { it.copy(isFinished = false) }
    val every = foxes.map { it.copy(isFinished = true) }

    assertThat((content(none).rest.single() as SeriesRow).countLabel).isEqualTo("3 books")
    assertThat((content(every).rest.single() as SeriesRow).countLabel).isEqualTo("3 books")
  }

  @Test
  fun `a filter counts what it lets through, and a single book of a series is shown itself`() {
    val two = foxes + foxes[0].copy(bookId = "f11", title = "Moon Foxes 11 - Ice")

    val new = content(two, filter = ShelfFilter.NOT_STARTED).rest.single() as SeriesRow
    assertThat(new.countLabel).isEqualTo("2 books")
    val finished = content(two, filter = ShelfFilter.FINISHED).rest.single() as ShelfRow
    assertThat(finished.key).isEqualTo("f1")
    // Alone it needs its whole name.
    assertThat(finished.title).isEqualTo("Moon Foxes 1 - Hello")
  }

  @Test
  fun `a series stands among the books by its name, by title and by author`() {
    val last = alone.copy(bookId = "y", title = "Yard", author = "Ada")

    assertThat(content(foxes + alone + last, sort = ShelfSort.TITLE).rest.map { it.key })
      .containsExactly("z", series(foxes).key, "y")
    assertThat(content(foxes + alone + last, sort = ShelfSort.AUTHOR).rest.map { it.key })
      .containsExactly("y", series(foxes).key, "z")
  }

  private fun series(books: List<BookSummary>) = BookSeriesRules.of(books).single()

  @Test
  fun `inside a series the books are in its order, without its name in front of each`() {
    val state = bookSeriesUiState(series(foxes), mapOf("f2" to 2f)) as BookSeriesUiState.Content

    assertThat(state.name).isEqualTo("Moon Foxes")
    assertThat(state.countLabel).isEqualTo("3 books · 1 finished")
    assertThat(state.books.map { it.title }).containsExactly("1 · Hello", "2 · The Lamp", "10 · Snow")
    assertThat(state.books.map { it.author }).containsExactly(null, null, null)
    assertThat(state.continueListening?.key).isEqualTo("f2")
  }

  @Test
  fun `of several being heard the last one goes on, and of none nothing does`() {
    val heard = foxes.mapIndexed { i, it ->
      it.copy(positionMs = 5, isFinished = false, lastPlayedAtEpochMs = if (i == 0) 9L else 2L)
    }
    val new = foxes.map { it.copy(positionMs = 0, isFinished = false) }

    assertThat((bookSeriesUiState(series(heard), emptyMap()) as BookSeriesUiState.Content).continueListening?.key)
      .isEqualTo("f10")
    assertThat((bookSeriesUiState(series(new), emptyMap()) as BookSeriesUiState.Content).continueListening)
      .isNull()
  }

  @Test
  fun `a series that has gone says so`() {
    assertThat(bookSeriesUiState(null, emptyMap())).isEqualTo(BookSeriesUiState.NotFound)
  }
}
