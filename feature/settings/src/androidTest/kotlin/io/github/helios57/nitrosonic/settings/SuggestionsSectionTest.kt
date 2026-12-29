package io.github.helios57.nitrosonic.settings

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SuggestionsSectionTest {

  @get:Rule
  val composeRule = createComposeRule()

  private val control = object : SuggestionsControl {
    override val state = MutableStateFlow<SuggestionsState?>(SuggestionsState(enabled = true, goesOn = false, remembers = true))
    var stored: suspend () -> StoredHistory = { StoredHistory(2, 1_800_000_000_000, listOf(HeardSong("Harbour", "Anna", 1_800_000_100_000, true))) }
    var deletions = 0
    var canDelete = true

    override fun setEnabled(enabled: Boolean) {
      state.value = state.value?.copy(enabled = enabled)
    }

    override fun setGoesOn(goesOn: Boolean) {
      state.value = state.value?.copy(goesOn = goesOn)
    }

    override fun setRemembers(remembers: Boolean) {
      state.value = state.value?.copy(remembers = remembers)
    }

    override suspend fun stored() = stored.invoke()

    override suspend fun delete() {
      if (!canDelete) throw IOException("away")
      deletions++
      stored = { StoredHistory(0, null, emptyList()) }
    }
  }

  private fun show() = composeRule.setContent { SuggestionsSection(control).Content(onNavigate = {}) }

  @Test
  fun bothSwitchesShowAndChangeTheirOwnSetting() {
    show()
    composeRule.onNodeWithText(GOES_ON_TITLE).assertIsOff().performClick()
    composeRule.onNodeWithText(GOES_ON_TITLE).assertIsOn()
    composeRule.onNodeWithText(SUGGESTIONS_SETTING_TITLE).assertIsOn().performClick()
    composeRule.onNodeWithText(SUGGESTIONS_SETTING_TITLE).assertIsOff()
    composeRule.onNodeWithText(GOES_ON_TITLE).assertDoesNotExist()
    composeRule.onNodeWithText(HISTORY_TITLE).assertDoesNotExist()
    composeRule.onNodeWithText(HISTORY_SHOW_LABEL).assertExists()
  }

  @Test
  fun whatIsKeptCanBeLookedAtAndDeleted() {
    show()
    composeRule.onNodeWithText(HISTORY_TITLE).assertIsOn().performClick()
    composeRule.onNodeWithText(HISTORY_TITLE).assertIsOff()

    composeRule.onNodeWithText(HISTORY_SHOW_LABEL).performClick()
    composeRule.onNodeWithText("2 songs since", substring = true).assertExists()
    composeRule.onNodeWithText("Harbour").assertExists()
    composeRule.onNodeWithText("Anna", substring = true).assertTextContains("skipped", substring = true)
    composeRule.onNodeWithText(HISTORY_DELETE_LABEL).performClick()
    composeRule.onNodeWithText(HISTORY_EMPTY_TEXT).assertExists()
    composeRule.onNodeWithText(HISTORY_DELETE_LABEL).assertDoesNotExist()
    assertThat(control.deletions).isEqualTo(1)
    composeRule.onNodeWithText(HISTORY_CLOSE_LABEL).performClick()
    composeRule.onNodeWithText(HISTORY_EMPTY_TEXT).assertDoesNotExist()
  }

  @Test
  fun aServerOutOfReachIsSaidAndNothingSeemsDeleted() {
    control.canDelete = false
    show()
    composeRule.onNodeWithText(HISTORY_SHOW_LABEL).performClick()
    composeRule.onNodeWithText(HISTORY_DELETE_LABEL).performClick()
    composeRule.onNodeWithText(HISTORY_NOT_DELETED_TEXT).assertExists()
    composeRule.onNodeWithText("Harbour").assertExists()
    composeRule.onNodeWithText(HISTORY_CLOSE_LABEL).performClick()

    control.stored = { throw IOException("away") }
    composeRule.onNodeWithText(HISTORY_SHOW_LABEL).performClick()
    composeRule.onNodeWithText(HISTORY_AWAY_TEXT).assertExists()
  }

  @Test
  fun aServerThatCannotSuggestAnythingShowsNothing() {
    control.state.value = null
    show()
    composeRule.onNodeWithText(SUGGESTIONS_SETTING_TITLE).assertDoesNotExist()
  }
}
