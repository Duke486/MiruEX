package com.spatialmedia.player

import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.VideoFormatSpec
import com.spatialmedia.domain.VideoProjection

/**
 * Result of Layer-1 filename/path VR & 3D format detection.
 *
 * - [explicitMatch] = `true` when strong VR180/VR360/3D tokens matched in the path or title.
 * - [hasSoftVrHint] = `true` when non-specific VR hints (e.g. `/VR/` folder, `[VR]`, `8KVR`, `FISHEYE`)
 *   were present without explicit projection/stereo tags; consumed by Layer-2 dimension corroboration
 *   so 2:1 VR180 videos inside a `/VR/` folder auto-detect cleanly without false-positiving 16:9 2D videos.
 */
data class VideoProjectionMatch(
    val format: VideoFormatSpec,
    val explicitMatch: Boolean,
    val hasSoftVrHint: Boolean = false,
    val reasonLabel: String? = null
)

/**
 * Layer-1 fast (0ms) detector for 2D / 3D / VR180 / VR360 projection and stereo layout
 * from a media file path, parent folder, or title.
 *
 * Detection priority:
 * 1. Explicit VR180 (Top-Bottom / Side-by-Side, including DeoVR/SLR/HereSphere/4XVR/Fisheye/RF52/Chinese/catalog-code cues)
 * 2. Explicit VR360 (Side-by-Side / Top-Bottom / Mono)
 * 3. VR folder/token + stereo tag (defaults to VR180 SBS/TB)
 * 4. Flat 3D Side-by-Side / Top-Bottom
 * 5. Default fallback: CURVED_2D + MONO (preserving [VideoProjectionMatch.hasSoftVrHint] for L2)
 *
 * Uses strict token boundaries so normal numbers and words like `1080p`, `2160p`, `360p`, `1800`,
 * `3600`, `180 Degrees South`, `Show.E01.SBS.1080p`, `1TB`, `driver`, `ever`, `over`, or `2024`
 * never false-positive as VR formats.
 */
object VideoProjectionDetector {

    private const val LEFT = """(?:^|[\s._\-\[\(/\\])"""
    private const val RIGHT = """(?=$|[\s._\-\]\)/\\?&])"""

    // --- 1. VR180 explicit patterns ---
    // VR180 Top-Bottom: 180_TB, 180_OU, 180_3dv, 180x180_TB, TB_180, OU_180, 3DV_180, 180上下, 上下180
    private val VR180_TB_DIRECT = Regex(
        pattern = """$LEFT(?:VR[\s._\-]?)?(?:180(?:x180)?|180[\s._\-]180x180|F180|180F)[\s._\-]?(?:TB|OU|TAB|3DV)$RIGHT""" +
            """|$LEFT(?:TB|OU|TAB|3DV)[\s._\-]?(?:180(?:x180)?|VR180)$RIGHT""" +
            """|(?<!\d)180\s*[°度]?\s*(?:TB|OU)$RIGHT""" +
            """|(?<!\d)180\s*[°度]?\s*上下(?=$|[\s._\-\]\)/\\】）?&]|3D|分屏|立体|格式|双目|半宽|全高|半高)""" +
            """|上下\s*180(?:\s*[°度]|(?=$|[\s._\-\]\)/\\】）?&]))""",
        option = RegexOption.IGNORE_CASE
    )

    // VR180 general tags: VR180, 180VR, 180°, 180deg, 180度, F180, 180F, MKX200, MKX220, VRCA220, FISHEYE190/200/180, RF52
    private val VR180_TAG = Regex(
        pattern = """$LEFT(?:VR[\s._\-]?180|180[\s._\-]?VR|180[\s._\-]?DEG|F180|180F|180[\s._\-]?F|MKX[\s._\-]?2(?:00|20)|VRCA[\s._\-]?220|FISHEYE[\s._\-]?(?:180|190|200|220)|RF[\s._\-]?5\.?2)$RIGHT""" +
            """|(?:^|[\s._\-\[\(/\\])180[°度]""",
        option = RegexOption.IGNORE_CASE
    )

