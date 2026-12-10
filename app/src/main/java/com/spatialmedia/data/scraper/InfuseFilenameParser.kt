package com.spatialmedia.data.scraper

import java.util.Locale

/**
 * Infuse 风格工业级确定性文件名与目录上下文解析器。
 *
 * 支持：
 * - 英文电影、中文电影、中英双语电影（含标题内数字如 2001 / Blade Runner 2049 / 1917）
 * - 美剧/英剧（S01E03、2x05、Season 02/05.mkv）
 * - 国剧/日韩剧/番剧（[ANi] 中/日双语 - 12、第05集、第二季第12集、EP16、[07]）
 * - 3D / VR180 / VR360 空间片源标识提取与噪声剥离
 * - 结合父目录 / 祖父目录上下文进行剧名、年份与季数推理
 */
object InfuseFilenameParser {

    private val VIDEO_EXTENSIONS = setOf(
        "mkv", "mp4", "avi", "mov", "m4v", "ts", "m2ts", "wmv",
        "flv", "webm", "iso", "rmvb", "mpg", "mpeg", "strm"
    )

    private val GENERIC_CONTAINER_DIRS = setOf(
        "movie", "movies", "film", "films", "cinema",
        "tv", "tvshow", "tvshows", "tv shows", "series", "show", "shows",
        "anime", "animation", "documentary", "documentaries",
        "video", "videos", "vr", "vr180", "vr360", "3d", "4k", "8k", "uhd",
        "download", "downloads", "media", "share", "public", "nas", "webdav",
        "bdmv", "stream", "video_ts", "playlist", "extras", "bonus",
        "电影", "电视剧", "剧集", "美剧", "英剧", "日剧", "韩剧", "国剧", "国产剧",
        "动漫", "番剧", "动画", "纪录片", "综艺", "视频", "合集", "片库", "影视",
        "高清", "蓝光", "原盘", "精选", "未分类"
    )

    private val GENERIC_FILENAMES = setOf(
        "movie", "video", "film", "index", "main", "stream", "feature", "sample", "trailer"
    )

    // 季目录正则：Season 02 / S04 / Series 1 / 第2季 / 第二季
    private val SEASON_DIR_REGEX = Regex(
        """^(?:season|series|s)\s*0*(\d{1,2})$|^第\s*([0-9]{1,2}|[一二三四五六七八九十]+)\s*[季部]$""",
        RegexOption.IGNORE_CASE
    )
    private val SPECIALS_DIR_REGEX = Regex(
        """^(?:specials?|sps?|ovas?|oads?|特典|特别篇|番外)$""",
        RegexOption.IGNORE_CASE
    )

