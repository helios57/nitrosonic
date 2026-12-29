package io.github.helios57.nitrosonic.settings

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

const val SUGGESTIONS_SETTING_TITLE: String = "Suggest similar songs"
const val SUGGESTIONS_SETTING_SUMMARY: String =
  "Your own server compares how your songs sound and suggests ones that go together. For that, this phone tells it " +
    "which songs you have."
const val GOES_ON_TITLE: String = "Go on with similar songs"
const val GOES_ON_SUMMARY: String = "When the last song in the queue begins, similar ones are added after it."
const val HISTORY_TITLE: String = "Remember what you play"
const val HISTORY_SUMMARY: String =
  "Your own server keeps which songs you played or skipped, and when, so that suggestions fit you better. After 12 " +
    "months it deletes them. Audiobooks are not included."
const val HISTORY_SHOW_LABEL: String = "Show what is kept"
const val HISTORY_DIALOG_TITLE: String = "Kept on your server"
const val HISTORY_DELETE_LABEL: String = "Delete all of it"
const val HISTORY_CLOSE_LABEL: String = "Close"
const val HISTORY_EMPTY_TEXT: String = "Your server keeps nothing about what you played."
const val HISTORY_LOADING_TEXT: String = "Asking your server"
const val HISTORY_AWAY_TEXT: String = "The server can't be reached. Try again later."
const val HISTORY_NOT_DELETED_TEXT: String = "The server can't be reached, so nothing was deleted. Try again later."

data class SuggestionsState(val enabled: Boolean, val goesOn: Boolean, val remembers: Boolean)

data class HeardSong(val title: String, val artist: String, val atEpochMs: Long, val skipped: Boolean)

/** @param plays how many there are; [latest] holds only the newest of them. */
data class StoredHistory(val plays: Int, val sinceEpochMs: Long?, val latest: List<HeardSong>)

/** Supplied by `:app`, for the reason [OftenPlayedControl] gives. */
interface SuggestionsControl {

  /** Null while there is nothing to set, because the server has no companion service that could suggest anything. */
  val state: Flow<SuggestionsState?>

  fun setEnabled(enabled: Boolean)

  fun setGoesOn(goesOn: Boolean)

  fun setRemembers(remembers: Boolean)

  /** What the server keeps about this person's listening. Throws an [IOException] when it cannot be asked. */
  suspend fun stored(): StoredHistory

  /** Throws an [IOException] when it was not deleted. */
  suspend fun delete()
}

/** Whether the server may suggest songs, whether the music goes on with them by itself, and what it remembers for that. */
class SuggestionsSection @Inject constructor(private val control: SuggestionsControl) : SettingsSection {

  override val order: Int = 135

  @Composable
  override fun Content(onNavigate: (NavKey) -> Unit) {
    val current by control.state.collectAsStateWithLifecycle(null)
    val state = current ?: return
    var looking by rememberSaveable { mutableStateOf(false) }
    if (looking) HistoryDialog(control, onClose = { looking = false })
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm)) {
      SwitchRow(SUGGESTIONS_SETTING_TITLE, SUGGESTIONS_SETTING_SUMMARY, state.enabled, onCheckedChange = control::setEnabled)
      if (state.enabled) {
        SwitchRow(GOES_ON_TITLE, GOES_ON_SUMMARY, state.goesOn, onCheckedChange = control::setGoesOn)
        SwitchRow(HISTORY_TITLE, HISTORY_SUMMARY, state.remembers, onCheckedChange = control::setRemembers)
      }
      // Also when all of it is switched off: what was kept until then is still there.
      OutlinedButton(onClick = { looking = true }) { Text(HISTORY_SHOW_LABEL) }
    }
  }
}

@Composable
private fun HistoryDialog(control: SuggestionsControl, onClose: () -> Unit) {
  var history by remember { mutableStateOf<StoredHistory?>(null) }
  var problem by remember { mutableStateOf<String?>(null) }
  var deleting by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()

  suspend fun attempt(failure: String, block: suspend () -> Unit) {
    problem = null
    try {
      block()
    } catch (_: IOException) {
      problem = failure
    }
  }

  LaunchedEffect(control) { attempt(HISTORY_AWAY_TEXT) { history = control.stored() } }
  val known = history
  AlertDialog(
    onDismissRequest = onClose,
    title = { Text(HISTORY_DIALOG_TITLE) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm)) {
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        when {
          known == null -> if (problem == null) Text(HISTORY_LOADING_TEXT)
          known.plays == 0 -> Text(HISTORY_EMPTY_TEXT)
          else -> HistoryList(known)
        }
      }
    },
    confirmButton = { TextButton(onClick = onClose) { Text(HISTORY_CLOSE_LABEL) } },
    dismissButton = {
      if (known != null && known.plays > 0) {
        TextButton(
          enabled = !deleting,
          onClick = {
            deleting = true
            scope.launch {
              attempt(HISTORY_NOT_DELETED_TEXT) {
                control.delete()
                history = StoredHistory(0, null, emptyList())
              }
              deleting = false
            }
          },
        ) { Text(HISTORY_DELETE_LABEL) }
      }
    },
  )
}

@Composable
private fun HistoryList(history: StoredHistory) {
  val context = LocalContext.current
  val count = if (history.plays == 1) "1 song" else "${history.plays} songs"
  val since = history.sinceEpochMs?.let { " since " + DateUtils.formatDateTime(context, it, DAY) }.orEmpty()
  val more = if (history.plays > history.latest.size) ". The latest ${history.latest.size}:" else ":"
  Text(count + since + more)
  LazyColumn(verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.xs)) {
    items(history.latest) { song ->
      Column {
        Text(song.title, style = MaterialTheme.typography.bodyMedium)
        val time = DateUtils.formatDateTime(context, song.atEpochMs, DAY or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL)
        Text(
          listOfNotNull(song.artist.ifEmpty { null }, time, "skipped".takeIf { song.skipped }).joinToString(" · "),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}

private const val DAY = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR
