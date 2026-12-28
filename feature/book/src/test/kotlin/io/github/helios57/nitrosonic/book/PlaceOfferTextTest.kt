package io.github.helios57.nitrosonic.book

import io.github.helios57.nitrosonic.database.entity.PlaceOfferEntity
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class PlaceOfferTextTest {

  private val offer = PlaceOfferEntity("book", "Kitchen tablet", "part-2", 200_000, 3_800_000, taken = true, atEpochMs = 1)

  @Test
  fun `a place that was taken over offers the way back`() {
    assertThat(placeOfferText(offer)).isEqualTo("Continued from where Kitchen tablet stopped.")
    assertThat(followPlaceLabel(offer)).isEqualTo("Back to 1:03:20")
  }

  @Test
  fun `a place that was not taken over offers the way there`() {
    val waiting = offer.copy(taken = false)
    assertThat(placeOfferText(waiting)).isEqualTo("On Kitchen tablet this book is at another place.")
    assertThat(followPlaceLabel(waiting)).isEqualTo("Go to 1:03:20")
  }

  @Test
  fun `a device without a name is another device`() {
    assertThat(placeOfferText(offer.copy(device = " "))).isEqualTo("Continued from where another device stopped.")
  }
}
