package io.github.helios57.nitrosonic.library

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.Song
import java.util.Collections
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The suggestions below a playlist, as they are drawn, and that each control reaches what it names. */
@RunWith(AndroidJUnit4::class)
class PlaylistSuggestionsAreaTest {

  @get:Rule
  val composeRule = createComposeRule()

  private val done: MutableList<String> = Collections.synchronizedList(mutableListOf())

  private fun song(id: String) = Song(id, 1, "Song $id", null, null, null, "Somebody", null, null, 60, "mp3", null)

  private val two = PlaylistSuggestionsUiState(
    "p", listOf(SuggestionRow(song("x"), "Close to Song a and Song b"), SuggestionRow(song("y"), null)),
  )

  private var shown by mutableStateOf<PlaylistSuggestionsUiState?>(two)

  private fun show(state: PlaylistSuggestionsUiState?) {
    shown = state
    val actions = SuggestionActions(
      onLean = { done += "lean $it" },
      onAdd = { done += "add ${it.id}" },
      onRefuse = { done += "refuse ${it.id}" },
      onUndo = { done += "undo ${it.id}" },
      onPlay = { done += "play ${it.id}" },
      onRetry = { done += "retry" },
    )
    composeRule.setContent { LazyColumn { suggestionItems(shown, actions) } }
  }

  @Test
  fun eachControlIsAboutItsOwnSong() {
    show(two)
    composeRule.onNodeWithText("Close to Song a and Song b", substring = true).assertIsDisplayed()
    composeRule.onNodeWithContentDescription(addSuggestionLabel("Song y")).assertHeightIsAtLeast(40.dp).performClick()
    composeRule.onNodeWithContentDescription(refuseSuggestionLabel("Song x")).performClick()
    composeRule.onNodeWithText("Song y", substring = true).assertHeightIsAtLeast(48.dp).performClick()
    composeRule.onNodeWithText(CALMER_LABEL).performClick()
    composeRule.onNodeWithText(LIVELIER_LABEL).performClick()
    assertThat(done).containsExactly("add y", "refuse x", "play y", "lean CALMER", "lean LIVELIER")
  }

  @Test
  fun withoutACompanionThereIsNotAWordAboutIt() {
    show(null)
    composeRule.onNodeWithText(SUGGESTIONS_TITLE).assertDoesNotExist()
    composeRule.onNodeWithText(CALMER_LABEL).assertDoesNotExist()
  }

  @Test
  fun oneSentAwayCanComeBackAndWhenAllAreGoneThereAreOthers() {
    show(two.copy(rows = two.rows.map { it.copy(refused = it.song.id == "x") }))
    composeRule.onNodeWithContentDescription(addSuggestionLabel("Song x")).assertDoesNotExist()
    composeRule.onNodeWithText(OTHER_SUGGESTIONS_LABEL).assertDoesNotExist()
    composeRule.onNodeWithText(UNDO_LABEL).performClick()

    shown = two.copy(rows = two.rows.map { it.copy(refused = true) })
    composeRule.onNodeWithText(OTHER_SUGGESTIONS_LABEL).performClick()
    assertThat(done).containsExactly("undo x", "retry")
  }

  @Test
  fun itSaysHowThingsStand() {
    show(two.copy(direction = SuggestionDirection.CALMER, ready = false, rows = two.rows.map { it.copy(adding = true) }))
    composeRule.onNodeWithText(CALMER_LABEL).assertIsSelected()
    composeRule.onNodeWithText(LIVELIER_LABEL).assertIsNotSelected()
    composeRule.onNodeWithText(SUGGESTIONS_COMPARING_LABEL).assertIsDisplayed()
    composeRule.onNodeWithContentDescription(addSuggestionLabel("Song x")).assertIsNotEnabled()

    shown = PlaylistSuggestionsUiState("p", emptyList())
    composeRule.onNodeWithText(NO_SUGGESTIONS_LABEL).assertIsDisplayed()

    shown = PlaylistSuggestionsUiState("p", emptyList(), notice = SUGGESTIONS_FAILED_LABEL)
    composeRule.onNodeWithText(NO_SUGGESTIONS_LABEL).assertDoesNotExist()
    composeRule.onNodeWithText(RETRY_LABEL).performClick()
    assertThat(done).containsExactly("retry")
  }

  private inner class Companion : PlaylistSuggestionSource {
    override val available = flowOf(true)

    override suspend fun suggest(seeds: List<String>, list: String?, direction: SuggestionDirection?, count: Int): SongSuggestionsFound {
      done += "suggest $seeds $list $direction"
      return SongSuggestionsFound(listOf("x", "y").map { SongSuggestion(song(it), seeds) }, ready = true)
    }

    override suspend fun answer(list: String, song: Song, yes: Boolean?) {
      done += "answer ${song.id} $yes"
    }

    override suspend fun add(playlist: Playlist, song: Song) {
      done += "add ${song.id} to ${playlist.id}"
    }

    override suspend fun play(songs: List<Song>, startIndex: Int) {
      done += "play ${songs.map { it.id }} from $startIndex"
    }
  }

  private fun showPageOf(owner: String) {
    val playlist = Playlist("p", "Mornings", 1, 60, owner, null)
    val page = PlaylistViewModel(StoredPlaylistSource(playlist, listOf(song("a")), username = "admin"))
    val editor = PlaylistEditViewModel(NoPlaylistEdits)
    val suggesting = PlaylistSuggestionsViewModel(Companion())
    val playing = NowPlayingViewModel(MutableStateFlow(null))
    composeRule.setContent {
      PlaylistScreen(
        playlistId = "p",
        onBack = {},
        onOpenPlayer = { done += "player" },
        onAddToPlaylist = {},
        editor = editor,
        viewModel = page,
        playing = playing,
        suggesting = suggesting,
      )
    }
    composeRule.onNodeWithText("Song a").assertIsDisplayed()
  }

  @Test
  fun onAPlaylistsPageItAsksAndAnswers() {
    showPageOf("admin")
    composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText("Song x", substring = true).fetchSemanticsNodes().isNotEmpty() }
    composeRule.onNodeWithContentDescription(refuseSuggestionLabel("Song x")).performClick()
    composeRule.onNodeWithText(UNDO_LABEL).performClick()
    composeRule.onNodeWithText("Song x", substring = true).performClick()
    composeRule.onNodeWithContentDescription(addSuggestionLabel("Song y")).performClick()
    composeRule.onNodeWithText(LIVELIER_LABEL).performClick()
    composeRule.waitForIdle()

    assertThat(done.first()).isEqualTo("suggest [a] p null")
    assertThat(done.drop(1)).containsExactlyInAnyOrder(
      "answer x false", "answer x null", "play [x, y] from 0", "player", "add y to p", "answer y true", "suggest [a] p LIVELIER",
    )
  }

  @Test
  fun belowSomebodyElsesPlaylistThereIsNothing() {
    showPageOf("somebody")
    composeRule.waitForIdle()
    composeRule.onNodeWithText(SUGGESTIONS_TITLE).assertDoesNotExist()
    assertThat(done).isEmpty()
  }
}

/** Nobody to ask, which is what most people have. */
internal object NoSuggestions : PlaylistSuggestionSource {
  override val available = flowOf(false)
  override suspend fun suggest(seeds: List<String>, list: String?, direction: SuggestionDirection?, count: Int): SongSuggestionsFound? = null
  override suspend fun answer(list: String, song: Song, yes: Boolean?) = error("not asked here")
  override suspend fun add(playlist: Playlist, song: Song) = error("not asked here")
  override suspend fun play(songs: List<Song>, startIndex: Int) = error("not asked here")
}
