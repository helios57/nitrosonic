package io.github.helios57.nitrosonic.companion

import io.github.helios57.nitrosonic.network.SubsonicAuth
import java.util.zip.GZIPInputStream
import kotlinx.serialization.json.Json
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest

/** The rules of the companion service without its database, its limits and its care about passwords. */
internal class FakeCompanion : AutoCloseable {

  private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
  private val people = mutableMapOf<String, MutableMap<Key, Entry>>()
  private val names = mutableMapOf<String, String>()
  private var keys = 0
  private var valid = mutableMapOf<String, Pair<String, String>>()
  var epoch = 1
  var isDown = false
  var logins = 0
  val requests = mutableListOf<String>()

  /** False: the version before suggestions. */
  var suggests = true
  var isReady = true
  val parts = mutableListOf<SongsRequest>()
  val questions = mutableListOf<SuggestRequest>()
  val answers = mutableListOf<AnswerRequest>()

  /** What happens elsewhere while the n-th part of a list of songs arrives, and before its answer is there. */
  var beforePart: (Int) -> Unit = {}
  var afterPart: (Int) -> Unit = {}
  private var partsSeen = 0

  val devices: Collection<String> get() = synchronized(this) { names.values.toList() }

  private val songs = mutableMapOf<String, Map<String, OwnSong>>()
  private val states = mutableMapOf<String, String>()

  class Entry(val item: Item, val install: String)

