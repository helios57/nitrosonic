package io.github.helios57.nitrosonic.ui.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/** The books of one series. [key] is `BookSeries.key`, which the same names give again after a restart. */
@Serializable
data class BookSeriesRoute(val key: String) : NavKey
