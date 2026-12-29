package io.github.helios57.nitrosonic.ui.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/** The songs that go with one song. [title] is that song's, which the page is headed with before it knows anything. */
@Serializable
data class SimilarSongsRoute(val songId: String, val title: String) : NavKey
