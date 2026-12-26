package dev.arrhub.api

import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.LocalDate

/** One movie (Radarr) or series (Sonarr), in the shape the screens need. */
data class MediaItem(
    val id: Int?,              // null for search results that aren't in the library yet
    val title: String,
    val year: Int?,
    val overview: String?,
    val posterUrl: String?,
    val status: String,        // e.g. "Downloaded", "Missing", "12/24 episodes"
    val monitored: Boolean,
    val inLibrary: Boolean,
    val missing: Boolean,      // in the library but files are missing
    val raw: JsonObject,       // the server's own object, sent back when adding
)

data class CalendarEntry(
    val date: LocalDate,
    val time: Instant?,
    val title: String,
    val detail: String,
    val hasFile: Boolean,
    val service: dev.arrhub.auth.ArrService,
    /** The movie or show it belongs to, in the library. */
    val titleId: Int?,
    val picture: String? = null,
    /** An episode in words ("Episode 8", "Season finale", "Season 3 begins"); the phone's calendar shows this instead of [detail]. */
    val words: String? = null,
)

data class QualityProfile(val id: Int, val name: String)
data class RootFolder(val id: Int, val path: String, val freeSpace: Long?)

data class AddOptions(
    val qualityProfileId: Int,
    val rootFolderPath: String,
    val monitored: Boolean = true,
    val searchNow: Boolean = true,
    /** Shows: which episodes to get, in Sonarr's own words ("all", "future", "firstSeason"...). */
    val episodes: String = "all",
)
