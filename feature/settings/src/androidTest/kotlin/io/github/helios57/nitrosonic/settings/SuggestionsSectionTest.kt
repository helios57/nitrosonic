package io.github.helios57.nitrosonic.settings

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SuggestionsSectionTest {

  @get:Rule
  val composeRule = createComposeRule()

  private val control = object : SuggestionsControl {
    override val state = MutableStateFlow<SuggestionsState?>(SuggestionsState(enabled = true, goesOn = false))

    override fun setEnabled(enabled: Boolean) {
      state.value = state.value?.copy(enabled = enabled)
    }

    override fun setGoesOn(goesOn: Boolean) {
      state.value = state.value?.copy(goesOn = goesOn)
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
  }

  @Test
  fun aServerThatCannotSuggestAnythingShowsNothing() {
    control.state.value = null
    show()
    composeRule.onNodeWithText(SUGGESTIONS_SETTING_TITLE).assertDoesNotExist()
  }
}