    // 品质与空间格式徽章规则（按展示优先级排序）
    private val BADGE_RULES: List<Pair<String, Regex>> = listOf(
        "VR180" to Regex("""(?i)(?<![A-Za-z0-9])(?:vr[\s._-]?180|180x180|180[\s._-]?3dh|mkx200|fisheye190)(?![A-Za-z0-9])"""),
        "VR360" to Regex("""(?i)(?<![A-Za-z0-9])(?:vr[\s._-]?360|360x180|360[\s._-]?tb|360°)(?![A-Za-z0-9])"""),
        "3D" to Regex("""(?i)(?<![A-Za-z0-9])3d(?![A-Za-z0-9])"""),
        "HSBS" to Regex("""(?i)(?<![A-Za-z0-9])(?:h[\s._-]?sbs|half[\s._-]?sbs)(?![A-Za-z0-9])"""),
        "SBS" to Regex("""(?i)(?<![A-Za-z0-9])(?:f[\s._-]?sbs|full[\s._-]?sbs|sbs|3dh|lr)(?![A-Za-z0-9])"""),
        "HOU" to Regex("""(?i)(?<![A-Za-z0-9])(?:h[\s._-]?ou|half[\s._-]?ou|h[\s._-]?tb|half[\s._-]?tb)(?![A-Za-z0-9])"""),
        "OU" to Regex("""(?i)(?<![A-Za-z0-9])(?:ou|over[\s._-]?under|top[\s._-]?bottom|tab|3dv)(?![A-Za-z0-9])"""),
        "8K" to Regex("""(?i)(?<![A-Za-z0-9])(?:8k|4320p)(?![A-Za-z0-9])"""),
        "4K" to Regex("""(?i)(?<![A-Za-z0-9])(?:4k|2160p|uhd)(?![A-Za-z0-9])"""),
        "1080P" to Regex("""(?i)(?<![A-Za-z0-9])1080[pi](?![A-Za-z0-9])"""),
        "720P" to Regex("""(?i)(?<![A-Za-z0-9])720p(?![A-Za-z0-9])"""),
        "DV" to Regex("""(?i)(?<![A-Za-z0-9])(?:dv|dovi|dolby[\s._-]?vision)(?![A-Za-z0-9])|杜比视界"""),
        "HDR10+" to Regex("""(?i)(?<![A-Za-z0-9])hdr10(?:\+|plus)(?![A-Za-z0-9])"""),
        "HDR" to Regex("""(?i)(?<![A-Za-z0-9])(?:hdr10|hdr|hlg)(?![A-Za-z0-9])"""),
        "IMAX" to Regex("""(?i)(?<![A-Za-z0-9])imax(?![A-Za-z0-9])"""),
        "REMUX" to Regex("""(?i)(?<![A-Za-z0-9])(?:bd)?remux(?![A-Za-z0-9])|蓝光原盘|原盘"""),
        "BLURAY" to Regex("""(?i)(?<![A-Za-z0-9])(?:blu[\s._-]?ray|bdrip|brrip|bd)(?![A-Za-z0-9])|蓝光"""),
        "WEB-DL" to Regex("""(?i)(?<![A-Za-z0-9])web[\s._-]?dl(?![A-Za-z0-9])"""),
        "WEBRIP" to Regex("""(?i)(?<![A-Za-z0-9])webrip(?![A-Za-z0-9])"""),
        "ATMOS" to Regex("""(?i)(?<![A-Za-z0-9])atmos(?![A-Za-z0-9])|杜比全景声"""),
        "TRUEHD" to Regex("""(?i)(?<![A-Za-z0-9])truehd(?![A-Za-z0-9])"""),
        "DTS-HD" to Regex("""(?i)(?<![A-Za-z0-9])(?:dts[\s._-]?hd|dts[\s._-]?x|dtsx)(?![A-Za-z0-9])"""),
        "DDP" to Regex("""(?i)(?<![A-Za-z0-9])(?:ddp(?:\d(?:\.\d)?)?|dd\+(?:\d(?:\.\d)?)?|eac3)(?![A-Za-z0-9])"""),
        "HEVC" to Regex("""(?i)(?<![A-Za-z0-9])(?:hevc|h\.?265|x265)(?![A-Za-z0-9])"""),
        "AV1" to Regex("""(?i)(?<![A-Za-z0-9])av1(?![A-Za-z0-9])"""),
        "H264" to Regex("""(?i)(?<![A-Za-z0-9])(?:h\.?264|x264|avc)(?![A-Za-z0-9])"""),
        "60FPS" to Regex("""(?i)(?<![A-Za-z0-9])60fps(?![A-Za-z0-9])|60帧"""),
        "10BIT" to Regex("""(?i)(?<![A-Za-z0-9])(?:10[\s._-]?bit|hi10p)(?![A-Za-z0-9])""")
    )

    // 剧集模式（按明确程度从高到低）
    private val SXXEXX_REGEX = Regex(
        """(?i)(?<![A-Za-z0-9])S(\d{1,2})[\s._-]*E(\d{1,3})(?:[\s._-]*(?:E|-)?\d{1,3})?(?![A-Za-z0-9])"""
    )
    private val SEASON_EPISODE_WORD_REGEX = Regex(
        """(?i)(?<![A-Za-z0-9])Season[\s._-]*(\d{1,2})[\s._-]*(?:Episode|Ep|E)[\s._-]*(\d{1,3})(?![A-Za-z0-9])"""
    )
    private val X_EPISODE_REGEX = Regex(
        """(?i)(?<![A-Za-z0-9])(\d{1,2})x(\d{1,3})(?![A-Za-z0-9])"""
    )
    private val CN_SEASON_EPISODE_REGEX = Regex(
        """第\s*([0-9]{1,2}|[一二三四五六七八九十]+)\s*季[\s._-]*第\s*([0-9]{1,3}|[一二三四五六七八九十百零]+)\s*[集话話]"""
    )
    private val CN_EPISODE_ONLY_REGEX = Regex(
        """第\s*([0-9]{1,3}|[一二三四五六七八九十百零]+)\s*[集话話]"""
    )
    private val CN_SEASON_ONLY_REGEX = Regex(
        """第\s*([0-9]{1,2}|[一二三四五六七八九十]+)\s*季"""
    )
    private val EP_MARKER_REGEX = Regex(
        """(?i)(?<![A-Za-z0-9])(?:EP|E)(\d{1,3})(?:v\d)?(?![A-Za-z0-9])"""
    )
    private val SEASON_ONLY_REGEX = Regex(
        """(?i)(?<![A-Za-z0-9])(?:S(\d{1,2})|Season[\s._-]*(\d{1,2}))(?![A-Za-z0-9])"""
    )
    private val ANIME_DASH_EPISODE_REGEX = Regex(
        """\s+-\s+(\d{1,3})(?:v\d)?(?=\s|$|[\[\(【（])"""
    )
    private val BRACKET_EPISODE_REGEX = Regex(
        """[\[\【]\s*(?:EP|E)?(\d{1,3})(?:v\d)?\s*[\]\】]"""
    )
    private val LEADING_NUMERIC_EPISODE_REGEX = Regex(
        """^0*(\d{1,3})(?:v\d)?(?:[\s._-]|$)"""
    )

