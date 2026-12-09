package com.spatialmedia.domain

interface MediaRepository {
    suspend fun authenticate(server: ServerConfig): Result<ServerConfig>
    suspend fun getLibraries(): Result<List<MediaLibrary>>
    suspend fun getContinueWatching(limit: Int = 12): Result<List<MediaItem>>
    suspend fun getItems(
        libraryId: String,
        startIndex: Int = 0,
        limit: Int = 60,
        searchQuery: String? = null,
        sortBy: MediaSortBy = MediaSortBy.DATE_CREATED,
        sortDirection: SortDirection = SortDirection.defaultFor(sortBy)
    ): Result<PaginatedItems>
    suspend fun getLatestItems(libraryId: String, limit: Int = 12): Result<List<MediaItem>> =
        getItems(
            libraryId = libraryId,
            startIndex = 0,
            limit = limit,
            sortBy = MediaSortBy.DATE_CREATED,
            sortDirection = SortDirection.DESCENDING
        ).map { it.items }
    suspend fun getItemsByView(
        libraryId: String,
        viewMode: LibraryViewMode = LibraryViewMode.ALL,
        folderId: String? = null,
        startIndex: Int = 0,
        limit: Int = 60,
        searchQuery: String? = null,
        sortBy: MediaSortBy = MediaSortBy.DATE_CREATED,
        sortDirection: SortDirection = SortDirection.defaultFor(sortBy)
    ): Result<PaginatedItems> =
        getItems(
            libraryId = libraryId,
            startIndex = startIndex,
            limit = limit,
            searchQuery = searchQuery,
            sortBy = sortBy,
            sortDirection = sortDirection
        )
    suspend fun getItemsByMediaTypes(
        mediaTypes: Set<MediaType>,
        startIndex: Int = 0,
        limit: Int = 60,
        searchQuery: String? = null,
        sortBy: MediaSortBy = MediaSortBy.DATE_CREATED,
        sortDirection: SortDirection = SortDirection.defaultFor(sortBy),
        genre: String? = null
    ): Result<PaginatedItems> = Result.success(PaginatedItems(emptyList(), 0))
    suspend fun getGlobalShuffleItems(limit: Int = 16): Result<List<MediaItem>> =
        Result.success(emptyList())
    suspend fun getGlobalPlayableShuffleItems(
        mediaTypes: Set<MediaType>,
        limit: Int = 50
    ): Result<List<MediaItem>> = getGlobalShuffleItems(limit = limit)
    suspend fun getShuffleItems(
        libraryId: String,
        limit: Int = 50,
        folderId: String? = null
    ): Result<List<MediaItem>> =
        getItems(libraryId = libraryId, startIndex = 0, limit = limit, sortBy = MediaSortBy.DATE_CREATED)
            .map { page -> page.items.filter { !it.isFolder && it.type != MediaType.FOLDER }.shuffled() }
    suspend fun getItemDetail(itemId: String): Result<MediaItem>
    suspend fun getAdditionalParts(itemId: String): Result<List<MediaItem>> =
        Result.success(emptyList())
    suspend fun getItemCollections(itemId: String): Result<List<MediaItem>> =
        Result.success(emptyList())
    suspend fun getSimilarItems(itemId: String, limit: Int = 16): Result<List<MediaItem>> =
        Result.success(emptyList())
    suspend fun getCollectionItems(collectionId: String, limit: Int = 120): Result<List<MediaItem>> =
        Result.success(emptyList())
    suspend fun getSeasons(seriesId: String): Result<List<Season>>
    suspend fun getEpisodes(seriesId: String, seasonId: String): Result<List<Episode>>
    suspend fun resolvePlayback(item: MediaItem, mediaSourceId: String? = null): Result<PlaybackSpec>
    suspend fun reportPlaybackStart(spec: PlaybackSpec, positionMs: Long): Result<Unit>
    suspend fun reportPlaybackProgress(spec: PlaybackSpec, positionMs: Long, isPaused: Boolean): Result<Unit>
    suspend fun reportPlaybackStopped(spec: PlaybackSpec, positionMs: Long): Result<Unit>
}

interface AppConfigStore {
    fun loadConfig(): AppSecretsConfig
    fun saveConfig(config: AppSecretsConfig)
    fun updateConfig(transform: (AppSecretsConfig) -> AppSecretsConfig): AppSecretsConfig {
        val updated = transform(loadConfig())
        saveConfig(updated)
        return updated
    }
    fun upsertServer(server: ServerConfig): AppSecretsConfig
    fun setActiveServer(serverId: String): AppSecretsConfig
    fun removeServer(serverId: String): AppSecretsConfig
}

interface DiagnosticLogger {
    fun log(tag: String, message: String, throwable: Throwable? = null)
    fun exportRedactedReport(): String
    fun clear()
}
