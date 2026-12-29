package io.github.helios57.nitrosonic.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow

const val SUGGESTIONS_SETTING_TITLE: String = "Suggest similar songs"
const val SUGGESTIONS_SETTING_SUMMARY: String =
  "Your own server compares how your songs sound and suggests ones that go together. For that, this phone tells it " +
    "which songs you have."
const val GOES_ON_TITLE: String = "Go on with similar songs"
const val GOES_ON_SUMMARY: String = "When the last song in the queue begins, similar ones are added after it."

data class SuggestionsState(val enabled: Boolean, val goesOn: Boolean)

/** Supplied by `:app`, for the reason [OftenPlayedControl] gives. */
interface SuggestionsControl {

  /** Null while there is nothing to set, because the server has no companion service that could suggest anything. */
  val state: Flow<SuggestionsState?>

  fun setEnabled(enabled: Boolean)

  fun setGoesOn(goesOn: Boolean)
}

/** Whether the server may suggest songs, and whether the music goes on with them by itself. */
class SuggestionsSection @Inject constructor(private val control: SuggestionsControl) : SettingsSection {

  override val order: Int = 135

  @Composable
  override fun Content(onNavigate: (NavKey) -> Unit) {
    val current by control.state.collectAsStateWithLifecycle(null)
    val state = current ?: return
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm)) {
      SwitchRow(SUGGESTIONS_SETTING_TITLE, SUGGESTIONS_SETTING_SUMMARY, state.enabled, onCheckedChange = control::setEnabled)
      if (state.enabled) SwitchRow(GOES_ON_TITLE, GOES_ON_SUMMARY, state.goesOn, onCheckedChange = control::setGoesOn)
    }
  }
}