    // 前导与尾部括号噪声
    private val LEADING_BRACKET_TAG_REGEX = Regex("""^(?:[\[\【][^\]\】]{1,48}[\]\】]\s*)+""")
    private val TRAILING_BRACKET_TAG_REGEX = Regex("""(?:\s*[\[\【][^\]\】]{1,64}[\]\】])+$""")
    private val ANY_SQUARE_BRACKET_REGEX = Regex("""[\[\【][^\]\】]*[\]\】]""")

    // 年份模式
    private val PAREN_YEAR_REGEX = Regex("""[\(\（\[\【]\s*(19\d{2}|20[0-3]\d)\s*[\)\）\]\】]""")
    private val STANDALONE_YEAR_REGEX = Regex("""(?:^|[\s._-])(19\d{2}|20[0-3]\d)(?=$|[\s._-])""")

    // 技术截断边界标记（命中后截断其右侧所有技术/压制组标签）
    private val TECH_CUT_REGEX = Regex(
        """(?i)(?<![A-Za-z0-9])(?:""" +
            """4320p|2160p|1080p|1080i|720p|576p|480p|8k|4k|uhd|""" +
            """blu[\s._-]?ray|bdremux|bdrip|brrip|remux|web[\s._-]?dl|webrip|hdtv|dvdrip|hdrip|hdcam|tsrip|camrip|""" +
            """hdr10\+|hdr10plus|hdr10|hdr|hlg|dovi|dolby[\s._-]?vision|dv|""" +
            """hevc|h\.?265|x265|h\.?264|x264|avc|av1|vp9|xvid|divx|mpeg2|10bit|10-bit|8bit|hi10p|""" +
            """atmos|truehd|dts[\s._-]?hd|dts[\s._-]?x|dtsx|dts|ddp\d?\.?\d?|dd\+\d?\.?\d?|dd5\.?1|eac3|ac3|aac\d?\.?\d?|flac|lpcm|opus|mp3|""" +
            """vr[\s._-]?180|vr[\s._-]?360|180x180|360x180|360°|mkx200|fisheye190|""" +
            """hsbs|half[\s._-]?sbs|fsbs|full[\s._-]?sbs|sbs|hou|half[\s._-]?ou|over[\s._-]?under|top[\s._-]?bottom|3dh|3dv|3d|""" +
            """imax|remastered|repack|proper|unrated|extended|directors?[\s._-]?cut|theatrical|criterion|complete|""" +
            """60fps|120fps|24fps|amzn|dsnp|atvp|hmax|baha|nf[\s._-]web""" +
            """)(?![A-Za-z0-9])""" +
            """|(?:国粤双语|国日双语|国英双语|中英双语|简繁中字|简繁字幕|内封简繁|内封字幕|特效字幕|中文字幕|国语中字|粤语中字|国语|粤语|双语|中字|高码率|蓝光原盘|原盘|无删减|未删减|导演剪辑版|加长版|杜比视界|杜比全景声|60帧|蓝光)"""
    )

    // 压制组尾缀，如 -FLUX, -WiKi, -NTb
    private val RELEASE_GROUP_SUFFIX_REGEX = Regex("""-[A-Za-z0-9]{2,14}$""")

    // 明显相机/乱码命名检测
    private val CRYPTIC_TITLE_REGEX = Regex(
        """(?i)^(?:vid|img|dsc|mov|pxl|mvi|rec|cam|clip|video|file|sample)[\s._-]?\d{3,}(?:[\s._-]\d+)*$|^\d{5,}$|^[a-f0-9]{8,}$"""
    )

    private val CJK_CHAR_REGEX = Regex("""[\u4E00-\u9FFF\u3400-\u4DBF\u3040-\u30FF\uAC00-\uD7AF]""")
    private val LATIN_WORD_REGEX = Regex("""[A-Za-z]{2,}""")
    private val ROMAN_NUMERAL_ONLY_REGEX = Regex("""^(?:I|II|III|IV|V|VI|VII|VIII|IX|X|OVA|OAD|SP|TV|UC|EX|DX|M\d{1,2})$""")
    private val BILINGUAL_SLASH_REGEX = Regex("""\s+/\s+""")
    private val MULTI_WHITESPACE_REGEX = Regex("""\s{2,}""")
    private val BILINGUAL_SPLIT_REGEX = Regex("""\s+(?:/|\|)\s+""")
    private val RESOLUTION_NUMBERS = setOf(240, 360, 480, 576, 720, 1080, 2160, 4320, 264, 265)

