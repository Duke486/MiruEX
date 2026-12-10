package com.spatialmedia.ui.state

import com.spatialmedia.data.scraper.MetadataSource
import com.spatialmedia.data.scraper.ScrapeActivityEntry
import com.spatialmedia.data.scraper.ScrapeItemResult
import com.spatialmedia.domain.MediaItem
import com.spatialmedia.domain.MediaLibrary
import com.spatialmedia.domain.MediaSortBy
import com.spatialmedia.domain.Season
import com.spatialmedia.domain.SortDirection
import java.util.Locale

internal fun buildScrapeActivityEntry(
    itemResult: ScrapeItemResult,
    timestampMs: Long = System.currentTimeMillis()
): ScrapeActivityEntry {
    val meta = itemResult.metadata
    val displayTitle = meta.title.takeIf { it.isNotBlank() }
        ?: itemResult.parsed.cleanTitle.takeIf { it.isNotBlank() }
        ?: itemResult.relativePath.substringAfterLast('/').ifBlank { "未命名影片" }
    val matched = meta.source != MetadataSource.FILENAME || meta.tmdbId != null
    val detail = itemResult.aiDetail.ifBlank {
        val yearSuffix = meta.year?.let { "（$it）" }.orEmpty()
        when (meta.source) {
            MetadataSource.LOCAL_NFO -> "本地 NFO 命中$yearSuffix"
            MetadataSource.TMDB -> "TMDB 精准命中$yearSuffix"
            MetadataSource.AI_TMDB -> if (meta.tmdbId != null) {
                "AI 解析 → TMDB 命中$yearSuffix"
            } else {
                "AI 辅助补全元数据$yearSuffix"
            }
            MetadataSource.FILENAME -> "未命中 TMDB（保留文件名）"
        }
    }
    return ScrapeActivityEntry(
        itemId = itemResult.itemId,
        displayTitle = displayTitle,
        source = meta.source,
        matched = matched,
        aiInvolved = itemResult.aiInvolved || meta.source == MetadataSource.AI_TMDB,
        detail = detail,
        timestampMs = timestampMs
    )
}

internal fun prependScrapeActivity(
    existing: List<ScrapeActivityEntry>,
    entry: ScrapeActivityEntry,
    maxSize: Int = CinemaUiState.MAX_SCRAPE_ACTIVITY_LOG_SIZE
): List<ScrapeActivityEntry> {
    if (maxSize <= 0) return emptyList()
    val updated = ArrayList<ScrapeActivityEntry>(minOf(existing.size + 1, maxSize))
    updated.add(entry)
    for (old in existing) {
        if (updated.size >= maxSize) break
        if (old.itemId != entry.itemId) {
            updated.add(old)
        }
    }
    return updated
}

internal fun filterAndSortMediaItems(
    items: List<MediaItem>,
    searchQuery: String,
    sortBy: MediaSortBy,
    sortDirection: SortDirection = SortDirection.defaultFor(sortBy)
): List<MediaItem> {
    val trimmed = searchQuery.trim()
    val filtered = if (trimmed.isEmpty()) {
        items
    } else {
        items.filter { item ->
            item.title.contains(trimmed, ignoreCase = true) ||
                (item.originalTitle?.contains(trimmed, ignoreCase = true) == true) ||
                item.overview.contains(trimmed, ignoreCase = true) ||
                item.genres.any { it.contains(trimmed, ignoreCase = true) } ||
                (item.filePath?.contains(trimmed, ignoreCase = true) == true)
        }
    }
    val asc = sortDirection == SortDirection.ASCENDING
    return when (sortBy) {
        MediaSortBy.DATE_CREATED -> if (asc) filtered.reversed() else filtered
        MediaSortBy.NAME -> filtered
            .map { it to it.title.lowercase(Locale.ROOT) }
            .sortedWith(
                if (asc) compareBy { it.second }
                else compareByDescending { it.second }
            )
            .map { it.first }
        MediaSortBy.RATING -> filtered
            .map { it to it.title.lowercase(Locale.ROOT) }
            .sortedWith(
                if (asc) {
                    compareBy<Pair<MediaItem, String>> { it.first.rating == null }
                        .thenBy { it.first.rating ?: Float.POSITIVE_INFINITY }
                        .thenBy { it.second }
                } else {
                    compareBy<Pair<MediaItem, String>> { it.first.rating == null }
                        .thenByDescending { it.first.rating ?: Float.NEGATIVE_INFINITY }
                        .thenBy { it.second }
                }
            )
            .map { it.first }
        MediaSortBy.YEAR -> filtered
            .map { it to it.title.lowercase(Locale.ROOT) }
            .sortedWith(
                if (asc) {
                    compareBy<Pair<MediaItem, String>> { it.first.year == null }
                        .thenBy { it.first.year ?: Int.MAX_VALUE }
                        .thenBy { it.second }
                } else {
                    compareBy<Pair<MediaItem, String>> { it.first.year == null }
                        .thenByDescending { it.first.year ?: Int.MIN_VALUE }
                        .thenBy { it.second }
                }
            )
            .map { it.first }
        MediaSortBy.DURATION -> filtered
            .map { it to it.title.lowercase(Locale.ROOT) }
            .sortedWith(
                if (asc) {
                    compareBy<Pair<MediaItem, String>> { it.first.runtimeTicks <= 0L }
                        .thenBy { it.first.runtimeTicks }
                        .thenBy { it.second }
                } else {
                    compareBy<Pair<MediaItem, String>> { it.first.runtimeTicks <= 0L }
                        .thenByDescending { it.first.runtimeTicks }
                        .thenBy { it.second }
                }
            )
            .map { it.first }
        MediaSortBy.RANDOM -> filtered.shuffled()
    }
}

