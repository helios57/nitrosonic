package io.github.helios57.nitrosonic.library

import io.github.helios57.nitrosonic.model.Song
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SimilarSongsViewModelTest {

  private fun song(id: String) = Song(id, 1, "Song $id", null, null, null, null, null, null, 60, "mp3", null)

  private inner class FakeSource : SimilarSongsSource {
    val done = mutableListOf<String>()
    var answer: suspend (String) -> SongSuggestionsFound? =
      { SongSuggestionsFound(listOf("x", "y").map { SongSuggestion(song(it), emptyList()) }, ready = true) }
    override val available = MutableStateFlow(false)
    override val account = MutableStateFlow<Any?>("a")
    override suspend fun similarTo(songId: String) = answer(songId).also { done += "similar to $songId" }
    override suspend fun play(songs: List<Song>, startIndex: Int) { done += "play ${songs.map { it.id }} from $startIndex" }
    override suspend fun enqueue(songs: List<Song>) { done += "enqueue ${songs.map { it.id }}" }
    override suspend fun playNext(songs: List<Song>) { done += "next ${songs.map { it.id }}" }
  }

  private val source = FakeSource()

  @BeforeEach fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

  @AfterEach fun tearDown() = Dispatchers.resetMain()

  @Test
  fun `it shows the songs like one, and the same ones on the way back to it`() = runTest {
    val vm = SimilarSongsViewModel(source)
    vm.open("a")
    assertThat(vm.uiState.value?.loading).isTrue
    advanceUntilIdle()
    assertThat(vm.uiState.value).isEqualTo(SimilarSongsUiState("a", listOf(song("x"), song("y"))))

    vm.open("a")
    advanceUntilIdle()
    assertThat(source.done).containsExactly("similar to a")
  }

  @Test
  fun `another song is another list, and a late answer about the first is not shown for it`() = runTest {
    val vm = SimilarSongsViewModel(source)
    val normal = source.answer
    source.answer = { if (it == "a") awaitCancellation() else normal(it) }
    vm.open("a")
    advanceUntilIdle()
    vm.open("b")
    advanceUntilIdle()
    assertThat(vm.uiState.value?.songId).isEqualTo("b")
    assertThat(vm.uiState.value?.songs).hasSize(2)
  }

  @Test
  fun `a failure can be tried again, by the button and by coming back`() = runTest {
    val vm = SimilarSongsViewModel(source)
    val normal = source.answer
    source.answer = { throw IOException("away") }
    vm.open("a")
    advanceUntilIdle()
    assertThat(vm.uiState.value).isEqualTo(SimilarSongsUiState("a", failed = true))
    vm.open("a")
    advanceUntilIdle()
    assertThat(vm.uiState.value?.failed).isTrue

    source.answer = normal
    vm.retry()
    advanceUntilIdle()
    assertThat(vm.uiState.value?.songs).hasSize(2)
  }

  @Test
  fun `nobody to ask is an empty list, and songs still being compared are said to be`() = runTest {
    val vm = SimilarSongsViewModel(source)
    source.answer = { null }
    vm.open("a")
    advanceUntilIdle()
    assertThat(vm.uiState.value).isEqualTo(SimilarSongsUiState("a"))

    source.answer = { SongSuggestionsFound(emptyList(), ready = false) }
    vm.open("b")
    advanceUntilIdle()
    assertThat(vm.uiState.value).isEqualTo(SimilarSongsUiState("b", ready = false))
  }

  @Test
  fun `the songs can be played, shuffled and queued`() = runTest {
    val vm = SimilarSongsViewModel(source)
    vm.play(0)
    vm.open("a")
    advanceUntilIdle()
    source.done.clear()
    vm.play(1)
    vm.playNext(song("y"))
    vm.enqueue(song("x"))
    advanceUntilIdle()
    assertThat(source.done).containsExactly("play [x, y] from 1", "next [y]", "enqueue [x]")
    vm.shuffle()
    advanceUntilIdle()
    assertThat(source.done.last()).startsWith("play [").endsWith("] from 0")
  }

  @Test
  fun `the next person does not see what was found for the last one`() = runTest {
    val vm = SimilarSongsViewModel(source)
    vm.open("a")
    advanceUntilIdle()
    source.account.value = null
    source.account.value = "b"
    advanceUntilIdle()
    assertThat(vm.uiState.value).isNull()
    vm.open("a")
    advanceUntilIdle()
    assertThat(source.done).containsExactly("similar to a", "similar to a")
  }

  @Test
  fun `a list that was not finished is asked for again on the way back to it`() = runTest {
    val vm = SimilarSongsViewModel(source)
    source.answer = { SongSuggestionsFound(listOf(SongSuggestion(song("x"), emptyList())), ready = false) }
    vm.open("a")
    advanceUntilIdle()
    vm.open("a")
    advanceUntilIdle()
    assertThat(source.done).hasSize(2)
  }

  @Test
  fun `it says whether there is anybody to ask`() = runTest {
    val vm = SimilarSongsViewModel(source)
    advanceUntilIdle()
    assertThat(vm.available.value).isFalse
    source.available.value = true
    advanceUntilIdle()
    assertThat(vm.available.value).isTrue
  }
}
