package com.spatialmedia.data.webdav

import com.spatialmedia.domain.SubtitleTrackSpec
import java.util.Locale

data class MatchedLocalAssets(
    val nfoFile: WebDavResource? = null,
    val posterFile: WebDavResource? = null,
    val backdropFile: WebDavResource? = null,
    val subtitleFiles: List<MatchedSubtitleFile> = emptyList()
)

data class MatchedSubtitleFile(
    val resource: WebDavResource,
    val languageCode: String,
    val displayTitle: String,
    val mimeType: String,
    val isDefault: Boolean
)

data class ParsedEpisodeInfo(
    val showTitleHint: String?,
    val seasonNumber: Int,
    val episodeNumber: Int,
    val episodeTitleHint: String? = null
)

data class ParsedTitleAndYear(
    val title: String,
    val year: Int?
)

/**
 * Infuse-style local media asset matcher for WebDAV directories.
 *
 * Identifies streamable video files (excluding disc images like `.iso` and hidden sidecars),
 * matches companion `.nfo`, `poster/folder/cover`, `fanart/backdrop`, and same-name subtitles
 * (`.srt`, `.vtt`, `.ass`, `.ssa`, including language suffixes like `.zh.srt` / `.chs.ass`),
 * and parses movie vs TV show (`Show/Season XX/Show.S01E01.mkv`) directory hierarchies.
 */
object WebDavLocalAssetMatcher {

    val SUPPORTED_VIDEO_EXTENSIONS: Set<String> = setOf(
        "mkv", "mp4", "mov", "avi", "ts", "m2ts", "mts",
        "webm", "m4v", "flv", "wmv", "mpg", "mpeg", "rmvb", "vob", "ogm", "3gp",
        "strm"
    )

    private val INNER_MEDIA_EXTENSIONS: Set<String> = SUPPORTED_VIDEO_EXTENSIONS - "strm"

    val EXCLUDED_EXTENSIONS: Set<String> = setOf(
        "iso", "img", "bin", "cue", "bdmv", "ifo", "bup",
        "rar", "zip", "7z", "tar", "gz", "part", "tmp"
    )

    val IMAGE_EXTENSIONS: Set<String> = setOf("jpg", "jpeg", "png", "webp")

    val SUBTITLE_EXTENSIONS: Set<String> = setOf("srt", "vtt", "ass", "ssa", "sup")

    private val POSTER_STEMS = listOf("poster", "folder", "cover", "movie", "show", "thumb")
    private val BACKDROP_STEMS = listOf("fanart", "backdrop", "background", "fanart1", "backdrop1", "backdrop0", "landscape")

    private val SEASON_DIR_REGEX = Regex(
        pattern = """^(?:season[\s._\-]*(\d{1,3})|s(\d{1,3})|第\s*(\d{1,3}|[一二三四五六七八九十零两]+)\s*季)$""",
        option = RegexOption.IGNORE_CASE
    )
    private val SPECIALS_DIR_REGEX = Regex(
        pattern = """^(?:specials?|season[\s._\-]*0+|s0+|特别篇|特典|ova)$""",
        option = RegexOption.IGNORE_CASE
    )

    // Matches S01E02, S1.E02, S01E02E03, 1x02
    private val EPISODE_SXXEXX_REGEX = Regex(
        pattern = """(?:^|[\s._\-\[\(])S(\d{1,3})[\s._\-]*E(\d{1,3})(?:[\s._\-]*E\d{1,3})?(?=$|[\s._\-\]\)\.])""",
        option = RegexOption.IGNORE_CASE
    )
    private val EPISODE_NXNN_REGEX = Regex(
        pattern = """(?:^|[\s._\-\[\(])(\d{1,2})x(\d{1,3})(?=$|[\s._\-\]\)\.])""",
        option = RegexOption.IGNORE_CASE
    )
    private val EPISODE_CN_REGEX = Regex(
        pattern = """第\s*(\d{1,3})\s*[集话話回]"""
    )
    private val EPISODE_EP_ONLY_REGEX = Regex(
        pattern = """(?:^|[\s._\-\[\(])(?:EP|E)(\d{1,3})(?=$|[\s._\-\]\)\.])""",
        option = RegexOption.IGNORE_CASE
    )

