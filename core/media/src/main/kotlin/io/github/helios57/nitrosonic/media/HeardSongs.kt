package io.github.helios57.nitrosonic.media

/** Is told which music was played and which was skipped. Bound by `:app`, which knows whether anybody may know. */
interface HeardSongs {

  /** @param sinceMs how long ago the song began. */
  fun heard(songId: String, sinceMs: Long, skipped: Boolean)
}
