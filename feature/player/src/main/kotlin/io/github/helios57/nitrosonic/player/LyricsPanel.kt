package io.github.helios57.nitrosonic.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.model.LyricLine
import io.github.helios57.nitrosonic.model.SongLyrics
import kotlinx.coroutines.delay

/**
 * The words, where the artwork stands otherwise.
 *
 * Timed ones follow the music: the line being sung is lit and kept in the upper third, and a tap on
 * a line plays from there. A finger on the list stops the following, and [FOLLOW_AGAIN_MILLIS] after
 * it has gone the list returns to the line.
 *
 * [position] is read in here and not passed as a number, so that a tick of the clock reaches the
 * line that changes and nothing above it.
 */
@Composable
internal fun LyricsPanel(
  lyrics: SongLyrics,
  position: () -> Long,
  onSeekTo: (Long) -> Unit,
  modifier: Modifier = Modifier,
) {
  val now by rememberUpdatedState(position)
  val current by remember(lyrics) { derivedStateOf { lyrics.lineAt(now()) } }
  // Of these words: the next song's begin at their top.
  val listState = remember(lyrics) { LazyListState() }
  val touched by listState.interactionSource.collectIsDraggedAsState()
  var following by remember(lyrics) { mutableStateOf(true) }

  LaunchedEffect(lyrics, touched) {
    if (touched) {
      following = false
    } else if (!following) {
      delay(FOLLOW_AGAIN_MILLIS)
      following = true
    }
  }
  LaunchedEffect(lyrics, current, following) {
    val line = current ?: return@LaunchedEffect
    if (following) listState.animateScrollToItem(line, -listState.layoutInfo.viewportSize.height / 3)
  }

  Surface(
    color = MaterialTheme.colorScheme.surfaceContainer,
    shape = MaterialTheme.shapes.large,
    modifier = modifier.semantics { contentDescription = LYRICS_LABEL },
  ) {
    LazyColumn(
      state = listState,
      contentPadding = PaddingValues(vertical = NitrosonicSpacing.md),
      modifier = Modifier.fillMaxSize(),
    ) {
      itemsIndexed(lyrics.lines) { index, line ->
        if (lyrics.timed) {
          TimedLine(line, sung = index == current, onClick = { onSeekTo(line.startMs) })
        } else {
          Text(
            text = line.text,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = NitrosonicSpacing.lg, vertical = NitrosonicSpacing.xs),
          )
        }
      }
    }
  }
}

@Composable
private fun TimedLine(line: LyricLine, sung: Boolean, onClick: () -> Unit) {
  Box(
    contentAlignment = Alignment.CenterStart,
    modifier = Modifier
      .fillMaxWidth()
      // An empty line is a pause in the singing: room, and nothing to tap or to read out.
      .then(
        if (line.text.isBlank()) {
          Modifier
        } else {
          Modifier
            .clickable(onClickLabel = PLAY_FROM_LINE_LABEL, onClick = onClick)
            .semantics { selected = sung }
        },
      )
      .heightIn(min = NitrosonicSpacing.minTouchTarget)
      .padding(horizontal = NitrosonicSpacing.lg, vertical = NitrosonicSpacing.xs),
  ) {
    Text(
      text = line.text,
      // The colour alone changes: another size or weight would break the lines anew as they are sung.
      style = MaterialTheme.typography.titleMedium,
      color = if (sung) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}

/** The panel's own name. */
internal const val LYRICS_LABEL = "Lyrics"

/** The button's two names: what a tap does. */
internal const val SHOW_LYRICS_LABEL = "Show lyrics"
internal const val HIDE_LYRICS_LABEL = "Show cover art"

internal const val PLAY_FROM_LINE_LABEL = "play from this line"

private const val FOLLOW_AGAIN_MILLIS = 4_000L
