package io.github.helios57.nitrosonic

import android.Manifest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.Lifecycle
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import io.github.helios57.nitrosonic.designsystem.component.SONG_MENU_LABEL
import io.github.helios57.nitrosonic.model.AlbumListType
import io.github.helios57.nitrosonic.model.Song
import io.github.helios57.nitrosonic.model.SubsonicCredentials
import io.github.helios57.nitrosonic.network.SubsonicClient
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Assume.assumeNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Suggestions the whole way: real music that was really measured, the real companion service, and this app.
 *
 * Skipped unless the instrumentation argument `suggestionsUrl` names a server that has both, with the fixtures and, in
 * the same music library, eight albums "Quiet album n" and eight "Lively album n" of one song each. The titles say what
 * the music is; nothing but the measurement of the sound tells the service. The user is admin / testpass, and the app is
 * not signed in.
 */
@RunWith(AndroidJUnit4::class)
class SuggestionsJourneyTest {

  @get:Rule(order = 0)
  val notificationPermission: GrantPermissionRule =
    GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)

  @get:Rule(order = 1)
  val composeRule = createAndroidComposeRule<MainActivity>()

  private val url: String? = InstrumentationRegistry.getArguments().getString("suggestionsUrl")
  private val server by lazy { SubsonicClient(SubsonicCredentials(url!!, USERNAME, PASSWORD)) }

  @Before
  fun aPlaylistOfThreeQuietSongs() {
    assumeNotNull(url)
    runBlocking {
      deleteOurs()
      val seeds = songs().filter { it.title in SEEDS }
      check(seeds.size == SEEDS.size) { "The server has ${seeds.map(Song::title)} of $SEEDS" }
      server.createPlaylist(PLAYLIST, seeds.map(Song::id))
    }
  }

  @After
  fun leaveTheServerAsItWas() {
    if (url != null) runBlocking { deleteOurs() }
  }

  @Test
  fun aPlaylistGrowsAQueueGoesOnAndWhatWasPlayedCanBeSeenAndDeleted() {
    composeRule.reachLibraryScreen(url!!, firstAlbum = "Lively album 1")

    // ---- Below the playlist: quiet music for a quiet list ---------------------------------------
    openThePlaylist()
    val offered = suggestions()
    assertThat(offered.take(QUIET_LEFT)).allMatch { it.startsWith("Quiet") }
    assertThat(offered).doesNotContainAnyElementsOf(SEEDS)

    val taken = offered[0]
    tapSuggestion("Add $taken")
    await("the server to have $taken in the list") { taken in listed() }

    val refused = offered[1]
    tapSuggestion("Do not suggest $refused")
    awaitText("Not suggested here again")
    Thread.sleep(SETTLE_MS)
    Espresso.pressBack()
    openThePlaylist()
    assertThat(suggestions()).isNotEmpty.doesNotContain(taken, refused)

    // ---- More like this: lively music for a lively song -------------------------------------------
    composeRule.onNodeWithTag("nav:tab:Albums").performClick()
    openTheAlbum("Lively album 1")
    composeRule.onAllNodesWithContentDescription(SONG_MENU_LABEL).onFirst().performClick()
    composeRule.onNodeWithText("More like this").performClick()
    awaitText("Like Lively piece 1")
    composeRule.waitUntil("songs like it", TIMEOUT_MS) { titles().any { it != "Lively piece 1" } }
    assertThat(titles().filter { it != "Lively piece 1" }.take(3)).allMatch { it.startsWith("Lively") }
    composeRule.pressBackToLibraryScreen()

    // ---- The queue goes on by itself, once it is asked to -----------------------------------------
    openSettings()
    composeRule.onNode(hasText("Go on with similar songs") and isToggleable()).performScrollTo().performClick()
    composeRule.pressBackToLibraryScreen()
    openTheAlbum("Quiet album 8")
    composeRule.onNodeWithText("Quiet piece 8").performClick()
    composeRule.waitUntil("the player", TIMEOUT_MS) {
      composeRule.onAllNodesWithContentDescription("Play queue").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithContentDescription("Play queue").performClick()
    composeRule.waitUntil("more songs in the queue", TIMEOUT_MS) { titles().size > 1 }
    assertThat(titles()[1]).startsWith("Quiet")
    Espresso.pressBack()

    // Heard for some seconds and left: that is a skip, and the next one begins.
    Thread.sleep(LISTEN_MS)
    composeRule.onNodeWithContentDescription("Next").performClick()
    Thread.sleep(LISTEN_MS)
    composeRule.pausePlayback()

    // ---- What was played: with the server, on the screen, and gone when asked ---------------------
    // Not pressBackToLibraryScreen(): the list is scrolled down, and what that looks for is not on the screen.
    Espresso.pressBack()
    composeRule.onNodeWithTag("nav:tab:Albums").performClick()
    composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
    composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    Thread.sleep(SETTLE_MS)
    openSettings()
    composeRule.onNodeWithText("Show what is kept").performScrollTo().performClick()
    awaitText("Delete all of it")
    awaitText("Quiet piece 8")
    assertThat(texts().single { it.endsWith("skipped") }).startsWith("Quiet artist 8")
    composeRule.onNodeWithText("Delete all of it").performClick()
    awaitText("Your server keeps nothing about what you played.")
    composeRule.onNodeWithText("Close").performClick()
    composeRule.onNodeWithText("Show what is kept").performClick()
    awaitText("Your server keeps nothing about what you played.")
  }

  private fun openThePlaylist() {
    composeRule.onNodeWithTag("nav:tab:Playlists").performClick()
    awaitText(PLAYLIST)
    composeRule.onNodeWithText(PLAYLIST).performClick()
    composeRule.waitUntil("the list's songs", TIMEOUT_MS) { titles().isNotEmpty() }
  }

  /** The titles offered below the open playlist, from the top. */
  private fun suggestions(): List<String> {
    val page = composeRule.onNode(hasScrollToNodeAction())
    val found = LinkedHashSet<String>()
    // Right after signing in the app does not know yet that there is somebody to ask, and the title is not there.
    composeRule.waitUntil("suggestions", TIMEOUT_MS) {
      runCatching { page.performScrollToNode(hasText("Suggestions for this playlist")) }.isSuccess &&
        (described("Add Quiet").isNotEmpty() || described("Add Lively").isNotEmpty())
    }
    // A screen at a time: only what is near the screen exists.
    repeat(MOST_SUGGESTIONS) {
      val seen = described("Add ").filter { "piece" in it }
      found += seen.map { it.removePrefix("Add ") }
      page.performScrollToNode(hasContentDescription(seen.last()))
    }
    return found.toList()
  }

  private fun tapSuggestion(label: String) {
    composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription(label))
    composeRule.onNodeWithContentDescription(label).performClick()
  }

  private fun openTheAlbum(name: String) {
    composeRule.onAllNodes(hasScrollToNodeAction())[0].performScrollToNode(hasText(name))
    composeRule.onNodeWithText(name).performClick()
    composeRule.waitUntil("the songs of $name", TIMEOUT_MS) {
      composeRule.onAllNodesWithContentDescription(SONG_MENU_LABEL).fetchSemanticsNodes().isNotEmpty()
    }
  }

  private fun openSettings() {
    composeRule.onNodeWithContentDescription("Settings").performClick()
    awaitText("Suggest similar songs")
  }

  /** Song titles on the screen, from the top, without the ones in the bar at the bottom. */
  private fun titles(): List<String> = composeRule.onAllNodes(hasText(" piece ", substring = true)).notTheMiniPlayer()
    .fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
    .filter { TITLE.matches(it) }

  private fun texts(): List<String> = composeRule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
    .fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

  private fun described(prefix: String): List<String> =
    composeRule.onAllNodesWithContentDescription(prefix, substring = true).fetchSemanticsNodes()
      .flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }.filter { it.startsWith(prefix) }

  private fun awaitText(text: String) {
    runCatching {
      composeRule.waitUntil(TIMEOUT_MS) { composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }.onFailure { throw AssertionError("\"$text\" did not appear. On screen: ${texts()}", it) }
  }

  private fun await(what: String, look: suspend () -> Boolean) {
    val deadline = System.currentTimeMillis() + TIMEOUT_MS
    while (System.currentTimeMillis() < deadline) {
      if (runBlocking { look() }) return
      Thread.sleep(200)
    }
    throw AssertionError("Waited for $what")
  }

  private suspend fun listed(): List<String> =
    server.getPlaylist(server.getPlaylists().single { it.name == PLAYLIST }.id, MUSIC_LIBRARY_ID).songs.map(Song::title)

  private suspend fun songs(): List<Song> =
    server.getAlbumList2(MUSIC_LIBRARY_ID, AlbumListType.ALPHABETICAL_BY_NAME, size = 50, offset = 0)
      .filter { it.name.startsWith("Quiet album") }
      .flatMap { server.getAlbum(it.id, MUSIC_LIBRARY_ID).songs }

  private suspend fun deleteOurs() =
    server.getPlaylists().filter { it.name == PLAYLIST }.forEach { server.deletePlaylist(it.id) }

  private companion object {
    const val PLAYLIST = "Quiet evening (journey)"
    val SEEDS = listOf("Quiet piece 1", "Quiet piece 2", "Quiet piece 3")

    /** Eight are quiet, and three of them are in the list. One is left to chance. */
    const val QUIET_LEFT = 4
    const val MOST_SUGGESTIONS = 8
    val TITLE = Regex("(Quiet|Lively) piece \\d")

    const val MUSIC_LIBRARY_ID = 1
    const val TIMEOUT_MS = 30_000L
    const val LISTEN_MS = 5_000L
    const val SETTLE_MS = 3_000L
  }
}