    // VR180 SBS direct patterns: 180_180x180_3dh, 180x180, 180_SBS, 180_LR, 180_3dh, 180_DH, LR_180, SBS_180, 3DH_180, DH_180, 180左右, 左右180
    private val VR180_SBS_EXPLICIT = Regex(
        pattern = """$LEFT(?:180[\s._\-]180x180[\s._\-]3DH|180x180(?:[\s._\-]?(?:SBS|LR|3DH|DH))?|(?:VR[\s._\-]?)?180[\s._\-]?(?:SBS|LR|3DH|DH))$RIGHT""" +
            """|$LEFT(?:SBS|LR|3DH|DH)[\s._\-]?(?:180(?:x180)?|F180|VR180)$RIGHT""" +
            """|(?<!\d)180\s*[°度]?\s*(?:SBS|LR)$RIGHT""" +
            """|(?<!\d)180\s*[°度]?\s*左右|左右\s*180(?:\s*[°度]|(?=$|[\s._\-\]\)/\\】）?&]))""",
        option = RegexOption.IGNORE_CASE
    )

    // Universal DeoVR / SLR / HereSphere horizontal & vertical stereo VR suffixes (_3DH / _3DV)
    private val VR_3DH_EXPLICIT = Regex(
        pattern = """$LEFT(?:3DH)$RIGHT""",
        option = RegexOption.IGNORE_CASE
    )
    private val VR_3DV_EXPLICIT = Regex(
        pattern = """$LEFT(?:3DV)$RIGHT""",
        option = RegexOption.IGNORE_CASE
    )

    // Standard VR180 studio catalog IDs like SAVR-001, DSVR-1234, KMVR00567 (strictly bounded, never matches ordinary words)
    private val VR_CATALOG_CODE = Regex(
        pattern = """$LEFT[A-Z]{2,5}VR[\-_]?\d{2,5}$RIGHT""",
        option = RegexOption.IGNORE_CASE
    )

    // --- 2. VR360 explicit stereo and mono markers ---
    private val VR360_SBS_DIRECT = Regex(
        pattern = """$LEFT(?:VR[\s._\-]?)?360[\s._\-]?(?:SBS|LR|3DH)$RIGHT|$LEFT(?:SBS|LR|3DH)[\s._\-]?(?:VR[\s._\-]?)?360$RIGHT""",
        option = RegexOption.IGNORE_CASE
    )
    private val VR360_TB_DIRECT = Regex(
        pattern = """$LEFT(?:VR[\s._\-]?)?360[\s._\-]?(?:TB|OU|TAB|3DV)$RIGHT|$LEFT(?:TB|OU|TAB|3DV)[\s._\-]?(?:VR[\s._\-]?)?360$RIGHT""",
        option = RegexOption.IGNORE_CASE
    )
    private val VR360_TAG = Regex(
        pattern = """$LEFT(?:VR[\s._\-]?360|360[\s._\-]?VR|360[\s._\-]?DEG)$RIGHT|(?:_|[\[\(/\\])360$RIGHT|(?:^|[\s._\-\[\(/\\])360[°度]""",
        option = RegexOption.IGNORE_CASE
    )

    // --- 3. Soft VR cues (folder/tag like /VR/, /VR视频/, [VR], 8KVR, VR_8K, DEOVR, HERESPHERE, FISHEYE) ---
    private val SOFT_VR_HINT = Regex(
        pattern = """$LEFT(?:VR|3DVR|VR3D|[45678]K[\s._\-]?VR|VR[\s._\-]?[45678]K|DEOVR|HERESPHERE|FISHEYE)$RIGHT""" +
            """|[/\\](?:VR|VR视频|VR片库|VR电影|VR影片|VR资源|180VR|3DVR)(?=[/\\]|$)""",
        option = RegexOption.IGNORE_CASE
    )

    // Bounded stereo modifiers used alongside VR180/VR360/VR tags
    private val STEREO_TB_MODIFIER = Regex(
        pattern = """(?:^|[\s._\-\[\(/\\]|180|360)(?:TB|OU|TAB|HTAB|FTAB|3DV|TOP[\s._\-]?BOTTOM|OVER[\s._\-]?UNDER)$RIGHT""" +
            """|上下(?:3D|分屏|立体|格式|双目|半宽|全高|半高)""" +
            """|(?:^|[\s._\-\[\(/\\【（]|(?:180|360)\s*[°度]?|3D|VR)上下(?=$|[\s._\-\]\)/\\】）?&])""",
        option = RegexOption.IGNORE_CASE
    )
    private val STEREO_SBS_MODIFIER = Regex(
        pattern = """(?:^|[\s._\-\[\(/\\]|180|360)(?:SBS|HSBS|FSBS|LR|3DH|SIDE[\s._\-]?BY[\s._\-]?SIDE)$RIGHT|左右""",
        option = RegexOption.IGNORE_CASE
    )

