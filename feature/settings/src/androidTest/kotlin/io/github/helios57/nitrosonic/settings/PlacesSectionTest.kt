package io.github.helios57.nitrosonic.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlacesSectionTest {

  @get:Rule
  val composeRule = createComposeRule()

  private val control = object : PlacesControl {
    override val state = MutableStateFlow<PlacesState?>(PlacesState(enabled = true, lastMs = null, problem = null))
    var deletions = 0

    override fun setEnabled(enabled: Boolean) {
      state.value = state.value?.copy(enabled = enabled)
    }

    override fun deleteFromServer() {
      deletions++
    }
  }

  private fun show() = composeRule.setContent { PlacesSection(control).Content(onNavigate = {}) }

  @Test
  fun theSwitchShowsAndChangesTheSetting() {
    show()
    composeRule.onNodeWithText(PLACES_TITLE).assertIsOn().performClick()
    composeRule.onNodeWithText(PLACES_TITLE).assertIsOff()
  }

  @Test
  fun aServerWithoutACompanionShowsNothingUntilThereIsOne() {
    val state = control.state.value
    control.state.value = null
    show()
    composeRule.onNodeWithText(PLACES_TITLE).assertDoesNotExist()
    control.state.value = state
    composeRule.onNodeWithText(PLACES_TITLE).assertIsDisplayed()
  }

  @Test
  fun aProblemIsSaidInsteadOfTheLastExchange() {
    control.state.value = PlacesState(enabled = true, lastMs = System.currentTimeMillis(), problem = null)
    show()
    composeRule.onNodeWithText("Last exchanged", substring = true).assertIsDisplayed()
    control.state.value = control.state.value?.copy(problem = PlacesProblem.UNREACHABLE)
    composeRule.onNodeWithText(PlacesProblem.UNREACHABLE.text).assertIsDisplayed()
    composeRule.onNodeWithText("Last exchanged", substring = true).assertDoesNotExist()
  }

  @Test
  fun nothingIsDeletedBeforeItWasConfirmed() {
    show()
    composeRule.onNodeWithText(PLACES_DELETE_LABEL).performClick()
    composeRule.onNodeWithText(PLACES_DELETE_TEXT).assertIsDisplayed()
    composeRule.onNodeWithText(PLACES_KEEP).performClick()
    assertThat(control.deletions).isZero()

    composeRule.onNodeWithText(PLACES_DELETE_LABEL).performClick()
    composeRule.onNodeWithText(PLACES_DELETE_CONFIRM).performClick()
    assertThat(control.deletions).isEqualTo(1)
    composeRule.onNodeWithText(PLACES_DELETE_TITLE).assertDoesNotExist()
  }
}
