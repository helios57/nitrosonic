package io.github.helios57.nitrosonic.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.helios57.nitrosonic.database.CredentialStore
import io.github.helios57.nitrosonic.designsystem.component.Message
import io.github.helios57.nitrosonic.designsystem.component.ScreenHeader
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.media.PlaybackLauncher
import io.github.helios57.nitrosonic.media.QueueEditor
import io.github.helios57.nitrosonic.model.Song
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Opens the songs similar to one. Null where nobody can say which those are, and then no menu mentions it. */
val LocalMoreLikeThis = staticCompositionLocalOf<((Song) -> Unit)?> { null }

/** What the page of similar songs needs. */
interface SimilarSongsSource : QueueSink {
  val available: Flow<Boolean>

  /** Who is signed in, and where. */
  val account: Flow<Any?>

  /** Null when there is nobody to ask. Throws when there is and it failed. */
  suspend fun similarTo(songId: String): SongSuggestionsFound?

  suspend fun play(songs: List<Song>, startIndex: Int)
}

/**
 * @property songId the song these are similar to. The screen may be on another one already.
 * @property ready see [SongSuggestionsFound].
 */
data class SimilarSongsUiState(
  val songId: String,
  val songs: List<Song> = emptyList(),
  val loading: Boolean = false,
  val ready: Boolean = true,
  val failed: Boolean = false,
)

@HiltViewModel
class SimilarSongsViewModel(private val source: SimilarSongsSource) : ViewModel() {

  @Inject
  constructor(suggestions: SongSuggestions, launcher: PlaybackLauncher, queue: QueueEditor, credentials: CredentialStore) :
    this(RepositorySimilarSongs(suggestions, launcher, queue, credentials))

  /** Whether there is anybody to ask. */
  val available: StateFlow<Boolean> = source.available.stateIn(viewModelScope, SharingStarted.Eagerly, false)

  private val state = MutableStateFlow<SimilarSongsUiState?>(null)
  val uiState: StateFlow<SimilarSongsUiState?> = state.asStateFlow()

  private var loading: Job? = null

  init {
    // This lives as long as the app is open, and the next person must not find the last one's songs here.
    viewModelScope.launch {
      source.account.distinctUntilChanged().drop(1).collect {
        loading?.cancel()
        state.value = null
      }
    }
  }

  /**
   * What is shown stays when it is about this song already: coming back to a list that has changed is no way back.
   * Unless there was more to come.
   */
  fun open(songId: String) {
    val shown = state.value
    if (shown?.songId == songId && (shown.loading || shown.ready && shown.songs.isNotEmpty())) return
    load(songId)
  }

  fun retry() {
    state.value?.let { load(it.songId) }
  }

  private fun load(songId: String) {
    loading?.cancel()
    state.value = SimilarSongsUiState(songId, loading = true)
    loading = viewModelScope.launch {
      state.value = attempt { source.similarTo(songId) }.fold(
        onSuccess = { SimilarSongsUiState(songId, it?.songs.orEmpty().map(SongSuggestion::song), ready = it?.ready ?: true) },
        onFailure = { SimilarSongsUiState(songId, failed = true) },
      )
    }
  }

  fun play(index: Int) = withSongs { source.play(it, index) }

  fun shuffle() = withSongs { source.play(it.shuffled(), 0) }

  fun playNext(song: Song) = withSongs { source.playNext(listOf(song)) }

  fun enqueue(song: Song) = withSongs { source.enqueue(listOf(song)) }

  private fun withSongs(block: suspend (List<Song>) -> Unit) {
    val songs = state.value?.songs.orEmpty()
    if (songs.isNotEmpty()) viewModelScope.launch { block(songs) }
  }
}

private class RepositorySimilarSongs(
  private val suggestions: SongSuggestions,
  private val launcher: PlaybackLauncher,
  private val queue: QueueEditor,
  credentials: CredentialStore,
) : SimilarSongsSource {
  override val available = suggestions.available
  override val account = credentials.credentials.map { login -> login?.let { it.baseUrl to it.username } }
  override suspend fun similarTo(songId: String) = suggestions.suggest(listOf(songId), null, null, SIMILAR_SONGS)
  override suspend fun play(songs: List<Song>, startIndex: Int) = launcher.play(songs, startIndex)
  override suspend fun enqueue(songs: List<Song>) = queue.enqueue(songs)
  override suspend fun playNext(songs: List<Song>) = queue.playNext(songs)
}

/** The songs that go with one song. */
@Composable
fun SimilarSongsScreen(
  songId: String,
  title: String,
  onBack: () -> Unit,
  onOpenPlayer: () -> Unit,
  onAddToPlaylist: (List<Song>) -> Unit,
  modifier: Modifier = Modifier,
  viewModel: SimilarSongsViewModel = hiltViewModel(),
  playing: NowPlayingViewModel = hiltViewModel(),
) {
  LaunchedEffect(songId) { viewModel.open(songId) }
  val current by viewModel.uiState.collectAsStateWithLifecycle()
  val uiState = current?.takeIf { it.songId == songId } ?: SimilarSongsUiState(songId, loading = true)
  val playingSongId by playing.songId.collectAsStateWithLifecycle()

  Column(modifier = modifier.fillMaxSize()) {
    ScreenHeader(title = similarTitle(title), onBack = onBack)
    when {
      uiState.loading -> Message(text = SIMILAR_LOADING_LABEL, loading = true)
      uiState.failed -> {
        Message(text = SUGGESTIONS_FAILED_LABEL)
        TextButton(onClick = viewModel::retry) { Text(RETRY_LABEL) }
      }
      uiState.songs.isEmpty() -> Message(text = if (uiState.ready) NOTHING_SIMILAR_LABEL else SUGGESTIONS_COMPARING_LABEL)
      else -> LazyColumn(
        contentPadding = PaddingValues(
          start = NitrosonicSpacing.gutter, end = NitrosonicSpacing.gutter, bottom = NitrosonicSpacing.xxl,
        ),
        verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.xs),
      ) {
        item(key = "actions") {
          PlayButtons(onPlay = { viewModel.play(0); onOpenPlayer() }, onShuffle = { viewModel.shuffle(); onOpenPlayer() })
        }
        itemsIndexed(uiState.songs, key = { _, song -> "song:" + song.id }) { index, song ->
          SongRow(
            song = song,
            detail = song.artistName,
            playing = song.id == playingSongId,
            menu = songMenu(
              onPlayNext = { viewModel.playNext(song) },
              onAddToQueue = { viewModel.enqueue(song) },
              onAddToPlaylist = { onAddToPlaylist(listOf(song)) },
            ),
            onClick = { viewModel.play(index); onOpenPlayer() },
          )
        }
      }
    }
  }
}

internal fun similarTitle(title: String) = "Like $title"
internal const val MORE_LIKE_THIS_LABEL = "More like this"
internal const val SIMILAR_LOADING_LABEL = "Looking for similar songs"
internal const val NOTHING_SIMILAR_LABEL = "Nothing here sounds like this song yet."
private const val SIMILAR_SONGS = 30