    /**
     * 解析单个媒体路径或文件名，返回清洗后的片名、年份、季集、品质徽章与置信度。
     *
     * @param pathOrFilename 相对路径、绝对路径或纯文件名（兼容 `/` 与 `\`）。
     */
    fun parse(pathOrFilename: String): ParsedMediaFilename {
        // 先保护文件名中以空白包围的双语斜杠（如 `卧虎藏龙 / Crouching Tiger...`），避免误当路径分隔符切分
        val normalizedPath = pathOrFilename.trim()
            .replace('\\', '/')
            .replace(BILINGUAL_SLASH_REGEX, " | ")
        val segments = normalizedPath.split('/').filter { it.isNotBlank() }
        val rawFilename = segments.lastOrNull().orEmpty()
        if (rawFilename.isBlank()) {
            return ParsedMediaFilename(cleanTitle = "", confidence = 0f, rawFilename = "")
        }

        val dirSegments = if (segments.size > 1) segments.dropLast(1) else emptyList()
        val stem = stripVideoExtension(rawFilename)

        // 1. 提取品质徽章（优先文件名，辅以目录标签）
        val badges = extractBadges(stem)

        // 2. 分析目录上下文（季目录 + 剧名/片名父目录）
        val dirContext = parseDirectoryContext(dirSegments)

        // 3. 检测并提取文件名中的季/集信息与有效前缀
        val tvExtract = extractTvInfo(stem, dirContext)

        // 4. 在保留候选片名区域中提取年份与剥离技术标签
        var working = tvExtract.titleSegment
        val hadTrailingBrackets = TRAILING_BRACKET_TAG_REGEX.containsMatchIn(working)
        val hadLeadingOrTrailingBrackets =
            LEADING_BRACKET_TAG_REGEX.containsMatchIn(working) || hadTrailingBrackets

        // 先去除前导字幕组/站点方括号，例如 [ANi]、[LoliHouse]、[电影天堂...]
        working = working.replace(LEADING_BRACKET_TAG_REGEX, "")

        // 在剥离尾部括号前先检查圆括号/方括号里的年份，例如 Inception (2010) [BluRay 1080p]
        val parenYearExtract = extractParenthesizedYear(working)
        working = parenYearExtract.remaining
        var detectedYear = parenYearExtract.year

        // 去掉尾部方括号标签，例如 [1080P][Baha][CHT] / [BluRay 1080p]
        working = working.replace(TRAILING_BRACKET_TAG_REGEX, "")
        // 清理中间残留方括号技术块（如 [WebRip][1080p]）
        working = working.replace(ANY_SQUARE_BRACKET_REGEX, " ")

        // 检测技术标记截断点（分辨率、编码、HDR、3D/VR、国语中字等）
        val techMatch = TECH_CUT_REGEX.find(working)
        val strippedTechTags = techMatch != null || badges.isNotEmpty() || hadLeadingOrTrailingBrackets
        if (techMatch != null) {
            working = working.substring(0, techMatch.range.first)
        }

        // 如果还没有年份，从剩余片名里提取独立四位年份（保护如 2001/1917/2049/请回答1988 等片名数字）
        if (detectedYear == null) {
            val standaloneYearExtract = extractStandaloneYear(working)
            working = standaloneYearExtract.remaining
            detectedYear = standaloneYearExtract.year
        }

        // 清理末尾残留的季数标记（例如 `庆余年.第二季` -> `庆余年`，季数已记录）
        var season = tvExtract.season ?: dirContext.season
        val cnSeasonInTitle = CN_SEASON_ONLY_REGEX.find(working)
        if (cnSeasonInTitle != null) {
            val parsedSeason = parseChineseOrArabicInt(cnSeasonInTitle.groupValues[1])
            if (parsedSeason != null) {
                if (season == null) season = parsedSeason
                working = working.substring(0, cnSeasonInTitle.range.first)
            }
        }

        // 剥离尾部压制组（仅当尾部尚未被技术标签/年份/剧集标记/括号切掉且前面仍有片名主体）
        val strippedWorking = working.trim()
        val tailUntouched = techMatch == null &&
            detectedYear == null &&
            tvExtract.titleSegment.length == stem.length &&
            cnSeasonInTitle == null &&
            !hadTrailingBrackets
        if (tailUntouched && RELEASE_GROUP_SUFFIX_REGEX.containsMatchIn(strippedWorking)) {
            val withoutGroup = strippedWorking.replace(RELEASE_GROUP_SUFFIX_REGEX, "").trim()
            if (withoutGroup.any { it == '.' || it == '_' || it == ' ' }) {
                working = withoutGroup
            }
        }

        // 5. 规范化分隔符并拆分双语片名
        val normalizedCandidate = normalizeTitleText(working)
        var (primaryTitle, secondaryTitle) = splitBilingualTitle(normalizedCandidate)

        // 6. 若文件名本身缺少片名（如 EP16.mkv / 01.mkv / movie.mkv），回退到父/祖父目录
        val isTvShow = tvExtract.isTvShow || dirContext.season != null
        var usedParentTitle = false
        var parentConfirmed = false
        val parentTitleHint = dirContext.titleHint

        if (isGenericOrEmptyTitle(primaryTitle, allowShortNumericMovie = detectedYear != null && !isTvShow) && !parentTitleHint.isNullOrBlank()) {
            val (pPrimary, pSecondary) = splitBilingualTitle(parentTitleHint)
            primaryTitle = pPrimary
            if (secondaryTitle == null) secondaryTitle = pSecondary
            usedParentTitle = true
            parentConfirmed = true
        } else if (!parentTitleHint.isNullOrBlank()) {
            val normPrimary = normalizeForComparison(primaryTitle)
            val normParent = normalizeForComparison(parentTitleHint)
            if (normPrimary.isNotEmpty() && (normParent.contains(normPrimary) || normPrimary.contains(normParent))) {
                parentConfirmed = true
            }
        }

        if (detectedYear == null && dirContext.yearHint != null) {
            detectedYear = dirContext.yearHint
        }

        val episode = tvExtract.episode
        val finalSeason = when {
            season != null -> season
            episode != null && isTvShow -> 1
            else -> null
        }

        // 如果仍为空（极端情况），用清洗后的 stem 兜底
        if (primaryTitle.isBlank()) {
            primaryTitle = normalizeTitleText(stem)
        }

        // 7. 综合置信度评分（0f..1f）
        val confidence = computeConfidence(
            cleanTitle = primaryTitle,
            secondaryTitle = secondaryTitle,
            year = detectedYear,
            season = finalSeason,
            episode = episode,
            isTvShow = isTvShow,
            strippedTechTags = strippedTechTags,
            badges = badges,
            parentConfirmed = parentConfirmed,
            usedParentTitle = usedParentTitle
        )

        return ParsedMediaFilename(
            cleanTitle = primaryTitle,
            secondaryTitle = secondaryTitle,
            year = detectedYear,
            season = finalSeason,
            episode = episode,
            isTvShowHint = isTvShow,
            mediaBadges = badges,
            confidence = confidence,
            rawFilename = rawFilename,
            parentDirectoryHint = parentTitleHint
        )
    }

