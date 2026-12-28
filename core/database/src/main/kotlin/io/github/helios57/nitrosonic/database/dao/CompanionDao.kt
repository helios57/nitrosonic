package io.github.helios57.nitrosonic.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import io.github.helios57.nitrosonic.database.entity.CompanionStateEntity
import io.github.helios57.nitrosonic.database.entity.MediaProgressEntity
import io.github.helios57.nitrosonic.database.entity.ParkedPlacesEntity
import io.github.helios57.nitrosonic.database.entity.PlaceOfferEntity
import io.github.helios57.nitrosonic.database.entity.PlaceSyncEntity
import io.github.helios57.nitrosonic.database.entity.SongEntity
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

  /** The places in books. Music has places too, and those never leave the phone. */
  @Query(
    "SELECT p.* FROM media_progress p JOIN songs s ON s.id = p.mediaId WHERE s.libraryId IN " +
      "(SELECT musicFolderId FROM libraries WHERE role = :role)",
  )
  suspend fun placesIn(role: LibraryRole): List<MediaProgressEntity>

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

  @Query("SELECT payload FROM parked_places WHERE account = :account")
  suspend fun parked(account: String): String?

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
