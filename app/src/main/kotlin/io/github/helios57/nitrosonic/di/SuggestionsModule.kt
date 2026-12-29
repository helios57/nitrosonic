package io.github.helios57.nitrosonic.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import io.github.helios57.nitrosonic.companion.CompanionSettings
import io.github.helios57.nitrosonic.companion.CompanionTriggers
import io.github.helios57.nitrosonic.companion.Direction
import io.github.helios57.nitrosonic.companion.Suggestions
import io.github.helios57.nitrosonic.database.ListeningSettings
import io.github.helios57.nitrosonic.library.SongSuggestion
import io.github.helios57.nitrosonic.library.SongSuggestions
import io.github.helios57.nitrosonic.library.SongSuggestionsFound
import io.github.helios57.nitrosonic.library.SuggestionDirection
import io.github.helios57.nitrosonic.media.SimilarSongs
import io.github.helios57.nitrosonic.model.Song
import io.github.helios57.nitrosonic.settings.SettingsSection
import io.github.helios57.nitrosonic.settings.SuggestionsControl
import io.github.helios57.nitrosonic.settings.SuggestionsSection
import io.github.helios57.nitrosonic.settings.SuggestionsState
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Brings what the companion suggests to the lists of songs, to a queue that runs out and to the settings. In `:app` for the reason [OftenPlayedModule] gives. */
@Module
@InstallIn(SingletonComponent::class)
interface SuggestionsModule {

  @Binds
  fun bindSuggestions(suggestions: CompanionSuggestions): SongSuggestions

  @Binds
  fun bindSimilarSongs(songs: CompanionSimilarSongs): SimilarSongs

  @Binds
  fun bindControl(control: CompanionSuggestionsControl): SuggestionsControl

  @Binds
  @IntoSet
  fun bindSection(section: SuggestionsSection): SettingsSection
}

class CompanionSuggestions @Inject constructor(
  private val suggestions: Suggestions,
  settings: CompanionSettings,
) : SongSuggestions {

  override val available: Flow<Boolean> = settings.suggestions.map { it == true }

  override suspend fun suggest(seeds: List<String>, list: String?, direction: SuggestionDirection?, count: Int): SongSuggestionsFound? {
    val leaning = when (direction) {
      SuggestionDirection.CALMER -> Direction.CALMER
      SuggestionDirection.LIVELIER -> Direction.LIVELIER
      null -> null
    }
    val found = suggestions.suggest(seeds, list, leaning, count) ?: return null
    return SongSuggestionsFound(found.songs.map { SongSuggestion(it.song, it.because) }, found.ready)
  }

  override suspend fun answer(list: String, song: Song, yes: Boolean?) = suggestions.answer(list, song, yes)
}

class CompanionSimilarSongs @Inject constructor(
  private val suggestions: Suggestions,
  companion: CompanionSettings,
  listening: ListeningSettings,
) : SimilarSongs {

  override val goesOn: Flow<Boolean> =
    combine(listening.goesOn, companion.suggestions) { wanted, suggests -> wanted && suggests == true }.distinctUntilChanged()

  /** Close to where the queue has got to, which may be far from where it began. */
  override suspend fun after(queue: List<String>): List<Song> =
    suggestions.suggest(queue.takeLast(SEEDS), list = null, count = AT_A_TIME, leaveOut = queue.dropLast(SEEDS))
      ?.songs.orEmpty().map { it.song }

  private companion object {
    const val SEEDS = 25
    const val AT_A_TIME = 10
  }
}

@Singleton
class CompanionSuggestionsControl @Inject constructor(
  private val suggestions: Suggestions,
  private val listening: ListeningSettings,
  private val triggers: CompanionTriggers,
  companion: CompanionSettings,
) : SuggestionsControl {

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  override val state: Flow<SuggestionsState?> = combine(companion.suggestions, listening.goesOn) { suggests, goesOn ->
    suggests?.let { SuggestionsState(it, goesOn) }
  }

  override fun setEnabled(enabled: Boolean) {
    scope.launch {
      suggestions.setEnabled(enabled)
      triggers.syncSoon()
    }
  }

  override fun setGoesOn(goesOn: Boolean) {
    scope.launch { listening.setGoesOn(goesOn) }
  }
}
