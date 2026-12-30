package io.github.helios57.nitrosonic.book

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.helios57.nitrosonic.designsystem.component.Message
import io.github.helios57.nitrosonic.designsystem.component.ScreenHeader
import io.github.helios57.nitrosonic.designsystem.theme.BookVoice
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing

/** The books of one series, in its order. [seriesKey] is what the shelf knows it by. */
@Composable
fun BookSeriesScreen(
  seriesKey: String,
  onBack: () -> Unit,
  onBookClick: (String) -> Unit,
  onOpenPlayer: () -> Unit,
  modifier: Modifier = Modifier,
  viewModel: BookshelfViewModel = hiltViewModel(),
) {
  val state by remember(viewModel, seriesKey) { viewModel.series(seriesKey) }
    .collectAsStateWithLifecycle(initialValue = BookSeriesUiState.Loading)
  BookSeriesContent(
    state = state,
    onBack = onBack,
    onBookClick = onBookClick,
    onResume = { bookId ->
      viewModel.resume(bookId)
      onOpenPlayer()
    },
    coverArtUrl = viewModel::coverArtUrl,
    modifier = modifier,
  )
}

@Composable
internal fun BookSeriesContent(
  state: BookSeriesUiState,
  onBack: () -> Unit,
  onBookClick: (String) -> Unit,
  onResume: (String) -> Unit,
  coverArtUrl: suspend (String, Int) -> String,
  modifier: Modifier = Modifier,
) {
  BookVoice {
    Column(modifier = modifier.fillMaxSize()) {
      ScreenHeader(title = (state as? BookSeriesUiState.Content)?.name, onBack = onBack)
      when (state) {
        BookSeriesUiState.Loading -> Centred(Modifier) { Message(text = LOADING_BOOKS_LABEL, loading = true) }
        BookSeriesUiState.NotFound -> Centred(Modifier) { Message(text = SERIES_NOT_FOUND_LABEL) }
        is BookSeriesUiState.Content -> LazyColumn(
          modifier = Modifier.fillMaxSize(),
          contentPadding = PaddingValues(horizontal = NitrosonicSpacing.lg, vertical = NitrosonicSpacing.sm),
          verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm),
        ) {
          state.continueListening?.let { row ->
            item(key = "continue") { SectionHeader(CONTINUE_LISTENING_LABEL) }
            item(key = "continue ${row.key}") { BookRow(row, onBookClick, onResume, coverArtUrl) }
          }
          item(key = "books") { SectionHeader(state.countLabel) }
          items(state.books, key = ShelfRow::key) { row -> BookRow(row, onBookClick, onResume, coverArtUrl) }
        }
      }
    }
  }
}
