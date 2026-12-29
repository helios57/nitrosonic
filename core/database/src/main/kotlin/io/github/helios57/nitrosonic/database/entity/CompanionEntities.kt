package io.github.helios57.nitrosonic.database.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * What this phone and the companion service last agreed on about one entry: a place in a book, a bookmark or a
 * book's settings. Whatever differs from it was changed here since and still has to be sent.
 *
 * [rev] 0 means nothing is agreed any more, because the companion begins again; [state] and [atEpochMs] still say
 * since when the entry is as it is.
 */
@Entity(tableName = "place_sync", primaryKeys = ["kind", "id"])
data class PlaceSyncEntity(
  val kind: String,
  val id: String,
  val rev: Long,
  val atEpochMs: Long,
  /** The entry's content as text, or [GONE]. */
  val state: String,
  /** The other device that wrote it, or empty when it was this one. */
  val device: String,
) {
  companion object {
    const val GONE = "-"
  }
}

/** The places of somebody who is signed out on this phone at the moment, in parts because a row has a largest size. */
@Entity(tableName = "parked_places", primaryKeys = ["account", "part"])
data class ParkedPlacesEntity(val account: String, val part: Int, val payload: String)

/** Another place in a book that the listener may want instead of the current one. */
@Entity(tableName = "place_offers")
data class PlaceOfferEntity(
  @PrimaryKey val bookId: String,
  val device: String,
  val mediaId: String,
  val positionMs: Long,
  /** The same place counted from the start of the book, to show it. */
  val bookPositionMs: Long,
  /** True: the place of [device] is the current one and this is where this phone was. False: the other way round. */
  val taken: Boolean,
  val atEpochMs: Long,
)

/** Small facts about the companion that have to change together with the tables above. */
@Entity(tableName = "companion_state")
data class CompanionStateEntity(@PrimaryKey val name: String, val value: String)

/** A song the companion was told about, and a number that changes with what it was told. */
@Entity(tableName = "told_songs")
data class ToldSongEntity(@PrimaryKey val id: String, val hash: Long)

/** A song [account] heard or skipped, begun at [atEpochMs], for as long as the companion does not know. */
@Entity(tableName = "heard_songs")
data class HeardSongEntity(
  @PrimaryKey(autoGenerate = true) val row: Long = 0,
  val account: String,
  val songId: String,
  val atEpochMs: Long,
  val skipped: Boolean,
  val title: String,
  val artist: String,
)

/** What the companion needs to know about a song. */
data class MusicSongRow(val id: String, val title: String, val artistName: String?, val albumName: String?, val durationSeconds: Int)
