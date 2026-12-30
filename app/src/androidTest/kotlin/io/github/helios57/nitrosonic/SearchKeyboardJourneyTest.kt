package io.github.helios57.nitrosonic

import android.Manifest
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Back while the keyboard is up puts the keyboard away and nothing else. It took the search with it.
 *
 * With the real activity and the real keyboard, because the two compete for the same key: whichever
 * asked the system for it last gets it, and the search asked on its first letter.
 */
@RunWith(AndroidJUnit4::class)
class SearchKeyboardJourneyTest {

  @get:Rule(order = 0)
  val notificationPermission: GrantPermissionRule =
    GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)

  @get:Rule(order = 1)
  val composeRule = createAndroidComposeRule<MainActivity>()

  @Test
  fun backPutsTheKeyboardAwayFirstAndLeavesTheSearchOnlyAfterThat() = backTwice(Espresso::pressBack)

  /**
   * The same when the key comes to the app and not to the keyboard. The search must hold on to it all
   * along: while it stood aside for the keyboard, a back that came in between closed the app.
   */
  @Test
  fun aBackTheKeyboardDoesNotTakeIsNotTheWayOutOfTheApp() = backTwice {
    composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
  }

  private fun backTwice(back: () -> Unit) {
    composeRule.reachLibraryScreen()
    composeRule.onNodeWithText(SEARCH).performClick()
    awaitKeyboard(shown = true)
    composeRule.onNodeWithText(SEARCH).performTextInput(QUERY)
    composeRule.waitUntil("the search to be on", TIMEOUT_MILLIS) { searching() }

    back()
    check(!composeRule.activity.isFinishing) { "back closed the app" }
    awaitKeyboard(shown = false)
    composeRule.waitForIdle()
    composeRule.onNodeWithText(QUERY).assertExists("the search went away with the keyboard")
    check(searching()) { "the search went away with the keyboard" }

    back()
    composeRule.waitUntil("the search to be left", TIMEOUT_MILLIS) { !searching() }
  }

  /** The cross in the field is there exactly while something is searched for. */
  private fun searching(): Boolean =
    composeRule.onAllNodesWithContentDescription(CLEAR).fetchSemanticsNodes().isNotEmpty()

  private fun awaitKeyboard(shown: Boolean) =
    composeRule.waitUntil("the keyboard to be ${if (shown) "up" else "away"}", TIMEOUT_MILLIS) {
      composeRule.runOnUiThread {
        ViewCompat.getRootWindowInsets(composeRule.activity.window.decorView)
          ?.isVisible(WindowInsetsCompat.Type.ime()) == shown
      }
    }

  private companion object {
    const val SEARCH = "Search this library"
    const val CLEAR = "Clear the search"
    const val QUERY = "track"
    const val TIMEOUT_MILLIS = 15_000L
  }
}