internal fun sanitizeEmbyLibrariesForDiskCache(libraries: List<MediaLibrary>): List<MediaLibrary> =
    libraries.map { lib -> if (lib.imageUrl != null) lib.copy(imageUrl = null) else lib }

internal fun shouldClearDetailOverlayState(state: CinemaUiState): Boolean =
    state.activeCollection != null ||
        state.detailParts.isNotEmpty() ||
        state.detailCollections.isNotEmpty() ||
        state.detailSimilarItems.isNotEmpty() ||
        state.focusedEpisodeId != null ||
        state.detailBackDepth > 0

internal fun clearDetailOverlayFields(state: CinemaUiState): CinemaUiState =
    state.copy(
        detailParts = emptyList(),
        detailCollections = emptyList(),
        detailSimilarItems = emptyList(),
        activeCollection = null,
        collectionItems = emptyList(),
        isCollectionLoading = false,
        focusedEpisodeId = null,
        detailBackDepth = 0
    )

internal fun resolveTargetSeasonId(
    seasons: List<Season>,
    currentSelectedSeasonId: String?,
    targetSeasonNumber: Int?,
    userExplicitlySelectedSeason: Boolean
): String? {
    val currentValidSeasonId = currentSelectedSeasonId?.takeIf { id -> seasons.any { it.id == id } }
    if (userExplicitlySelectedSeason && currentValidSeasonId != null) {
        return currentValidSeasonId
    }
    val matchedFocusSeasonId = targetSeasonNumber?.let { sn ->
        seasons.firstOrNull { it.seasonNumber == sn }?.id
    }
    return matchedFocusSeasonId
        ?: currentValidSeasonId
        ?: seasons.firstOrNull()?.id
}

internal fun applyLocalPlaybackProgress(
    state: CinemaUiState,
    itemId: String,
    positionMs: Long,
    durationMs: Long,
    played: Boolean
): CinemaUiState {
    val posTicks = if (played) 0L else positionMs.coerceAtLeast(0L) * 10_000L
    val runtimeTicksHint = durationMs.coerceAtLeast(0L) * 10_000L

    fun MediaItem.patched(): MediaItem {
        if (id != itemId) return this
        val resolvedRuntime = if (runtimeTicks > 0L) runtimeTicks else runtimeTicksHint
        return copy(
            runtimeTicks = resolvedRuntime,
            playbackPositionTicks = posTicks,
            played = played
        )
    }

    return state.copy(
        items = if (state.items.any { it.id == itemId }) {
            state.items.map { it.patched() }
        } else {
            state.items
        },
        homeRandomPicks = if (state.homeRandomPicks.any { it.id == itemId }) {
            state.homeRandomPicks.map { it.patched() }
        } else {
            state.homeRandomPicks
        },
        homeLatestMovies = if (state.homeLatestMovies.any { it.id == itemId }) {
            state.homeLatestMovies.map { it.patched() }
        } else {
            state.homeLatestMovies
        },
        homeLatestShows = if (state.homeLatestShows.any { it.id == itemId }) {
            state.homeLatestShows.map { it.patched() }
        } else {
            state.homeLatestShows
        },
        latestShelves = if (state.latestShelves.any { shelf -> shelf.items.any { it.id == itemId } }) {
            state.latestShelves.map { shelf ->
                if (shelf.items.any { it.id == itemId }) {
                    shelf.copy(items = shelf.items.map { it.patched() })
                } else {
                    shelf
                }
            }
        } else {
            state.latestShelves
        },
        playbackQueue = if (state.playbackQueue.any { it.item.id == itemId }) {
            state.playbackQueue.map { entry ->
                if (entry.item.id == itemId) entry.copy(item = entry.item.patched()) else entry
            }
        } else {
            state.playbackQueue
        },
        selectedItem = state.selectedItem?.patched(),
        detailParts = if (state.detailParts.any { it.item.id == itemId }) {
            state.detailParts.map { part ->
                if (part.item.id == itemId) part.copy(item = part.item.patched()) else part
            }
        } else {
            state.detailParts
        },
        collectionItems = if (state.collectionItems.any { it.id == itemId }) {
            state.collectionItems.map { it.patched() }
        } else {
            state.collectionItems
        },
        detailSimilarItems = if (state.detailSimilarItems.any { it.id == itemId }) {
            state.detailSimilarItems.map { it.patched() }
        } else {
            state.detailSimilarItems
        },
        episodes = if (state.episodes.any { it.id == itemId }) {
            state.episodes.map { ep ->
                if (ep.id != itemId) ep
                else {
                    val resolvedRuntime = if (ep.runtimeTicks > 0L) ep.runtimeTicks else runtimeTicksHint
                    ep.copy(
                        runtimeTicks = resolvedRuntime,
                        playbackPositionTicks = posTicks,
                        played = played
                    )
                }
            }
        } else {
            state.episodes
        }
    )
}