    private fun stripVideoExtension(filename: String): String {
        var current = filename
        val lastDot = current.lastIndexOf('.')
        if (lastDot <= 0 || lastDot == current.length - 1) return current
        val ext = current.substring(lastDot + 1).lowercase(Locale.ROOT)
        if (ext in VIDEO_EXTENSIONS) {
            current = current.substring(0, lastDot)
            // 兼容 MoviePilot / AList / CloudDrive 双扩展名 STRM（如 Movie.2024.2160p.mkv.strm）
            if (ext == "strm") {
                val innerDot = current.lastIndexOf('.')
                if (innerDot > 0 && innerDot < current.length - 1) {
                    val innerExt = current.substring(innerDot + 1).lowercase(Locale.ROOT)
                    if (innerExt in VIDEO_EXTENSIONS && innerExt != "strm") {
                        current = current.substring(0, innerDot)
                    }
                }
            }
        }
        return current
    }

    private fun extractBadges(text: String): List<String> {
        val found = linkedSetOf<String>()
        for ((badge, regex) in BADGE_RULES) {
            if (regex.containsMatchIn(text)) {
                // 避免冗余叠加：已有 HSBS 不再加 SBS；已有 HOU 不再加 OU；已有 HDR10+ 不再加 HDR
                if (badge == "SBS" && "HSBS" in found) continue
                if (badge == "OU" && "HOU" in found) continue
                if (badge == "HDR" && "HDR10+" in found) continue
                if (badge == "4K" && "8K" in found) continue
                found.add(badge)
            }
        }
        return found.toList()
    }

    private data class DirectoryContext(
        val season: Int? = null,
        val titleHint: String? = null,
        val yearHint: Int? = null
    )

