package io.github.helios57.nitrosonic.book

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.helios57.nitrosonic.database.AudiobookRepository
import io.github.helios57.nitrosonic.database.PlaceOffers
import io.github.helios57.nitrosonic.database.entity.PlaceOfferEntity
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.media.AudiobookSnapshot
import io.github.helios57.nitrosonic.media.BookPlaces
import io.github.helios57.nitrosonic.media.PlaybackConnection
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

const val DISMISS_PLACE_LABEL: String = "Stay here"

@HiltViewModel
@OptIn(ExperimentalCoroutinesApi::class)
class PlaceOfferViewModel @Inject constructor(
  private val offers: PlaceOffers,
  private val launcher: BookPlaybackLauncher,
  private val connection: PlaybackConnection,
  private val snapshot: AudiobookSnapshot,
  private val places: BookPlaces,
  private val books: AudiobookRepository,
) : ViewModel() {

  /** For this book, or for the one on the player when it is null. */
  fun offer(bookId: String?): Flow<PlaceOfferEntity?> =
    if (bookId != null) offers.forBook(bookId) else connection.mediaId
      .map { file ->
        snapshot.awaitLoaded()
        file?.let(snapshot::itemFor)?.bookId
      }
      .distinctUntilChanged()
      .flatMapLatest { if (it == null) flowOf(null) else offers.forBook(it) }

  /** A paused player stays paused, and a book that is not on the player starts there. */
  fun follow(offer: PlaceOfferEntity) {
    viewModelScope.launch {
      launcher.seekTo(offer.mediaId, offer.positionMs)
      // A player that stands still writes nothing down, and the book would open at the other place again.
      places.changing(books.fileIds(offer.bookId)) { books.moveTo(offer.mediaId, offer.positionMs) }
      offers.withdraw(offer.bookId)
    }
  }

  fun dismiss(offer: PlaceOfferEntity) {
    viewModelScope.launch { offers.withdraw(offer.bookId) }
  }
}

@Composable
internal fun PlaceOffer(
  bookId: String?,
  onFollowed: () -> Unit = {},
  viewModel: PlaceOfferViewModel = hiltViewModel(),
) {
  val offer by remember(bookId, viewModel) { viewModel.offer(bookId) }.collectAsStateWithLifecycle(null)
  offer?.let {
    PlaceOfferCard(
      offer = it,
      onFollow = {
        viewModel.follow(it)
        onFollowed()
      },
      onDismiss = { viewModel.dismiss(it) },
    )
  }
}

@Composable
internal fun PlaceOfferCard(
  offer: PlaceOfferEntity,
  onFollow: () -> Unit,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    shape = MaterialTheme.shapes.medium,
    modifier = modifier.fillMaxWidth().padding(bottom = NitrosonicSpacing.lg),
  ) {
    Column(modifier = Modifier.padding(NitrosonicSpacing.md)) {
      Text(text = placeOfferText(offer), style = MaterialTheme.typography.bodyMedium)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm)) {
        TextButton(onClick = onFollow) { Text(followPlaceLabel(offer)) }
        TextButton(onClick = onDismiss) { Text(DISMISS_PLACE_LABEL) }
      }
    }
  }
}

internal fun placeOfferText(offer: PlaceOfferEntity): String {
  val device = offer.device.ifBlank { "another device" }
  return if (offer.taken) "Continued from where $device stopped." else "On $device this book is at another place."
}

internal fun followPlaceLabel(offer: PlaceOfferEntity): String =
  "${if (offer.taken) "Back" else "Go"} to ${formatClock(offer.bookPositionMs)}"
