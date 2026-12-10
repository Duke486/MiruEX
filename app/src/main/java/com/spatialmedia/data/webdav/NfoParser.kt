package com.spatialmedia.data.webdav

import kotlinx.serialization.Serializable
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException
import java.io.StringReader
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.xml.parsers.DocumentBuilderFactory

@Serializable
enum class NfoType {
    MOVIE,
    TVSHOW,
    EPISODE,
    UNKNOWN
}

@Serializable
data class NfoMetadata(
    val type: NfoType = NfoType.UNKNOWN,
    val title: String? = null,
    val originalTitle: String? = null,
    val plot: String? = null,
    val year: Int? = null,
    val rating: Float? = null,
    val genres: List<String> = emptyList(),
    val tmdbId: String? = null,
    val imdbId: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val runtimeMinutes: Int? = null,
    val showTitle: String? = null,
    val posterUrl: String? = null,
    val backdropUrl: String? = null
) {
    val isEmpty: Boolean
        get() = title.isNullOrBlank() &&
            originalTitle.isNullOrBlank() &&
            plot.isNullOrBlank() &&
            year == null &&
            rating == null &&
            genres.isEmpty() &&
            tmdbId.isNullOrBlank() &&
            season == null &&
            episode == null &&
            posterUrl.isNullOrBlank() &&
            backdropUrl.isNullOrBlank()
}

/**
 * Fault-tolerant parser for Kodi / Emby / TinyMediaManager `.nfo` XML files.
 * Supports `<movie>`, `<tvshow>`, and `<episodedetails>`, sanitizes illegal XML control
 * characters and unescaped ampersands, and gracefully falls back to regex tag extraction
 * when encountering truncated or malformed XML.
 */
object NfoParser {