    private fun parseDirectoryContext(dirSegments: List<String>): DirectoryContext {
        if (dirSegments.isEmpty()) return DirectoryContext()

        var season: Int? = null
        var titleCandidateRaw: String? = null

        // 从最内层目录向外回溯，最多看 3 层
        val reversed = dirSegments.asReversed().take(3)
        for (dir in reversed) {
            val trimmed = dir.trim()
            val lower = trimmed.lowercase(Locale.ROOT)
            if (lower in GENERIC_CONTAINER_DIRS) continue

            val seasonMatch = SEASON_DIR_REGEX.matchEntire(trimmed)
            if (seasonMatch != null) {
                val numStr = seasonMatch.groupValues[1].ifBlank { seasonMatch.groupValues[2] }
                season = parseChineseOrArabicInt(numStr)
                continue
            }
            if (SPECIALS_DIR_REGEX.matchEntire(trimmed) != null) {
                season = 0
                continue
            }

            if (titleCandidateRaw == null) {
                titleCandidateRaw = trimmed
                break
            }
        }

        if (titleCandidateRaw == null) {
            return DirectoryContext(season = season)
        }

        var cleanedDir = titleCandidateRaw.replace(LEADING_BRACKET_TAG_REGEX, "")
        val parenYear = extractParenthesizedYear(cleanedDir)
        cleanedDir = parenYear.remaining
        var yearHint = parenYear.year

        cleanedDir = cleanedDir.replace(TRAILING_BRACKET_TAG_REGEX, "")
        cleanedDir = cleanedDir.replace(ANY_SQUARE_BRACKET_REGEX, " ")

        if (season == null) {
            SEASON_ONLY_REGEX.find(cleanedDir)?.let { match ->
                val s = (match.groupValues[1].ifBlank { match.groupValues[2] }).toIntOrNull()
                if (s != null) {
                    season = s
                    cleanedDir = cleanedDir.substring(0, match.range.first)
                }
            } ?: CN_SEASON_ONLY_REGEX.find(cleanedDir)?.let { match ->
                val s = parseChineseOrArabicInt(match.groupValues[1])
                if (s != null) {
                    season = s
                    cleanedDir = cleanedDir.substring(0, match.range.first)
                }
            }
        }

        val techMatch = TECH_CUT_REGEX.find(cleanedDir)
        if (techMatch != null) {
            cleanedDir = cleanedDir.substring(0, techMatch.range.first)
        }
        if (yearHint == null) {
            val standaloneYear = extractStandaloneYear(cleanedDir)
            cleanedDir = standaloneYear.remaining
            yearHint = standaloneYear.year
        }
        val titleHint = normalizeTitleText(cleanedDir).takeIf { it.isNotBlank() }
        return DirectoryContext(season = season, titleHint = titleHint, yearHint = yearHint)
    }

    private data class TvExtractResult(
        val titleSegment: String,
        val season: Int? = null,
        val episode: Int? = null,
        val isTvShow: Boolean = false
    )

    private fun extractTvInfo(stem: String, dirContext: DirectoryContext): TvExtractResult {
        // 1. S01E03
        SXXEXX_REGEX.find(stem)?.let { match ->
            return TvExtractResult(
                titleSegment = stem.substring(0, match.range.first),
                season = match.groupValues[1].toIntOrNull(),
                episode = match.groupValues[2].toIntOrNull(),
                isTvShow = true
            )
        }

        // 2. Season 01 Episode 03
        SEASON_EPISODE_WORD_REGEX.find(stem)?.let { match ->
            return TvExtractResult(
                titleSegment = stem.substring(0, match.range.first),
                season = match.groupValues[1].toIntOrNull(),
                episode = match.groupValues[2].toIntOrNull(),
                isTvShow = true
            )
        }

        // 3. 2x05
        X_EPISODE_REGEX.find(stem)?.let { match ->
            val seasonNum = match.groupValues[1].toIntOrNull()
            val epNum = match.groupValues[2].toIntOrNull()
            if (seasonNum != null && epNum != null && seasonNum <= 50) {
                return TvExtractResult(
                    titleSegment = stem.substring(0, match.range.first),
                    season = seasonNum,
                    episode = epNum,
                    isTvShow = true
                )
            }
        }

        // 4. 第2季第05集 / 第二季第十二话
        CN_SEASON_EPISODE_REGEX.find(stem)?.let { match ->
            return TvExtractResult(
                titleSegment = stem.substring(0, match.range.first),
                season = parseChineseOrArabicInt(match.groupValues[1]),
                episode = parseChineseOrArabicInt(match.groupValues[2]),
                isTvShow = true
            )
        }

        // 5. 第05集 / 第十二话
        CN_EPISODE_ONLY_REGEX.find(stem)?.let { match ->
            val before = stem.substring(0, match.range.first)
            val seasonInBefore = CN_SEASON_ONLY_REGEX.find(before)?.let {
                parseChineseOrArabicInt(it.groupValues[1])
            }
            return TvExtractResult(
                titleSegment = before,
                season = seasonInBefore ?: dirContext.season,
                episode = parseChineseOrArabicInt(match.groupValues[1]),
                isTvShow = true
            )
        }

        // 6. EP16 / E08
        EP_MARKER_REGEX.find(stem)?.let { match ->
            val before = stem.substring(0, match.range.first)
            val seasonInBefore = SEASON_ONLY_REGEX.find(before)?.let {
                (it.groupValues[1].ifBlank { it.groupValues[2] }).toIntOrNull()
            }
            val cleanedBefore = if (seasonInBefore != null) {
                SEASON_ONLY_REGEX.find(before)?.let { before.substring(0, it.range.first) } ?: before
            } else {
                before
            }
            return TvExtractResult(
                titleSegment = cleanedBefore,
                season = seasonInBefore ?: dirContext.season,
                episode = match.groupValues[1].toIntOrNull(),
                isTvShow = true
            )
        }

        // 7. 番剧横杠集数：`[ANi] 葬送的芙莉莲 / Sousou no Frieren - 12 [1080P]`
        val dashMatches = ANIME_DASH_EPISODE_REGEX.findAll(stem).toList()
        for (match in dashMatches.asReversed()) {
            val ep = match.groupValues[1].toIntOrNull() ?: continue
            if (ep in 0..999 && ep !in RESOLUTION_NUMBERS) {
                return TvExtractResult(
                    titleSegment = stem.substring(0, match.range.first),
                    season = dirContext.season,
                    episode = ep,
                    isTvShow = true
                )
            }
        }

        // 8. 番剧方括号集数：`[SweetSub] 间谍过家家 / SPY x FAMILY [07][1080p]`
        val bracketMatches = BRACKET_EPISODE_REGEX.findAll(stem).toList()
        for (match in bracketMatches) {
            if (match.range.first == 0) continue // 跳过开头字幕组编号
            val ep = match.groupValues[1].toIntOrNull() ?: continue
            if (ep in 0..999 && ep !in RESOLUTION_NUMBERS) {
                return TvExtractResult(
                    titleSegment = stem.substring(0, match.range.first),
                    season = dirContext.season,
                    episode = ep,
                    isTvShow = true
                )
            }
        }

        // 9. 位于季目录内的纯数字/前导数字集数：`Sherlock/Season 1/01.A.Study.in.Pink.mkv`
        if (dirContext.season != null) {
            LEADING_NUMERIC_EPISODE_REGEX.find(stem)?.let { match ->
                val ep = match.groupValues[1].toIntOrNull()
                if (ep != null && ep in 0..999 && ep !in RESOLUTION_NUMBERS) {
                    return TvExtractResult(
                        titleSegment = "",
                        season = dirContext.season,
                        episode = ep,
                        isTvShow = true
                    )
                }
            }
        }

        // 10. 仅含季数标记（整季包或单季合集）
        SEASON_ONLY_REGEX.find(stem)?.let { match ->
            val seasonNum = (match.groupValues[1].ifBlank { match.groupValues[2] }).toIntOrNull()
            if (seasonNum != null) {
                return TvExtractResult(
                    titleSegment = stem.substring(0, match.range.first),
                    season = seasonNum,
                    episode = null,
                    isTvShow = true
                )
            }
        }

        return TvExtractResult(
            titleSegment = stem,
            season = dirContext.season,
            episode = null,
            isTvShow = dirContext.season != null
        )
    }

