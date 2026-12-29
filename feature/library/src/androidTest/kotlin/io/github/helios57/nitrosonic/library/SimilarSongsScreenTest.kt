package io.github.helios57.nitrosonic.library

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.nitrosonic.designsystem.component.ADD_TO_PLAYLIST_LABEL
import io.github.helios57.nitrosonic.designsystem.component.ADD_TO_QUEUE_LABEL
import io.github.helios57.nitrosonic.designsystem.component.PLAY_NEXT_LABEL
import io.github.helios57.nitrosonic.designsystem.component.SONG_MENU_LABEL
import io.github.helios57.nitrosonic.model.Song
import java.io.IOException
import java.util.Collections
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SimilarSongsScreenTest {

  @get:Rule
  val composeRule = createComposeRule()

  private val done: MutableList<String> = Collections.synchronizedList(mutableListOf())
  private var answer: () -> SongSuggestionsFound? =
    { SongSuggestionsFound(listOf("x", "y").map { SongSuggestion(song(it), emptyList()) }, ready = true) }

  private fun song(id: String) = Song(id, 1, "Song $id", null, null, null, "Somebody", null, null, 60, "mp3", null)

  private val source = object : SimilarSongsSource {
    override val available = flowOf(true)
    override val account = flowOf("somebody")
    override suspend fun similarTo(songId: String) = answer()
    override suspend fun play(songs: List<Song>, startIndex: Int) { done += "play ${songs.size} from $startIndex" }
    override suspend fun enqueue(songs: List<Song>) { done += "enqueue ${songs.map { it.id }}" }
    override suspend fun playNext(songs: List<Song>) { done += "next ${songs.map { it.id }}" }
  }

  private fun show() {
    val viewModel = SimilarSongsViewModel(source)
    val playing = NowPlayingViewModel(MutableStateFlow(null))
    composeRule.setContent {
      CompositionLocalProvider(LocalMoreLikeThis provides { done += "like ${it.id}" }) {
        SimilarSongsScreen(
          songId = "a",
          title = "Harbour",
          onBack = { done += "back" },
          onOpenPlayer = { done += "player" },
          onAddToPlaylist = { songs -> done += "toPlaylist ${songs.map { it.id }}" },
          viewModel = viewModel,
          playing = playing,
        )
      }
    }
  }

  private fun menu(row: Int, label: String) {
    composeRule.onAllNodesWithContentDescription(SONG_MENU_LABEL)[row].performClick()
    composeRule.onNodeWithText(label).performClick()
  }

  @Test
  fun everythingOnThePageDoesWhatItSays() {
    show()
    composeRule.onNodeWithText("Like Harbour").assertIsDisplayed()
    composeRule.onNodeWithText("Song y").performClick()
    menu(0, PLAY_NEXT_LABEL)
    menu(1, ADD_TO_QUEUE_LABEL)
    menu(0, ADD_TO_PLAYLIST_LABEL)
    menu(1, MORE_LIKE_THIS_LABEL)
    composeRule.onNodeWithText(PLAY_ALL_LABEL).performClick()
    composeRule.onNodeWithText(SHUFFLE_ALL_LABEL).performClick()
    composeRule.waitForIdle()
    assertThat(done).containsExactlyInAnyOrder(
      "play 2 from 1", "player", "next [x]", "enqueue [y]", "toPlaylist [x]", "like y",
      "play 2 from 0", "player", "play 2 from 0", "player",
    )
  }

  @Test
  fun itSaysWhenThereIsNothingAndCanBeAskedAgainAfterAFailure() {
    answer = { throw IOException("away") }
    show()
    composeRule.onNodeWithText(SUGGESTIONS_FAILED_LABEL).assertIsDisplayed()
    answer = { null }
    composeRule.onNodeWithText(RETRY_LABEL).performClick()
    composeRule.onNodeWithText(NOTHING_SIMILAR_LABEL).assertIsDisplayed()
  }

  @Test
  fun aSongThatCanGoNowhereHasNoMenuAndWithoutACompanionNoMenuMentionsIt() {
    composeRule.setContent {
      androidx.compose.foundation.layout.Column {
        SongRow(song("a"), null, playing = false, menu = songMenu({}, {}, {}), onClick = {})
        CompositionLocalProvider(LocalMoreLikeThis provides { }) {
          SongRow(song("chapter"), null, playing = false, menu = emptyList(), onClick = {})
        }
      }
    }
    composeRule.onNodeWithContentDescription(SONG_MENU_LABEL).performClick()
    composeRule.onNodeWithText(PLAY_NEXT_LABEL).assertIsDisplayed()
    composeRule.onNodeWithText(MORE_LIKE_THIS_LABEL).assertDoesNotExist()
  }
}
