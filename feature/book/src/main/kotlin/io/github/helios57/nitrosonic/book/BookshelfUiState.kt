package io.github.helios57.nitrosonic.book

import io.github.helios57.nitrosonic.model.BookSeries
import io.github.helios57.nitrosonic.model.BookSeriesRules
import io.github.helios57.nitrosonic.model.BookSettings
import io.github.helios57.nitrosonic.model.BookSummary
import io.github.helios57.nitrosonic.model.ShelfSort
import io.github.helios57.nitrosonic.model.browse.BrowseText

/** Which books the shelf shows. */
enum class ShelfFilter { ALL, IN_PROGRESS, NOT_STARTED, FINISHED }

/** One place on the shelf: a series, or a book that belongs to none. */
sealed interface ShelfEntry {
  /** What the list knows it by. */
  val key: String
}

/** Several books behind one card. */
data class SeriesRow(
  override val key: String,
  val name: String,
  val coverArtId: String?,
  /** "88 books · 3 finished". */
  val countLabel: String,
) : ShelfEntry

/**
 * One row, with its words already made: the percentage and the time left are worked out once per
 * emission and not once per recomposition of every row.
 */
data class ShelfRow(
  val book: BookSummary,
  /** The book's own title, or inside a series what is left of it there. */
  val title: String,
  /** Null inside a series, whose name says it. */
  val author: String?,
  /** "45%", or null for a book that has not been started or is finished. */
  val percentLabel: String?,
  /** "3 h 12 m left" or "Finished", or null for a book that has not been started. */
  val remainingLabel: String?,
) : ShelfEntry {
  override val key: String get() = book.bookId
}

/** What the shelf shows. A sealed interface so the screen's `when` is exhaustive. */
sealed interface BookshelfUiState {

  /** The first query has not returned. */
  data object Loading : BookshelfUiState

  /** It has, and this library holds no audiobooks. */
  data object Empty : BookshelfUiState

  /**
   * The two groups are values and not getters over one list. They were getters, and every read of
   * one filtered the whole shelf again, on the main thread, each time a position was written.
   */
  data class Content(
    /** The top of the shelf: what the listener is part-way through. Always most recent first. */
    val continueListening: List<ShelfRow>,
    /** Everything else that [filter] lets through, each series as one, in [sort] order. */
    val rest: List<ShelfEntry>,
    /** What the fast-scroll index over [rest] is made of: titles, or authors when sorted by them. */
    val indexLabels: List<String>,
    val sort: ShelfSort,
    val filter: ShelfFilter,
    /** Sorting or filtering one book is not a choice. */
    val offersFilter: Boolean,
  ) : BookshelfUiState
}

/**
 * `null` is "the first query has not returned", which is a different fact from "there are no
 * audiobooks" -- collapsing them shows "you have no audiobooks" for the second before the shelf
 * loads, and that reads as a broken app rather than as a slow one.
 *
 * [books] arrives most recently heard first, and the top group keeps that. [seriesOf] finds what
 * belongs together among **all** of them, so that a filter that lets one book of a series through
 * does not turn it into another series; that one book is then shown itself.
 */
internal fun bookshelfUiState(
  books: List<BookSummary>?,
  speeds: Map<String, Float>,
  sort: ShelfSort,
  filter: ShelfFilter,
  seriesOf: (List<BookSummary>) -> List<BookSeries>,
): BookshelfUiState {
  if (books == null) return BookshelfUiState.Loading
  if (books.isEmpty()) return BookshelfUiState.Empty

  // Only the whole shelf has a top group. Under a filter, "Continue listening" over one half of
  // what the filter let through would be a heading for nothing the listener asked about.
  val current = if (filter == ShelfFilter.ALL) books.filter { it.isInProgress } else emptyList()
  val places = seriesOf(books).mapNotNull { series ->
    val shown = series.books.filter { filter.includes(it) }
    when {
      shown.size > 1 -> ShelfPlace(series.name, series.name, shown, series.key)
      // At the top already.
      shown.isEmpty() || (series.books.size == 1 && shown.single() in current) -> null
      else -> shown.single().let { ShelfPlace(it.title, it.author, shown, series = null) }
    }
  }.sortedWith(order(sort, byDate = filter == ShelfFilter.IN_PROGRESS))
  return BookshelfUiState.Content(
    continueListening = current.map { shelfRow(it, speeds) },
    rest = places.map { it.entry(speeds) },
    indexLabels = places.map { if (sort == ShelfSort.AUTHOR) it.author else it.name },
    sort = sort,
    filter = filter,
    offersFilter = books.size > 1,
  )
}

