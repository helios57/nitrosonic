package io.github.helios57.nitrosonic.book

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.helios57.nitrosonic.database.entity.PlaceOfferEntity
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaceOfferCardTest {

  @get:Rule
  val composeRule = createComposeRule()

  @Test
  fun bothAnswersAreThereAndDoWhatTheySay() {
    val answers = mutableListOf<String>()
    composeRule.setContent {
      PlaceOfferCard(
        offer = PlaceOfferEntity("book", "Kitchen tablet", "part-2", 200_000, 3_800_000, taken = true, atEpochMs = 1),
        onFollow = { answers += "back" },
        onDismiss = { answers += "stay" },
      )
    }
    composeRule.onNodeWithText("Continued from where Kitchen tablet stopped.").assertIsDisplayed()
    composeRule.onNodeWithText("Back to 1:03:20").assertHeightIsAtLeast(40.dp).performClick()
    composeRule.onNodeWithText("Stay here").assertHeightIsAtLeast(40.dp).performClick()
    assertThat(answers).containsExactly("back", "stay")
  }
}
