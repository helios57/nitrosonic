package io.github.helios57.nitrosonic.companion

import io.github.helios57.nitrosonic.database.entity.BookSettingsEntity
import io.github.helios57.nitrosonic.database.entity.BookmarkEntity
import io.github.helios57.nitrosonic.database.entity.MediaProgressEntity
import io.github.helios57.nitrosonic.database.entity.PlaceSyncEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

internal const val PROGRESS = "progress"
internal const val BOOKMARK = "bookmark"
internal const val SETTINGS = "settings"

internal data class Key(val kind: String, val id: String)

@Serializable internal data class ProgressData(val positionMs: Long, val finished: Boolean)

@Serializable
internal data class BookmarkData(val bookId: String, val mediaId: String, val positionMs: Long, val note: String, val createdAt: Long)

@Serializable internal data class SettingsData(val speed: Float, val skipSilence: Boolean)

/** An entry as it stands on this phone. [at] is null where the table does not say when it was changed. */
internal data class Local(val key: Key, val data: JsonObject, val at: Long?) {
  val state: String get() = data.toString()
}

private val strict = Json { ignoreUnknownKeys = true; encodeDefaults = true }

internal fun MediaProgressEntity.toLocal() =
  Local(Key(PROGRESS, mediaId), strict.encodeToJsonElement(ProgressData(positionMs, isFinished)).jsonObject, lastPlayedAtEpochMs)

internal fun BookmarkEntity.toLocal() = Local(
  Key(BOOKMARK, "$mediaId|$createdAtEpochMs|$positionMs"),
  strict.encodeToJsonElement(BookmarkData(bookId, mediaId, positionMs, note.take(MAX_NOTE), createdAtEpochMs)).jsonObject,
  createdAtEpochMs,
)

internal fun BookSettingsEntity.toLocal() =
  Local(Key(SETTINGS, bookId), strict.encodeToJsonElement(SettingsData(speed, skipSilence)).jsonObject, null)

internal inline fun <reified T> JsonObject.read(): T = strict.decodeFromJsonElement<T>(this)

/** The item's content in the form [Local.state] has, null when this version of the app cannot make sense of it. */
internal fun Item.state(): String? = try {
  when {
    deleted -> PlaceSyncEntity.GONE
    data == null -> null
    else -> when (kind) {
      PROGRESS -> strict.encodeToJsonElement(data.read<ProgressData>().also { require(it.positionMs >= 0) })
      BOOKMARK -> strict.encodeToJsonElement(data.read<BookmarkData>())
      SETTINGS -> strict.encodeToJsonElement(data.read<SettingsData>().also { require(it.speed.isFinite()) })
      else -> null
    }?.toString()
  }
} catch (_: SerializationException) {
  null
} catch (_: IllegalArgumentException) {
  null
}

/** Whether the entry was changed here since both sides agreed. */
internal fun changedHere(local: Local?, agreed: PlaceSyncEntity?): Boolean = when {
  agreed == null -> local != null
  agreed.rev == 0L -> true
  (local?.state ?: PlaceSyncEntity.GONE) != agreed.state -> true
  // Heard again and stopped at the same second: that decides which file of a book is the current one.
  else -> local?.key?.kind == PROGRESS && local.at!! > agreed.atEpochMs
}

/** Since when the entry is as it is here. [now]: when it was cleared, if it was and that is known. */
internal fun changedAt(local: Local?, agreed: PlaceSyncEntity?, now: Long): Long = when {
  local?.key?.kind == PROGRESS -> local.at!!
  agreed != null && agreed.state == (local?.state ?: PlaceSyncEntity.GONE) -> agreed.atEpochMs
  // Never agreed on. Settings do not say how old they are, so those of a device that is known already win.
  agreed == null -> local?.at ?: UNKNOWN_AGE
  local?.key?.kind == BOOKMARK && agreed.state != PlaceSyncEntity.GONE -> local.at!!
  else -> now
}

internal enum class Verdict { TAKE, KEEP, SAME }

/**
 * What to do with [item] from the companion. [heardBefore]: the entry was only touched by pressing play, so its time
 * is not a reason to keep it, and this is when its book was really heard last.
 */
internal fun judge(item: Item, state: String, local: Local?, agreed: PlaceSyncEntity?, now: Long, heardBefore: Long?): Verdict {
  if (state == (local?.state ?: PlaceSyncEntity.GONE)) return Verdict.SAME
  if (!changedHere(local, agreed)) return Verdict.TAKE
  // An echo of something this phone said, and it has moved on meanwhile.
  if (item.mine && local != null && agreed?.rev != 0L) return Verdict.KEEP
  val here = when {
    heardBefore != null -> maxOf(agreed?.atEpochMs ?: 0L, heardBefore)
    // Two phones that do not know how old their settings are: those of the phone that came first count.
    agreed == null && item.kind == SETTINGS -> 0L
    else -> changedAt(local, agreed, now)
  }
  return if (item.at > here) Verdict.TAKE else Verdict.KEEP
}

internal const val MAX_NOTE = 1_000
private const val UNKNOWN_AGE = 1L
