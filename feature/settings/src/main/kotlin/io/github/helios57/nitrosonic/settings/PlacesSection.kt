package io.github.helios57.nitrosonic.settings

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow

const val PLACES_TITLE: String = "Books on all your devices"
const val PLACES_SUMMARY: String =
  "Your place in each book, your bookmarks and each book's speed go to your own server, so that every device you sign " +
    "in on carries on where you stopped."
const val PLACES_DELETE_LABEL: String = "Delete from the server"
const val PLACES_DELETE_TITLE: String = "Delete your places from the server?"
const val PLACES_DELETE_TEXT: String =
  "They stay on this phone, and this phone stops sending them. What the server keeps about your music and what you " +
    "played is deleted too, and song suggestions are switched off. Switch both off on your other devices as well, or " +
    "they will send theirs again."
const val PLACES_DELETE_CONFIRM: String = "Delete"
const val PLACES_KEEP: String = "Cancel"

enum class PlacesProblem(val text: String) {
  UNREACHABLE("The server can't be reached. Your places are sent as soon as it can."),
  REFUSED("The server did not accept the last exchange. Nitrosonic will try again."),
  SIGNED_OUT("This phone was signed out from another device. Sign out here and sign in again to go on."),
  NOT_DELETED("The server can't be reached, so nothing was deleted. Try again later."),
}

/** [lastMs] is when places were last exchanged, null when they never were. */
data class PlacesState(val enabled: Boolean, val lastMs: Long?, val problem: PlacesProblem?)

/** Supplied by `:app`, for the reason [OftenPlayedControl] gives. */
interface PlacesControl {

  /** Null while there is nothing to set, because the server has no companion service. */
  val state: Flow<PlacesState?>

  fun setEnabled(enabled: Boolean)

  fun deleteFromServer()
}

/** Whether places in books are kept on the server, and a way to remove them from there. */
class PlacesSection @Inject constructor(private val control: PlacesControl) : SettingsSection {

  override val order: Int = 130

  @Composable
  override fun Content(onNavigate: (NavKey) -> Unit) {
    val state by control.state.collectAsStateWithLifecycle(null)
    state?.let { PlacesSummary(it, onEnabledChange = control::setEnabled, onDelete = control::deleteFromServer) }
  }
}

@Composable
internal fun PlacesSummary(
  state: PlacesState,
  onEnabledChange: (Boolean) -> Unit,
  onDelete: () -> Unit,
  modifier: Modifier = Modifier,
) {
  var confirming by rememberSaveable { mutableStateOf(false) }
  if (confirming) {
    AlertDialog(
      onDismissRequest = { confirming = false },
      title = { Text(PLACES_DELETE_TITLE) },
      text = { Text(PLACES_DELETE_TEXT) },
      confirmButton = {
        TextButton(
          onClick = {
            confirming = false
            onDelete()
          },
        ) { Text(PLACES_DELETE_CONFIRM) }
      },
      dismissButton = { TextButton(onClick = { confirming = false }) { Text(PLACES_KEEP) } },
    )
  }
  Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm)) {
    SwitchRow(title = PLACES_TITLE, summary = PLACES_SUMMARY, checked = state.enabled, onCheckedChange = onEnabledChange)
    val line = state.problem?.text ?: state.lastMs?.takeIf { state.enabled }?.let {
      "Last exchanged ${DateUtils.getRelativeTimeSpanString(it, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)}"
    }
    line?.let { Text(text = it, style = MaterialTheme.typography.bodyMedium) }
    OutlinedButton(onClick = { confirming = true }) { Text(PLACES_DELETE_LABEL) }
  }
}
