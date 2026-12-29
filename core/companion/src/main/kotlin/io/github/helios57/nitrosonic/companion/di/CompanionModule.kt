package io.github.helios57.nitrosonic.companion.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import io.github.helios57.nitrosonic.companion.PlaceSync
import io.github.helios57.nitrosonic.companion.PlayHistory
import io.github.helios57.nitrosonic.database.BeforeSignOut

@Module
@InstallIn(SingletonComponent::class)
internal object CompanionModule {

  @Provides
  @IntoSet
  fun provideBeforeSignOut(sync: PlaceSync, history: PlayHistory): BeforeSignOut = BeforeSignOut {
    // The key goes with the last step, so this is the first.
    try {
      history.beforeSignOut()
    } finally {
      sync.signOut()
    }
  }
}