  private val server = MockWebServer().apply {
    dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse {
        val part = if (request.target.endsWith("/songs")) ++partsSeen else 0
        if (part > 0) beforePart(part)
        val answer = synchronized(this@FakeCompanion) { answer(request) }
        if (part > 0) afterPart(part)
        return answer
      }
    }
    start()
  }

  val url: String get() = server.url("/").toString()

  fun entries(user: String): Map<Key, Item> = synchronized(this) { people[user].orEmpty().mapValues { it.value.item } }

  /** As after a restored backup: what [user] had at that time, and a new beginning. */
  fun restore(user: String, entries: Map<Key, Item>) = synchronized(this) {
    val old = people[user].orEmpty()
    people[user] = entries.mapValues { (key, item) -> Entry(item, old[key]?.install ?: "?") }.toMutableMap()
    epoch++
  }

  fun songs(user: String): Map<String, OwnSong> = synchronized(this) { songs[user].orEmpty() }

  /** Each once, however often it was sent. */
  private val plays = mutableMapOf<String, LinkedHashSet<Play>>()

  /** What the next request with plays is answered with instead of taking them. */
  var playsRefused: Int? = null

  fun plays(user: String): List<Play> = synchronized(this) { plays[user].orEmpty().toList() }

  fun forgetSongs() = synchronized(this) {
    songs.clear()
    states.clear()
  }

  fun forgetKeys() = synchronized(this) { valid.clear() }

  private fun answer(request: RecordedRequest): MockResponse {
    val path = request.target.removePrefix("/nitrosonic/api/v1/")
    requests += path
    if (isDown) return MockResponse(code = 502)
    if (path == "info") return ok("""{"service":"nitrosonic-companion","api":1}""")
    if (path == "login") {
      val login = json.decodeFromString<LoginRequest>(request.body!!.utf8())
      logins++
      if (login.token != SubsonicAuth.token("testpass", login.salt)) return MockResponse(code = 401)
      names[login.installId] = login.deviceName
      val key = "key-${keys++}"
      valid[key] = login.user.lowercase() to login.installId
      return ok(json.encodeToString(LoginResponse(key, Long.MAX_VALUE)))
    }
    val key = request.headers["Authorization"]?.removePrefix("Bearer ")
    val (user, install) = valid[key] ?: return MockResponse(code = 401)
    return when (path) {
      "sync" -> ok(json.encodeToString(sync(user, install, json.decodeFromString(request.body!!.utf8()))))
      "songs" -> if (suggests) take(user, json.decodeFromString(unpacked(request))) else MockResponse(code = 404)
      "suggest" -> if (suggests) suggest(user, json.decodeFromString(unpacked(request))) else MockResponse(code = 404)
      "answer" -> MockResponse(code = 204).also { answers += json.decodeFromString<AnswerRequest>(request.body!!.utf8()) }
      "plays" -> playsRefused?.let { playsRefused = null; MockResponse(code = it) } ?: MockResponse(code = 204).also {
        val sent = json.decodeFromString<PlaysRequest>(request.body!!.utf8()).plays
        check(sent.size <= 500)
        plays.getOrPut(user, ::LinkedHashSet) += sent
      }
      "me/history" -> if (request.method == "DELETE") {
        MockResponse(code = 204).also { plays.remove(user) }
      } else {
        val all = plays[user].orEmpty().sortedByDescending { it.at }
        ok(json.encodeToString(HistoryResponse(all.size, all.lastOrNull()?.at, all.take(50))))
      }
      "logout" -> MockResponse(code = 204).also { valid.remove(key) }
      "me/data" -> MockResponse(code = 204).also {
        people.remove(user)
        plays.remove(user)
        songs.remove(user)
        states.remove(user)
        valid.values.removeAll { it.first == user }
      }
      else -> MockResponse(code = 404)
    }
  }

  private fun sync(user: String, install: String, request: SyncRequest): SyncResponse {
    val entries = people.getOrPut(user) { mutableMapOf() }
    val known = request.epoch == null || request.epoch == "$epoch.$user"
    for (change in request.changes) {
      val key = Key(change.kind, change.id)
      val stored = entries[key]
      if (stored == null && change.deleted) continue
      val successor = stored == null || known && (stored.item.rev == change.baseRev || stored.install == install)
      if (!successor && change.at <= stored!!.item.at) continue
      val rev = (entries.values.maxOfOrNull { it.item.rev } ?: 0) + 1
      entries[key] = Entry(Item(change.kind, change.id, change.at, rev, change.deleted, change.data), install)
    }
    val new = entries.values.filter { !known || it.item.rev > request.since }.sortedBy { it.item.rev }
    val page = new.take(PAGE).map { it.item.copy(device = names[it.install].orEmpty(), mine = it.install == install) }
    return SyncResponse("$epoch.$user", page.lastOrNull()?.rev ?: request.since, new.size > PAGE, page)
  }

  private fun unpacked(request: RecordedRequest): String {
    check(request.headers["Content-Encoding"] == "gzip")
    return GZIPInputStream(request.body!!.toByteArray().inputStream()).bufferedReader().readText()
  }

  private fun take(user: String, part: SongsRequest): MockResponse {
    parts += part
    if (part.base != null && part.base != states[user]) return MockResponse(code = 409)
    if (!part.last) return ok("{}")
    val all = parts.filter { it.upload == part.upload }
    val old = if (part.base == null) emptyMap() else songs[user].orEmpty()
    val new = old - all.flatMap { it.removed }.toSet() + all.flatMap { it.songs }.associateBy { it.id }
    songs[user] = new
    states[user] = "state-${new.hashCode()}"
    return ok("""{"state":"${states[user]}","songs":${new.size}}""")
  }

  /** The songs nobody asked about, in the order of their names. */
  private fun suggest(user: String, question: SuggestRequest): MockResponse {
    questions += question
    val found = songs[user].orEmpty().keys.sorted().filter { it !in question.seeds && it !in question.leaveOut }
    val answer = SuggestResponse(states[user], isReady, found.take(question.count).map { Suggested(it, question.seeds.take(2)) })
    return ok(json.encodeToString(answer))
  }

  private fun ok(body: String) = MockResponse(code = 200, body = body)

  override fun close() = server.close()

  private companion object {
    /** Small, so that the tests go through more than one page. */
    const val PAGE = 3
  }
}
