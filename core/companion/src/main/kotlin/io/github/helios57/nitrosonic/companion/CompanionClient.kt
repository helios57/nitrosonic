package io.github.helios57.nitrosonic.companion

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

@Serializable
internal data class LoginRequest(val user: String, val token: String, val salt: String, val installId: String, val deviceName: String) {
  override fun toString() = "LoginRequest(user=$user, deviceName=$deviceName)"
}

@Serializable
internal data class LoginResponse(val key: String, val expiresAt: Long) {
  override fun toString() = "LoginResponse(expiresAt=$expiresAt)"
}

@Serializable
internal data class Change(
  val kind: String,
  val id: String,
  val at: Long,
  val baseRev: Long = 0,
  val deleted: Boolean = false,
  val data: JsonObject? = null,
  val ref: String? = null,
)

@Serializable
internal data class SyncRequest(val now: Long, val epoch: String?, val since: Long, val changes: List<Change>)

@Serializable
internal data class Item(
  val kind: String,
  val id: String,
  val at: Long,
  val rev: Long,
  val deleted: Boolean = false,
  val data: JsonObject? = null,
  val device: String = "",
  val mine: Boolean = false,
)

@Serializable
internal data class SyncResponse(val epoch: String, val rev: Long, val more: Boolean, val items: List<Item>)

@Serializable
internal data class OwnSong(val id: String, val title: String, val artist: String, val album: String, val seconds: Double)

/** A part of the list of songs here. Without [base] it is the whole list, with it what changed since that state. */
@Serializable
internal data class SongsRequest(
  val upload: String,
  val base: String?,
  val songs: List<OwnSong>,
  val removed: List<String>,
  val last: Boolean,
)

@Serializable internal data class SongsResponse(val state: String? = null)

@Serializable
internal data class SuggestRequest(
  val seeds: List<String>,
  val list: String?,
  val leaveOut: List<String>,
  val direction: String?,
  val count: Int,
)

@Serializable internal data class Suggested(val id: String, val because: List<String> = emptyList())

@Serializable
internal data class SuggestResponse(val state: String? = null, val ready: Boolean = true, val songs: List<Suggested> = emptyList())

/** @param yes null takes the answer back. */
@Serializable
internal data class AnswerRequest(val list: String, val song: String, val yes: Boolean?, val title: String, val artist: String)

/** @param at when it began. */
@Serializable internal data class Play(val song: String, val at: Long, val skipped: Boolean = false, val title: String = "", val artist: String = "")

@Serializable internal data class PlaysRequest(val now: Long, val plays: List<Play>)

@Serializable internal data class HistoryResponse(val plays: Int = 0, val since: Long? = null, val latest: List<Play> = emptyList())

@Serializable private data class Info(val service: String = "", val api: Int = 0)

/** The companion answered, and the answer was no. */
internal class RefusedException(val status: Int) : IOException("The companion refused with $status")

/**
 * Talks to the companion service, which lives under the music server's own address. Nothing is typed in anywhere, and
 * the login goes to no other host than it already does.
 */
internal class CompanionClient(serverUrl: String, private val http: OkHttpClient = shared) {

  private val base: HttpUrl? = serverUrl.toHttpUrlOrNull()?.newBuilder()?.query(null)?.fragment(null)
    ?.addPathSegments("nitrosonic/api/v1/")?.build()

  /** False when the server answers with anything else, like its own web page. @throws IOException without an answer. */
  suspend fun isThere(): Boolean = try {
    json.decodeFromString<Info>(call("GET", "info")).let { it.service == SERVICE && it.api == API }
  } catch (e: RefusedException) {
    // A gateway that is up while what is behind it is not says nothing about whether there is a companion.
    if (e.status >= 500) throw e
    false
  } catch (_: SerializationException) {
    false
  }

  suspend fun login(request: LoginRequest): LoginResponse = decode(call("POST", "login", body = body(json.encodeToString(request))))

  suspend fun sync(key: String, request: SyncRequest): SyncResponse =
    decode(call("POST", "sync", key, body(json.encodeToString(request))))

  suspend fun songs(key: String, request: SongsRequest): SongsResponse =
    decode(call("POST", "songs", key, packed(json.encodeToString(request)), PACKED))

  suspend fun suggest(key: String, request: SuggestRequest): SuggestResponse =
    decode(call("POST", "suggest", key, packed(json.encodeToString(request)), PACKED))

  suspend fun answer(key: String, request: AnswerRequest) {
    call("POST", "answer", key, body(json.encodeToString(request)))
  }

  suspend fun plays(key: String, request: PlaysRequest) {
    call("POST", "plays", key, body(json.encodeToString(request)))
  }

  suspend fun history(key: String): HistoryResponse = decode(call("GET", "me/history", key))

  suspend fun deleteHistory(key: String) {
    call("DELETE", "me/history", key)
  }

  suspend fun logout(key: String) {
    call("POST", "logout", key, body(""))
  }

  suspend fun deleteEverything(key: String) {
    call("DELETE", "me/data", key)
  }

  private inline fun <reified T> decode(text: String): T = try {
    json.decodeFromString<T>(text)
  } catch (_: SerializationException) {
    throw IOException("The companion answered something else")
  }

  private suspend fun call(method: String, path: String, key: String? = null, body: RequestBody? = null, encoding: String? = null): String {
    val url = base?.newBuilder(path)?.build() ?: throw IOException("Not an address")
    val request = Request.Builder().url(url).method(method, body)
    key?.let { request.header("Authorization", "Bearer $it") }
    encoding?.let { request.header("Content-Encoding", it) }
    return runInterruptible(Dispatchers.IO) {
      http.newCall(request.build()).execute().use { answer ->
        if (!answer.isSuccessful) throw RefusedException(answer.code)
        if (answer.body.source().request(MAX_BYTES + 1)) throw IOException("The answer is too long")
        answer.body.string()
      }
    }
  }

  internal companion object {
    const val SERVICE = "nitrosonic-companion"
    const val API = 1
    private const val MAX_BYTES = 4_000_000L
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
    private const val PACKED = "gzip"
    private val JSON_TYPE = "application/json".toMediaType()
    private fun body(text: String) = text.toRequestBody(JSON_TYPE)

    private fun packed(text: String): RequestBody {
      val bytes = ByteArrayOutputStream()
      GZIPOutputStream(bytes).bufferedWriter().use { it.write(text) }
      return bytes.toByteArray().toRequestBody(JSON_TYPE)
    }

    /** Follows no redirect: a login is for the address it was meant for. */
    private val shared = OkHttpClient.Builder().followRedirects(false).callTimeout(20, TimeUnit.SECONDS)
      .connectTimeout(6, TimeUnit.SECONDS).build()
  }
}
