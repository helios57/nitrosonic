package io.github.helios57.nitrosonic.companion

import android.app.Activity
import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import android.util.Log
import io.github.helios57.nitrosonic.database.CredentialStore
import io.github.helios57.nitrosonic.database.dao.CompanionDao
import io.github.helios57.nitrosonic.media.BookPlaces
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Decides when places are exchanged. One exchange at a time, and one more if somebody asked meanwhile. */
@Singleton
class CompanionTriggers @Inject constructor(
  private val sync: PlaceSync,
  private val suggestions: Suggestions,
  private val history: PlayHistory,
  private val places: BookPlaces,
  private val credentials: CredentialStore,
  private val dao: CompanionDao,
) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val asked = Channel<Unit>(Channel.CONFLATED)
  private val changed = Channel<Unit>(Channel.CONFLATED)

  private val _outcome = MutableStateFlow<SyncOutcome?>(null)
  val outcome: StateFlow<SyncOutcome?> = _outcome.asStateFlow()

  fun syncSoon() {
    asked.trySend(Unit)
  }

  fun start(application: Application) {
    scope.launch {
      for (request in asked) {
        _outcome.value = attempt()
        guarded { suggestions.prepare() }
        guarded { history.send() }
      }
    }

    scope.launch {
      credentials.credentials.distinctUntilChanged().collect { login ->
        // At once, and before anything is played: from here on a place written down is this person's.
        if (login != null) guarded { sync.signedInAs(login.username) }
        syncSoon()
      }
    }

    // On play, because the book may have gone on elsewhere while this phone lay about.
    scope.launch { places.playing.collect { if (it != null) syncSoon() } }

    scope.launch { dao.observeChanges().drop(1).collect { changed.trySend(Unit) } }
    scope.launch {
      for (change in changed) {
        // The place of a playing book is written every few seconds. Once a minute is enough for that.
        withTimeoutOrNull(WHILE_PLAYING_MS) { places.playing.first { it == null } }
        delay(SETTLE_MS)
        // Every song that begins gets here too, and has nothing to say to the companion.
        if (guarded { sync.hasChanges() } != false) syncSoon()
      }
    }

    application.registerActivityLifecycleCallbacks(Foreground(::syncSoon))
    application.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(
      object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = syncSoon()
      },
    )
  }

  private suspend fun attempt(): SyncOutcome = guarded { sync.syncNow() } ?: SyncOutcome.REFUSED

  private suspend fun <T : Any> guarded(block: suspend () -> T): T? = try {
    block()
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    // Whatever it is, the player goes on without it. Only the kind: the message may hold what somebody listens to.
    Log.w("Companion", "The exchange failed: ${e.javaClass.name}")
    null
  }

  /** Calls [onForeground] when the first screen of the app comes up, and not for every one after it. */
  private class Foreground(private val onForeground: () -> Unit) : Application.ActivityLifecycleCallbacks {
    private var started = 0

    override fun onActivityStarted(activity: Activity) {
      if (started++ == 0) onForeground()
    }

    override fun onActivityStopped(activity: Activity) {
      started--
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
  }

  private companion object {
    const val WHILE_PLAYING_MS = 60_000L
    const val SETTLE_MS = 3_000L
  }
}
