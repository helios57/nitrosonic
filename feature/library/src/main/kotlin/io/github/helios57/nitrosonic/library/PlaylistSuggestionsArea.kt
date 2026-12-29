package io.github.helios57.nitrosonic.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import io.github.helios57.nitrosonic.designsystem.component.Message
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicIcons
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.model.Song

/** What can be done with the suggestions below a playlist. */
internal class SuggestionActions(
  val onLean: (SuggestionDirection) -> Unit,
  val onAdd: (Song) -> Unit,
  val onRefuse: (Song) -> Unit,
  val onUndo: (Song) -> Unit,
  val onPlay: (Song) -> Unit,
  val onRetry: () -> Unit,
)

/** The rest of a playlist's page. Nothing at all for as long as [suggestions] is null. */
internal fun LazyListScope.suggestionItems(suggestions: PlaylistSuggestionsUiState?, actions: SuggestionActions) {
  if (suggestions == null) return
  item(key = "suggestions") { SuggestionsHeader(suggestions, actions.onLean) }
  items(suggestions.rows, key = { "suggestion:" + it.song.id }) { row ->
    if (row.refused) RefusedRow(row, actions) else SuggestedRow(row, actions)
  }
  item(key = "suggestions-end") { SuggestionsFooter(suggestions, actions.onRetry) }
}

@Composable
private fun SuggestionsHeader(suggestions: PlaylistSuggestionsUiState, onLean: (SuggestionDirection) -> Unit) {
  Column(modifier = Modifier.padding(top = NitrosonicSpacing.lg)) {
    SectionHeader(SUGGESTIONS_TITLE)
    Row(horizontalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm)) {
      for ((direction, label) in LEANINGS) {
        FilterChip(selected = suggestions.direction == direction, onClick = { onLean(direction) }, label = { Text(label) })
      }
    }
    if (suggestions.loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
  }
}

@Composable
private fun SuggestedRow(row: SuggestionRow, actions: SuggestionActions) {
  Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Column(
      modifier = Modifier
        .weight(1f)
        .clickable { actions.onPlay(row.song) }
        .heightIn(min = NitrosonicSpacing.minTouchTarget)
        .padding(vertical = NitrosonicSpacing.xs),
      verticalArrangement = Arrangement.Center,
    ) {
      Text(row.song.title, style = MaterialTheme.typography.bodyLarge, maxLines = TITLE_LINES, overflow = TextOverflow.Ellipsis)
      row.song.artistName?.ifBlank { null }?.let { Detail(it, lines = 1) }
      row.reason?.let { Detail(it, lines = TITLE_LINES) }
    }
    IconButton(onClick = { actions.onAdd(row.song) }, enabled = !row.adding) {
      Icon(NitrosonicIcons.Plus, contentDescription = addSuggestionLabel(row.song.title))
    }
    IconButton(onClick = { actions.onRefuse(row.song) }, enabled = !row.adding) {
      Icon(NitrosonicIcons.Close, contentDescription = refuseSuggestionLabel(row.song.title))
    }
  }
}

@Composable
private fun RefusedRow(row: SuggestionRow, actions: SuggestionActions) {
  Row(
    modifier = Modifier.fillMaxWidth().heightIn(min = NitrosonicSpacing.minTouchTarget),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(modifier = Modifier.weight(1f)) {
      Detail(row.song.title, lines = 1)
      Detail(SUGGESTION_REFUSED_LABEL, lines = 1)
    }
    TextButton(onClick = { actions.onUndo(row.song) }) { Text(UNDO_LABEL) }
  }
}

@Composable
private fun SuggestionsFooter(suggestions: PlaylistSuggestionsUiState, onRetry: () -> Unit) {
  Column {
    suggestions.notice?.let { Message(text = it) }
    when {
      suggestions.loading -> Unit
      suggestions.notice == SUGGESTIONS_FAILED_LABEL -> TextButton(onClick = onRetry) { Text(RETRY_LABEL) }
      !suggestions.ready -> Message(text = SUGGESTIONS_COMPARING_LABEL)
      suggestions.rows.isEmpty() -> Message(text = NO_SUGGESTIONS_LABEL)
    }
    if (suggestions.isUsedUp && !suggestions.loading) TextButton(onClick = onRetry) { Text(OTHER_SUGGESTIONS_LABEL) }
  }
}

@Composable
private fun Detail(text: String, lines: Int) = Text(
  text = text,
  style = MaterialTheme.typography.bodySmall,
  color = MaterialTheme.colorScheme.onSurfaceVariant,
  maxLines = lines,
  overflow = TextOverflow.Ellipsis,
)

private const val TITLE_LINES = 2
private val LEANINGS = listOf(SuggestionDirection.CALMER to CALMER_LABEL, SuggestionDirection.LIVELIER to LIVELIER_LABEL)
