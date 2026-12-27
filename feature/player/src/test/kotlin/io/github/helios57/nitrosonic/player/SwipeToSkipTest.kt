package io.github.helios57.nitrosonic.player

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SwipeToSkipTest {

  private fun swipe(offset: Float, velocity: Float = 0f, width: Int = 1_000) =
    swipeOf(offset, velocity, width, flick = 1_500f)

  @Test
  fun `a quarter of the artwork is a swipe, to the left the next song and to the right the previous`() {
    assertThat(swipe(-250f)).isEqualTo(Swipe.NEXT)
    assertThat(swipe(250f)).isEqualTo(Swipe.PREVIOUS)
    assertThat(swipe(-249f)).isEqualTo(Swipe.NONE)
  }

  @Test
  fun `a short flick is one too`() {
    assertThat(swipe(-40f, velocity = -2_000f)).isEqualTo(Swipe.NEXT)
    assertThat(swipe(40f, velocity = 2_000f)).isEqualTo(Swipe.PREVIOUS)
    assertThat(swipe(40f, velocity = 1_000f)).isEqualTo(Swipe.NONE)
  }

  @Test
  fun `flicked back again it is nothing, however far it was`() {
    assertThat(swipe(-600f, velocity = 2_000f)).isEqualTo(Swipe.NONE)
  }

  @Test
  fun `before it was measured it is nothing`() {
    assertThat(swipe(-600f, width = 0)).isEqualTo(Swipe.NONE)
  }
}
