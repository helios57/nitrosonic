package io.github.helios57.nitrosonic.network

import io.github.helios57.nitrosonic.model.LyricLine
import io.github.helios57.nitrosonic.model.SubsonicCredentials
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlinx.coroutines.runBlocking

/** The bodies are what Navidrome 0.63.2 answered for a song with an `.lrc`, with a plain one, and without. */
class LyricsEndpointTest {

  private lateinit var server: MockWebServer
  private lateinit var client: SubsonicClient

  @BeforeEach
  fun setUp() {
    server = MockWebServer()
    server.start()
    client = SubsonicClient(SubsonicCredentials(server.url("/").toString(), "alice", "sesame"))
  }

  @AfterEach
  fun tearDown() {
    if (::server.isInitialized) server.close()
  }

  private fun answer(payload: String) = server.enqueue(
    MockResponse.Builder().body(
      """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"navidrome",""" +
        """"serverVersion":"0.63.2 (be10f89c)","openSubsonic":true,$payload}}""",
    ).build(),
  )

  @Test
  fun `timed lyrics arrive line by line, with the song named in the request`() = runTest {
    answer(
      """"lyricsList":{"structuredLyrics":[{"displayArtist":"A","displayTitle":"Probe","lang":"xxx","line":[
        {"start":1000,"value":"First line"},{"start":5500,"value":"Zweite Zeile mit Ü"},
        {"start":9000,"value":""},{"start":12000,"value":"Twice"}],"synced":true}]}""",
    )

    val lyrics = checkNotNull(client.getLyrics("song-7"))

    val url = server.takeRequest().url
    assertThat(url.encodedPath).isEqualTo("/rest/getLyricsBySongId")
    assertThat(url.queryParameter("id")).isEqualTo("song-7")
    assertThat(url.queryParameter("t")).isNotBlank()
    assertThat(lyrics.timed).isTrue()
    assertThat(lyrics.lines).containsExactly(
      LyricLine(1_000, "First line"), LyricLine(5_500, "Zweite Zeile mit Ü"), LyricLine(9_000, ""), LyricLine(12_000, "Twice"),
    )
  }

  @Test
  fun `plain lyrics have no start times`() = runTest {
    answer(""""lyricsList":{"structuredLyrics":[{"lang":"xxx","line":[{"value":"Plain one"},{"value":"Plain two"}],"synced":false}]}""")

    val lyrics = checkNotNull(client.getLyrics("s"))

    assertThat(lyrics.timed).isFalse()
    assertThat(lyrics.lines.map { it.text }).containsExactly("Plain one", "Plain two")
  }

  @Test
  fun `a song without lyrics has none`() = runTest {
    answer(""""lyricsList":{}""")

    assertThat(client.getLyrics("s")).isNull()
  }

  @Test
  fun `the version that follows the music wins, and its offset is applied`() = runTest {
    answer(
      """"lyricsList":{"structuredLyrics":[
        {"lang":"eng","line":[{"value":"plain"}],"synced":false},
        {"lang":"eng","offset":500,"line":[{"start":200,"value":"a"},{"start":3000,"value":"b"}],"synced":true}]}""",
    )

    assertThat(client.getLyrics("s")?.lines).containsExactly(LyricLine(0, "a"), LyricLine(2_500, "b"))
  }

  @Test
  fun `a song the server does not know is a failure and not a song without lyrics`() {
    server.enqueue(
      MockResponse.Builder().body(
        """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":70,"message":"data not found"}}}""",
      ).build(),
    )

    assertThatThrownBy { runBlocking { client.getLyrics("nope") } }.isInstanceOf(SubsonicErrorException::class.java)
  }
}
