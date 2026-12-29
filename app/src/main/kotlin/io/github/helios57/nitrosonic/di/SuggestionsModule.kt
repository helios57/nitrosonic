package io.github.helios57.nitrosonic.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.github.helios57.nitrosonic.companion.Direction
import io.github.helios57.nitrosonic.companion.Suggestions
import io.github.helios57.nitrosonic.library.SongSuggestion
import io.github.helios57.nitrosonic.library.SongSuggestions
import io.github.helios57.nitrosonic.library.SongSuggestionsFound
import io.github.helios57.nitrosonic.library.SuggestionDirection
import io.github.helios57.nitrosonic.model.Song
import javax.inject.Inject

/** Brings what the companion suggests to the lists of songs. In `:app` for the reason [OftenPlayedModule] gives. */
@Module
@InstallIn(SingletonComponent::class)
interface SuggestionsModule {

  @Binds
  fun bindSuggestions(suggestions: CompanionSuggestions): SongSuggestions
}

class CompanionSuggestions @Inject constructor(private val suggestions: Suggestions) : SongSuggestions {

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