    private val ILLEGAL_XML_CHARS = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\uFFFE\\uFFFF]")
    private val BARE_AMPERSAND = Regex("&(?!(?:amp|lt|gt|quot|apos|#\\d+|#x[0-9a-fA-F]+);)")
    private val CDATA_SEGMENT_REGEX = Regex("""<!\[CDATA\[[\s\S]*?]]>""")
    private val YEAR_REGEX = Regex("\\b(18\\d{2}|19\\d{2}|20\\d{2}|21\\d{2})\\b")
    private val INT_REGEX = Regex("-?\\d+")
    private val FLOAT_REGEX = Regex("\\d+(?:\\.\\d+)?")
    private val ROOT_BLOCK_REGEX = Regex(
        pattern = "<(movie|tvshow|episodedetails)\\b[^>]*>[\\s\\S]*?</\\1>",
        option = RegexOption.IGNORE_CASE
    )
    private val ROOT_OPEN_TAG_REGEX = Regex(
        pattern = "<(movie|tvshow|episodedetails)\\b",
        option = RegexOption.IGNORE_CASE
    )
    private val UNIQUE_ID_REGEX = Regex(
        pattern = "<uniqueid\\b([^>]*)>([\\s\\S]*?)</uniqueid>",
        option = RegexOption.IGNORE_CASE
    )
    private val RATINGS_BLOCK_REGEX = Regex(
        pattern = "<ratings\\b[^>]*>([\\s\\S]*?)</ratings>",
        option = RegexOption.IGNORE_CASE
    )
    private val RATING_ITEM_REGEX = Regex(
        pattern = "<rating\\b([^>]*)>([\\s\\S]*?)</rating>",
        option = RegexOption.IGNORE_CASE
    )
    private val FANART_BLOCK_REGEX = Regex(
        pattern = "<fanart\\b[^>]*>([\\s\\S]*?)</fanart>",
        option = RegexOption.IGNORE_CASE
    )
    private val THUMB_TAG_REGEX = Regex(
        pattern = "<thumb\\b([^>]*)>([\\s\\S]*?)</thumb>",
        option = RegexOption.IGNORE_CASE
    )
    private val NUMERIC_ENTITY_DEC = Regex("&#(\\d+);")
    private val NUMERIC_ENTITY_HEX = Regex("&#x([0-9a-fA-F]+);", RegexOption.IGNORE_CASE)

    private data class TagRegexPair(
        val closed: Regex,
        val openOnly: Regex
    )

    private val tagRegexCache = ConcurrentHashMap<String, TagRegexPair>()

    private val DOCUMENT_BUILDER_FACTORY: ThreadLocal<DocumentBuilderFactory> =
        ThreadLocal.withInitial {
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                isCoalescing = true
                isIgnoringComments = true
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
                runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
                runCatching { isXIncludeAware = false }
                runCatching { isExpandEntityReferences = false }
            }
        }

    private val STRICT_ERROR_HANDLER = object : ErrorHandler {
        override fun warning(exception: SAXParseException) = Unit
        override fun error(exception: SAXParseException) = throw exception
        override fun fatalError(exception: SAXParseException) = throw exception
    }

    private fun tagRegexFor(tag: String): TagRegexPair {
        val key = tag.lowercase(Locale.ROOT)
        return tagRegexCache.computeIfAbsent(key) { t ->
            TagRegexPair(
                closed = Regex(
                    pattern = "<$t\\b[^>]*>([\\s\\S]*?)</$t>",
                    option = RegexOption.IGNORE_CASE
                ),
                openOnly = Regex(
                    pattern = "<$t\\b[^>]*>([^<]+)",
                    option = RegexOption.IGNORE_CASE
                )
            )
        }
    }

    fun parse(rawContent: String?): NfoMetadata? {
        if (rawContent.isNullOrBlank()) return null

        val cleaned = sanitizeXml(rawContent)
        if (cleaned.isBlank()) return null

        parseWithDom(cleaned)?.let { return it }

        val extractedBlock = ROOT_BLOCK_REGEX.find(cleaned)?.value
        if (extractedBlock != null && extractedBlock != cleaned) {
            parseWithDom(extractedBlock)?.let { return it }
        }

        return parseFallbackRegex(cleaned)
    }

    internal fun sanitizeXml(raw: String): String {
        var text = raw.removePrefix("\uFEFF").trim()
        val firstTagIndex = text.indexOf('<')
        if (firstTagIndex > 0) {
            text = text.substring(firstTagIndex)
        }
        text = ILLEGAL_XML_CHARS.replace(text, "")
        text = escapeBareAmpersandsOutsideCdata(text)
        return text.trim()
    }

    private fun escapeBareAmpersandsOutsideCdata(text: String): String {
        if (!text.contains("<![CDATA[")) {
            return BARE_AMPERSAND.replace(text, "&amp;")
        }
        val sb = StringBuilder(text.length + 16)
        var lastIndex = 0
        for (match in CDATA_SEGMENT_REGEX.findAll(text)) {
            if (match.range.first > lastIndex) {
                sb.append(BARE_AMPERSAND.replace(text.substring(lastIndex, match.range.first), "&amp;"))
            }
            sb.append(match.value)
            lastIndex = match.range.last + 1
        }
        if (lastIndex < text.length) {
            sb.append(BARE_AMPERSAND.replace(text.substring(lastIndex), "&amp;"))
        }
        return sb.toString()
    }

    private fun parseWithDom(xml: String): NfoMetadata? {
        return try {
            val builder = requireNotNull(DOCUMENT_BUILDER_FACTORY.get()).newDocumentBuilder().apply {
                setErrorHandler(STRICT_ERROR_HANDLER)
            }
            val doc = builder.parse(InputSource(StringReader(xml)))
            val root = doc.documentElement ?: return null

            val type = when (root.tagName.lowercase()) {
                "movie" -> NfoType.MOVIE
                "tvshow" -> NfoType.TVSHOW
                "episodedetails" -> NfoType.EPISODE
                else -> NfoType.UNKNOWN
            }

            val title = firstDirectChildText(root, "title")
            val originalTitle = firstDirectChildText(root, "originaltitle")
            val plot = firstDirectChildText(root, "plot")
                ?: firstDirectChildText(root, "outline")
            val year = parseYear(
                firstDirectChildText(root, "year")
                    ?: firstDirectChildText(root, "premiered")
                    ?: firstDirectChildText(root, "aired")
                    ?: firstDirectChildText(root, "releasedate")
            )
            val rating = parseDomRating(root)
            val genres = extractGenres(allDirectChildTexts(root, "genre"))
            val (tmdbId, imdbId) = parseDomIds(root)
            val season = parseInt(firstDirectChildText(root, "season"))
            val episode = parseInt(firstDirectChildText(root, "episode"))
            val runtimeMinutes = parseRuntimeMinutes(firstDirectChildText(root, "runtime"))
            val showTitle = firstDirectChildText(root, "showtitle")
            val (posterUrl, backdropUrl) = parseDomArtwork(root, type)

            val metadata = NfoMetadata(
                type = type,
                title = title,
                originalTitle = originalTitle,
                plot = plot,
                year = year,
                rating = rating,
                genres = genres,
                tmdbId = tmdbId,
                imdbId = imdbId,
                season = season,
                episode = episode,
                runtimeMinutes = runtimeMinutes,
                showTitle = showTitle,
                posterUrl = posterUrl,
                backdropUrl = backdropUrl
            )
            if (metadata.isEmpty && metadata.type == NfoType.UNKNOWN) null else metadata
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseDomRating(root: Element): Float? {
        val ratingsContainer = firstDirectChildElement(root, "ratings")
        if (ratingsContainer != null) {
            val ratingElements = directChildElements(ratingsContainer, "rating")
            val preferred = ratingElements.firstOrNull {
                it.getAttribute("default").equals("true", ignoreCase = true)
            } ?: ratingElements.firstOrNull()
            val nestedValue = preferred?.let { firstDirectChildText(it, "value") }
            parseRating(nestedValue)?.let { return it }
        }
        return parseRating(firstDirectChildText(root, "rating"))
    }

    private fun parseDomIds(root: Element): Pair<String?, String?> {
        var tmdbId = firstDirectChildText(root, "tmdbid")
        var imdbId = firstDirectChildText(root, "imdbid")
        val uniqueIds = directChildElements(root, "uniqueid")
        for (el in uniqueIds) {
            val idType = el.getAttribute("type").lowercase()
            val value = el.textContent?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            when (idType) {
                "tmdb" -> if (tmdbId == null) tmdbId = value
                "imdb" -> if (imdbId == null) imdbId = value
            }
        }
        return tmdbId to imdbId
    }

    private fun parseDomArtwork(root: Element, type: NfoType): Pair<String?, String?> {
        val directThumbs = directChildElements(root, "thumb")
        var posterUrl: String? = null
        var fallbackThumb: String? = null
        var backdropUrl: String? = null

        for (el in directThumbs) {
            val value = sanitizeArtworkValue(el.textContent) ?: continue
            val aspect = el.getAttribute("aspect").trim().lowercase()
            when {
                aspect == "poster" && posterUrl == null -> posterUrl = value
                aspect in setOf("fanart", "backdrop", "landscape") && backdropUrl == null -> backdropUrl = value
                aspect.isEmpty() && fallbackThumb == null -> fallbackThumb = value
                type == NfoType.EPISODE && aspect == "thumb" && posterUrl == null -> posterUrl = value
            }
        }

        if (backdropUrl == null) {
            val fanartEl = firstDirectChildElement(root, "fanart")
            if (fanartEl != null) {
                backdropUrl = directChildElements(fanartEl, "thumb")
                    .firstNotNullOfOrNull { sanitizeArtworkValue(it.textContent) }
                    ?: sanitizeArtworkValue(fanartEl.textContent)
            }
        }

        return (posterUrl ?: fallbackThumb) to backdropUrl
    }

    private fun sanitizeArtworkValue(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        // 过滤明显包含子标签文本或换行的异常值
        if (trimmed.contains('\n') || trimmed.contains('\r') || trimmed.contains('<')) return null
        return trimmed
    }

    private fun parseFallbackRegex(xml: String): NfoMetadata? {
        val type = when (ROOT_OPEN_TAG_REGEX.find(xml)?.groupValues?.getOrNull(1)?.lowercase()) {
            "movie" -> NfoType.MOVIE
            "tvshow" -> NfoType.TVSHOW
            "episodedetails" -> NfoType.EPISODE
            else -> NfoType.UNKNOWN
        }

        val title = extractFirstTagRegex(xml, "title")
        val originalTitle = extractFirstTagRegex(xml, "originaltitle")
        val plot = extractFirstTagRegex(xml, "plot") ?: extractFirstTagRegex(xml, "outline")
        val year = parseYear(
            extractFirstTagRegex(xml, "year")
                ?: extractFirstTagRegex(xml, "premiered")
                ?: extractFirstTagRegex(xml, "aired")
                ?: extractFirstTagRegex(xml, "releasedate")
        )
        val rating = extractFallbackRating(xml)
        val genres = extractGenres(extractAllTagsRegex(xml, "genre"))
        var tmdbId = extractFirstTagRegex(xml, "tmdbid")
        var imdbId = extractFirstTagRegex(xml, "imdbid")
        for (match in UNIQUE_ID_REGEX.findAll(xml)) {
            val attrs = match.groupValues[1]
            val value = unescapeXml(match.groupValues[2].trim()).takeIf { it.isNotEmpty() } ?: continue
            if (tmdbId == null && attrs.contains("tmdb", ignoreCase = true)) {
                tmdbId = value
            } else if (imdbId == null && attrs.contains("imdb", ignoreCase = true)) {
                imdbId = value
            }
        }
        val season = parseInt(extractFirstTagRegex(xml, "season"))
        val episode = parseInt(extractFirstTagRegex(xml, "episode"))
        val runtimeMinutes = parseRuntimeMinutes(extractFirstTagRegex(xml, "runtime"))
        val showTitle = extractFirstTagRegex(xml, "showtitle")
        val (posterUrl, backdropUrl) = extractFallbackArtwork(xml, type)

        val metadata = NfoMetadata(
            type = type,
            title = title,
            originalTitle = originalTitle,
            plot = plot,
            year = year,
            rating = rating,
            genres = genres,
            tmdbId = tmdbId,
            imdbId = imdbId,
            season = season,
            episode = episode,
            runtimeMinutes = runtimeMinutes,
            showTitle = showTitle,
            posterUrl = posterUrl,
            backdropUrl = backdropUrl
        )
        return if (metadata.isEmpty) null else metadata
    }

    private fun extractFallbackArtwork(xml: String, type: NfoType): Pair<String?, String?> {
        var backdropUrl: String? = null
        val fanartBlock = FANART_BLOCK_REGEX.find(xml)?.groupValues?.getOrNull(1)
        if (fanartBlock != null) {
            backdropUrl = THUMB_TAG_REGEX.find(fanartBlock)
                ?.groupValues?.getOrNull(2)
                ?.let { sanitizeArtworkValue(unescapeXml(it)) }
                ?: sanitizeArtworkValue(unescapeXml(fanartBlock))
        }

        val withoutFanart = FANART_BLOCK_REGEX.replace(xml, "")
        var posterUrl: String? = null
        var fallbackThumb: String? = null
        for (match in THUMB_TAG_REGEX.findAll(withoutFanart)) {
            val attrs = match.groupValues[1].lowercase()
            val value = sanitizeArtworkValue(unescapeXml(match.groupValues[2])) ?: continue
            when {
                attrs.contains("aspect=\"poster\"") || attrs.contains("aspect='poster'") -> {
                    if (posterUrl == null) posterUrl = value
                }
                attrs.contains("aspect=\"fanart\"") || attrs.contains("aspect='fanart'") ||
                    attrs.contains("aspect=\"backdrop\"") || attrs.contains("aspect='backdrop'") -> {
                    if (backdropUrl == null) backdropUrl = value
                }
                type == NfoType.EPISODE && (attrs.contains("aspect=\"thumb\"") || attrs.contains("aspect='thumb'")) -> {
                    if (posterUrl == null) posterUrl = value
                }
                !attrs.contains("aspect=") -> {
                    if (fallbackThumb == null) fallbackThumb = value
                }
            }
        }
        return (posterUrl ?: fallbackThumb) to backdropUrl
    }

    private fun extractFallbackRating(xml: String): Float? {
        val ratingsBlock = RATINGS_BLOCK_REGEX.find(xml)?.groupValues?.getOrNull(1)
        if (ratingsBlock != null) {
            val matches = RATING_ITEM_REGEX.findAll(ratingsBlock).toList()
            val preferred = matches.firstOrNull {
                it.groupValues[1].contains("default=\"true\"", ignoreCase = true) ||
                    it.groupValues[1].contains("default='true'", ignoreCase = true)
            } ?: matches.firstOrNull()
            if (preferred != null) {
                parseRating(extractFirstTagRegex(preferred.groupValues[2], "value"))?.let { return it }
            }
        }
        val strippedRatings = RATINGS_BLOCK_REGEX.replace(xml, "")
        return parseRating(extractFirstTagRegex(strippedRatings, "rating"))
    }

    private fun directChildElements(parent: Element, tagName: String): List<Element> {
        val result = mutableListOf<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType == Node.ELEMENT_NODE && node is Element) {
                if (node.tagName.equals(tagName, ignoreCase = true)) {
                    result += node
                }
            }
        }
        return result
    }

    private fun firstDirectChildElement(parent: Element, tagName: String): Element? =
        directChildElements(parent, tagName).firstOrNull()

    private fun firstDirectChildText(parent: Element, tagName: String): String? =
        firstDirectChildElement(parent, tagName)
            ?.textContent
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    private fun allDirectChildTexts(parent: Element, tagName: String): List<String> =
        directChildElements(parent, tagName)
            .mapNotNull { it.textContent?.trim()?.takeIf { text -> text.isNotEmpty() } }

    private fun extractFirstTagRegex(xml: String, tag: String): String? {
        val pair = tagRegexFor(tag)
        pair.closed.find(xml)?.groupValues?.getOrNull(1)?.let { content ->
            val cleaned = cleanFallbackText(content)
            if (cleaned != null) return cleaned
        }
        // Tolerate unclosed tag truncated before the next tag or EOF
        return pair.openOnly.find(xml)?.groupValues?.getOrNull(1)?.let(::cleanFallbackText)
    }

    private fun extractAllTagsRegex(xml: String, tag: String): List<String> {
        return tagRegexFor(tag).closed.findAll(xml)
            .mapNotNull { cleanFallbackText(it.groupValues[1]) }
            .toList()
    }

    private fun cleanFallbackText(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.startsWith("<![CDATA[") && trimmed.endsWith("]]>")) {
            return trimmed
                .removePrefix("<![CDATA[")
                .removeSuffix("]]>")
                .trim()
                .takeIf { it.isNotEmpty() }
        }
        return unescapeXml(trimmed).trim().takeIf { it.isNotEmpty() }
    }

    private fun unescapeXml(value: String): String {
        var result = value
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
        result = NUMERIC_ENTITY_DEC.replace(result) { match ->
            decodeXmlCodePoint(match.groupValues[1].toIntOrNull()) ?: match.value
        }
        result = NUMERIC_ENTITY_HEX.replace(result) { match ->
            decodeXmlCodePoint(match.groupValues[1].toIntOrNull(16)) ?: match.value
        }
        return result.replace("&amp;", "&")
    }

    private fun decodeXmlCodePoint(codePoint: Int?): String? {
        if (codePoint == null) return null
        if (!Character.isValidCodePoint(codePoint)) return null
        if (codePoint == 0 || codePoint in 0xD800..0xDFFF) return null
        return String(Character.toChars(codePoint))
    }

    private fun extractGenres(rawGenres: List<String>): List<String> {
        val seen = LinkedHashSet<String>()
        for (entry in rawGenres) {
            entry.split('/', ',', '，', '、')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .forEach { seen += it }
        }
        return seen.toList()
    }

    private fun parseYear(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        return YEAR_REGEX.find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    private fun parseRating(raw: String?): Float? {
        if (raw.isNullOrBlank()) return null
        val parsed = FLOAT_REGEX.find(raw.replace(',', '.'))?.value?.toFloatOrNull() ?: return null
        return parsed.takeIf { it in 0f..10f }
    }

    private fun parseInt(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        return INT_REGEX.find(raw)?.value?.toIntOrNull()
    }

    private fun parseRuntimeMinutes(raw: String?): Int? {
        val value = parseInt(raw) ?: return null
        return value.takeIf { it > 0 }
    }
}
