package io.github.helios57.nitrosonic.library

import io.github.helios57.nitrosonic.model.Playlist
import io.github.helios57.nitrosonic.model.Song
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** Suggestions below a playlist: that nothing gets into it by itself, and that an answer is one. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistSuggestionsViewModelTest {

  private fun song(id: String) = Song(id, 1, "Song $id", null, null, null, null, null, null, 60, "mp3", null)
  private fun playlist(id: String) = Playlist(id, "Playlist $id", 2, 120, "admin", null)
  private val inList = listOf(song("a"), song("b"))

  private inner class FakeSource : PlaylistSuggestionSource {
    override val available = flowOf(true)
    val done = mutableListOf<String>()
    var found: SongSuggestionsFound? =
      SongSuggestionsFound(listOf("x", "y", "z").map { SongSuggestion(song(it), listOf("b", "a")) }, ready = true)
    var server: suspend (String) -> Unit = {}

    private suspend fun say(what: String) {
      done += what
      server(what)
    }

    override suspend fun suggest(seeds: List<String>, list: String?, direction: SuggestionDirection?, count: Int): SongSuggestionsFound? {
      say("suggest $seeds $list $direction")
      return found
    }

    override suspend fun answer(list: String, song: Song, yes: Boolean?) = say("answer $list ${song.id} $yes")
    override suspend fun add(playlist: Playlist, song: Song) = say("add ${song.id} to ${playlist.id}")
    override suspend fun play(songs: List<Song>, startIndex: Int) = say("play ${songs.map { it.id }} from $startIndex")
  }

  private val source = FakeSource()
  private val vm = PlaylistSuggestionsViewModel(source)
  private val shown get() = vm.uiState.value!!
  private val ids get() = shown.rows.map { it.song.id }

  @BeforeEach fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

  @AfterEach fun tearDown() = Dispatchers.resetMain()

  private fun TestScope.open(id: String = "p") {
    vm.open(playlist(id), inList)
    advanceUntilIdle()
  }

  @Test
  fun `it shows what goes with the playlist, and why, and adds nothing`() = runTest {
    open()
    assertThat(ids).containsExactly("x", "y", "z")
    assertThat(shown.rows.first().reason).isEqualTo("Close to Song b and Song a")
    assertThat(source.done).containsExactly("suggest [a, b] p null")
  }

  @Test
  fun `with nobody to ask there is nothing to see`() = runTest {
    source.found = null
    open()
    assertThat(source.done).hasSize(1)
    assertThat(vm.uiState.value).isNull()
  }

  @Test
  fun `the reason names two songs at most, and only ones in the playlist`() {
    assertThat(reasonLabel(listOf("a", "gone", "b", "c"), inList + song("c"))).isEqualTo("Close to Song a and Song b")
    assertThat(reasonLabel(listOf("gone", "a"), inList)).isEqualTo("Close to Song a")
    assertThat(reasonLabel(listOf("gone"), inList)).isNull()
  }

  @Test
  fun `one that is added goes into the playlist once, and is a yes`() = runTest {
    open()
    vm.add(song("y"))
    vm.add(song("y"))
    assertThat(shown.rows.single { it.adding }.song.id).isEqualTo("y")
    advanceUntilIdle()
    assertThat(ids).containsExactly("x", "z")
    assertThat(source.done.drop(1)).containsExactly("add y to p", "answer p y true")
  }

  @Test
  fun `one that could not be added stays, and says so`() = runTest {
    open()
    source.server = { if (it.startsWith("add")) throw IOException() }
    vm.add(song("y"))
    advanceUntilIdle()
    assertThat(ids).containsExactly("x", "y", "z")
    assertThat(shown.rows.none { it.adding }).isTrue
    assertThat(shown.notice).isNotNull
    assertThat(source.done).noneMatch { it.startsWith("answer") }
  }

  @Test
  fun `added is added, whether the companion heard of it or not`() = runTest {
    open()
    source.server = { if (it.startsWith("answer")) throw IOException() }
    vm.add(song("y"))
    advanceUntilIdle()
    assertThat(ids).containsExactly("x", "z")
    assertThat(shown.notice).isNull()
  }

  @Test
  fun `one sent away keeps its row, so that it can come back`() = runTest {
    open()
    vm.refuse(song("x"))
    assertThat(shown.rows.first().refused).isTrue
    vm.undo(song("x"))
    advanceUntilIdle()
    assertThat(shown.rows.none { it.refused }).isTrue
    assertThat(source.done.drop(1)).containsExactly("answer p x false", "answer p x null")
  }

  @Test
  fun `an undo waits for what it undoes`() = runTest {
    open()
    val slow = CompletableDeferred<Unit>()
    source.server = { if (it.endsWith("false")) slow.await() }
    vm.refuse(song("x"))
    vm.undo(song("x"))
    advanceUntilIdle()
    assertThat(source.done.drop(1)).containsExactly("answer p x false")
    slow.complete(Unit)
    advanceUntilIdle()
    assertThat(source.done.last()).isEqualTo("answer p x null")
  }

  @Test
  fun `an answer that did not arrive is mentioned`() = runTest {
    open()
    source.server = { if (it.startsWith("answer")) throw IOException() }
    vm.refuse(song("x"))
    advanceUntilIdle()
    assertThat(shown.notice).isEqualTo(SUGGESTION_ANSWER_FAILED_LABEL)
    assertThat(shown.rows.first().refused).isTrue
  }

  @Test
  fun `what was answered does not come back with the next ones`() = runTest {
    open()
    vm.refuse(song("x"))
    vm.refuse(song("y"))
    assertThat(shown.isUsedUp).isFalse
    vm.refuse(song("z"))
    assertThat(shown.isUsedUp).isTrue
    source.found = SongSuggestionsFound(listOf("z", "v").map { SongSuggestion(song(it), emptyList()) }, ready = false)
    vm.retry()
    advanceUntilIdle()
    assertThat(ids).containsExactly("v")
    assertThat(shown.ready).isFalse
  }

  @Test
  fun `calmer asks for calmer, and calmer again for neither`() = runTest {
    open()
    vm.lean(SuggestionDirection.CALMER)
    assertThat(shown.direction).isEqualTo(SuggestionDirection.CALMER)
    assertThat(shown.loading).isTrue
    assertThat(ids).describedAs("what is there stays until the others are").hasSize(3)
    advanceUntilIdle()
    assertThat(shown.direction).isEqualTo(SuggestionDirection.CALMER)
    assertThat(shown.loading).isFalse
    vm.lean(SuggestionDirection.CALMER)
    advanceUntilIdle()
    assertThat(shown.direction).isNull()
    assertThat(source.done).containsExactly("suggest [a, b] p null", "suggest [a, b] p CALMER", "suggest [a, b] p null")
  }

  @Test
  fun `a question that failed can be asked again`() = runTest {
    source.server = { throw IOException() }
    open()
    assertThat(shown.notice).isEqualTo(SUGGESTIONS_FAILED_LABEL)
    assertThat(shown.rows).isEmpty()
    source.server = {}
    vm.retry()
    advanceUntilIdle()
    assertThat(shown.notice).isNull()
    assertThat(ids).hasSize(3)
  }

  @Test
  fun `a song that got into the playlist some other way is no suggestion any more`() = runTest {
    open()
    vm.songsAre(inList + song("z"))
    assertThat(ids).containsExactly("x", "y")
  }

  @Test
  fun `another playlist does not begin with the last one's suggestions`() = runTest {
    open("p")
    vm.lean(SuggestionDirection.LIVELIER)
    advanceUntilIdle()
    vm.open(playlist("q"), inList)
    assertThat(vm.uiState.value).isNull()
    advanceUntilIdle()
    assertThat(shown.playlistId).isEqualTo("q")
    assertThat(source.done.last()).isEqualTo("suggest [a, b] q null")
    vm.close()
    assertThat(vm.uiState.value).isNull()
  }

  @Test
  fun `a late answer about the last playlist changes nothing in this one`() = runTest {
    open("p")
    val slow = CompletableDeferred<Unit>()
    source.server = { if (it.startsWith("add")) slow.await() }
    vm.add(song("x"))
    advanceUntilIdle()
    open("q")
    slow.complete(Unit)
    advanceUntilIdle()
    assertThat(ids).containsExactly("x", "y", "z")
  }

  @Test
  fun `a tap plays them from there on, without the ones sent away`() = runTest {
    open()
    vm.refuse(song("x"))
    vm.play(song("z"))
    vm.play(song("x"))
    advanceUntilIdle()
    assertThat(source.done.filter { it.startsWith("play") }).containsExactly("play [y, z] from 1")
  }
}
