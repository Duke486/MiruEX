package com.spatialmedia.data.scraper

import com.spatialmedia.domain.DiagnosticLogger
import com.spatialmedia.domain.MediaType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 标准媒体库三层混合智能刮削引擎：
 * - L1：本地 NFO / 同目录元数据直通（零网络开销）
 * - L2：确定性 `MediaFilenameParser` + `TmdbApiClient`（名称相似度 + 年份加权打分）
 * - L3：仅针对 L2 未命中/低置信度歧义项批量调用 `AiMetadataFallbackClient`，再二次精准查 TMDB
 * - 支持用户通过 `manualMatchByTmdbId` 手动指定 TMDB ID 纠偏
 */
class HybridScraperEngine(
    private val tmdbClient: TmdbApiClient? = null,
    private val aiClient: AiMetadataFallbackClient? = null,
    private val parser: MediaFilenameParser = MediaFilenameParser,
    private val minMatchConfidence: Float = DEFAULT_MIN_MATCH_CONFIDENCE,
    private val logger: DiagnosticLogger? = null,
    private val maxTmdbConcurrency: Int = DEFAULT_MAX_TMDB_CONCURRENCY
) {

    fun isTmdbConfigured(): Boolean = tmdbClient != null && tmdbClient.isConfigured()

    fun isAiConfigured(): Boolean = aiClient != null && aiClient.isConfigured()

    private data class TmdbMatchOutcome(
        val metadata: ScrapedMetadata?,
        val evaluated: Boolean
    )

    /**
     * 刮削单条媒体项。
     */
    suspend fun scrapeSingle(target: ScrapeTarget): ScrapeItemResult {
        val batch = scrapeBatch(listOf(target))
        return batch.results.getValue(target.itemId)
    }

    /**
     * 批量执行 L1 -> L2（有界并发）-> L3 三层混合刮削流水线：
     * - 通过 `onItemResult` 逐条流式回报已完成的刮削结果，支持 UI 实时刷新海报墙；
     * - 通过 `onProgress` 回调以单调递增、线程安全方式实时上报简体中文进度。
     */
    suspend fun scrapeBatch(
        targets: List<ScrapeTarget>,
        onProgress: (ScrapeProgress) -> Unit = {},
        onItemResult: (ScrapeItemResult) -> Unit = {}
    ): BatchScrapeResult {
        val total = targets.size
        if (total == 0) {
            val done = ScrapeProgress(
                totalCount = 0,
                processedCount = 0,
                matchedCount = 0,
                phase = ScrapePhase.COMPLETED,
                statusMessage = "当前没有需要刮削的媒体文件"
            )
            onProgress(done)
            return BatchScrapeResult(
                results = emptyMap(),
                progress = done,
                aiTokenBudget = currentAiBudget()
            )
        }

        val resultsMap = linkedMapOf<String, ScrapeItemResult>()
        val unresolvedForAi = mutableListOf<Pair<ScrapeTarget, ParsedMediaFilename>>()
        val tmdbEvaluatedIds = hashSetOf<String>()
        val stateMutex = Mutex()
        val processedCounter = AtomicInteger(0)
        val matchedCounter = AtomicInteger(0)
        val localNfoCounter = AtomicInteger(0)
        val tmdbMatchedCounter = AtomicInteger(0)
        val aiMatchedCounter = AtomicInteger(0)
        val failedCounter = AtomicInteger(0)

        var aiActiveCount = 0
        var aiLastDetail = ""

        fun buildProgressLocked(
            phase: ScrapePhase,
            currentItemTitle: String = "",
            statusMessage: String
        ): ScrapeProgress {
            val aiMatched = aiMatchedCounter.get()
            return ScrapeProgress(
                totalCount = total,
                processedCount = processedCounter.get(),
                matchedCount = matchedCounter.get(),
                aiFallbackCount = aiMatched,
                phase = phase,
                currentItemTitle = currentItemTitle,
                statusMessage = statusMessage,
                localNfoCount = localNfoCounter.get(),
                tmdbMatchedCount = tmdbMatchedCounter.get(),
                aiMatchedCount = aiMatched,
                failedCount = failedCounter.get(),
                aiActiveCount = aiActiveCount,
                aiLastDetail = aiLastDetail
            )
        }

        val canUseTmdb = tmdbClient != null && tmdbClient.isConfigured()
        val parsedTargets = targets.map { it to parser.parse(it.relativePath) }
        val l2Candidates = mutableListOf<Pair<ScrapeTarget, ParsedMediaFilename>>()

        // L1：现有本地 NFO 与封面齐全时直接零网络直通（不调 TMDB，不调 AI）
        for ((target, parsed) in parsedTargets) {
            val local = target.localMetadata
            if (local != null && !local.needsTmdbSupplement && !local.title.isNullOrBlank()) {
                val localMetadata = buildLocalMetadata(local, parsed).copy(
                    scrapeSignature = target.scrapeSignature
                )
                val itemResult = ScrapeItemResult(
                    itemId = target.itemId,
                    relativePath = target.relativePath,
                    parsed = parsed,
                    metadata = localMetadata,
                    aiInvolved = false,
                    aiDetail = DETAIL_LOCAL_NFO
                )
                resultsMap[target.itemId] = itemResult
                val processed = processedCounter.incrementAndGet()
                matchedCounter.incrementAndGet()
                localNfoCounter.incrementAndGet()
                onItemResult(itemResult)
                onProgress(
                    buildProgressLocked(
                        phase = ScrapePhase.LOCAL_METADATA,
                        currentItemTitle = localMetadata.title,
                        statusMessage = "已采用现有本地 NFO 与封面：${localMetadata.title}（$processed/$total）"
                    )
                )
            } else {
                l2Candidates += target to parsed
            }
        }

        // L2 & L3：仅对缺少 NFO 或缺少封面的条目有界并发（Semaphore(4)）按需补全，默认绝不覆盖已有 NFO 与本地封面
        if (l2Candidates.isNotEmpty()) {
            val tmdbSemaphore = Semaphore(maxTmdbConcurrency.coerceAtLeast(1))
            coroutineScope {
                val detailCache = TmdbDetailFlightCache(this)

                // L2：并发执行确定性解析（或直接按 NFO 内 tmdbId 查询）+ TMDB 补全
                val l2Jobs = l2Candidates.map { (target, parsed) ->
                    async {
                        val local = target.localMetadata
                        val effectiveParsed = refineParsedWithLocalNfo(parsed, local)
                        val l2Outcome: TmdbMatchOutcome = if (target.skipTmdbL2 && local?.hasLocalNfo != true) {
                            // 此前已确认 L2 TMDB 未命中，本次仅为新配置的 AI 补判，跳过冗余 TMDB 搜索
                            TmdbMatchOutcome(metadata = null, evaluated = true)
                        } else if (canUseTmdb) {
                            tmdbSemaphore.withPermit {
                                val byId = local?.tmdbId
                                    ?.takeIf { it > 0 }
                                    ?.let { id ->
                                        fetchDirectByTmdbId(
                                            client = tmdbClient!!,
                                            tmdbId = id,
                                            local = local,
                                            parsed = effectiveParsed,
                                            detailCache = detailCache
                                        )
                                    }
                                if (byId != null) {
                                    TmdbMatchOutcome(metadata = byId, evaluated = true)
                                } else if (effectiveParsed.cleanTitle.isNotBlank()) {
                                    matchViaTmdbWithOutcome(
                                        parsed = effectiveParsed,
                                        source = MetadataSource.TMDB,
                                        detailCache = detailCache
                                    )
                                } else {
                                    TmdbMatchOutcome(metadata = null, evaluated = true)
                                }
                            }
                        } else {
                            TmdbMatchOutcome(metadata = null, evaluated = false)
                        }

                        val l2Metadata = l2Outcome.metadata?.let {
                            mergeLocalPriority(local, it).copy(
                                scrapeSignature = target.scrapeSignature,
                                tmdbAttempted = true,
                                aiAttempted = false
                            )
                        }

                        stateMutex.withLock {
                            if (l2Outcome.evaluated) {
                                tmdbEvaluatedIds.add(target.itemId)
                            }
                            if (l2Metadata != null) {
                                val detailText = when {
                                    local != null && local.hasLocalNfo -> DETAIL_TMDB_SUPPLEMENT_ARTWORK
                                    local != null && local.hasLocalArtwork -> DETAIL_TMDB_SUPPLEMENT_NFO
                                    else -> DETAIL_TMDB_MATCHED
                                }
                                val itemResult = ScrapeItemResult(
                                    itemId = target.itemId,
                                    relativePath = target.relativePath,
                                    parsed = parsed,
                                    metadata = l2Metadata,
                                    aiInvolved = false,
                                    aiDetail = detailText
                                )
                                resultsMap[target.itemId] = itemResult
                                val processed = processedCounter.incrementAndGet()
                                matchedCounter.incrementAndGet()
                                tmdbMatchedCounter.incrementAndGet()
                                onItemResult(itemResult)
                                onProgress(
                                    buildProgressLocked(
                                        phase = ScrapePhase.TMDB_MATCHING,
                                        currentItemTitle = l2Metadata.title,
                                        statusMessage = "已按需补全 TMDB 元数据：${l2Metadata.title}（$processed/$total）"
                                    )
                                )
                            } else if (local != null && local.hasLocalNfo && !local.title.isNullOrBlank()) {
                                // 已有本地 NFO 但未从 TMDB 补到封面（如未配置 TMDB Key 或冷门片）：保留 NFO 不浪费 AI
                                val preservedLocal = buildLocalMetadata(local, parsed).copy(
                                    scrapeSignature = target.scrapeSignature,
                                    tmdbAttempted = l2Outcome.evaluated,
                                    aiAttempted = false
                                )
                                val itemResult = ScrapeItemResult(
                                    itemId = target.itemId,
                                    relativePath = target.relativePath,
                                    parsed = parsed,
                                    metadata = preservedLocal,
                                    aiInvolved = false,
                                    aiDetail = DETAIL_LOCAL_NFO_PRESERVED
                                )
                                resultsMap[target.itemId] = itemResult
                                val processed = processedCounter.incrementAndGet()
                                matchedCounter.incrementAndGet()
                                localNfoCounter.incrementAndGet()
                                onItemResult(itemResult)
                                onProgress(
                                    buildProgressLocked(
                                        phase = ScrapePhase.LOCAL_METADATA,
                                        currentItemTitle = preservedLocal.title,
                                        statusMessage = "已保留本地 NFO：${preservedLocal.title}（$processed/$total）"
                                    )
                                )
                            } else {
                                unresolvedForAi.add(target to parsed)
                                val processed = processedCounter.get()
                                val label = parsed.cleanTitle.ifBlank { parsed.rawFilename }
                                onProgress(
                                    buildProgressLocked(
                                        phase = ScrapePhase.TMDB_MATCHING,
                                        currentItemTitle = label,
                                        statusMessage = "待 AI 兜底识别：$label（$processed/$total）"
                                    )
                                )
                            }
                        }
                    }
                }
                l2Jobs.awaitAll()

                // L3：仅对未命中/歧义项批量调用 AI 兜底，再用推理结果有界并发二次精准查 TMDB
                if (unresolvedForAi.isNotEmpty()) {
                    val targetOrder = targets.withIndex().associate { it.value.itemId to it.index }
                    val orderedUnresolved = unresolvedForAi.sortedBy {
                        targetOrder[it.first.itemId] ?: Int.MAX_VALUE
                    }
                    val unresolvedCount = orderedUnresolved.size
                    val activeAiClient = aiClient?.takeIf { it.isConfigured() }
                    val canUseAi = activeAiClient != null
                    val activeModelLabel = activeAiClient?.getActiveModelLabel()
                        ?: AiMetadataFallbackClient.UNCONFIGURED_MODEL_LABEL
                    var aiAttempted = false
                    var aiQuotaExhausted = false

                    val aiBatchResult: AiBatchInferenceResult = if (activeAiClient == null) {
                        val unconfiguredDetail =
                            "存在 ${unresolvedCount} 部疑难片名未命中 TMDB（未配置 AI 兜底，可在设置中配置后开启智能辅助）"
                        val noticeProgress = stateMutex.withLock {
                            aiActiveCount = 0
                            aiLastDetail = unconfiguredDetail
                            buildProgressLocked(
                                phase = ScrapePhase.AI_FALLBACK,
                                statusMessage = unconfiguredDetail
                            )
                        }
                        onProgress(noticeProgress)
                        logger?.log(TAG, "L3 跳过 AI 兜底：未配置 AI 服务 pendingCount=$unresolvedCount")
                        AiBatchInferenceResult(suggestions = emptyMap(), evaluatedIds = emptySet(), skippedByQuota = false)
                    } else {
                        val inputs = orderedUnresolved.map { (target, parsed) ->
                            AiFallbackInput(
                                id = target.itemId,
                                relativePath = target.relativePath,
                                parsedTitleHint = parsed.cleanTitle,
                                parsedYearHint = parsed.year,
                                isTvHint = parsed.isTvShowHint
                            )
                        }
                        val budgetBefore = activeAiClient.getTokenBudgetState()
                        if (budgetBefore.isExhausted) {
                            aiQuotaExhausted = true
                            val quotaProgress = stateMutex.withLock {
                                aiActiveCount = 0
                                aiLastDetail = DETAIL_AI_QUOTA_EXHAUSTED
                                buildProgressLocked(
                                    phase = ScrapePhase.AI_FALLBACK,
                                    statusMessage = DETAIL_AI_QUOTA_EXHAUSTED
                                )
                            }
                            onProgress(quotaProgress)
                            logger?.log(TAG, "L3 跳过 AI 解析：今日 Token 配额已用尽 pendingCount=$unresolvedCount")
                            activeAiClient.inferMetadataBatchDetailed(inputs)
                        } else {
                            val startAiDetail =
                                "AI ($activeModelLabel) 正在批量解析 ${unresolvedCount} 部疑难文件名..."
                            val startProgress = stateMutex.withLock {
                                aiActiveCount = unresolvedCount
                                aiLastDetail = startAiDetail
                                buildProgressLocked(
                                    phase = ScrapePhase.AI_FALLBACK,
                                    statusMessage = startAiDetail
                                )
                            }
                            onProgress(startProgress)
                            logger?.log(
                                TAG,
                                "进入 L3 AI 批量辅助解析 phase=AI_FALLBACK pendingCount=$unresolvedCount model=$activeModelLabel"
                            )

                            val detailedOutcome = activeAiClient.inferMetadataBatchDetailed(inputs)
                            val rawSuggestions = detailedOutcome.suggestions
                            val budgetAfter = activeAiClient.getTokenBudgetState()
                            val hitQuotaDuringBatch = detailedOutcome.skippedByQuota ||
                                budgetAfter.skippedBatchCount > budgetBefore.skippedBatchCount ||
                                (budgetAfter.isExhausted && rawSuggestions.isEmpty())

                            if (hitQuotaDuringBatch) {
                                aiQuotaExhausted = true
                                aiAttempted = detailedOutcome.evaluatedIds.isNotEmpty()
                                val quotaProgress = stateMutex.withLock {
                                    aiActiveCount = if (rawSuggestions.isNotEmpty()) rawSuggestions.size else 0
                                    aiLastDetail = DETAIL_AI_QUOTA_EXHAUSTED
                                    buildProgressLocked(
                                        phase = ScrapePhase.AI_FALLBACK,
                                        statusMessage = DETAIL_AI_QUOTA_EXHAUSTED
                                    )
                                }
                                onProgress(quotaProgress)
                                logger?.log(
                                    TAG,
                                    "L3 AI 配额触发上限 resolvedCount=${rawSuggestions.size} pendingCount=$unresolvedCount"
                                )
                            } else {
                                aiAttempted = detailedOutcome.evaluatedIds.isNotEmpty()
                                val parsedDetail =
                                    "AI ($activeModelLabel) 已解析 ${rawSuggestions.size}/${unresolvedCount} 部候选片名，正在二次核验 TMDB..."
                                val afterAiProgress = stateMutex.withLock {
                                    aiLastDetail = parsedDetail
                                    buildProgressLocked(
                                        phase = ScrapePhase.AI_FALLBACK,
                                        statusMessage = parsedDetail
                                    )
                                }
                                onProgress(afterAiProgress)
                            }
                            detailedOutcome
                        }
                    }
                    val aiSuggestions = aiBatchResult.suggestions
                    val aiEvaluatedIds = aiBatchResult.evaluatedIds

                    val l3Jobs = orderedUnresolved.map { (target, parsed) ->
                        async {
                            val local = target.localMetadata
                            val suggestion = aiSuggestions[target.itemId]
                            val itemAiEvaluated = target.itemId in aiEvaluatedIds
                            val aiTmdbOutcome = if (suggestion != null && canUseTmdb) {
                                val refined = mergeAiSuggestion(parsed, suggestion)
                                tmdbSemaphore.withPermit {
                                    matchViaTmdbWithOutcome(
                                        parsed = refined,
                                        source = MetadataSource.AI_TMDB,
                                        detailCache = detailCache
                                    )
                                }
                            } else {
                                TmdbMatchOutcome(metadata = null, evaluated = false)
                            }
                            val aiTmdbMetadata = aiTmdbOutcome.metadata?.let { mergeLocalPriority(local, it) }
                            val tmdbWasEvaluated = target.skipTmdbL2 ||
                                (target.itemId in tmdbEvaluatedIds) ||
                                aiTmdbOutcome.evaluated

                            val finalMetadata = (aiTmdbMetadata
                                ?: mergeLocalPriority(local, buildFilenameFallbackMetadata(parsed, suggestion)))
                                .copy(
                                    scrapeSignature = target.scrapeSignature,
                                    tmdbAttempted = tmdbWasEvaluated,
                                    aiAttempted = itemAiEvaluated
                                )
                            val (itemAiInvolved, itemAiDetail) = when {
                                aiTmdbMetadata != null -> {
                                    val cleanTitle = suggestion?.title?.trim()?.takeIf { it.isNotBlank() }
                                        ?: finalMetadata.title
                                    val yearPart = (suggestion?.year ?: finalMetadata.year)
                                        ?.let { " ($it)" }
                                        .orEmpty()
                                    true to "AI 解析「$cleanTitle$yearPart」→ TMDB 命中"
                                }
                                suggestion != null -> {
                                    true to DETAIL_AI_DIRECT_FALLBACK
                                }
                                itemAiEvaluated -> {
                                    true to DETAIL_AI_UNMATCHED
                                }
                                else -> {
                                    false to DETAIL_UNMATCHED
                                }
                            }

                            val itemResult = ScrapeItemResult(
                                itemId = target.itemId,
                                relativePath = target.relativePath,
                                parsed = parsed,
                                metadata = finalMetadata,
                                aiInvolved = itemAiInvolved,
                                aiDetail = itemAiDetail
                            )

                            stateMutex.withLock {
                                resultsMap[target.itemId] = itemResult
                                val processed = processedCounter.incrementAndGet()
                                if (aiTmdbMetadata != null) {
                                    matchedCounter.incrementAndGet()
                                    aiMatchedCounter.incrementAndGet()
                                } else {
                                    failedCounter.incrementAndGet()
                                }
                                aiActiveCount = (aiActiveCount - 1).coerceAtLeast(0)
                                if (canUseAi && !aiQuotaExhausted) {
                                    aiLastDetail = itemAiDetail
                                }
                                onItemResult(itemResult)
                                onProgress(
                                    buildProgressLocked(
                                        phase = ScrapePhase.AI_FALLBACK,
                                        currentItemTitle = finalMetadata.title,
                                        statusMessage = if (aiTmdbMetadata != null) {
                                            "AI 纠偏命中：${finalMetadata.title}（$processed/$total）"
                                        } else {
                                            "已回退文件名展示：${finalMetadata.title}（$processed/$total）"
                                        }
                                    )
                                )
                            }
                        }
                    }
                    l3Jobs.awaitAll()

                    stateMutex.withLock {
                        aiActiveCount = 0
                        if (canUseAi && !aiQuotaExhausted) {
                            val finalAiHit = aiMatchedCounter.get()
                            aiLastDetail =
                                "AI ($activeModelLabel) 已辅助解析 ${unresolvedCount} 部疑难片名，TMDB 二次命中 $finalAiHit 部"
                        }
                    }
                }
            }
        }

        val orderedResults = linkedMapOf<String, ScrapeItemResult>()
        for (target in targets) {
            resultsMap[target.itemId]?.let { orderedResults[target.itemId] = it }
        }

        val finalProcessed = processedCounter.get()
        val finalMatched = matchedCounter.get()
        val finalLocalNfo = localNfoCounter.get()
        val finalTmdbMatched = tmdbMatchedCounter.get()
        val finalAiMatched = aiMatchedCounter.get()
        val finalFailed = failedCounter.get()

        val completed = stateMutex.withLock {
            aiActiveCount = 0
            ScrapeProgress(
                totalCount = total,
                processedCount = finalProcessed,
                matchedCount = finalMatched,
                aiFallbackCount = finalAiMatched,
                phase = ScrapePhase.COMPLETED,
                statusMessage = "刮削完成：共精准匹配 $finalMatched/$total 项（本地 NFO $finalLocalNfo · TMDB $finalTmdbMatched · AI $finalAiMatched · 未匹配 $finalFailed）",
                localNfoCount = finalLocalNfo,
                tmdbMatchedCount = finalTmdbMatched,
                aiMatchedCount = finalAiMatched,
                failedCount = finalFailed,
                aiActiveCount = 0,
                aiLastDetail = aiLastDetail
            )
        }
        onProgress(completed)

        return BatchScrapeResult(
            results = orderedResults,
            progress = completed,
            aiTokenBudget = currentAiBudget()
        )
    }

    /**
     * 拉取指定剧集的分季详情（用于剧集单集级标题、简介与 Quest 3 安全尺寸 `w300` 剧照回填）。
     */
    suspend fun fetchSeasonDetail(
        tvId: Int,
        seasonNumber: Int
    ): TmdbSeasonDetail? {
        val client = tmdbClient ?: return null
        if (!client.isConfigured() || tvId <= 0 || seasonNumber < 0) return null
        return try {
            client.getSeasonDetail(tvId, seasonNumber)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            logger?.log(TAG, "TMDB 分季详情拉取失败 tvId=$tvId season=$seasonNumber", t)
            null
        }
    }

    /**
     * 按 Quest 3 内存安全规范生成单集 `w300` 剧照 URL。
     */
    fun buildEpisodeStillUrl(stillPath: String?): String? =
        tmdbClient?.buildStillUrl(stillPath)

    /**
     * 手动通过 TMDB ID 精准纠偏（适用于同名翻拍、外语冷门片或用户手动核验）。
     */
    suspend fun manualMatchByTmdbId(
        tmdbId: Int,
        mediaType: MediaType,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
        mediaBadges: List<String> = emptyList()
    ): Result<ScrapedMetadata> {
        if (tmdbId <= 0) {
            return Result.failure(IllegalArgumentException("无效的 TMDB ID：$tmdbId"))
        }
        val client = tmdbClient
        if (client == null || !client.isConfigured()) {
            return Result.failure(IllegalStateException("尚未配置 TMDB API Key，无法执行手动匹配"))
        }

        return runCatching {
            when (mediaType) {
                MediaType.MOVIE, MediaType.VIDEO -> {
                    val detail = client.getMovieDetail(tmdbId)
                    buildMovieMetadata(
                        detail = detail,
                        badges = mediaBadges,
                        source = MetadataSource.TMDB,
                        confidence = 1.0f,
                        isManualOverride = true
                    )
                }
                MediaType.SERIES, MediaType.EPISODE -> {
                    val detail = client.getTvDetail(tmdbId)
                    val effectiveSeason = seasonNumber ?: if (episodeNumber != null) 1 else null
                    val episodeDetail = if (effectiveSeason != null && episodeNumber != null) {
                        runCatching {
                            client.getSeasonDetail(tmdbId, effectiveSeason)
                                .episodes
                                .firstOrNull { it.episodeNumber == episodeNumber }
                        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
                    } else {
                        null
                    }
                    buildTvMetadata(
                        detail = detail,
                        seasonNumber = effectiveSeason,
                        episodeNumber = episodeNumber,
                        episodeDetail = episodeDetail,
                        badges = mediaBadges,
                        source = MetadataSource.TMDB,
                        confidence = 1.0f,
                        isManualOverride = true
                    )
                }
                MediaType.FOLDER -> throw IllegalArgumentException("文件夹条目不支持手动 TMDB 匹配")
            }
        }.onFailure { if (it is CancellationException) throw it }
    }

    private class TmdbDetailFlightCache(private val scope: CoroutineScope) {
        private val mutex = Mutex()
        private val movieFlights = mutableMapOf<Int, Deferred<TmdbMovieDetail?>>()
        private val tvFlights = mutableMapOf<Int, Deferred<TmdbTvDetail?>>()
        private val seasonFlights = mutableMapOf<Pair<Int, Int>, Deferred<TmdbSeasonDetail?>>()

        suspend fun getOrFetchMovie(client: TmdbApiClient, movieId: Int): TmdbMovieDetail? {
            val deferred = mutex.withLock {
                movieFlights.getOrPut(movieId) {
                    scope.async {
                        try {
                            client.getMovieDetail(movieId)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            null
                        }
                    }
                }
            }
            return deferred.await()
        }

        suspend fun getOrFetchTv(client: TmdbApiClient, tvId: Int): TmdbTvDetail? {
            val deferred = mutex.withLock {
                tvFlights.getOrPut(tvId) {
                    scope.async {
                        try {
                            client.getTvDetail(tvId)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            null
                        }
                    }
                }
            }
            return deferred.await()
        }

        suspend fun getOrFetchSeason(
            client: TmdbApiClient,
            tvId: Int,
            seasonNumber: Int
        ): TmdbSeasonDetail? {
            val key = tvId to seasonNumber
            val deferred = mutex.withLock {
                seasonFlights.getOrPut(key) {
                    scope.async {
                        try {
                            client.getSeasonDetail(tvId, seasonNumber)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            null
                        }
                    }
                }
            }
            return deferred.await()
        }
    }

    private suspend fun matchViaTmdbWithOutcome(
        parsed: ParsedMediaFilename,
        source: MetadataSource,
        detailCache: TmdbDetailFlightCache
    ): TmdbMatchOutcome {
        val client = tmdbClient ?: return TmdbMatchOutcome(metadata = null, evaluated = false)
        return if (parsed.isTvShowHint) {
            matchTvViaTmdb(client, parsed, source, detailCache)
        } else {
            matchMovieViaTmdb(client, parsed, source, detailCache)
        }
    }

    private suspend fun matchMovieViaTmdb(
        client: TmdbApiClient,
        parsed: ParsedMediaFilename,
        source: MetadataSource,
        detailCache: TmdbDetailFlightCache
    ): TmdbMatchOutcome {
        val queryTitles = buildQueryTitles(parsed)
        if (queryTitles.isEmpty()) return TmdbMatchOutcome(metadata = null, evaluated = true)
        val candidates = linkedMapOf<Int, TmdbMovieResult>()
        var anySearchSucceeded = false

        // 先带年份精确检索主片名，不足时尝试双语副片名，最后放宽年份重试
        for (query in queryTitles) {
            val found = try {
                val res = client.searchMovie(query, parsed.year)
                anySearchSucceeded = true
                res
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logger?.log(TAG, "TMDB 电影搜索失败", t)
                emptyList()
            }
            found.forEach { candidates.putIfAbsent(it.id, it) }

            val currentBest = pickBestMovie(candidates.values, parsed)
            if (currentBest != null && currentBest.second >= STRONG_EARLY_ACCEPT_SCORE) {
                return TmdbMatchOutcome(
                    metadata = hydrateMovie(client, currentBest.first, currentBest.second, parsed, source, detailCache),
                    evaluated = true
                )
            }
        }

        if (parsed.year != null) {
            for (query in queryTitles) {
                val found = try {
                    val res = client.searchMovie(query, year = null)
                    anySearchSucceeded = true
                    res
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    logger?.log(TAG, "TMDB 电影无年份重试失败", t)
                    emptyList()
                }
                found.forEach { candidates.putIfAbsent(it.id, it) }
            }
        }

        val best = pickBestMovie(candidates.values, parsed)
            ?: return TmdbMatchOutcome(metadata = null, evaluated = anySearchSucceeded)
        if (best.second < minMatchConfidence) {
            return TmdbMatchOutcome(metadata = null, evaluated = anySearchSucceeded)
        }
        return TmdbMatchOutcome(
            metadata = hydrateMovie(client, best.first, best.second, parsed, source, detailCache),
            evaluated = true
        )
    }

    private suspend fun matchTvViaTmdb(
        client: TmdbApiClient,
        parsed: ParsedMediaFilename,
        source: MetadataSource,
        detailCache: TmdbDetailFlightCache
    ): TmdbMatchOutcome {
        val queryTitles = buildQueryTitles(parsed)
        if (queryTitles.isEmpty()) return TmdbMatchOutcome(metadata = null, evaluated = true)
        val candidates = linkedMapOf<Int, TmdbTvResult>()
        var anySearchSucceeded = false

        for (query in queryTitles) {
            val found = try {
                val res = client.searchTv(query, parsed.year)
                anySearchSucceeded = true
                res
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logger?.log(TAG, "TMDB 剧集搜索失败", t)
                emptyList()
            }
            found.forEach { candidates.putIfAbsent(it.id, it) }

            val currentBest = pickBestTv(candidates.values, parsed)
            if (currentBest != null && currentBest.second >= STRONG_EARLY_ACCEPT_SCORE) {
                return TmdbMatchOutcome(
                    metadata = hydrateTv(client, currentBest.first, currentBest.second, parsed, source, detailCache),
                    evaluated = true
                )
            }
        }

        if (parsed.year != null) {
            for (query in queryTitles) {
                val found = try {
                    val res = client.searchTv(query, year = null)
                    anySearchSucceeded = true
                    res
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    logger?.log(TAG, "TMDB 剧集无年份重试失败", t)
                    emptyList()
                }
                found.forEach { candidates.putIfAbsent(it.id, it) }
            }
        }

        val best = pickBestTv(candidates.values, parsed)
            ?: return TmdbMatchOutcome(metadata = null, evaluated = anySearchSucceeded)
        if (best.second < minMatchConfidence) {
            return TmdbMatchOutcome(metadata = null, evaluated = anySearchSucceeded)
        }
        return TmdbMatchOutcome(
            metadata = hydrateTv(client, best.first, best.second, parsed, source, detailCache),
            evaluated = true
        )
    }

    private suspend fun hydrateMovie(
        client: TmdbApiClient,
        candidate: TmdbMovieResult,
        score: Float,
        parsed: ParsedMediaFilename,
        source: MetadataSource,
        detailCache: TmdbDetailFlightCache
    ): ScrapedMetadata {
        val detail = detailCache.getOrFetchMovie(client, candidate.id)

        if (detail != null) {
            return buildMovieMetadata(detail, parsed.mediaBadges, source, score)
        }

        return ScrapedMetadata(
            tmdbId = candidate.id,
            mediaType = MediaType.MOVIE,
            title = candidate.title.ifBlank { candidate.originalTitle ?: parsed.cleanTitle },
            originalTitle = candidate.originalTitle,
            overview = candidate.overview,
            year = candidate.releaseYear ?: parsed.year,
            rating = candidate.voteAverage?.takeIf { it > 0f },
            genres = TmdbApiClient.mapGenreIdsToChinese(candidate.genreIds),
            posterUrl = client.buildPosterUrl(candidate.posterPath),
            backdropUrl = client.buildBackdropUrl(candidate.backdropPath),
            mediaBadges = parsed.mediaBadges,
            source = source,
            confidence = score
        )
    }

    private suspend fun hydrateTv(
        client: TmdbApiClient,
        candidate: TmdbTvResult,
        score: Float,
        parsed: ParsedMediaFilename,
        source: MetadataSource,
        detailCache: TmdbDetailFlightCache
    ): ScrapedMetadata {
        val detail = detailCache.getOrFetchTv(client, candidate.id)

        val targetSeason = parsed.season ?: if (parsed.episode != null) 1 else null
        val episodeDetail = if (targetSeason != null && parsed.episode != null) {
            val seasonDetail = detailCache.getOrFetchSeason(client, candidate.id, targetSeason)
            seasonDetail?.episodes?.firstOrNull { it.episodeNumber == parsed.episode }
        } else {
            null
        }

        if (detail != null) {
            return buildTvMetadata(
                detail = detail,
                seasonNumber = targetSeason,
                episodeNumber = parsed.episode,
                episodeDetail = episodeDetail,
                badges = parsed.mediaBadges,
                source = source,
                confidence = score
            )
        }

        return ScrapedMetadata(
            tmdbId = candidate.id,
            mediaType = if (parsed.episode != null) MediaType.EPISODE else MediaType.SERIES,
            title = candidate.name.ifBlank { candidate.originalName ?: parsed.cleanTitle },
            originalTitle = candidate.originalName,
            overview = episodeDetail?.overview?.ifBlank { candidate.overview } ?: candidate.overview,
            year = candidate.firstAirYear ?: parsed.year,
            rating = candidate.voteAverage?.takeIf { it > 0f },
            genres = TmdbApiClient.mapGenreIdsToChinese(candidate.genreIds),
            posterUrl = client.buildPosterUrl(candidate.posterPath),
            backdropUrl = client.buildBackdropUrl(candidate.backdropPath),
            seasonNumber = targetSeason,
            episodeNumber = parsed.episode,
            episodeTitle = episodeDetail?.name?.takeIf { it.isNotBlank() },
            episodeStillUrl = client.buildStillUrl(episodeDetail?.stillPath),
            mediaBadges = parsed.mediaBadges,
            source = source,
            confidence = score
        )
    }

    private fun buildMovieMetadata(
        detail: TmdbMovieDetail,
        badges: List<String>,
        source: MetadataSource,
        confidence: Float,
        isManualOverride: Boolean = false
    ): ScrapedMetadata {
        val client = tmdbClient
        return ScrapedMetadata(
            tmdbId = detail.id,
            mediaType = MediaType.MOVIE,
            title = detail.title.ifBlank { detail.originalTitle.orEmpty() },
            originalTitle = detail.originalTitle,
            overview = detail.overview,
            year = detail.releaseYear,
            rating = detail.voteAverage?.takeIf { it > 0f },
            genres = detail.genres.map { it.name }.filter { it.isNotBlank() },
            posterUrl = client?.buildPosterUrl(detail.posterPath),
            backdropUrl = client?.buildBackdropUrl(detail.backdropPath),
            mediaBadges = badges,
            source = source,
            confidence = confidence,
            isManualOverride = isManualOverride
        )
    }

    private fun buildTvMetadata(
        detail: TmdbTvDetail,
        seasonNumber: Int?,
        episodeNumber: Int?,
        episodeDetail: TmdbEpisodeDetail?,
        badges: List<String>,
        source: MetadataSource,
        confidence: Float,
        isManualOverride: Boolean = false
    ): ScrapedMetadata {
        val client = tmdbClient
        return ScrapedMetadata(
            tmdbId = detail.id,
            mediaType = if (episodeNumber != null) MediaType.EPISODE else MediaType.SERIES,
            title = detail.name.ifBlank { detail.originalName.orEmpty() },
            originalTitle = detail.originalName,
            overview = episodeDetail?.overview?.ifBlank { detail.overview } ?: detail.overview,
            year = detail.firstAirYear,
            rating = detail.voteAverage?.takeIf { it > 0f },
            genres = detail.genres.map { it.name }.filter { it.isNotBlank() },
            posterUrl = client?.buildPosterUrl(detail.posterPath),
            backdropUrl = client?.buildBackdropUrl(detail.backdropPath),
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            episodeTitle = episodeDetail?.name?.takeIf { it.isNotBlank() },
            episodeStillUrl = client?.buildStillUrl(episodeDetail?.stillPath),
            mediaBadges = badges,
            source = source,
            confidence = confidence,
            isManualOverride = isManualOverride
        )
    }

    private fun refineParsedWithLocalNfo(
        parsed: ParsedMediaFilename,
        local: LocalMetadataHint?
    ): ParsedMediaFilename {
        if (local == null || !local.hasLocalNfo) return parsed
        val nfoTitle = local.title?.trim()?.takeIf { it.isNotBlank() }
        val nfoOrig = local.originalTitle?.trim()?.takeIf { it.isNotBlank() && !it.equals(nfoTitle, ignoreCase = true) }
        val isTv = when (local.mediaType) {
            MediaType.SERIES, MediaType.EPISODE -> true
            MediaType.MOVIE -> false
            else -> parsed.isTvShowHint
        }
        return parsed.copy(
            cleanTitle = nfoTitle ?: parsed.cleanTitle,
            secondaryTitle = nfoOrig ?: parsed.secondaryTitle,
            year = local.year ?: parsed.year,
            isTvShowHint = isTv
        )
    }

    private suspend fun fetchDirectByTmdbId(
        client: TmdbApiClient,
        tmdbId: Int,
        local: LocalMetadataHint,
        parsed: ParsedMediaFilename,
        detailCache: TmdbDetailFlightCache
    ): ScrapedMetadata? {
        val isTv = when (local.mediaType) {
            MediaType.SERIES, MediaType.EPISODE -> true
            MediaType.MOVIE, MediaType.VIDEO -> false
            else -> parsed.isTvShowHint
        }
        return if (isTv) {
            val detail = detailCache.getOrFetchTv(client, tmdbId) ?: return null
            val targetSeason = local.seasonNumber ?: parsed.season
            val targetEpisode = local.episodeNumber ?: parsed.episode
            val episodeDetail = if (targetSeason != null && targetEpisode != null) {
                detailCache.getOrFetchSeason(client, tmdbId, targetSeason)
                    ?.episodes
                    ?.firstOrNull { it.episodeNumber == targetEpisode }
            } else {
                null
            }
            buildTvMetadata(
                detail = detail,
                seasonNumber = targetSeason,
                episodeNumber = targetEpisode,
                episodeDetail = episodeDetail,
                badges = parsed.mediaBadges,
                source = MetadataSource.TMDB,
                confidence = 1.0f
            )
        } else {
            val detail = detailCache.getOrFetchMovie(client, tmdbId) ?: return null
            buildMovieMetadata(
                detail = detail,
                badges = parsed.mediaBadges,
                source = MetadataSource.TMDB,
                confidence = 1.0f
            )
        }
    }

    /**
     * 默认本地 NFO 与本地封面严格优先合并：
     * - 已有本地 NFO 时：完整保留 NFO 提供的片名/原名/简介/年份/评分/类型/TMDB ID，仅由 TMDB 补齐空缺字段与缺失封面；
     * - 已有本地封面/背景图时：严格保留既有本地封面与背景图，绝不被 TMDB 覆盖。
     */
    private fun mergeLocalPriority(
        local: LocalMetadataHint?,
        remote: ScrapedMetadata
    ): ScrapedMetadata {
        if (local == null) return remote
        val preferLocalNfo = local.hasLocalNfo
        return remote.copy(
            tmdbId = local.tmdbId ?: remote.tmdbId,
            mediaType = local.mediaType ?: remote.mediaType,
            title = if (preferLocalNfo && !local.title.isNullOrBlank()) local.title.trim() else remote.title,
            originalTitle = if (preferLocalNfo && !local.originalTitle.isNullOrBlank()) {
                local.originalTitle
            } else {
                remote.originalTitle
            },
            overview = if (preferLocalNfo && !local.overview.isNullOrBlank()) local.overview else remote.overview,
            year = if (preferLocalNfo && local.year != null) local.year else remote.year,
            rating = if (preferLocalNfo && local.rating != null) local.rating else remote.rating,
            genres = if (preferLocalNfo && local.genres.isNotEmpty()) local.genres else remote.genres,
            posterUrl = local.posterUrl?.takeIf { it.isNotBlank() } ?: remote.posterUrl,
            backdropUrl = local.backdropUrl?.takeIf { it.isNotBlank() } ?: remote.backdropUrl
        )
    }

    private fun buildLocalMetadata(
        local: LocalMetadataHint,
        parsed: ParsedMediaFilename
    ): ScrapedMetadata {
        val resolvedType = local.mediaType ?: when {
            (local.episodeNumber ?: parsed.episode) != null -> MediaType.EPISODE
            parsed.isTvShowHint -> MediaType.SERIES
            else -> MediaType.MOVIE
        }
        return ScrapedMetadata(
            tmdbId = local.tmdbId,
            mediaType = resolvedType,
            title = local.title.orEmpty().trim(),
            originalTitle = local.originalTitle,
            overview = local.overview.orEmpty(),
            year = local.year ?: parsed.year,
            rating = local.rating,
            genres = local.genres,
            posterUrl = local.posterUrl,
            backdropUrl = local.backdropUrl,
            seasonNumber = local.seasonNumber ?: parsed.season,
            episodeNumber = local.episodeNumber ?: parsed.episode,
            episodeTitle = local.episodeTitle,
            mediaBadges = parsed.mediaBadges,
            source = MetadataSource.LOCAL_NFO,
            confidence = 1.0f
        )
    }

    private fun buildFilenameFallbackMetadata(
        parsed: ParsedMediaFilename,
        aiSuggestion: AiParsedSuggestion?
    ): ScrapedMetadata {
        val title = aiSuggestion?.title?.takeIf { it.isNotBlank() && aiSuggestion.confidence >= 0.7f }
            ?: parsed.cleanTitle.ifBlank { parsed.rawFilename }
        val isTv = (aiSuggestion?.mediaType?.equals("tv", ignoreCase = true) == true) || parsed.isTvShowHint
        val episode = aiSuggestion?.episode ?: parsed.episode
        val season = aiSuggestion?.season ?: parsed.season
        val mediaType = when {
            episode != null -> MediaType.EPISODE
            isTv -> MediaType.SERIES
            "VR180" in parsed.mediaBadges || "VR360" in parsed.mediaBadges -> MediaType.VIDEO
            else -> MediaType.MOVIE
        }
        return ScrapedMetadata(
            tmdbId = null,
            mediaType = mediaType,
            title = title,
            originalTitle = aiSuggestion?.originalTitle ?: parsed.secondaryTitle,
            overview = "",
            year = aiSuggestion?.year ?: parsed.year,
            rating = null,
            genres = emptyList(),
            posterUrl = null,
            backdropUrl = null,
            seasonNumber = season,
            episodeNumber = episode,
            episodeTitle = null,
            mediaBadges = parsed.mediaBadges,
            source = MetadataSource.FILENAME,
            confidence = parsed.confidence
        )
    }

    private fun mergeAiSuggestion(
        parsed: ParsedMediaFilename,
        suggestion: AiParsedSuggestion
    ): ParsedMediaFilename {
        val isTv = suggestion.mediaType.equals("tv", ignoreCase = true) ||
            suggestion.episode != null ||
            parsed.isTvShowHint
        return parsed.copy(
            cleanTitle = suggestion.title.trim().ifBlank { parsed.cleanTitle },
            secondaryTitle = suggestion.originalTitle?.trim()?.takeIf { it.isNotBlank() } ?: parsed.secondaryTitle,
            year = suggestion.year ?: parsed.year,
            season = suggestion.season ?: parsed.season,
            episode = suggestion.episode ?: parsed.episode,
            isTvShowHint = isTv,
            confidence = suggestion.confidence.coerceIn(0f, 1f)
        )
    }

    private fun buildQueryTitles(parsed: ParsedMediaFilename): List<String> =
        listOfNotNull(
            parsed.cleanTitle.trim().takeIf { it.isNotEmpty() },
            parsed.secondaryTitle?.trim()?.takeIf { it.isNotEmpty() && !it.equals(parsed.cleanTitle, ignoreCase = true) }
        )

    private fun pickBestMovie(
        candidates: Collection<TmdbMovieResult>,
        parsed: ParsedMediaFilename
    ): Pair<TmdbMovieResult, Float>? {
        val queries = buildQueryTitles(parsed)
        return candidates
            .map { candidate ->
                val score = scoreCandidate(
                    queryTitles = queries,
                    queryYear = parsed.year,
                    candidateTitles = listOfNotNull(candidate.title, candidate.originalTitle),
                    candidateYear = candidate.releaseYear,
                    popularity = candidate.popularity
                )
                candidate to score
            }
            .maxByOrNull { it.second }
    }

    private fun pickBestTv(
        candidates: Collection<TmdbTvResult>,
        parsed: ParsedMediaFilename
    ): Pair<TmdbTvResult, Float>? {
        val queries = buildQueryTitles(parsed)
        return candidates
            .map { candidate ->
                val score = scoreCandidate(
                    queryTitles = queries,
                    queryYear = parsed.year,
                    candidateTitles = listOfNotNull(candidate.name, candidate.originalName),
                    candidateYear = candidate.firstAirYear,
                    popularity = candidate.popularity
                )
                candidate to score
            }
            .maxByOrNull { it.second }
    }

    /**
     * 计算名称相似度 + 年份加权 + 热度微调综合得分（0f..1f）。
     */
    internal fun scoreCandidate(
        queryTitles: List<String>,
        queryYear: Int?,
        candidateTitles: List<String>,
        candidateYear: Int?,
        popularity: Float = 0f
    ): Float {
        var bestTitleSim = 0f
        for (q in queryTitles) {
            for (c in candidateTitles) {
                val sim = titleSimilarity(q, c)
                if (sim > bestTitleSim) bestTitleSim = sim
            }
        }
        if (bestTitleSim < MIN_TITLE_SIMILARITY) {
            return (bestTitleSim * 0.6f).coerceIn(0f, 1f)
        }

        val yearAdjustment = if (queryYear != null && candidateYear != null) {
            when (abs(queryYear - candidateYear)) {
                0 -> 0.22f
                1 -> 0.10f
                2 -> -0.05f
                else -> -0.25f
            }
        } else {
            0f
        }

        val popularityTiebreaker = (popularity / 500f).coerceIn(0f, 0.04f)
        return (bestTitleSim + yearAdjustment + popularityTiebreaker).coerceIn(0f, 1f)
    }

    internal fun titleSimilarity(a: String, b: String): Float {
        val normA = normalizeTitle(a)
        val normB = normalizeTitle(b)
        if (normA.isEmpty() || normB.isEmpty()) return 0f
        if (normA == normB) return 1.0f

        val maxLen = max(normA.length, normB.length)
        val minLen = min(normA.length, normB.length)
        val levSim = 1f - (levenshteinDistance(normA, normB).toFloat() / maxLen.toFloat())

        val tokensA = tokenize(a)
        val tokensB = tokenize(b)
        val jaccardSim = if (tokensA.isNotEmpty() && tokensB.isNotEmpty()) {
            val intersection = tokensA.intersect(tokensB).size.toFloat()
            val union = tokensA.union(tokensB).size.toFloat()
            intersection / union
        } else {
            0f
        }

        val containmentSim = if (minLen >= 3 && (normA.contains(normB) || normB.contains(normA))) {
            (0.75f * (minLen.toFloat() / maxLen.toFloat()) + 0.20f).coerceAtMost(0.95f)
        } else {
            0f
        }

        return max(levSim, max(jaccardSim, containmentSim)).coerceIn(0f, 1f)
    }

    private fun normalizeTitle(text: String): String =
        text.lowercase(Locale.ROOT)
            .filter { it.isLetterOrDigit() || it.code >= 0x2E80 }

    private fun tokenize(text: String): Set<String> =
        text.lowercase(Locale.ROOT)
            .split(TOKENIZE_SPLIT_REGEX)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    private fun levenshteinDistance(s: String, t: String): Int {
        val m = s.length
        val n = t.length
        if (m == 0) return n
        if (n == 0) return m

        var prev = IntArray(n + 1) { it }
        var curr = IntArray(n + 1)
        for (i in 1..m) {
            curr[0] = i
            val sc = s[i - 1]
            for (j in 1..n) {
                val cost = if (sc == t[j - 1]) 0 else 1
                curr[j] = min(
                    min(curr[j - 1] + 1, prev[j] + 1),
                    prev[j - 1] + cost
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[n]
    }

    private fun currentAiBudget(): AiTokenBudgetState =
        aiClient?.getTokenBudgetState() ?: AiTokenBudgetState(dateKey = LocalDate.now().toString())

    companion object {
        private const val TAG = "HybridScraperEngine"
        const val DEFAULT_MIN_MATCH_CONFIDENCE = 0.62f
        const val DEFAULT_MAX_TMDB_CONCURRENCY = 4
        private const val STRONG_EARLY_ACCEPT_SCORE = 0.90f
        private const val MIN_TITLE_SIMILARITY = 0.50f
        private const val DETAIL_LOCAL_NFO = "本地 NFO 命中"
        private const val DETAIL_LOCAL_NFO_PRESERVED = "已采用本地 NFO（保留原元数据）"
        private const val DETAIL_TMDB_SUPPLEMENT_ARTWORK = "保留本地 NFO，TMDB 补齐缺失封面"
        private const val DETAIL_TMDB_SUPPLEMENT_NFO = "保留本地封面，TMDB 补齐元数据"
        private const val DETAIL_TMDB_MATCHED = "TMDB 精准命中"
        private const val DETAIL_AI_DIRECT_FALLBACK = "AI 直接补全元数据（TMDB 未命中）"
        private const val DETAIL_AI_UNMATCHED = "AI 未能识别，未能匹配（保留文件名）"
        private const val DETAIL_UNMATCHED = "未能匹配（保留文件名）"
        private const val DETAIL_AI_QUOTA_EXHAUSTED = "今日 AI Token 配额已达上限，已跳过 AI 解析"
        private val TOKENIZE_SPLIT_REGEX = Regex("""[\s._:/\-：·'"!?&,+]+""")
    }
}
