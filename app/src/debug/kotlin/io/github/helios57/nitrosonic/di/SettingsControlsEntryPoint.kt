package io.github.helios57.nitrosonic.di

import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.github.helios57.nitrosonic.database.dao.CompanionDao

/** The app's own controls for its tests: built by hand they would be others than the ones that ship. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface SettingsControlsEntryPoint {
  fun suggestions(): CompanionSuggestionsControl
  fun songSuggestions(): CompanionSuggestions
  fun similarSongs(): CompanionSimilarSongs
  fun places(): CompanionPlacesControl
  fun oftenPlayed(): OftenPlayedSongsControl
  fun companionDao(): CompanionDao
}
