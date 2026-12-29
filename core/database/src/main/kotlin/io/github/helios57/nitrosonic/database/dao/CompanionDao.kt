package io.github.helios57.nitrosonic.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import io.github.helios57.nitrosonic.database.entity.CompanionStateEntity
import io.github.helios57.nitrosonic.database.entity.HeardSongEntity
import io.github.helios57.nitrosonic.database.entity.MusicSongRow
import io.github.helios57.nitrosonic.database.entity.ParkedPlacesEntity
import io.github.helios57.nitrosonic.database.entity.PlaceOfferEntity
import io.github.helios57.nitrosonic.database.entity.PlaceSyncEntity
import io.github.helios57.nitrosonic.database.entity.SongEntity
import io.github.helios57.nitrosonic.database.entity.ToldSongEntity
import io.github.helios57.nitrosonic.model.LibraryRole
import kotlinx.coroutines.flow.Flow

@Dao
interface CompanionDao {

  @Query("SELECT * FROM place_sync")
  suspend fun agreed(): List<PlaceSyncEntity>

  @Upsert
  suspend fun agree(entry: PlaceSyncEntity)

  @Query("DELETE FROM place_sync WHERE kind = :kind AND id = :id")
  suspend fun forget(kind: String, id: String)

  @Query("UPDATE place_sync SET rev = 0")
  suspend fun unsettle()

  @Query("SELECT * FROM songs WHERE id IN (:ids)")
  suspend fun songs(ids: List<String>): List<SongEntity>

  @Query("SELECT value FROM companion_state WHERE name = :name")
  suspend fun state(name: String): String?

  @Query("SELECT * FROM companion_state")
  fun observeState(): Flow<List<CompanionStateEntity>>

  @Query("SELECT * FROM companion_state")
  suspend fun allState(): List<CompanionStateEntity>

  @Upsert
  suspend fun setState(state: CompanionStateEntity)

  @Query("DELETE FROM companion_state WHERE name = :name")
  suspend fun clearState(name: String)

  @Query(
    "SELECT s.id, s.title, s.artistName, s.albumName, s.durationSeconds FROM songs s " +
      "JOIN libraries l ON l.musicFolderId = s.libraryId WHERE l.role = :role",
  )
  suspend fun musicSongs(role: LibraryRole = LibraryRole.MUSIC): List<MusicSongRow>

  @Query(
    "SELECT s.id FROM songs s JOIN libraries l ON l.musicFolderId = s.libraryId " +
      "WHERE l.role = :role AND s.userRating = :rating",
  )
  suspend fun musicRated(rating: Int, role: LibraryRole = LibraryRole.MUSIC): List<String>

  @Query("SELECT * FROM told_songs")
  suspend fun toldSongs(): List<ToldSongEntity>

  @Upsert
  suspend fun toldSongs(songs: List<ToldSongEntity>)

  @Query("DELETE FROM told_songs WHERE id IN (:ids)")
  suspend fun untellSongs(ids: List<String>)

  @Query("DELETE FROM told_songs")
  suspend fun untellAllSongs()

  @Insert
  suspend fun addHeard(song: HeardSongEntity)

  /** The oldest first. */
  @Query("SELECT * FROM heard_songs WHERE account = :account ORDER BY `row` LIMIT :limit")
  suspend fun heard(account: String, limit: Int): List<HeardSongEntity>

  @Query("SELECT COUNT(*) FROM heard_songs")
  suspend fun heardCount(): Int

  @Query("DELETE FROM heard_songs WHERE `row` IN (:rows)")
  suspend fun deleteHeard(rows: List<Long>)

  @Query("DELETE FROM heard_songs WHERE account = :account")
  suspend fun deleteHeardOf(account: String)

  @Query("DELETE FROM heard_songs")
  suspend fun clearHeard()

  /** Drops what began before [before], and all but the newest [keep]. */
  @Query(
    "DELETE FROM heard_songs WHERE atEpochMs < :before OR `row` NOT IN " +
      "(SELECT `row` FROM heard_songs ORDER BY `row` DESC LIMIT :keep)",
  )
  suspend fun trimHeard(before: Long, keep: Int)

  @Upsert
  suspend fun offer(offer: PlaceOfferEntity)

  @Query("SELECT * FROM place_offers")
  suspend fun offers(): List<PlaceOfferEntity>

  @Query("SELECT * FROM place_offers WHERE bookId = :bookId")
  fun observeOffer(bookId: String): Flow<PlaceOfferEntity?>

  @Query("DELETE FROM place_offers WHERE bookId = :bookId")
  suspend fun withdraw(bookId: String)

  @Upsert
  suspend fun park(places: ParkedPlacesEntity)

  @Query("SELECT payload FROM parked_places WHERE account = :account ORDER BY part")
  suspend fun parked(account: String): List<String>

  @Query("DELETE FROM parked_places WHERE account = :account")
  suspend fun unpark(account: String)

  @Query("DELETE FROM media_progress")
  suspend fun clearPlaces()

  @Query("DELETE FROM bookmarks")
  suspend fun clearBookmarks()

  @Query("DELETE FROM book_settings")
  suspend fun clearSettings()

  @Query("DELETE FROM place_sync")
  suspend fun clearAgreed()

  @Query("DELETE FROM place_offers")
  suspend fun clearOffers()

  @Query("DELETE FROM bookmarks WHERE mediaId = :mediaId AND createdAtEpochMs = :createdAt AND positionMs = :positionMs")
  suspend fun deleteBookmark(mediaId: String, createdAt: Long, positionMs: Long)

  /** Emits whenever a place, a bookmark or a book's settings may have changed. */
  @Query(
    "SELECT (SELECT COUNT(*) FROM media_progress) + (SELECT COUNT(*) FROM bookmarks) + " +
      "(SELECT COUNT(*) FROM book_settings)",
  )
  fun observeChanges(): Flow<Int>
}