/**
 * `&& !isFinished`, not `hasStarted` alone. A finished book keeps its position, so on position
 * alone the shelf goes on offering to resume a book the listener has heard to the end.
 */
private val BookSummary.isInProgress: Boolean get() = hasStarted && !isFinished

private fun ShelfFilter.includes(book: BookSummary): Boolean = when (this) {
  ShelfFilter.ALL -> true
  ShelfFilter.IN_PROGRESS -> book.isInProgress
  // A book marked finished by hand has no position either, and it is not "not started".
  ShelfFilter.NOT_STARTED -> !book.hasStarted && !book.isFinished
  ShelfFilter.FINISHED -> book.isFinished
}

/** What stands at one place of the shelf, before it has words. [series] is null for a book itself. */
private class ShelfPlace(val name: String, val author: String, val books: List<BookSummary>, val series: String?) {
  val isFinished: Boolean = books.all { it.isFinished }
  val lastHeard: Long = books.maxOf { it.lastPlayedAtEpochMs }
  val firstId: String = books.first().bookId

  fun entry(speeds: Map<String, Float>): ShelfEntry =
    if (series == null) shelfRow(books.single(), speeds) else SeriesRow(series, name, books.cover(), countLabel(books))
}

/** The first one there is, in the order of the series. */
private fun List<BookSummary>.cover(): String? = firstNotNullOfOrNull { it.coverArtId }

/**
 * The last keys make each order total. "Recent" is by name too, up to what was heard to its end,
 * which comes last: what is being heard is at the top of the shelf already. When only that is
 * asked for, and so nothing is at the top, it is [byDate].
 */
private fun order(sort: ShelfSort, byDate: Boolean): Comparator<ShelfPlace> {
  val byName = compareBy(BookSeriesRules.ByName, ShelfPlace::name).thenBy(ShelfPlace::firstId)
  return when (sort) {
    ShelfSort.RECENT -> compareBy(ShelfPlace::isFinished)
      .thenByDescending { if (byDate || it.isFinished) it.lastHeard else 0L }
      .then(byName)
    ShelfSort.TITLE -> byName
    ShelfSort.AUTHOR -> compareBy(BookSeriesRules.ByName, ShelfPlace::author).then(byName)
  }
}

private fun countLabel(books: List<BookSummary>): String {
  val finished = books.count { it.isFinished }
  return when (finished) {
    0, books.size -> BrowseText.bookCountLabel(books.size)
    else -> "${BrowseText.bookCountLabel(books.size)} · $finished finished"
  }
}

/** What the page of one series shows. */
sealed interface BookSeriesUiState {
  data object Loading : BookSeriesUiState

  /** Its books have gone, or are called something else now. */
  data object NotFound : BookSeriesUiState

  data class Content(
    val name: String,
    val countLabel: String,
    /** The one heard last, when it is not finished. It is among [books] as well. */
    val continueListening: ShelfRow?,
    val books: List<ShelfRow>,
  ) : BookSeriesUiState
}

internal fun bookSeriesUiState(series: BookSeries?, speeds: Map<String, Float>): BookSeriesUiState {
  if (series == null) return BookSeriesUiState.NotFound
  val rows = series.books.map { book ->
    shelfRow(book, speeds)
      .copy(title = BookSeriesRules.place(book.title, series.key).fullTitle, author = null)
  }
  return BookSeriesUiState.Content(
    name = series.name,
    countLabel = countLabel(series.books),
    continueListening = rows.filter { it.book.isInProgress }.maxByOrNull { it.book.lastPlayedAtEpochMs },
    books = rows,
  )
}

private fun shelfRow(book: BookSummary, speeds: Map<String, Float>): ShelfRow {
  val row = ShelfRow(book, book.title, book.author, percentLabel = null, remainingLabel = null)
  return when {
    book.isFinished -> row.copy(remainingLabel = FINISHED_LABEL)
    book.hasStarted -> row.copy(
      percentLabel = percentLabel(book.progressFraction),
      remainingLabel = formatRemaining(
        listeningMs(book.remainingMs, speeds[book.bookId] ?: BookSettings.DEFAULT_SPEED),
      ),
    )
    else -> row
  }
}
