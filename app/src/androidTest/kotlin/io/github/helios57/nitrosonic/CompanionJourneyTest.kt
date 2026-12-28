package io.github.helios57.nitrosonic

import android.Manifest
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The whole way with the real companion service: this app is one device, and this class plays another one over HTTP.
 *
 * Skipped unless the instrumentation argument `companionUrl` names a server that has both, with the fixtures, the
 * users admin / testpass and kid / kidpass, and an app that is not signed in. The service has a repository of its own.
 */
@RunWith(AndroidJUnit4::class)
class CompanionJourneyTest {

  @get:Rule(order = 0)
  val notificationPermission: GrantPermissionRule =
    GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)

  @get:Rule(order = 1)
  val composeRule = createAndroidComposeRule<MainActivity>()

  private val url: String? = InstrumentationRegistry.getArguments().getString("companionUrl")

  @Test
  fun aBookGoesOnFromAnotherDeviceAndEachPersonKeepsTheirOwn() {
    assumeNotNull(url)
    val other = OtherDevice(url!!)
    other.call("DELETE", "me/data")
    other.signIn()

    // Heard here, known there.
    composeRule.reachLibraryScreen(url)
    openTheBook()
    composeRule.startBookFromTheTop()
    Thread.sleep(LISTEN_MS)
    composeRule.pausePlayback()
    // Not the first one that arrives: pressing play sends the start of the book.
    val here = await("the other device to learn of the place") {
      other.places().singleOrNull { it.getJSONObject("data").getLong("positionMs") in 1_000L..9_000L }
    }
    val file = here.getString("id")

    // Heard there, and play pressed here: it goes on from there.
    other.listensTo(file, OTHER_PLACE_MS, here.getInt("rev"))
    composeRule.pressBackToLibraryScreen()
    openTheBook()
    composeRule.onNodeWithText("Resume").performClick()
    Thread.sleep(LISTEN_MS)
    composeRule.pausePlayback()
    val gone = await("the place to be written down") { place(file)?.takeIf { it > OTHER_PLACE_MS - REWIND_MS } }
    assertThat(gone).isLessThan(BOOK_MS)

    // Somebody else on this phone starts with nothing, and leaves nothing behind.
    composeRule.pressBackToLibraryScreen()
    signOut()
    composeRule.reachLibraryScreen(url, "kid", "kidpass")
    openTheBook()
    composeRule.onNodeWithText("Resume").assertDoesNotExist()
    assertThat(place(file)).isNull()

    composeRule.pressBackToLibraryScreen()
    signOut()
    composeRule.reachLibraryScreen(url)
    openTheBook()
    composeRule.onNodeWithText("Resume").assertExists()
    assertThat(place(file)).isGreaterThan(OTHER_PLACE_MS - REWIND_MS)
  }

  private fun openTheBook() {
    composeRule.openBookshelf()
    composeRule.openBookNamed("Second Book")
  }

  private fun signOut() {
    composeRule.onNodeWithContentDescription("Settings").performClick()
    composeRule.waitUntil(TIMEOUT_MS) { composeRule.onAllNodesWithText("Sign out").fetchSemanticsNodes().isNotEmpty() }
    composeRule.onNodeWithText("Sign out").performScrollTo().performClick()
    composeRule.onNode(hasText("Sign out") and hasAnyAncestor(isDialog())).performClick()
    composeRule.waitUntil(TIMEOUT_MS) { composeRule.onAllNodesWithText("Server URL").fetchSemanticsNodes().isNotEmpty() }
  }

  private fun place(file: String): Long? = runBlocking { journeyProgressDao().find(file)?.positionMs }

  private fun <T : Any> await(what: String, look: () -> T?): T {
    val deadline = System.currentTimeMillis() + TIMEOUT_MS
    while (System.currentTimeMillis() < deadline) {
      look()?.let { return it }
      Thread.sleep(200)
    }
    throw AssertionError("Waited for $what")
  }

  /** What another phone says to the service, in the words of the interface and without any code of this app. */
  private class OtherDevice(private val url: String) {
    private var key = ""

    init {
      signIn()
    }

    fun signIn() {
      val hash = MessageDigest.getInstance("MD5").digest("testpasssalt1234".toByteArray()).joinToString("") { "%02x".format(it) }
      val login = JSONObject(
        mapOf("user" to "admin", "token" to hash, "salt" to "salt1234", "installId" to "other-device-0001", "deviceName" to "Tablet"),
      )
      key = JSONObject(call("POST", "login", login)).getString("key")
    }

    fun places(changes: JSONArray = JSONArray()): List<JSONObject> {
      val request = JSONObject(mapOf("now" to System.currentTimeMillis(), "since" to 0)).put("changes", changes)
      val items = JSONObject(call("POST", "sync", request)).getJSONArray("items")
      return (0 until items.length()).map(items::getJSONObject).filter { it.getString("kind") == "progress" && !it.optBoolean("deleted") }
    }

    fun listensTo(file: String, positionMs: Long, rev: Int) {
      val data = JSONObject(mapOf("positionMs" to positionMs, "finished" to false))
      val change = JSONObject(mapOf("kind" to "progress", "id" to file, "at" to System.currentTimeMillis(), "baseRev" to rev))
      places(JSONArray().put(change.put("data", data)))
    }

    fun call(method: String, path: String, body: JSONObject? = null): String {
      val connection = URL("$url/nitrosonic/api/v1/$path").openConnection() as HttpURLConnection
      connection.requestMethod = method
      if (path != "login") connection.setRequestProperty("Authorization", "Bearer $key")
      if (body != null) {
        connection.setRequestProperty("Content-Type", "application/json")
        connection.doOutput = true
        connection.outputStream.use { it.write(body.toString().toByteArray()) }
      }
      check(connection.responseCode < 300) { "$method $path: ${connection.responseCode}" }
      return connection.inputStream.use { it.readBytes().decodeToString() }
    }
  }

  private companion object {
    const val TIMEOUT_MS = 30_000L
    const val LISTEN_MS = 4_000L
    const val BOOK_MS = 21_000L

    /** Out of reach for a book that plays on from where it was left here. */
    const val OTHER_PLACE_MS = 13_000L
    const val REWIND_MS = 2_500L
  }
}