    private val YEAR_PAREN_REGEX = Regex("""[\(\[【（](19\d{2}|20\d{2})[\)\]】）]""")
    private val YEAR_TOKEN_REGEX = Regex("""(?:^|[\s._\-])(19\d{2}|20\d{2})(?=$|[\s._\-])""")
    private val RELEASE_CUTOFF_REGEX = Regex(
        pattern = """(?:^|[\s._\-\[\(])(?:2160p|1080p|720p|480p|4k|uhd|hdr10\+?|hdr|dv|dolby[\s._\-]?vision|bluray|blu[\s._\-]?ray|bdrip|remux|web[\s._\-]?dl|webrip|hdtv|x264|x265|h\.?264|h\.?265|hevc|av1|aac|dts|truehd|atmos|10bit|8bit|vr180|vr360|3d[\s._\-]?sbs|3d[\s._\-]?tab|hsbs|fsbs|htab|sbs|180_sbs|360_sbs)(?=$|[\s._\-\]\)])""",
        option = RegexOption.IGNORE_CASE
    )
    private val BRACKET_TAG_REGEX = Regex("""\[[^\]]*\]|【[^】]*】""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    fun isHiddenOrSystemEntry(resource: WebDavResource): Boolean {
        val name = resource.name
        return name.startsWith(".") ||
            name.equals("Thumbs.db", ignoreCase = true) ||
            name.equals("@eaDir", ignoreCase = true) ||
            name.equals("#recycle", ignoreCase = true)
    }

    fun isVideoFile(resource: WebDavResource): Boolean {
        if (resource.isDirectory || isHiddenOrSystemEntry(resource)) return false
        val ext = resource.extension
        if (ext in EXCLUDED_EXTENSIONS) return false
        return ext in SUPPORTED_VIDEO_EXTENSIONS
    }

    fun isStrmFile(resource: WebDavResource): Boolean =
        !resource.isDirectory && !isHiddenOrSystemEntry(resource) && resource.extension == "strm"

    fun isStrmPath(path: String?): Boolean =
        !path.isNullOrBlank() && path.substringBefore('?').trimEnd('/').endsWith(".strm", ignoreCase = true)

    /**
     * 返回视频文件用于匹配同名 NFO / 封面 / 字幕的候选 stem 列表（有序去重）：
     * - 普通视频返回 `[stem]`；
     * - 双扩展名 STRM（如 `Movie.2024.2160p.mkv.strm`）优先匹配 `Movie.2024.2160p.mkv`，
     *   再兼容 MoviePilot / TMM / Kodi 常见的单扩展名资产 `Movie.2024.2160p`。
     */
    fun effectiveMediaStems(videoFile: WebDavResource): List<String> {
        val rawStem = videoFile.baseNameWithoutExtension
        if (!isStrmFile(videoFile)) return listOf(rawStem)
        val innerStem = stripInnerMediaExtension(rawStem)
        return if (innerStem != rawStem && innerStem.isNotBlank()) {
            listOf(rawStem, innerStem)
        } else {
            listOf(rawStem)
        }
    }

    private fun stripMediaExtensionsFromName(rawName: String): String {
        var current = rawName
        if (current.contains('.')) {
            val ext = current.substringAfterLast('.').lowercase(Locale.ROOT)
            if (ext in SUPPORTED_VIDEO_EXTENSIONS) {
                current = current.substringBeforeLast('.')
                if (ext == "strm") {
                    current = stripInnerMediaExtension(current)
                }
            }
        }
        return current
    }

    private fun stripInnerMediaExtension(stem: String): String {
        if (!stem.contains('.')) return stem
        val innerExt = stem.substringAfterLast('.').lowercase(Locale.ROOT)
        return if (innerExt in INNER_MEDIA_EXTENSIONS) stem.substringBeforeLast('.') else stem
    }

    fun isImageFile(resource: WebDavResource): Boolean =
        !resource.isDirectory && !isHiddenOrSystemEntry(resource) && resource.extension in IMAGE_EXTENSIONS

    fun isSubtitleFile(resource: WebDavResource): Boolean =
        !resource.isDirectory && !isHiddenOrSystemEntry(resource) && resource.extension in SUBTITLE_EXTENSIONS

    fun isNfoFile(resource: WebDavResource): Boolean =
        !resource.isDirectory && !isHiddenOrSystemEntry(resource) && resource.extension == "nfo"

    fun parseSeasonFolderNumber(folderName: String): Int? {
        val trimmed = folderName.trim()
        if (trimmed.isEmpty()) return null
        if (SPECIALS_DIR_REGEX.matches(trimmed)) return 0
        val match = SEASON_DIR_REGEX.matchEntire(trimmed) ?: return null
        val numeric = match.groupValues[1].ifEmpty { match.groupValues[2] }
        if (numeric.isNotEmpty()) return numeric.toIntOrNull()
        val chineseNum = match.groupValues[3]
        return chineseNum.toIntOrNull() ?: parseSimpleChineseNumber(chineseNum)
    }

    fun parseEpisodeInfo(
        fileName: String,
        fallbackSeasonNumber: Int? = null
    ): ParsedEpisodeInfo? {
        val stem = stripMediaExtensionsFromName(fileName)

        EPISODE_SXXEXX_REGEX.find(stem)?.let { match ->
            val season = match.groupValues[1].toIntOrNull() ?: return@let
            val episode = match.groupValues[2].toIntOrNull() ?: return@let
            val before = stem.substring(0, match.range.first).trim(' ', '.', '_', '-', '[', '(')
            val after = stem.substring(match.range.last + 1).trim(' ', '.', '_', '-', ']', ')')
            return ParsedEpisodeInfo(
                showTitleHint = cleanTitleFragment(before).takeIf { it.isNotEmpty() },
                seasonNumber = season,
                episodeNumber = episode,
                episodeTitleHint = extractEpisodeTitleHint(after)
            )
        }

        EPISODE_NXNN_REGEX.find(stem)?.let { match ->
            val season = match.groupValues[1].toIntOrNull() ?: return@let
            val episode = match.groupValues[2].toIntOrNull() ?: return@let
            val before = stem.substring(0, match.range.first).trim(' ', '.', '_', '-', '[', '(')
            val after = stem.substring(match.range.last + 1).trim(' ', '.', '_', '-', ']', ')')
            return ParsedEpisodeInfo(
                showTitleHint = cleanTitleFragment(before).takeIf { it.isNotEmpty() },
                seasonNumber = season,
                episodeNumber = episode,
                episodeTitleHint = extractEpisodeTitleHint(after)
            )
        }

        EPISODE_CN_REGEX.find(stem)?.let { match ->
            val episode = match.groupValues[1].toIntOrNull() ?: return@let
            val before = stem.substring(0, match.range.first).trim(' ', '.', '_', '-', '[', '(')
            val after = stem.substring(match.range.last + 1).trim(' ', '.', '_', '-', ']', ')')
            return ParsedEpisodeInfo(
                showTitleHint = cleanTitleFragment(before).takeIf { it.isNotEmpty() },
                seasonNumber = fallbackSeasonNumber ?: 1,
                episodeNumber = episode,
                episodeTitleHint = extractEpisodeTitleHint(after)
            )
        }

        if (fallbackSeasonNumber != null) {
            EPISODE_EP_ONLY_REGEX.find(stem)?.let { match ->
                val episode = match.groupValues[1].toIntOrNull() ?: return@let
                val before = stem.substring(0, match.range.first).trim(' ', '.', '_', '-', '[', '(')
                val after = stem.substring(match.range.last + 1).trim(' ', '.', '_', '-', ']', ')')
                return ParsedEpisodeInfo(
                    showTitleHint = cleanTitleFragment(before).takeIf { it.isNotEmpty() },
                    seasonNumber = fallbackSeasonNumber,
                    episodeNumber = episode,
                    episodeTitleHint = extractEpisodeTitleHint(after)
                )
            }
        }

        return null
    }

    /**
     * Extracts a clean display title and optional release year from a filename or folder name.
     */
    fun parseTitleAndYear(rawName: String): ParsedTitleAndYear {
        val withoutExt = stripMediaExtensionsFromName(rawName)

        var working = BRACKET_TAG_REGEX.replace(withoutExt, " ").trim()
        var year: Int? = null

        YEAR_PAREN_REGEX.find(working)?.let { match ->
            year = match.groupValues[1].toIntOrNull()
            working = working.substring(0, match.range.first).trim()
        }

        if (year == null) {
            val yearMatch = YEAR_TOKEN_REGEX.findAll(working).lastOrNull()
            if (yearMatch != null && yearMatch.range.first > 0) {
                year = yearMatch.groupValues[1].toIntOrNull()
                working = working.substring(0, yearMatch.range.first).trim()
            }
        }

        RELEASE_CUTOFF_REGEX.find(working)?.let { match ->
            if (match.range.first > 0) {
                working = working.substring(0, match.range.first).trim()
            }
        }

        val cleaned = cleanTitleFragment(working).ifBlank {
            cleanTitleFragment(withoutExt).ifBlank { withoutExt.trim() }
        }
        return ParsedTitleAndYear(title = cleaned, year = year)
    }

    /**
     * 单目录 O(1) 哈希资产索引（一次 O(N) 构建，彻底消除多视频/长篇番剧目录下的 O(N²) 遍历卡顿）。
     */
    class DirectoryAssetIndex(directoryEntries: List<WebDavResource>) {
        val videoCount: Int
        val nfoByBaseLower: Map<String, WebDavResource>
        val movieNfo: WebDavResource?
        val imageByBaseLower: Map<String, WebDavResource>
        val directoryPoster: WebDavResource?
        val directoryBackdrop: WebDavResource?

        init {
            var videos = 0
            val nfos = HashMap<String, WebDavResource>()
            val images = HashMap<String, WebDavResource>()
            var foundMovieNfo: WebDavResource? = null
            for (entry in directoryEntries) {
                if (entry.isDirectory) continue
                when {
                    isVideoFile(entry) -> videos++
                    isNfoFile(entry) -> {
                        val baseLower = entry.baseNameWithoutExtension.lowercase(Locale.ROOT)
                        nfos.putIfAbsent(baseLower, entry)
                        if (foundMovieNfo == null && entry.name.equals("movie.nfo", ignoreCase = true)) {
                            foundMovieNfo = entry
                        }
                    }
                    isImageFile(entry) -> {
                        val baseLower = entry.baseNameWithoutExtension.lowercase(Locale.ROOT)
                        images.putIfAbsent(baseLower, entry)
                    }
                }
            }
            videoCount = videos
            nfoByBaseLower = nfos
            movieNfo = foundMovieNfo
            imageByBaseLower = images
            directoryPoster = POSTER_STEMS.firstNotNullOfOrNull { images[it] }
            directoryBackdrop = BACKDROP_STEMS.firstNotNullOfOrNull { images[it] }
        }
    }

    /**
     * 基于 [DirectoryAssetIndex] 的 O(1) 视频伴生 NFO / 海报 / 剧照匹配（建索引阶段跳过外挂字幕扫描，零冗余开销）。
     */
    fun matchAssetsForVideoIndexed(
        videoFile: WebDavResource,
        index: DirectoryAssetIndex,
        allowDirectoryFallbackArtwork: Boolean = true,
        allowMovieNfoFallback: Boolean = true
    ): MatchedLocalAssets {
        val candidateStemsLower = effectiveMediaStems(videoFile).map { it.lowercase(Locale.ROOT) }

        val matchedNfo = candidateStemsLower.firstNotNullOfOrNull { stemLower ->
            index.nfoByBaseLower[stemLower]
        } ?: if (allowMovieNfoFallback && index.videoCount == 1) {
            index.movieNfo
        } else {
            null
        }

        val posterFile = candidateStemsLower.firstNotNullOfOrNull { stemLower ->
            VIDEO_POSTER_SUFFIXES.firstNotNullOfOrNull { suffix -> index.imageByBaseLower[stemLower + suffix] }
        } ?: if (allowDirectoryFallbackArtwork) index.directoryPoster else null

        val backdropFile = candidateStemsLower.firstNotNullOfOrNull { stemLower ->
            VIDEO_BACKDROP_SUFFIXES.firstNotNullOfOrNull { suffix -> index.imageByBaseLower[stemLower + suffix] }
        } ?: if (allowDirectoryFallbackArtwork) index.directoryBackdrop else null

        return MatchedLocalAssets(
            nfoFile = matchedNfo,
            posterFile = posterFile,
            backdropFile = backdropFile,
            subtitleFiles = emptyList()
        )
    }

    private val VIDEO_POSTER_SUFFIXES = listOf("-poster", "-thumb", "-cover", "")
    private val VIDEO_BACKDROP_SUFFIXES = listOf("-fanart", "-backdrop", "-landscape")

    /**
     * Matches companion `.nfo`, poster, backdrop, and external subtitle files in [directoryEntries]
     * for the given [videoFile].
     */
    fun matchAssetsForVideo(
        videoFile: WebDavResource,
        directoryEntries: List<WebDavResource>,
        allowDirectoryFallbackArtwork: Boolean = true,
        allowMovieNfoFallback: Boolean = true
    ): MatchedLocalAssets {
        val candidateStems = effectiveMediaStems(videoFile)
        val candidateStemsLower = candidateStems.map { it.lowercase(Locale.ROOT) }

        val siblingVideos = directoryEntries.filter(::isVideoFile)
        val nfoFiles = directoryEntries.filter(::isNfoFile)
        val imageFiles = directoryEntries.filter(::isImageFile)

        val matchedNfo = candidateStems.firstNotNullOfOrNull { stem ->
            nfoFiles.firstOrNull { it.baseNameWithoutExtension.equals(stem, ignoreCase = true) }
        } ?: if (allowMovieNfoFallback && siblingVideos.size == 1) {
            nfoFiles.firstOrNull { it.name.equals("movie.nfo", ignoreCase = true) }
        } else {
            null
        }

        val posterFile = candidateStemsLower.firstNotNullOfOrNull { stemLower ->
            findVideoSpecificImage(imageFiles, stemLower, listOf("-poster", "-thumb", "-cover", ""))
        } ?: if (allowDirectoryFallbackArtwork) findDirectoryPoster(imageFiles) else null

        val backdropFile = candidateStemsLower.firstNotNullOfOrNull { stemLower ->
            findVideoSpecificImage(imageFiles, stemLower, listOf("-fanart", "-backdrop", "-landscape"))
        } ?: if (allowDirectoryFallbackArtwork) findDirectoryBackdrop(imageFiles) else null

        val subtitles = matchSubtitles(videoFile, directoryEntries)

        return MatchedLocalAssets(
            nfoFile = matchedNfo,
            posterFile = posterFile,
            backdropFile = backdropFile,
            subtitleFiles = subtitles
        )
    }

    /**
     * Matches directory-level artwork and `tvshow.nfo` / `movie.nfo` for a show or movie folder.
     */
    fun matchDirectoryAssets(
        directoryEntries: List<WebDavResource>,
        preferTvShowNfo: Boolean
    ): MatchedLocalAssets {
        val nfoFiles = directoryEntries.filter(::isNfoFile)
        val imageFiles = directoryEntries.filter(::isImageFile)

        val nfo = if (preferTvShowNfo) {
            nfoFiles.firstOrNull { it.name.equals("tvshow.nfo", ignoreCase = true) }
        } else {
            nfoFiles.firstOrNull { it.name.equals("movie.nfo", ignoreCase = true) }
                ?: nfoFiles.singleOrNull()
        }

        return MatchedLocalAssets(
            nfoFile = nfo,
            posterFile = findDirectoryPoster(imageFiles),
            backdropFile = findDirectoryBackdrop(imageFiles),
            subtitleFiles = emptyList()
        )
    }

    /**
     * Finds season-specific poster images inside a show directory or season directory
     * (e.g. `season01-poster.jpg`, `season-specials-poster.jpg`, or `poster.jpg` inside the season dir).
     */
    fun findSeasonPoster(
        seasonNumber: Int,
        seasonDirEntries: List<WebDavResource>,
        showDirEntries: List<WebDavResource>
    ): WebDavResource? {
        val seasonImages = seasonDirEntries.filter(::isImageFile)
        findDirectoryPoster(seasonImages)?.let { return it }

        val showImages = showDirEntries.filter(::isImageFile)
        val padded = "%02d".format(Locale.ROOT, seasonNumber)
        val candidates = if (seasonNumber == 0) {
            listOf("season-specials-poster", "season00-poster", "specials-poster")
        } else {
            listOf("season$padded-poster", "season$seasonNumber-poster", "season $seasonNumber")
        }
        return showImages.firstOrNull { img ->
            val imgStem = img.baseNameWithoutExtension.lowercase(Locale.ROOT)
            candidates.any { imgStem == it }
        }
    }

    /**
     * Matches all same-name external subtitles in [directoryEntries] for [videoFile].
     * Prevents false matches against sibling videos with longer overlapping prefixes
     * (e.g., `Movie.2.srt` will not match `Movie.mkv` when `Movie.2.mkv` exists).
     */
    fun matchSubtitles(
        videoFile: WebDavResource,
        directoryEntries: List<WebDavResource>
    ): List<MatchedSubtitleFile> {
        val targetStems = effectiveMediaStems(videoFile)
        val siblingVideoStemsLower = directoryEntries
            .asSequence()
            .filter { isVideoFile(it) && it.path != videoFile.path }
            .flatMap { effectiveMediaStems(it).asSequence() }
            .map { it.lowercase(Locale.ROOT) }
            .distinct()
            .toList()

        val matched = mutableListOf<MatchedSubtitleFile>()

        for (entry in directoryEntries) {
            if (!isSubtitleFile(entry)) continue
            val subStem = entry.baseNameWithoutExtension
            val subStemLower = subStem.lowercase(Locale.ROOT)

            var matchedStemLower: String? = null
            var suffixPart: String? = null
            for (stem in targetStems) {
                val stemLower = stem.lowercase(Locale.ROOT)
                val suffix = when {
                    subStemLower == stemLower -> ""
                    subStemLower.startsWith("$stemLower.") -> subStem.substring(stem.length + 1)
                    subStemLower.startsWith("${stemLower}_") -> subStem.substring(stem.length + 1)
                    else -> null
                }
                if (suffix != null) {
                    matchedStemLower = stemLower
                    suffixPart = suffix
                    break
                }
            }
            if (matchedStemLower == null || suffixPart == null) continue

            // If another video in the same folder is a longer prefix match for this subtitle, skip it.
            val claimedByLongerSibling = siblingVideoStemsLower.any { siblingStem ->
                siblingStem.length > matchedStemLower.length &&
                    (subStemLower == siblingStem ||
                        subStemLower.startsWith("$siblingStem.") ||
                        subStemLower.startsWith("${siblingStem}_"))
            }
            if (claimedByLongerSibling) continue

            val parsedLang = parseSubtitleSuffix(suffixPart)
            matched += MatchedSubtitleFile(
                resource = entry,
                languageCode = parsedLang.languageCode,
                displayTitle = parsedLang.displayTitle,
                mimeType = subtitleMimeType(entry.extension),
                isDefault = parsedLang.explicitDefault
            )
        }

        if (matched.isEmpty()) return emptyList()

        // Sort Chinese / default subtitles first, preferring lightweight text subs over .sup within the same language
        val sorted = matched.sortedWith(
            compareByDescending<MatchedSubtitleFile> { it.isDefault }
                .thenByDescending { subtitlePriority(it.languageCode) }
                .thenBy { if (it.mimeType == "application/pgs") 1 else 0 }
                .thenBy { it.resource.name.lowercase(Locale.ROOT) }
        )

        val hasExplicitDefault = sorted.any { it.isDefault }
        return if (hasExplicitDefault) {
            sorted
        } else {
            sorted.mapIndexed { idx, item ->
                if (idx == 0) item.copy(isDefault = true) else item
            }
        }
    }

    fun toSubtitleTrackSpecs(
        matchedSubtitles: List<MatchedSubtitleFile>,
        urlBuilder: (WebDavResource) -> String
    ): List<SubtitleTrackSpec> = matchedSubtitles.mapIndexed { idx, sub ->
        SubtitleTrackSpec(
            id = "webdav_sub_$idx",
            title = sub.displayTitle,
            language = sub.languageCode,
            url = urlBuilder(sub.resource),
            mimeType = sub.mimeType,
            isExternal = true,
            isDefault = sub.isDefault
        )
    }

    fun subtitleMimeType(extension: String): String = when (extension.lowercase(Locale.ROOT)) {
        "vtt", "webvtt" -> "text/vtt"
        "ass", "ssa" -> "text/x-ssa"
        "sup" -> "application/pgs"
        else -> "application/x-subrip"
    }

    fun findDirectoryPoster(imageFiles: List<WebDavResource>): WebDavResource? {
        for (preferred in POSTER_STEMS) {
            imageFiles.firstOrNull {
                it.baseNameWithoutExtension.equals(preferred, ignoreCase = true)
            }?.let { return it }
        }
        return null
    }

    fun findDirectoryBackdrop(imageFiles: List<WebDavResource>): WebDavResource? {
        for (preferred in BACKDROP_STEMS) {
            imageFiles.firstOrNull {
                it.baseNameWithoutExtension.equals(preferred, ignoreCase = true)
            }?.let { return it }
        }
        return null
    }

    private fun findVideoSpecificImage(
        imageFiles: List<WebDavResource>,
        videoStemLower: String,
        suffixes: List<String>
    ): WebDavResource? {
        for (suffix in suffixes) {
            val expected = videoStemLower + suffix
            imageFiles.firstOrNull {
                it.baseNameWithoutExtension.lowercase(Locale.ROOT) == expected
            }?.let { return it }
        }
        return null
    }

    private data class SubtitleLanguageMeta(
        val languageCode: String,
        val displayTitle: String,
        val explicitDefault: Boolean
    )

    private fun parseSubtitleSuffix(rawSuffix: String): SubtitleLanguageMeta {
        if (rawSuffix.isBlank()) {
            return SubtitleLanguageMeta(
                languageCode = "und",
                displayTitle = "默认字幕",
                explicitDefault = false
            )
        }
        val tokens = rawSuffix.split('.', '_', '-')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val lowerTokens = tokens.map { it.lowercase(Locale.ROOT) }
        val explicitDefault = lowerTokens.any { it == "default" || it == "def" }
        val isForced = lowerTokens.any { it == "forced" }
        val isBilingual = lowerTokens.any {
            it in setOf("chs&eng", "eng&chs", "zh&en", "sc&en", "bilingual", "双语", "中英")
        } || (lowerTokens.any { it in setOf("chs", "sc", "zh", "chi", "zho", "cn") } &&
            lowerTokens.any { it in setOf("en", "eng") })

        val (langCode, baseTitle) = when {
            isBilingual -> "zh" to "中英双语"
            lowerTokens.any { it in setOf("chs", "sc", "gb", "hans", "简体", "简中") } ||
                rawSuffix.contains("zh-cn", ignoreCase = true) ||
                rawSuffix.contains("zh-hans", ignoreCase = true) -> "zh-Hans" to "简体中文"
            lowerTokens.any { it in setOf("cht", "tc", "big5", "hant", "繁体", "繁體", "繁中") } ||
                rawSuffix.contains("zh-tw", ignoreCase = true) ||
                rawSuffix.contains("zh-hk", ignoreCase = true) ||
                rawSuffix.contains("zh-hant", ignoreCase = true) -> "zh-Hant" to "繁体中文"
            lowerTokens.any { it in setOf("zh", "chi", "zho", "cn", "chinese", "中文") } -> "zh" to "中文字幕"
            lowerTokens.any { it in setOf("en", "eng", "english", "英文", "英语") } -> "en" to "英文字幕"
            lowerTokens.any { it in setOf("ja", "jp", "jpn", "japanese", "日文", "日语") } -> "ja" to "日文字幕"
            lowerTokens.any { it in setOf("ko", "kr", "kor", "korean", "韩文", "韩语") } -> "ko" to "韩文字幕"
            lowerTokens.any { it in setOf("fr", "fra", "fre") } -> "fr" to "法文字幕"
            lowerTokens.any { it in setOf("de", "deu", "ger") } -> "de" to "德文字幕"
            lowerTokens.any { it in setOf("es", "spa") } -> "es" to "西班牙语字幕"
            else -> {
                val cleanTag = tokens.filterNot {
                    it.equals("default", ignoreCase = true) || it.equals("forced", ignoreCase = true)
                }.joinToString(" ").ifBlank { "外挂字幕" }
                "und" to cleanTag
            }
        }

        val finalTitle = if (isForced) "$baseTitle（强制）" else baseTitle
        return SubtitleLanguageMeta(
            languageCode = langCode,
            displayTitle = finalTitle,
            explicitDefault = explicitDefault
        )
    }

    private fun subtitlePriority(langCode: String): Int = when (langCode) {
        "zh-Hans" -> 100
        "zh" -> 95
        "zh-Hant" -> 90
        "en" -> 50
        "und" -> 40
        else -> 20
    }

    private fun extractEpisodeTitleHint(afterToken: String): String? {
        if (afterToken.isBlank()) return null
        var candidate = BRACKET_TAG_REGEX.replace(afterToken, " ").trim()
        RELEASE_CUTOFF_REGEX.find(candidate)?.let { match ->
            candidate = candidate.substring(0, match.range.first).trim()
        }
        val cleaned = cleanTitleFragment(candidate)
        return cleaned.takeIf { it.isNotEmpty() }
    }

    private fun cleanTitleFragment(raw: String): String {
        val replaced = raw
            .replace('.', ' ')
            .replace('_', ' ')
            .trim(' ', '-', '—', '–', '·')
        return MULTI_SPACE_REGEX.replace(replaced, " ").trim()
    }

    private fun parseSimpleChineseNumber(raw: String): Int? {
        val map = mapOf(
            '零' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
            '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9
        )
        if (raw == "十") return 10
        if (raw.length == 1) return map[raw[0]]
        if (raw.contains('十')) {
            val parts = raw.split('十')
            val tens = if (parts[0].isEmpty()) 1 else (map[parts[0][0]] ?: return null)
            val ones = if (parts.size > 1 && parts[1].isNotEmpty()) (map[parts[1][0]] ?: return null) else 0
            return tens * 10 + ones
        }
        return null
    }
}