    private data class YearExtractResult(
        val remaining: String,
        val year: Int?
    )

    private fun extractParenthesizedYear(input: String): YearExtractResult {
        val matches = PAREN_YEAR_REGEX.findAll(input).toList()
        if (matches.isEmpty()) return YearExtractResult(input, null)

        // 从后向前查找最后一个前面还有片名的括号年份
        for (match in matches.asReversed()) {
            val year = match.groupValues[1].toIntOrNull() ?: continue
            if (year !in 1900..2035) continue
            val before = input.substring(0, match.range.first).trim()
            if (before.isNotEmpty()) {
                return YearExtractResult(before, year)
            }
        }
        return YearExtractResult(input, null)
    }

    private fun extractStandaloneYear(input: String): YearExtractResult {
        val matches = STANDALONE_YEAR_REGEX.findAll(input).toList()
        if (matches.isEmpty()) return YearExtractResult(input, null)

        // 从后向前挑选最后一个有效发行年份（保护 2001/1917/2012/Blade Runner 2049 等标题年份）
        for (match in matches.asReversed()) {
            val yearStr = match.groupValues[1]
            val year = yearStr.toIntOrNull() ?: continue
            if (year !in 1900..2035) continue

            // 计算 yearStr 本身的起始索引（跳过前导分隔符）
            val yearStart = match.groups[1]?.range?.first ?: match.range.first
            val before = input.substring(0, yearStart).trim(' ', '.', '_', '-')
            if (before.isEmpty()) continue

            // 特殊保护：双语片名中如果中文片名已包含该四位数字（例如 `请回答1988.Reply.1988`），
            // 则英文侧末尾的 1988 是片名本身，不是发行年份。
            if (CJK_CHAR_REGEX.containsMatchIn(before) && before.contains(yearStr)) {
                continue
            }

            return YearExtractResult(before, year)
        }
        return YearExtractResult(input, null)
    }

    private fun normalizeTitleText(raw: String): String {
        if (raw.isBlank()) return ""
        return raw
            .replace('.', ' ')
            .replace('_', ' ')
            .replace(MULTI_WHITESPACE_REGEX, " ")
            .trim(' ', '-', '.', '_', '/', '|', ':', '：', '·')
            .trim()
    }

