package io.github.helios57.nitrosonic.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.helios57.nitrosonic.database.CredentialStore
import io.github.helios57.nitrosonic.database.PlaylistRepository
import io.github.helios57.nitrosonic.database.RatingRepository
import io.github.helios57.nitrosonic.database.SyncFailure
import io.github.helios57.nitrosonic.media.OfflineDownloads
import io.github.helios57.nitrosonic.media.PlaybackLauncher
import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.PromotedPlaylist
import io.github.helios57.nitrosonic.model.Song
import io.github.helios57.nitrosonic.model.SongRating
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Songs that go with a playlist. Not one of them gets into it without being tapped. */
@HiltViewModel
class PlaylistSuggestionsViewModel(private val source: PlaylistSuggestionSource) : ViewModel() {

  @Inject
  constructor(
    suggestions: SongSuggestions,
    playlists: PlaylistRepository,
    ratings: RatingRepository,
    credentials: CredentialStore,
    downloads: OfflineDownloads,
    launcher: PlaybackLauncher,
  ) : this(RepositorySuggestionSource(suggestions, playlists, ratings, credentials, downloads, launcher))

  private val state = MutableStateFlow<PlaylistSuggestionsUiState?>(null)

  /** Null while there is nothing to show, which without a companion is always. */
  val uiState: StateFlow<PlaylistSuggestionsUiState?> = state.asStateFlow()

  private var playlist: Playlist? = null
  private var songs: List<Song> = emptyList()
  private var loading: Job? = null

  /** Answered since this playlist was opened. The companion may not have heard of it when it is asked again. */
  private val answered = mutableSetOf<String>()

  /** The screen came into view with this playlist: asked again each time, behind what is shown. */
  fun open(playlist: Playlist, songs: List<Song>) {
    if (this.playlist?.id != playlist.id) {
      state.value = null
      answered.clear()
    }
    this.playlist = playlist
    songsAre(songs)
    load(state.value?.direction)
  }

  /** The playlist changed under the suggestions. What is in it by now is not one any more. */
  fun songsAre(songs: List<Song>) {
    this.songs = songs
    val inIt = songs.mapTo(HashSet()) { it.id }
    state.update { shown -> shown?.copy(rows = shown.rows.filter { it.song.id !in inIt }) }
  }

  /** There is no playlist here that suggestions could go into. */
  fun close() {
    loading?.cancel()
    playlist = null
    state.value = null
  }

  /** The same one again takes it back. */
  fun lean(direction: SuggestionDirection) = load(direction.takeIf { state.value?.direction != it })

  fun retry() = load(state.value?.direction)

  private fun load(direction: SuggestionDirection?) {
    val playlist = playlist ?: return
    loading?.cancel()
    state.update { it?.copy(direction = direction, loading = true, notice = null) }
    loading = viewModelScope.launch {
      attempt { source.suggest(songs.map { it.id }, playlist.id, direction, COUNT) }.fold(
        onSuccess = { found -> state.value = found?.let { shown(playlist, it, direction) } },
        onFailure = {
          val before = state.value ?: PlaylistSuggestionsUiState(playlist.id, emptyList(), direction)
          state.value = before.copy(loading = false, notice = SUGGESTIONS_FAILED_LABEL)
        },
      )
    }
  }

  private fun shown(playlist: Playlist, found: SongSuggestionsFound, direction: SuggestionDirection?): PlaylistSuggestionsUiState {
    val inIt = songs.mapTo(HashSet()) { it.id }
    val rows = found.songs
      .filter { it.song.id !in inIt && it.song.id !in answered }
      .map { SuggestionRow(it.song, reasonLabel(it.because, songs)) }
    return PlaylistSuggestionsUiState(playlist.id, rows, direction, ready = found.ready)
  }

  fun add(song: Song) {
    val playlist = playlist ?: return
    val row = state.value?.rows?.firstOrNull { it.song.id == song.id } ?: return
    if (row.adding || row.refused) return
    change(song) { it.copy(adding = true) }
    viewModelScope.launch {
      attempt { source.add(playlist, song) }.fold(
        onSuccess = {
          ifStillOn(playlist) {
            answered += song.id
            state.update { shown -> shown?.copy(rows = shown.rows.filter { it.song.id != song.id }) }
          }
          // It is in the playlist, which is what was wanted. That the companion missed it costs a better guess, no more.
          attempt { source.answer(playlist.id, song, true) }
        },
        onFailure = { cause ->
          ifStillOn(playlist) {
            change(song) { it.copy(adding = false) }
            state.update { it?.copy(notice = SyncFailure.of(cause).describe(PLAYLIST_NOT_SAVED_LABEL)) }
          }
        },
      )
    }
  }

  fun refuse(song: Song) = answer(song, refused = true)

  fun undo(song: Song) = answer(song, refused = false)

  private fun answer(song: Song, refused: Boolean) {
    val playlist = playlist ?: return
    if (refused) answered += song.id else answered -= song.id
    change(song) { it.copy(refused = refused) }
    state.update { it?.copy(notice = null) }
    val before = answering
    answering = viewModelScope.launch {
      // One after the other: an undo that overtakes what it undoes would leave the song refused.
      before?.join()
      attempt { source.answer(playlist.id, song, if (refused) false else null) }.onFailure {
        ifStillOn(playlist) { state.update { it?.copy(notice = SUGGESTION_ANSWER_FAILED_LABEL) } }
      }
    }
  }

  private var answering: Job? = null

  /** Plays the suggestions from this one on. */
  fun play(song: Song) {
    val songs = state.value?.rows.orEmpty().filter { !it.refused }.map { it.song }
    val index = songs.indexOfFirst { it.id == song.id }
    if (index >= 0) viewModelScope.launch { source.play(songs, index) }
  }

  private fun change(song: Song, change: (SuggestionRow) -> SuggestionRow) =
    state.update { shown -> shown?.copy(rows = shown.rows.map { if (it.song.id == song.id) change(it) else it }) }

  private inline fun ifStillOn(playlist: Playlist, block: () -> Unit) {
    if (this.playlist?.id == playlist.id) block()
  }

  private companion object {
    const val COUNT = 8
  }
}

private class RepositorySuggestionSource(
  suggestions: SongSuggestions,
  private val playlists: PlaylistRepository,
  private val ratings: RatingRepository,
  private val credentials: CredentialStore,
  private val downloads: OfflineDownloads,
  private val launcher: PlaybackLauncher,
) : PlaylistSuggestionSource, SongSuggestions by suggestions {

  /** What is added to the songs with a thumb up gets one. The playlist follows from that. */
  override suspend fun add(playlist: Playlist, song: Song) {
    val isPromoted = credentials.load()?.let { playlist.name == PromotedPlaylist.nameFor(it.username) } ?: false
    // A second tap on a thumb takes it back, so one that is lit already is left alone.
    if (isPromoted && ratings.ratingOf(song.id).first() != SongRating.Promoted) {
      ratings.rate(song.id, SongRating.Promoted)
    } else {
      playlists.add(playlist.id, listOf(song.id))
    }
    downloads.resume()
  }

  override suspend fun play(songs: List<Song>, startIndex: Int) = launcher.play(songs, startIndex)
}
