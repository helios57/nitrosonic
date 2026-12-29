package io.github.helios57.nitrosonic.library

import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.Song
import kotlinx.coroutines.flow.Flow

/** Which way suggestions should lean. */
enum class SuggestionDirection { CALMER, LIVELIER }

/** @param because the ids of the songs asked about that it is closest to, the closest first. */
data class SongSuggestion(val song: Song, val because: List<String>)

/** @param ready false while the songs are still being compared, and there may be more to say later. */
data class SongSuggestionsFound(val songs: List<SongSuggestion>, val ready: Boolean)

/** Songs that go with others. Nothing here says where they come from: `:app` binds it. */
interface SongSuggestions {

  /** Whether there is anybody to ask. */
  val available: Flow<Boolean>

  /** Null when there is nobody to ask, and then nothing about suggestions is shown. Throws when there is and it failed. */
  suspend fun suggest(seeds: List<String>, list: String?, direction: SuggestionDirection?, count: Int): SongSuggestionsFound?

  /** @param yes whether [song] belongs into [list]; null takes the last answer back. */
  suspend fun answer(list: String, song: Song, yes: Boolean?)
}

/** What the suggestions below a playlist need of the rest of the app. */
interface PlaylistSuggestionSource : SongSuggestions {
  suspend fun add(playlist: Playlist, song: Song)

  suspend fun play(songs: List<Song>, startIndex: Int)
}

/**
 * @property reason "Close to Sunrise and Harbour".
 * @property adding it is on its way into the playlist.
 * @property refused it was sent away, and can be brought back for as long as the row is there.
 */
data class SuggestionRow(val song: Song, val reason: String?, val adding: Boolean = false, val refused: Boolean = false)

/**
 * @property playlistId whose they are. The screen may be on another playlist already.
 * @property ready see [SongSuggestionsFound].
 * @property notice what did not work. With no [rows] it is why there are none.
 */
data class PlaylistSuggestionsUiState(
  val playlistId: String,
  val rows: List<SuggestionRow>,
  val direction: SuggestionDirection? = null,
  val loading: Boolean = false,
  val ready: Boolean = true,
  val notice: String? = null,
) {
  /** Everything here has been answered, so it is time for others. */
  val isUsedUp: Boolean get() = rows.isNotEmpty() && rows.all { it.refused }
}

/** @param songs the playlist, for the names. */
internal fun reasonLabel(because: List<String>, songs: List<Song>): String? {
  val titles = because.mapNotNull { id -> songs.firstOrNull { it.id == id }?.title }.distinct().take(REASONS)
  return if (titles.isEmpty()) null else "Close to " + titles.joinToString(" and ")
}

private const val REASONS = 2

internal const val SUGGESTIONS_TITLE = "Suggestions for this playlist"
internal const val CALMER_LABEL = "Calmer"
internal const val LIVELIER_LABEL = "Livelier"
internal const val SUGGESTION_REFUSED_LABEL = "Not suggested here again"
internal const val UNDO_LABEL = "Undo"
internal const val OTHER_SUGGESTIONS_LABEL = "Suggest others"
internal const val SUGGESTIONS_COMPARING_LABEL = "Your server is still comparing your music. More suggestions come later."
internal const val NO_SUGGESTIONS_LABEL = "Nothing here goes with these songs yet."
internal const val SUGGESTIONS_FAILED_LABEL = "Could not get suggestions."
internal const val SUGGESTION_ANSWER_FAILED_LABEL = "Could not be passed on, so it may be suggested again."

internal fun addSuggestionLabel(title: String) = "Add $title"
internal fun refuseSuggestionLabel(title: String) = "Do not suggest $title"
