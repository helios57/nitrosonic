package io.github.helios57.nitrosonic.model

import java.text.Normalizer
import java.util.Locale

/** Books that belong together, in their order. [key] is [name] without case, accents and signs. */
data class BookSeries(val key: String, val name: String, val books: List<BookSummary>)

/**
 * A book inside its series. [number] is null when its title names none, [label] is how the number is
 * written ("4–6") or null when [title] already says it, and [title] is what is left without both.
 */
data class PlaceInSeries(val number: Int?, val label: String?, val title: String) {
  /** "14 · The Newcomer". */
  val fullTitle: String get() = if (label == null) title else "$label · $title"
}

/**
 * Which books belong together, and in which order.
 *
 * Servers know no series. What there is: the artist of an album, which for a radio play is most often
 * the series and for a book its author, and titles such as "Moon Foxes 117 – ...", "Folge 3- ..." or
 * "05- ...". A name only counts as a series when at least two books carry it, so a lone book stays a
 * book.
 *
 * The page for the browser has the same rules in its `series.js`. Change both.
 */
object BookSeriesRules {
  private const val COUNTED =
    "folgen?|teil|band|vol|volume|episode|nr|fall|cd|buch|book|part|kapitel|hörspiel|hörbuch"
  private const val SPACE = "[\\s_]"
  private const val RANGE = "(?:\\s?[-–]\\s?\\d{1,4}(?!\\d))?"

  private const val MIN_NAME = 3

  /** Shorter ones would swallow every title that happens to begin like them. */
  private const val MIN_NAME_TO_START_WITH = 5

  private val NOBODY = setOf(
    "", "unknown", "unknownartist", "unknownalbum", "various", "variousartists", "verschiedene",
    "verschiedeneinterpreten", "verschiedenekunstler", "unbekannt", "unbekannterinterpret",
    "unbekannterkunstler", "diverse", "soundtrack",
  )

  private val SIGNS = Regex("[^\\p{L}\\p{N}]")
  private val WORD = Regex("[\\p{L}\\p{N}]+")
  private val DIGITS = Regex("\\d+")
  private val GENERIC = ignoringCase("^(?:$COUNTED)$")
  private val EDGE = Regex("^[\\s_:,(–—/\\-]+|[\\s_:,(–—/\\-]+$")
  private val START = Regex("^[\\s_:,–—/\\-]+")
  private val TURNED = Regex("^([^\\s,&]+), ([^,&]+)$")
  private val AND = Regex("\\s*[&,;/]\\s+")

  /** What stands before a number: "Moon Foxes" of "Moon Foxes 117 – ...". */
  private val NUMBERED = ignoringCase(
    "^(.*?[\\p{L}\\p{N}].*?)[\\s_:,(–—\\-]+(?:(?:$COUNTED)\\.?$SPACE*)?#?\\d+(?![\\p{L}\\p{N}])",
  )

  /** What stands before a dash. */
  private val DASHED = Regex("^(.*?[\\p{L}\\p{N}].*?)(?:\\s+[\\-–—]|[\\-–—:]\\s)")

  private val NUMBER = ignoringCase(
    "^(?:(?:$COUNTED)\\.?$SPACE*#?(\\d{1,4}$RANGE)(?!\\d)|" +
      "#?(\\d{1,4})(?=$SPACE*[\\-–—:._)]|$)|(0\\d{1,3})(?!\\d))[\\s_:.,)–—/\\-]*",
  )
  private val NUMBER_LATER = ignoringCase(
    "(?:^|[^\\p{L}])(?:folgen?|teil|band|vol|volume|episode|nr|buch|book|part)\\.?$SPACE*#?(\\d{1,4})(?!\\d)",
  )

  /** The name is in front of the title, and not the first words of a sentence. */
  private val FOLLOWS =
    ignoringCase("^(?:$SPACE*[:,–—/\\-]|$SPACE+(?:(?:$COUNTED)\\.?$SPACE*)?#?\\d)")
  private val BRACKETS_AT_END = Regex("\\s*[(\\[]([^()\\[\\]]*)[)\\]]\\s*$")
  private val NOISE = ignoringCase(
    "\\s*\\((?:das\\s+)?(?:original[\\s\\-]*)?(?:h(?:ö|o)rspiel|h(?:ö|o)rbuch|ungek(?:ü|u)rzt)[^)]*\\)?\\s*$",
  )