    private fun splitBilingualTitle(title: String): Pair<String, String?> {
        if (title.isBlank()) return "" to null

        // 情况 A：显式 `/` 或 ` | ` 分隔的双语标题，例如 `葬送的芙莉莲 / Sousou no Frieren`
        val explicitParts = title.split(BILINGUAL_SPLIT_REGEX)
            .map { it.trim(' ', '-', '.', '_') }
            .filter { it.isNotBlank() }

        if (explicitParts.size >= 2) {
            val cjkPart = explicitParts.firstOrNull { CJK_CHAR_REGEX.containsMatchIn(it) }
            val latinPart = explicitParts.firstOrNull { !CJK_CHAR_REGEX.containsMatchIn(it) && LATIN_WORD_REGEX.containsMatchIn(it) }
            return if (cjkPart != null && latinPart != null) {
                cjkPart to latinPart
            } else {
                explicitParts[0] to explicitParts[1]
            }
        }

        // 情况 B：无斜杠的紧邻中英双语，例如 `流浪地球2 The Wandering Earth II`
        if (CJK_CHAR_REGEX.containsMatchIn(title)) {
            val tokens = title.split(' ').filter { it.isNotBlank() }
            if (tokens.size >= 2) {
                var lastCjkIndex = -1
                for (i in tokens.indices) {
                    if (CJK_CHAR_REGEX.containsMatchIn(tokens[i])) {
                        lastCjkIndex = i
                    }
                }
                if (lastCjkIndex >= 0 && lastCjkIndex < tokens.lastIndex) {
                    val leftPart = tokens.subList(0, lastCjkIndex + 1).joinToString(" ").trim(' ', '-')
                    val rightPart = tokens.subList(lastCjkIndex + 1, tokens.size).joinToString(" ").trim(' ', '-')
                    val latinLettersCount = rightPart.count { it in 'A'..'Z' || it in 'a'..'z' }
                    val rightWordCount = rightPart.split(' ').count { it.isNotBlank() }
                    val isSubstantialLatinTitle =
                        !ROMAN_NUMERAL_ONLY_REGEX.matches(rightPart.uppercase(Locale.ROOT)) &&
                            (rightWordCount >= 2 || latinLettersCount >= 4)

                    if (leftPart.isNotBlank() && isSubstantialLatinTitle) {
                        return leftPart to rightPart
                    }
                }
            }
        }

        return title to null
    }

    private fun isGenericOrEmptyTitle(title: String, allowShortNumericMovie: Boolean = false): Boolean {
        if (title.isBlank()) return true
        val lower = title.lowercase(Locale.ROOT).trim()
        if (lower in GENERIC_FILENAMES) return true
        if (!allowShortNumericMovie && lower.all { it.isDigit() }) return true
        return false
    }

    private fun computeConfidence(
        cleanTitle: String,
        secondaryTitle: String?,
        year: Int?,
        season: Int?,
        episode: Int?,
        isTvShow: Boolean,
        strippedTechTags: Boolean,
        badges: List<String>,
        parentConfirmed: Boolean,
        usedParentTitle: Boolean
    ): Float {
        if (cleanTitle.isBlank()) return 0f
        if (CRYPTIC_TITLE_REGEX.matches(cleanTitle)) return 0.25f

        val isVeryShortNonCjk = !CJK_CHAR_REGEX.containsMatchIn(cleanTitle) &&
            cleanTitle.count { it.isLetterOrDigit() } <= 2

        var score = if (isVeryShortNonCjk) 0.35f else 0.55f

        if (year != null) score += 0.25f
        if (season != null && episode != null) {
            score += 0.25f
        } else if (episode != null || isTvShow) {
            score += 0.16f
        }
        if (strippedTechTags) score += 0.10f
        if (!secondaryTitle.isNullOrBlank()) score += 0.08f
        if (parentConfirmed || usedParentTitle) score += 0.07f

        // 纯 VR180/VR360 实拍视频（无年份、无剧集号）往往非 TMDB 影视条目，适当下调置信度
        val isVrClip = ("VR180" in badges || "VR360" in badges) && year == null && !isTvShow
        if (isVrClip) {
            score -= 0.10f
        }

        return score.coerceIn(0f, 1f)
    }

    private fun normalizeForComparison(text: String): String {
        return text.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() || CJK_CHAR_REGEX.matches(it.toString()) }
    }

    /**
     * 解析阿拉伯数字或常见中文数字（支持一至九十九、一百二十等剧集/季数表达）。
     */
    internal fun parseChineseOrArabicInt(raw: String): Int? {
        val trimmed = raw.trim()
        trimmed.toIntOrNull()?.let { return it }
        if (trimmed.isEmpty()) return null

        val digits = mapOf(
            '零' to 0, '〇' to 0,
            '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
            '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9
        )
        var total = 0
        var current = 0
        for (ch in trimmed) {
            when {
                ch in digits -> current = digits.getValue(ch)
                ch == '十' -> {
                    total += (if (current == 0) 1 else current) * 10
                    current = 0
                }
                ch == '百' -> {
                    total += (if (current == 0) 1 else current) * 100
                    current = 0
                }
                else -> return null
            }
        }
        val result = total + current
        return result.takeIf { it > 0 }
    }
}
