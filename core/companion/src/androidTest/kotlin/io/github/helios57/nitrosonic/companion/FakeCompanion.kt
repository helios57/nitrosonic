package io.github.helios57.nitrosonic.companion

import io.github.helios57.nitrosonic.network.SubsonicAuth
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

  class Entry(val item: Item, val install: String)

  private val server = MockWebServer().apply {
    dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest) = synchronized(this@FakeCompanion) { answer(request) }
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
      "logout" -> MockResponse(code = 204).also { valid.remove(key) }
      "me/data" -> MockResponse(code = 204).also {
        people.remove(user)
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

  private fun ok(body: String) = MockResponse(code = 200, body = body)

  override fun close() = server.close()

  private companion object {
    /** Small, so that the tests go through more than one page. */
    const val PAGE = 3
  }
}
