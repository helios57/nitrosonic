package io.github.helios57.nitrosonic.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import io.github.helios57.nitrosonic.companion.CompanionSettings
import io.github.helios57.nitrosonic.companion.CompanionTriggers
import io.github.helios57.nitrosonic.companion.PlaceSync
import io.github.helios57.nitrosonic.companion.SyncOutcome
import io.github.helios57.nitrosonic.settings.PlacesControl
import io.github.helios57.nitrosonic.settings.PlacesProblem
import io.github.helios57.nitrosonic.settings.PlacesSection
import io.github.helios57.nitrosonic.settings.PlacesState
import io.github.helios57.nitrosonic.settings.SettingsSection
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Puts the places in books on the settings screen. In `:app` for the reason [OftenPlayedModule] gives. */
@Module
@InstallIn(SingletonComponent::class)
interface PlacesModule {

  @Binds
  fun bindControl(control: CompanionPlacesControl): PlacesControl

  @Binds
  @IntoSet
  fun bindSection(section: PlacesSection): SettingsSection
}

@Singleton
class CompanionPlacesControl @Inject constructor(
  private val sync: PlaceSync,
  private val triggers: CompanionTriggers,
  settings: CompanionSettings,
) : PlacesControl {

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val notDeleted = MutableStateFlow(false)

  override val state: Flow<PlacesState?> =
    combine(settings.enabled, settings.lastExchangeMs, triggers.outcome, notDeleted) { enabled, last, outcome, failed ->
      val problem = when {
        failed -> PlacesProblem.NOT_DELETED
        !enabled -> null
        outcome == SyncOutcome.UNREACHABLE -> PlacesProblem.UNREACHABLE
        outcome == SyncOutcome.REFUSED -> PlacesProblem.REFUSED
        outcome == SyncOutcome.DEVICE_SIGNED_OUT -> PlacesProblem.SIGNED_OUT
        else -> null
      }
      PlacesState(enabled, last, problem).takeIf { last != null || !enabled }
    }

  override fun setEnabled(enabled: Boolean) {
    scope.launch {
      notDeleted.value = false
      sync.setEnabled(enabled)
      triggers.syncSoon()
    }
  }

  override fun deleteFromServer() {
    scope.launch { notDeleted.value = sync.deleteFromCompanion() != SyncOutcome.DONE }
  }
}