    // --- 4. Flat 3D SBS / TB ---
    private val FLAT_3D_SBS = Regex(
        pattern = """$LEFT(?:3D[\s._\-]?SBS|HSBS|FSBS|HALF[\s._\-]?SBS|FULL[\s._\-]?SBS)$RIGHT|[._\-\s\[\(]LR(?=[._\-\s\]\)/\\?&]|$)""",
        option = RegexOption.IGNORE_CASE
    )

    private val FLAT_3D_TB = Regex(
        pattern = """$LEFT(?:3D[\s._\-]?(?:TAB|TB|OU)|HTAB|FTAB|HALF[\s._\-]?(?:OU|TAB|TB)|FULL[\s._\-]?(?:OU|TAB|TB))$RIGHT|[._\-\s\[\(](?:OU|TB)(?=[._\-\s\]\)/\\?&]|$)""",
        option = RegexOption.IGNORE_CASE
    )

    fun detect(pathOrTitle: String?): VideoFormatSpec = detectDetailed(pathOrTitle).format

    fun detectDetailed(pathOrTitle: String?): VideoProjectionMatch {
        if (pathOrTitle.isNullOrBlank()) {
            return VideoProjectionMatch(
                format = VideoFormatSpec(VideoProjection.CURVED_2D, StereoLayout.MONO),
                explicitMatch = false,
                hasSoftVrHint = false
            )
        }

        val input = pathOrTitle.trim()
        val hasSoftHint = SOFT_VR_HINT.containsMatchIn(input)

        // 1. VR180 (check TB before SBS since VR180 defaults to SBS)
        if (VR180_TB_DIRECT.containsMatchIn(input)) {
            return VideoProjectionMatch(
                format = VideoFormatSpec(VideoProjection.VR180, StereoLayout.TOP_BOTTOM),
                explicitMatch = true,
                hasSoftVrHint = true,
                reasonLabel = "文件名规则"
            )
        }
        if (VR180_TAG.containsMatchIn(input)) {
            val layout = if (STEREO_TB_MODIFIER.containsMatchIn(input)) {
                StereoLayout.TOP_BOTTOM
            } else {
                StereoLayout.SIDE_BY_SIDE
            }
            return VideoProjectionMatch(
                format = VideoFormatSpec(VideoProjection.VR180, layout),
                explicitMatch = true,
                hasSoftVrHint = true,
                reasonLabel = "文件名规则"
            )
        }
        if (VR180_SBS_EXPLICIT.containsMatchIn(input)) {
            return VideoProjectionMatch(
                format = VideoFormatSpec(VideoProjection.VR180, StereoLayout.SIDE_BY_SIDE),
                explicitMatch = true,
                hasSoftVrHint = true,
                reasonLabel = "文件名规则"
            )
        }

        // 2. VR360 (SBS / TB / Mono)
        if (VR360_SBS_DIRECT.containsMatchIn(input)) {
            return VideoProjectionMatch(
                format = VideoFormatSpec(VideoProjection.VR360, StereoLayout.SIDE_BY_SIDE),
                explicitMatch = true,
                hasSoftVrHint = true,
                reasonLabel = "文件名规则"
            )
        }
        if (VR360_TB_DIRECT.containsMatchIn(input)) {
            return VideoProjectionMatch(
                format = VideoFormatSpec(VideoProjection.VR360, StereoLayout.TOP_BOTTOM),
                explicitMatch = true,
                hasSoftVrHint = true,
                reasonLabel = "文件名规则"
            )
        }
        if (VR360_TAG.containsMatchIn(input)) {
            val layout = when {
                STEREO_SBS_MODIFIER.containsMatchIn(input) -> StereoLayout.SIDE_BY_SIDE
                STEREO_TB_MODIFIER.containsMatchIn(input) -> StereoLayout.TOP_BOTTOM
                else -> StereoLayout.MONO
            }
            return VideoProjectionMatch(
                format = VideoFormatSpec(VideoProjection.VR360, layout),
                explicitMatch = true,
                hasSoftVrHint = true,
                reasonLabel = "文件名规则"
            )
        }

        // 2.5 Universal DeoVR/SLR VR180 suffixes (3DH / 3DV) and VR catalog codes (e.g. SAVR-001)
        if (VR_3DV_EXPLICIT.containsMatchIn(input)) {
            return VideoProjectionMatch(
                format = VideoFormatSpec(VideoProjection.VR180, StereoLayout.TOP_BOTTOM),
                explicitMatch = true,
                hasSoftVrHint = true,
                reasonLabel = "文件名规则"
            )
        }
        if (VR_3DH_EXPLICIT.containsMatchIn(input)) {
            return VideoProjectionMatch(
                format = VideoFormatSpec(VideoProjection.VR180, StereoLayout.SIDE_BY_SIDE),
                explicitMatch = true,
                hasSoftVrHint = true,
                reasonLabel = "文件名规则"
            )
        }
        if (VR_CATALOG_CODE.containsMatchIn(input)) {
            val layout = if (STEREO_TB_MODIFIER.containsMatchIn(input)) {
                StereoLayout.TOP_BOTTOM
            } else {
                StereoLayout.SIDE_BY_SIDE
            }
            return VideoProjectionMatch(
                format = VideoFormatSpec(VideoProjection.VR180, layout),
                explicitMatch = true,
                hasSoftVrHint = true,
                reasonLabel = "番号/文件名规则"
            )
        }

        // 2.8 Soft VR folder/tag combined with an explicit stereo layout tag -> VR180 SBS/TB
        if (hasSoftHint) {
            if (STEREO_TB_MODIFIER.containsMatchIn(input)) {
                return VideoProjectionMatch(
                    format = VideoFormatSpec(VideoProjection.VR180, StereoLayout.TOP_BOTTOM),
                    explicitMatch = true,
                    hasSoftVrHint = true,
                    reasonLabel = "目录与立体标签"
                )
            }
            if (STEREO_SBS_MODIFIER.containsMatchIn(input)) {
                return VideoProjectionMatch(
                    format = VideoFormatSpec(VideoProjection.VR180, StereoLayout.SIDE_BY_SIDE),
                    explicitMatch = true,
                    hasSoftVrHint = true,
                    reasonLabel = "目录与立体标签"
                )
            }
        }

        // 3. Flat 3D SBS / TB
        if (FLAT_3D_SBS.containsMatchIn(input)) {
            return VideoProjectionMatch(
                format = VideoFormatSpec(VideoProjection.FLAT_2D, StereoLayout.SIDE_BY_SIDE),
                explicitMatch = true,
                hasSoftVrHint = hasSoftHint,
                reasonLabel = "文件名规则"
            )
        }
        if (FLAT_3D_TB.containsMatchIn(input)) {
            return VideoProjectionMatch(
                format = VideoFormatSpec(VideoProjection.FLAT_2D, StereoLayout.TOP_BOTTOM),
                explicitMatch = true,
                hasSoftVrHint = hasSoftHint,
                reasonLabel = "文件名规则"
            )
        }

        // 4. Default 2D (carry soft VR hint forward so L2 resolution/aspect check can corroborate 2:1 VR180)
        return VideoProjectionMatch(
            format = VideoFormatSpec(VideoProjection.CURVED_2D, StereoLayout.MONO),
            explicitMatch = false,
            hasSoftVrHint = hasSoftHint
        )
    }

    /**
     * Combines L1 detection across multiple candidate hints (file path, title, stream URL),
     * returning the first explicit match while preserving any soft VR hint across all sources.
     */
    fun detectFromCandidates(vararg candidates: String?): VideoProjectionMatch {
        var anySoftHint = false
        for (candidate in candidates) {
            if (candidate.isNullOrBlank()) continue
            val match = detectDetailed(candidate)
            if (match.hasSoftVrHint) {
                anySoftHint = true
            }
            if (match.explicitMatch) {
                return match.copy(hasSoftVrHint = match.hasSoftVrHint || anySoftHint)
            }
        }
        return VideoProjectionMatch(
            format = VideoFormatSpec(VideoProjection.CURVED_2D, StereoLayout.MONO),
            explicitMatch = false,
            hasSoftVrHint = anySoftHint
        )
    }
}
