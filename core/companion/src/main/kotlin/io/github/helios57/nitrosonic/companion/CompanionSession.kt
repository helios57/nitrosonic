package io.github.helios57.nitrosonic.companion

import android.content.Context
import android.os.Build
import android.provider.Settings
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.helios57.nitrosonic.database.CredentialStore
import io.github.helios57.nitrosonic.database.NitrosonicDatabase
import io.github.helios57.nitrosonic.database.entity.CompanionStateEntity
import io.github.helios57.nitrosonic.model.SubsonicCredentials
import io.github.helios57.nitrosonic.network.SubsonicAuth
import java.io.IOException
import java.security.SecureRandom
import java.time.Clock
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How an exchange with the companion went. */
enum class SyncOutcome { SIGNED_OUT, SWITCHED_OFF, NO_COMPANION, UNREACHABLE, REFUSED, DEVICE_SIGNED_OUT, DONE }

/** Whether there is a companion, and this device's login there. One for everything that talks to it. */
@Singleton
class CompanionSession internal constructor(
  private val database: NitrosonicDatabase,
  private val credentials: CredentialStore,
  private val clock: Clock,
  private val deviceName: String,
  private val clientFor: (String) -> CompanionClient,
) {

  @Inject
  internal constructor(
    @ApplicationContext context: Context,
    database: NitrosonicDatabase,
    credentials: CredentialStore,
    clock: Clock,
  ) : this(database, credentials, clock, nameOf(context), { CompanionClient(it) })

  private val dao get() = database.companionDao()
  private val signingIn = Mutex()

  /** In memory only. After a restart the app signs in again by itself. */
  @Volatile internal var key: Pair<SubsonicCredentials, String>? = null
    private set

  /** The server that was asked for a companion, the answer, and when that was. */
  @Volatile private var found: Triple<String, Boolean, Long>? = null

  /** A login the music server refused, and when. Asking on with it would lock out this person's other devices. */
  private var refused: Pair<SubsonicCredentials, Long>? = null

  /** Whoever is signing out. Something still on its way must not sign them in once more. */
  @Volatile private var leaving: SubsonicCredentials? = null

  internal suspend fun attempt(block: suspend (CompanionClient) -> Unit): SyncOutcome {
    val login = credentials.load() ?: return SyncOutcome.SIGNED_OUT
    val client = clientFor(login.baseUrl)
    return try {
      if (!isThere(client, login.baseUrl)) return SyncOutcome.NO_COMPANION
      block(client)
      SyncOutcome.DONE
    } catch (e: RefusedException) {
      when {
        e.status == 403 -> SyncOutcome.DEVICE_SIGNED_OUT
        e.status >= 500 -> SyncOutcome.UNREACHABLE
        else -> SyncOutcome.REFUSED
      }
    } catch (_: IOException) {
      SyncOutcome.UNREACHABLE
    }
  }

  private suspend fun isThere(client: CompanionClient, server: String): Boolean {
    found?.let { (asked, answer, at) ->
      if (asked == server && (answer || abs(clock.millis() - at) < ASK_AGAIN_MS)) return answer
    }
    return client.isThere().also { found = Triple(server, it, clock.millis()) }
  }

  /** @param wanted asked before signing in: this may have been switched off or deleted while it was on its way. */
  internal suspend fun <T> authorised(
    client: CompanionClient,
    login: SubsonicCredentials,
    wanted: suspend () -> Boolean = { true },
    block: suspend (String) -> T,
  ): T {
    val old = key?.takeIf { it.first == login }
    if (old != null) {
      try {
        return block(old.second)
      } catch (e: RefusedException) {
        if (e.status != 401) throw e
      }
    }
    return block(signingIn.withLock {
      // Somebody else may have signed in meanwhile, and doing it again would take their key away.
      key?.takeIf { it.first == login && it != old }?.second ?: run {
        if (login == leaving || credentials.load() != login || !wanted()) throw IOException("Not wanted any more")
        signIn(client, login)
      }
    })
  }

  /** Runs [block], after which the key is worth nothing, while nobody can sign in for a new one. */
  internal suspend fun ending(block: suspend () -> Unit) = signingIn.withLock {
    block()
    key = null
  }

  private suspend fun signIn(client: CompanionClient, login: SubsonicCredentials): String {
    refused?.let { (tried, at) ->
      if (tried == login && abs(clock.millis() - at) < ASK_AGAIN_MS) throw RefusedException(401)
    }
    val salt = ByteArray(12).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
    val install = dao.state(Accounts.INSTALL)
      ?: UUID.randomUUID().toString().also { dao.setState(CompanionStateEntity(Accounts.INSTALL, it)) }
    val answer = try {
      client.login(LoginRequest(login.username, SubsonicAuth.token(login.password, salt), salt, install, deviceName))
    } catch (e: RefusedException) {
      if (e.status == 401) refused = login to clock.millis()
      throw e
    }
    refused = null
    if (login == leaving) {
      dao.clearState(Accounts.INSTALL)
      client.logout(answer.key)
      throw IOException("Signed out meanwhile")
    }
    key = login to answer.key
    return answer.key
  }

  /** From here on [login] is not signed in again, until [arrived]. */
  internal fun leave(login: SubsonicCredentials?) {
    leaving = login
  }

  internal fun arrived() {
    leaving = null
  }

  internal fun forgetKey() {
    key = null
  }

  internal suspend fun giveBack(key: Pair<SubsonicCredentials, String>) = clientFor(key.first.baseUrl).logout(key.second)

  private companion object {
    const val ASK_AGAIN_MS = 60 * 60_000L

    /** The name its owner gave the device, which is how the others will call it. */
    fun nameOf(context: Context): String =
      Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)?.ifBlank { null } ?: Build.MODEL
  }
}
