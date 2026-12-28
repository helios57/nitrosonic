package io.github.helios57.nitrosonic.companion

import io.github.helios57.nitrosonic.database.entity.BookSettingsEntity
import io.github.helios57.nitrosonic.database.entity.BookmarkEntity
import io.github.helios57.nitrosonic.database.entity.MediaProgressEntity
import io.github.helios57.nitrosonic.database.entity.PlaceSyncEntity
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class MergeTest {

  private val now = 10_000L

  private fun place(positionMs: Long, at: Long, finished: Boolean = false) =
    MediaProgressEntity("s", positionMs, finished, at, 1f, false, 0f).toLocal()

  private fun item(local: Local?, at: Long, mine: Boolean = false, key: Key = Key(PROGRESS, "s")) =
    Item(key.kind, key.id, at, rev = 9, deleted = local == null, data = local?.data, mine = mine)

  private fun agreed(local: Local?, at: Long, rev: Long = 3, key: Key = Key(PROGRESS, "s")) =
    PlaceSyncEntity(key.kind, key.id, rev, at, local?.state ?: PlaceSyncEntity.GONE, "")

  private fun judge(item: Item, local: Local?, agreed: PlaceSyncEntity?, heardBefore: Long? = null) =
    judge(item, item.state()!!, local, agreed, now, heardBefore)

  @Test
  fun `what nobody touched here is taken, however old it says it is`() {
    assertThat(judge(item(place(1, 50), 50), place(9, 500), agreed(place(9, 500), 500))).isEqualTo(Verdict.TAKE)
    assertThat(judge(item(null, 50), place(9, 500), agreed(place(9, 500), 500))).isEqualTo(Verdict.TAKE)
  }

  @Test
  fun `when both sides moved, the later one wins and a tie stays here`() {
    val here = place(7, 600)
    val before = agreed(place(5, 500), 500)
    assertThat(judge(item(place(9, 601), 601), here, before)).isEqualTo(Verdict.TAKE)
    assertThat(judge(item(place(9, 600), 600), here, before)).isEqualTo(Verdict.KEEP)
    assertThat(judge(item(place(9, 599), 599), here, before)).isEqualTo(Verdict.KEEP)
  }

  @Test
  fun `pressing play is not listening`() {
    val pressedJustNow = place(5, 9_000)
    val before = agreed(place(5, 500), 500)
    assertThat(judge(item(place(9, 700), 700), pressedJustNow, before, heardBefore = 500)).isEqualTo(Verdict.TAKE)
    assertThat(judge(item(place(9, 700), 700), pressedJustNow, before)).isEqualTo(Verdict.KEEP)
    assertThat(judge(item(place(9, 400), 400), pressedJustNow, before, heardBefore = 500)).isEqualTo(Verdict.KEEP)
    // Heard here without a network after both had agreed: pressing play does not make that any less true.
    assertThat(judge(item(place(9, 700), 700), pressedJustNow, before, heardBefore = 800)).isEqualTo(Verdict.KEEP)
    assertThat(judge(item(place(9, 700), 700), pressedJustNow, null, heardBefore = 800)).isEqualTo(Verdict.KEEP)
  }

  @Test
  fun `an echo does not undo what happened since`() {
    assertThat(judge(item(place(5, 500), 505, mine = true), place(6, 502), null)).isEqualTo(Verdict.KEEP)
    assertThat(judge(item(place(5, 500), 500, mine = true), place(5, 500), null)).isEqualTo(Verdict.SAME)
  }

  @Test
  fun `after a restored backup the newer of the two counts, also between a phone and its own past`() {
    val unsettled = agreed(place(8, 800), 800, rev = 0)
    assertThat(judge(item(place(3, 300), 300, mine = true), place(8, 800), unsettled)).isEqualTo(Verdict.KEEP)
    assertThat(judge(item(place(9, 900), 900), place(8, 800), unsettled)).isEqualTo(Verdict.TAKE)
    val key = Key(BOOKMARK, "s|100|5")
    val mark = BookmarkEntity(bookId = "b", mediaId = "s", positionMs = 5, note = "", createdAtEpochMs = 100).toLocal()
    // Deleted here after the backup was made: it stays deleted.
    assertThat(judge(item(mark, 100, key = key), null, agreed(null, 700, rev = 0, key = key))).isEqualTo(Verdict.KEEP)
  }

  @Test
  fun `settings of a phone that is new here give way, and those changed later do not`() {
    val key = Key(SETTINGS, "b")
    val fast = BookSettingsEntity("b", 1.5f, false).toLocal()
    val slow = BookSettingsEntity("b", 0.8f, true).toLocal()
    assertThat(judge(item(fast, 5, key = key), slow, null)).isEqualTo(Verdict.TAKE)
    // What a first exchange sends, because no phone knows how old its settings are.
    assertThat(judge(item(fast, changedAt(fast, null, now), key = key), slow, null)).isEqualTo(Verdict.TAKE)
    assertThat(judge(item(fast, 5, key = key), slow, agreed(BookSettingsEntity("b", 1f, false).toLocal(), 3, key = key))).isEqualTo(Verdict.KEEP)
  }

  @Test
  fun `only what differs counts as changed`() {
    assertThat(changedHere(place(5, 500), agreed(place(5, 500), 500))).isFalse
    assertThat(changedHere(place(5, 501), agreed(place(5, 500), 500))).isTrue
    assertThat(changedHere(place(6, 500), agreed(place(5, 500), 500))).isTrue
    assertThat(changedHere(null, agreed(place(5, 500), 500))).isTrue
    assertThat(changedHere(null, agreed(null, 500))).isFalse
    assertThat(changedHere(null, null)).isFalse
    assertThat(changedHere(place(5, 500), agreed(place(5, 500), 500, rev = 0))).isTrue
  }

  @Test
  fun `a bookmark put back after it was deleted counts from now`() {
    val key = Key(BOOKMARK, "s|100|5")
    val mark = BookmarkEntity(bookId = "b", mediaId = "s", positionMs = 5, note = "n", createdAtEpochMs = 100).toLocal()
    assertThat(mark.key).isEqualTo(key)
    assertThat(changedAt(mark, null, now)).isEqualTo(100)
    assertThat(changedAt(mark, agreed(null, 700, key = key), now)).isEqualTo(now)
    assertThat(changedAt(null, agreed(mark, 100, key = key), now)).isEqualTo(now)
  }

  @Test
  fun `what this version does not understand is left alone`() {
    val data = place(5, 1).data
    assertThat(Item("lyrics", "x", 1, 1, data = data).state()).isNull()
    assertThat(Item(PROGRESS, "x", 1, 1, data = BookSettingsEntity("b", 1f, false).toLocal().data).state()).isNull()
    assertThat(Item(PROGRESS, "x", 1, 1).state()).isNull()
    assertThat(item(MediaProgressEntity("s", -5, false, 1, 1f, false, 0f).toLocal(), 1).state()).isNull()
  }
}
