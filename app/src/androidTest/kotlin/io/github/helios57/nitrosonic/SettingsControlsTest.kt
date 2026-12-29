package io.github.helios57.nitrosonic

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import io.github.helios57.nitrosonic.database.entity.CompanionStateEntity
import io.github.helios57.nitrosonic.di.SettingsControlsEntryPoint
import io.github.helios57.nitrosonic.library.SuggestionDirection
import io.github.helios57.nitrosonic.settings.PlacesProblem
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The switches in the settings reach what they switch, in the app as it is put together, and without a companion anywhere. */
@RunWith(AndroidJUnit4::class)
class SettingsControlsTest {

  private val app = EntryPointAccessors.fromApplication(
    InstrumentationRegistry.getInstrumentation().targetContext.applicationContext,
    SettingsControlsEntryPoint::class.java,
  )
  private val dao = app.companionDao()

  @Before
  fun setUp() = forget()

  @After
  fun tearDown() = forget()

  /** Every class here shares one app, and the next one must not find what this one switched. */
  private fun forget(): Unit = runBlocking {
    app.suggestions().setGoesOn(false)
    listOf("songs", "no suggestions", "no history", "off").forEach { dao.clearState(it) }
  }

  @Test
  fun suggestionsCanBeSwitchedOnceACompanionKnowsTheSongs(): Unit = runBlocking {
    val control = app.suggestions()
    assertThat(control.state.first()).describedAs("nobody to suggest anything").isNull()
    assertThat(app.songSuggestions().available.first()).isFalse

    dao.setState(CompanionStateEntity("songs", """{"account":"somebody","server":"http://elsewhere/","state":"1"}"""))
    val known = control.state.waitFor { it != null }!!
    assertThat(listOf(known.enabled, known.goesOn, known.remembers)).containsExactly(true, false, true)
    app.songSuggestions().available.waitFor { it }

    control.setGoesOn(true)
    app.similarSongs().goesOn.waitFor { it }
    control.setRemembers(false)
    control.state.waitFor { it?.remembers == false }

    control.setEnabled(false)
    control.state.waitFor { it?.enabled == false }
    app.songSuggestions().available.waitFor { !it }
    app.similarSongs().goesOn.waitFor { !it }
    assertThat(app.similarSongs().after(listOf("a"))).isEmpty()
    for (direction in SuggestionDirection.entries + null) {
      assertThat(app.songSuggestions().suggest(listOf("a"), null, direction, 5)).isNull()
    }
  }

  @Test
  fun aHistoryNobodyKeepsIsNotShownAsAnEmptyOne(): Unit = runBlocking {
    assertThat(runCatching { app.suggestions().stored() }.exceptionOrNull()).isInstanceOf(IOException::class.java)
    assertThat(runCatching { app.suggestions().delete() }.exceptionOrNull()).isInstanceOf(IOException::class.java)
  }

  @Test
  fun placesThatCouldNotBeDeletedAreSaidToBeThereStill(): Unit = runBlocking {
    val control = app.places()
    control.setEnabled(false)
    assertThat(control.state.waitFor { it?.enabled == false }?.problem).isNull()
    control.deleteFromServer()
    control.state.waitFor { it?.problem == PlacesProblem.NOT_DELETED }
    control.setEnabled(true)
    control.state.waitFor { it == null || it.enabled && it.problem != PlacesProblem.NOT_DELETED }
  }

  @Test
  fun songsPlayedOftenCanBeSwitchedOffAndCleared(): Unit = runBlocking {
    val control = app.oftenPlayed()
    val before = control.state.first().enabled
    control.setEnabled(false)
    control.state.waitFor { !it.enabled }
    control.clear()
    assertThat(control.state.waitFor { it.songs == 0 }.bytes).isZero
    control.setEnabled(before)
    control.state.waitFor { it.enabled == before }
  }

  private suspend fun <T> Flow<T>.waitFor(wanted: (T) -> Boolean): T = withTimeout(10_000) { first(wanted) }
}
