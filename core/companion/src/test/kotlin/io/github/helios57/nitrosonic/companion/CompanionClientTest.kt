package io.github.helios57.nitrosonic.companion

import java.io.IOException
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class CompanionClientTest {

  private val server = MockWebServer()

  @BeforeEach fun start() = server.start()

  @AfterEach fun stop() = server.close()

  private fun client(path: String = "/") = CompanionClient(server.url(path).toString())

  private fun answer(code: Int, body: String = "", vararg headers: Pair<String, String>) {
    val response = MockResponse.Builder().code(code).body(body)
    headers.forEach { (name, value) -> response.addHeader(name, value) }
    server.enqueue(response.build())
  }

  @Test
  fun `it is asked for under the music server's own address`(): Unit = runBlocking {
    for (path in listOf("/", "/music", "/music/")) {
      answer(200, """{"service":"nitrosonic-companion","api":1,"more":"later"}""")
      assertThat(client(path).isThere()).isTrue
      assertThat(server.takeRequest().target).isEqualTo("${path.trimEnd('/')}/nitrosonic/api/v1/info")
    }
  }

  @Test
  fun `a server without one is recognised by whatever else it says`(): Unit = runBlocking {
    answer(200, "<!doctype html><title>Navidrome</title>")
    answer(302, "", "Location" to "/app/")
    answer(404)
    answer(200, """{"service":"another"}""")
    answer(200, """{"service":"nitrosonic-companion","api":2}""")
    repeat(5) { assertThat(client().isThere()).isFalse }
  }

  @Test
  fun `one that is only down is not taken for none`() {
    answer(502)
    assertThatThrownBy { runBlocking { client().isThere() } }.isInstanceOf(IOException::class.java)
    assertThatThrownBy { runBlocking { CompanionClient("not an address").isThere() } }.isInstanceOf(IOException::class.java)
  }

  @Test
  fun `a login is not sent on to another address`() {
    answer(307, "", "Location" to server.url("/elsewhere").toString())
    assertThatThrownBy { runBlocking { client().login(LoginRequest("u", "t", "s", "i", "d")) } }
      .isInstanceOf(RefusedException::class.java)
    assertThat(server.requestCount).isEqualTo(1)
  }

  @Test
  fun `the key goes into a header and never into the address`(): Unit = runBlocking {
    answer(200, """{"epoch":"e","rev":4,"more":false,"items":[{"kind":"x","id":"y","at":1,"rev":4,"new":true}]}""")
    val answer = client().sync("the-key", SyncRequest(5, null, 3, emptyList()))
    assertThat(answer.items.single().id).isEqualTo("y")
    val request = server.takeRequest()
    assertThat(request.headers["Authorization"]).isEqualTo("Bearer the-key")
    assertThat(request.target).doesNotContain("the-key")
    assertThat(request.body!!.utf8()).isEqualTo("""{"now":5,"since":3,"changes":[]}""")
  }

  @Test
  fun `an answer without end is not read to the end`() {
    answer(200, " ".repeat(4_000_001))
    assertThatThrownBy { runBlocking { client().sync("k", SyncRequest(5, null, 0, emptyList())) } }
      .isInstanceOf(IOException::class.java)
  }
}
