package io.github.helios57.nitrosonic.book

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.nitrosonic.model.BookSeriesRules
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The page of one series, composed against a state the shipped rules made. */
@RunWith(AndroidJUnit4::class)
class BookSeriesContentTest {

  @get:Rule
  val composeRule = createComposeRule()

  private val opened = mutableListOf<String>()
  private val resumed = mutableListOf<String>()
  private var backs = 0

  private fun show(state: BookSeriesUiState) {
    composeRule.setContent {
      BookSeriesContent(
        state = state,
        onBack = { backs++ },
        onBookClick = { opened += it },
        onResume = { resumed += it },
        coverArtUrl = NO_COVER,
      )
    }
  }

  private fun foxes(positionOfTheSecond: Long) = bookSeriesUiState(
    BookSeriesRules.of(
      listOf(
        bookSummary(bookId = "f10", title = "Füchse 10 – Schnee", author = "Füchse"),
        bookSummary(bookId = "f2", title = "Folge 2: Das Licht", author = "Füchse", positionMs = positionOfTheSecond),
      ),
    ).single(),
    emptyMap(),
  )

  @Test
  fun theBooksStandInTheOrderOfTheirNumbersAndEachOpensItself() {
    show(foxes(positionOfTheSecond = 0))

    val second = composeRule.onNodeWithText("2 · Das Licht").fetchSemanticsNode().positionInRoot.y
    val tenth = composeRule.onNodeWithText("10 · Schnee").fetchSemanticsNode().positionInRoot.y
    assertThat(second).isLessThan(tenth)
    composeRule.onNodeWithText("Füchse").assertIsDisplayed()
    composeRule.onNodeWithText(CONTINUE_LISTENING_LABEL).assertDoesNotExist()

    composeRule.onNodeWithText("10 · Schnee").performClick()
    assertThat(opened).containsExactly("f10")
  }

  @Test
  fun theOneBeingHeardIsAtTheTopAsWellAndGoesOnFromThere() {
    show(foxes(positionOfTheSecond = STARTED_POSITION_MS))

    composeRule.onNodeWithText(CONTINUE_LISTENING_LABEL).assertIsDisplayed()
    composeRule.onAllNodesWithText("2 · Das Licht").assertCountEquals(2)
    composeRule.onAllNodesWithText(RESUME_LABEL)[0].performClick()
    assertThat(resumed).containsExactly("f2")
    assertThat(opened).isEmpty()
  }

  @Test
  fun aSeriesThatHasGoneSaysSoAndLetsYouBack() {
    show(BookSeriesUiState.NotFound)

    composeRule.onNodeWithText(SERIES_NOT_FOUND_LABEL).assertIsDisplayed()
    composeRule.onNodeWithContentDescription("Back").performClick()
    assertThat(backs).isEqualTo(1)
  }
}