  private fun ignoringCase(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

  private fun plain(text: String): String =
    Normalizer.normalize(text.replace("ß", "ss"), Normalizer.Form.NFKD)
      .lowercase(Locale.ROOT)
      .replace(SIGNS, "")

  private fun heads(text: String): List<String> = listOf(NUMBERED, DASHED)
    .mapNotNull { it.find(text)?.groupValues?.get(1)?.replace(EDGE, "") }
    .filter { plain(it).length >= MIN_NAME && !DIGITS.matches(plain(it)) && !GENERIC.matches(it) }

  private class Names(val byArtist: List<String>, val byTitle: List<String>)

  private fun namesOf(book: BookSummary): Names {
    // "Lindgren, Astrid" is "Astrid Lindgren".
    val artist = book.author.trim().replace(TURNED, "$2 $1")
    val byArtist = if (plain(artist) in NOBODY) {
      emptyList()
    } else {
      listOf(artist) + heads(artist) +
        artist.split(AND).filter { it != artist && plain(it).length >= MIN_NAME }
    }
    return Names(
      byArtist = byArtist.filter { plain(it) !in NOBODY },
      byTitle = (heads(book.title) + book.title.trim())
        .filter { plain(it).length >= MIN_NAME && plain(it) !in NOBODY },
    )
  }

  private class Group(val key: String) {
    val spelled = mutableMapOf<String, Int>()
    val books = mutableListOf<BookSummary>()
    fun add(book: BookSummary, name: String?) {
      books += book
      if (name != null) spelled.merge(name, 1, Int::plus)
    }
  }

  /** The whole shelf, every book in exactly one series. A series of one is a book by itself. */
  fun of(books: List<BookSummary>): List<BookSeries> {
    val names = books.map { it to namesOf(it) }
    val count = mutableMapOf<String, Int>()
    // How often a name stands first, which decides between two authors of the same books.
    val first = mutableMapOf<String, Int>()
    names.forEach { (_, name) ->
      (name.byArtist + name.byTitle).map(::plain).distinct().forEach { count.merge(it, 1, Int::plus) }
      name.byArtist.firstOrNull()?.let { first.merge(plain(it.split(AND).first()), 1, Int::plus) }
    }
    fun pick(candidates: List<String>): String? = candidates
      .filter { count.getValue(plain(it)) > 1 }
      .sortedWith(compareByDescending<String> { count[plain(it)] }.thenByDescending { first[plain(it)] ?: 0 })
      .firstOrNull()

    val groups = LinkedHashMap<String, Group>()
    fun put(key: String, name: String?, book: BookSummary) =
      groups.getOrPut(key) { Group(key) }.add(book, name)

    val alone = mutableListOf<BookSummary>()
    names.forEach { (book, name) ->
      val chosen = pick(name.byArtist) ?: pick(name.byTitle)
      if (chosen != null) put(plain(chosen), chosen, book) else alone += book
    }
    groups.values.filter { it.books.size == 1 }.forEach {
      groups.remove(it.key)
      alone += it.books
    }
    // A book left over whose title begins with the name of a series is one of it.
    val series = groups.values.filter { it.key.length >= MIN_NAME_TO_START_WITH }
      .sortedByDescending { it.key.length }
    alone.forEach { book ->
      val starts = WORD.findAll(book.title).runningFold("") { soFar, word -> soFar + plain(word.value) }.toSet()
      val home = series.firstOrNull { it.key in starts }
      if (home != null) home.add(book, null) else put("book ${book.bookId}", book.title, book)
    }
    return groups.values.map { group ->
      BookSeries(
        key = group.key,
        name = group.spelled.entries
          .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
          .first().key,
        books = if (group.books.size > 1) inOrder(group.books, group.key) else group.books.toList(),
      )
    }
  }

  /** Where a book called [title] stands in the series with [key]. */
  fun place(title: String, key: String): PlaceInSeries {
    var rest = withoutName(Normalizer.normalize(title, Normalizer.Form.NFC), key)
    val found = NUMBER.find(rest)
    val said = found?.groupValues?.drop(1)?.first(String::isNotEmpty)
      ?: NUMBER_LATER.find(rest)?.groupValues?.get(1)
    val ends = said.orEmpty().split('-', '–').mapNotNull { it.trim().toIntOrNull() }
    val number = ends.firstOrNull()
    val last = ends.lastOrNull()
    val label = if (number != null && last != null && last > number) "$number–$last" else number?.toString()
    if (found != null) rest = rest.substring(found.range.last + 1)
    // "[Moon Foxes, Band 5]" at the end says nothing new either.
    rest = rest.replace(BRACKETS_AT_END) { if (plain(it.groupValues[1]).startsWith(key)) "" else it.value }
      .replace(NOISE, "")
      .replace(START, "")
      .trim()
    return PlaceInSeries(number, label.takeIf { rest.isNotEmpty() }, rest.ifEmpty { title })
  }

  /** The name in front goes, as often as it is there. */
  private tailrec fun withoutName(title: String, key: String): String {
    val after = WORD.findAll(title)
      .map { it.range.last + 1 }
      .takeWhile { plain(title.substring(0, it)).length <= key.length }
      .firstOrNull { plain(title.substring(0, it)) == key }
      ?.let(title::substring)
    return if (after == null || !FOLLOWS.containsMatchIn(after) || after.replace(EDGE, "").isEmpty()) {
      title
    } else {
      withoutName(after.replace(START, ""), key)
    }
  }

  /** By number, then those without one by title. */
  private fun inOrder(books: List<BookSummary>, key: String): List<BookSummary> = books
    .map { it to place(it.title, key) }
    .sortedWith(
      compareBy<Pair<BookSummary, PlaceInSeries>> { it.second.number ?: Int.MAX_VALUE }
        .thenBy(ByName) { it.second.title }
        .thenBy { it.first.bookId },
    )
    .map { it.first }

  /** As a person sorts names: without case and accents, "Part 2" before "Part 10". */
  object ByName : Comparator<String> {
    private val ACCENTS = Regex("\\p{M}+")
    private val PIECES = Regex("\\d+|\\D+")

    override fun compare(a: String, b: String): Int {
      val left = pieces(a)
      val right = pieces(b)
      left.zip(right).forEach { (x, y) ->
        val byNumber = if (x[0].isDigit() && y[0].isDigit()) x.toBigInteger().compareTo(y.toBigInteger()) else 0
        val order = if (byNumber != 0) byNumber else x.compareTo(y)
        if (order != 0) return order
      }
      return left.size - right.size
    }

    private fun pieces(text: String): List<String> = PIECES
      .findAll(
        Normalizer.normalize(text.replace("ß", "ss"), Normalizer.Form.NFKD)
          .lowercase(Locale.ROOT).replace(ACCENTS, ""),
      )
      .map { it.value }
      .toList()
  }
}

/**
 * [BookSeriesRules] for somebody who asks again and again. Reading the names of several hundred books
 * takes a while, and a place that was written changes none of them, so what was found is kept until a
 * book, a title or an author changes.
 */
class BookSeriesFinder {
  private var names: List<Triple<String, String, String>> = emptyList()
  private var found: List<BookSeries> = emptyList()

  @Synchronized
  fun of(books: List<BookSummary>): List<BookSeries> {
    // The order of the shelf changes with every book that is opened, and it is no reason to read again.
    val now = books.map { Triple(it.bookId, it.title, it.author) }.sortedBy { it.first }
    if (now != names) {
      found = BookSeriesRules.of(books.sortedBy(BookSummary::bookId))
      names = now
    }
    val current = books.associateBy(BookSummary::bookId)
    return found.map { series -> series.copy(books = series.books.map { current.getValue(it.bookId) }) }
  }
}
