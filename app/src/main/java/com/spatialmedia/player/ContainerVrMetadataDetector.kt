package com.spatialmedia.player

import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.VideoFormatSpec
import com.spatialmedia.domain.VideoProjection
import java.util.Locale

/**
 * Pure-Kotlin Layer-2 VR / 3D detector powered by Media3 container metadata (`Format.stereoMode`,
 * `Format.projectionData`, XMP/spherical metadata text) and safe high-confidence VR180 dimension rules.
 *
 * Zero Android dependencies so every binary box layout (`sv3d`/`proj`/`equi`/`mshp`/`ytmp`/`cbmp`
 * and Matroska 20-byte Equirectangular `ProjectionPrivate`) is directly JVM-unit-tested.
 */
data class ContainerVrDetectionResult(
    val format: VideoFormatSpec,
    val isAuthoritativeContainer: Boolean,
    val reasonLabel: String
)

object ContainerVrMetadataDetector {

    // Mirrors androidx.media3.common.C.STEREO_MODE_* constants (kept pure Kotlin for JVM tests)
    const val STEREO_MODE_NO_VALUE = -1
    const val STEREO_MODE_MONO = 0
    const val STEREO_MODE_TOP_BOTTOM = 1
    const val STEREO_MODE_LEFT_RIGHT = 2
    const val STEREO_MODE_STEREO_MESH = 3

    private const val FOURCC_PROJ = 0x70726F6A // "proj"
    private const val FOURCC_EQUI = 0x65717569 // "equi"
    private const val FOURCC_CBMP = 0x63626D70 // "cbmp"
    private const val FOURCC_MSHP = 0x6D736870 // "mshp"
    private const val FOURCC_YTMP = 0x79746D70 // "ytmp"
    private const val FOURCC_PRHD = 0x70726864 // "prhd"

    private const val UINT32_MAX_DOUBLE = 4_294_967_296.0
    private const val VR180_EQUI_MAX_HORIZONTAL_SPAN = 0.65

    // High-confidence VR180 SBS 2:1 canvas bounds (each eye is a 1:1 square hemisphere)
    private const val TWO_TO_ONE_MIN_AR = 1.94f
    private const val TWO_TO_ONE_MAX_AR = 2.06f
    private const val STRICT_TWO_TO_ONE_MIN_AR = 1.96f
    private const val STRICT_TWO_TO_ONE_MAX_AR = 2.04f
    private const val ONE_TO_ONE_MIN_AR = 0.94f
    private const val ONE_TO_ONE_MAX_AR = 1.06f

    // 5K–8K exact 2:1 (e.g. 5120x2560, 5400x2700, 5760x2880, 6144x3072, 7680x3840, 8192x4096)
    // Standard 2D Blu-ray/Netflix/WEB-DL movies never use 5K–8K 2:1; VR180 SBS overwhelmingly does.
    private const val ULTRA_HIGH_RES_VR180_MIN_WIDTH = 4800
    private const val ULTRA_HIGH_RES_VR180_MIN_HEIGHT = 2400

    private const val SOFT_HINT_VR180_MIN_WIDTH = 2560
    private const val SOFT_HINT_VR180_MIN_HEIGHT = 1280
    private const val CONTAINER_STEREO_VR180_MIN_WIDTH = 2880
    private const val CONTAINER_STEREO_VR180_MIN_HEIGHT = 1440

    private val G_SPHERICAL_TRUE_REGEX = Regex(
        """<gspherical:spherical(?:\s[^>]*)?>\s*true\s*</gspherical:spherical>|gspherical:spherical\s*=\s*["']?true["']?"""
    )

    private enum class ParsedProjectionBox {
        EQUI_180,
        EQUI_360,
        MESH_SPHERICAL,
        CUBEMAP_360
    }

    fun detect(
        stereoMode: Int,
        projectionData: ByteArray?,
        metadataHints: List<String> = emptyList(),
        width: Int = 0,
        height: Int = 0,
        pixelWidthHeightRatio: Float = 1f,
        rotationDegrees: Int = 0,
        l1Hint: VideoProjectionMatch = VideoProjectionMatch(
            format = VideoFormatSpec(),
            explicitMatch = false,
            hasSoftVrHint = false
        )
    ): ContainerVrDetectionResult? {
        val rawAr = computeRawAspectRatio(width, height, pixelWidthHeightRatio, rotationDegrees)
        val effW = effectiveWidth(width, height, rotationDegrees)
        val effH = effectiveHeight(width, height, rotationDegrees)

        val containerStereo = mapStereoMode(stereoMode)
        val parsedBox = parseProjectionData(projectionData)
        val xmpMatch = parseSphericalTextHints(metadataHints)

        // --- Layer 2A: Authoritative container metadata (MP4 st3d/sv3d, MKV StereoMode/ProjectionPrivate, XMP) ---
        val containerProjection: VideoProjection? = when (parsedBox) {
            ParsedProjectionBox.EQUI_180 -> VideoProjection.VR180
            ParsedProjectionBox.EQUI_360,
            ParsedProjectionBox.CUBEMAP_360 -> VideoProjection.VR360
            ParsedProjectionBox.MESH_SPHERICAL -> {
                // Google Spatial Media V2 VR180 cameras (Canon RF5.2 / Insta360 EVO / Vuze XR / YouTube VR180)
                // emit `sv3d -> proj -> mshp` paired with `st3d = LEFT_RIGHT` or `STEREO_MESH`.
                when {
                    l1Hint.explicitMatch && l1Hint.format.projection == VideoProjection.VR360 -> VideoProjection.VR360
                    stereoMode == STEREO_MODE_LEFT_RIGHT || stereoMode == STEREO_MODE_STEREO_MESH -> VideoProjection.VR180
                    stereoMode == STEREO_MODE_TOP_BOTTOM -> {
                        if (rawAr != null && rawAr in ONE_TO_ONE_MIN_AR..ONE_TO_ONE_MAX_AR) {
                            VideoProjection.VR180
                        } else {
                            VideoProjection.VR360
                        }
                    }
                    else -> VideoProjection.VR360
                }
            }
            null -> xmpMatch?.projection
        }

        val resolvedContainerStereo = containerStereo ?: xmpMatch?.stereoLayout

        // Case 1: Container explicitly declares spherical projection (sv3d / ProjectionPrivate / XMP)
        if (containerProjection != null) {
            val layout = when {
                resolvedContainerStereo != null && resolvedContainerStereo != StereoLayout.MONO -> resolvedContainerStereo
                stereoMode == STEREO_MODE_MONO -> StereoLayout.MONO
                containerProjection == VideoProjection.VR180 -> when {
                    l1Hint.explicitMatch && l1Hint.format.stereoLayout != StereoLayout.MONO -> l1Hint.format.stereoLayout
                    rawAr != null && rawAr in ONE_TO_ONE_MIN_AR..ONE_TO_ONE_MAX_AR -> StereoLayout.TOP_BOTTOM
                    else -> StereoLayout.SIDE_BY_SIDE
                }
                containerProjection == VideoProjection.VR360 -> when {
                    l1Hint.explicitMatch && l1Hint.format.stereoLayout != StereoLayout.MONO -> l1Hint.format.stereoLayout
                    rawAr != null && rawAr in ONE_TO_ONE_MIN_AR..ONE_TO_ONE_MAX_AR -> StereoLayout.TOP_BOTTOM
                    rawAr != null && rawAr >= 3.2f -> StereoLayout.SIDE_BY_SIDE
                    else -> StereoLayout.MONO
                }
                else -> StereoLayout.MONO
            }
            return ContainerVrDetectionResult(
                format = VideoFormatSpec(containerProjection, layout),
                isAuthoritativeContainer = true,
                reasonLabel = "容器投影元数据"
            )
        }

        // Case 2: Container declares explicit stereo mode (MP4 st3d / MKV StereoMode) without sv3d
        if (resolvedContainerStereo != null && resolvedContainerStereo != StereoLayout.MONO) {
            val inferredProjection = when {
                l1Hint.explicitMatch &&
                    (l1Hint.format.projection == VideoProjection.VR180 || l1Hint.format.projection == VideoProjection.VR360) ->
                    l1Hint.format.projection
                // 2:1 high-res stereo SBS (each eye 1:1 square, >= 2880x1440) is VR180 SBS, never a 16:9 3D movie
                resolvedContainerStereo == StereoLayout.SIDE_BY_SIDE &&
                    rawAr != null && rawAr in TWO_TO_ONE_MIN_AR..TWO_TO_ONE_MAX_AR &&
                    effW >= CONTAINER_STEREO_VR180_MIN_WIDTH && effH >= CONTAINER_STEREO_VR180_MIN_HEIGHT ->
                    VideoProjection.VR180
                // 1:1 square stereo TB (>= 1440x1440) is VR180 TB
                resolvedContainerStereo == StereoLayout.TOP_BOTTOM &&
                    rawAr != null && rawAr in ONE_TO_ONE_MIN_AR..ONE_TO_ONE_MAX_AR &&
                    effW >= 1440 && effH >= 1440 ->
                    VideoProjection.VR180
                l1Hint.hasSoftVrHint -> VideoProjection.VR180
                else -> VideoProjection.FLAT_2D
            }
            return ContainerVrDetectionResult(
                format = VideoFormatSpec(inferredProjection, resolvedContainerStereo),
                isAuthoritativeContainer = true,
                reasonLabel = "容器立体元数据"
            )
        }

        // --- Layer 2B: Safe high-confidence VR180 dimension/aspect fallback (when L1 had no explicit match) ---
        if (!l1Hint.explicitMatch && rawAr != null && effW > 0 && effH > 0) {
            // Rule B1: Soft VR folder/tag hint (e.g. /VR/ or [VR]) + 2:1 >= 2560x1280 -> VR180 SBS
            if (l1Hint.hasSoftVrHint &&
                rawAr in TWO_TO_ONE_MIN_AR..TWO_TO_ONE_MAX_AR &&
                effW >= SOFT_HINT_VR180_MIN_WIDTH &&
                effH >= SOFT_HINT_VR180_MIN_HEIGHT
            ) {
                return ContainerVrDetectionResult(
                    format = VideoFormatSpec(VideoProjection.VR180, StereoLayout.SIDE_BY_SIDE),
                    isAuthoritativeContainer = false,
                    reasonLabel = "VR 目录 + 2:1 规格"
                )
            }

            // Rule B2: Soft VR folder/tag hint + 1:1 square >= 1920x1920 -> VR180 TB
            if (l1Hint.hasSoftVrHint &&
                rawAr in ONE_TO_ONE_MIN_AR..ONE_TO_ONE_MAX_AR &&
                effW >= 1920 &&
                effH >= 1920
            ) {
                return ContainerVrDetectionResult(
                    format = VideoFormatSpec(VideoProjection.VR180, StereoLayout.TOP_BOTTOM),
                    isAuthoritativeContainer = false,
                    reasonLabel = "VR 目录 + 1:1 规格"
                )
            }

            // Rule B3: Zero filename hints, strictly VR-exclusive 5K–8K exact 2:1 canvas
            // (5120x2560, 5400x2700, 5760x2880, 6144x3072, 7680x3840, 8192x4096) -> VR180 SBS
            if (rawAr in STRICT_TWO_TO_ONE_MIN_AR..STRICT_TWO_TO_ONE_MAX_AR &&
                effW >= ULTRA_HIGH_RES_VR180_MIN_WIDTH &&
                effH >= ULTRA_HIGH_RES_VR180_MIN_HEIGHT
            ) {
                val resTag = when {
                    effW >= 7400 -> "8K"
                    effW >= 6600 -> "7K"
                    effW >= 5700 -> "6K"
                    else -> "5K"
                }
                return ContainerVrDetectionResult(
                    format = VideoFormatSpec(VideoProjection.VR180, StereoLayout.SIDE_BY_SIDE),
                    isAuthoritativeContainer = false,
                    reasonLabel = "$resTag 2:1 VR 规格"
                )
            }
        }

        return null
    }

    private fun mapStereoMode(stereoMode: Int): StereoLayout? = when (stereoMode) {
        STEREO_MODE_LEFT_RIGHT,
        STEREO_MODE_STEREO_MESH -> StereoLayout.SIDE_BY_SIDE
        STEREO_MODE_TOP_BOTTOM -> StereoLayout.TOP_BOTTOM
        STEREO_MODE_MONO -> StereoLayout.MONO
        else -> null
    }

    /**
     * Parses MP4 `sv3d -> proj` box bytes (`equi`, `cbmp`, `mshp`, `ytmp`) as well as
     * Matroska 20-byte raw Equirectangular `ProjectionPrivate` payload.
     */
    private fun parseProjectionData(data: ByteArray?): ParsedProjectionBox? {
        if (data == null || data.size < 8) return null

        // First scan ISO BMFF box headers (`proj`, `equi`, `cbmp`, `mshp`, `ytmp`)
        val boxResult = scanIsoBoxes(data, offset = 0, limit = data.size, depth = 0)
        if (boxResult != null) return boxResult

        // Fallback: Matroska ProjectionType=1 (Equirectangular) raw 20-byte ProjectionPrivate:
        // [version(1)=0][flags(3)=0][boundsTop(4)][boundsBottom(4)][boundsLeft(4)][boundsRight(4)]
        if (data.size == 20 &&
            data[0].toInt() == 0 &&
            data[1].toInt() == 0 &&
            data[2].toInt() == 0 &&
            data[3].toInt() == 0
        ) {
            return classifyEquiBounds(
                boundsLeft = readUInt32Be(data, 12),
                boundsRight = readUInt32Be(data, 16)
            )
        }

        return null
    }

    private fun scanIsoBoxes(
        data: ByteArray,
        offset: Int,
        limit: Int,
        depth: Int
    ): ParsedProjectionBox? {
        if (depth > 4) return null
        var pos = offset
        while (pos + 8 <= limit) {
            val rawSize = readUInt32Be(data, pos)
            val fourcc = readInt32Be(data, pos + 4)
            val headerSize: Int
            val boxSize: Int
            when {
                rawSize == 0L -> {
                    headerSize = 8
                    boxSize = limit - pos
                }
                rawSize == 1L -> {
                    if (pos + 16 > limit) return null
                    val largeSize = readInt64Be(data, pos + 8)
                    if (largeSize !in 16L..(limit - pos).toLong()) return null
                    headerSize = 16
                    boxSize = largeSize.toInt()
                }
                rawSize in 8L..(limit - pos).toLong() -> {
                    headerSize = 8
                    boxSize = rawSize.toInt()
                }
                else -> return null
            }
            val payloadStart = pos + headerSize
            val boxEnd = pos + boxSize

            when (fourcc) {
                FOURCC_PROJ -> {
                    val nested = scanIsoBoxes(data, payloadStart, boxEnd, depth + 1)
                    if (nested != null) return nested
                }
                FOURCC_EQUI -> {
                    // FullBox: version(1) + flags(3) + top(4) + bottom(4) + left(4) + right(4) = 20 bytes
                    if (payloadStart + 20 <= boxEnd) {
                        val boundsLeft = readUInt32Be(data, payloadStart + 12)
                        val boundsRight = readUInt32Be(data, payloadStart + 16)
                        return classifyEquiBounds(boundsLeft, boundsRight)
                    }
                    return ParsedProjectionBox.EQUI_360
                }
                FOURCC_CBMP -> return ParsedProjectionBox.CUBEMAP_360
                FOURCC_MSHP, FOURCC_YTMP -> return ParsedProjectionBox.MESH_SPHERICAL
                FOURCC_PRHD -> Unit // projection header (pose yaw/pitch/roll), keep scanning siblings
            }

            pos = boxEnd
        }
        return null
    }

    private fun classifyEquiBounds(boundsLeft: Long, boundsRight: Long): ParsedProjectionBox {
        val leftFrac = boundsLeft.toDouble() / UINT32_MAX_DOUBLE
        val rightFrac = boundsRight.toDouble() / UINT32_MAX_DOUBLE
        val horizontalSpan = (1.0 - leftFrac - rightFrac).coerceIn(0.0, 1.0)
        return if (horizontalSpan in 0.05..VR180_EQUI_MAX_HORIZONTAL_SPAN) {
            ParsedProjectionBox.EQUI_180
        } else {
            ParsedProjectionBox.EQUI_360
        }
    }

    private fun parseSphericalTextHints(hints: List<String>): VideoFormatSpec? {
        if (hints.isEmpty()) return null
        val combined = hints.joinToString("\n")
        val lower = combined.lowercase(Locale.ROOT)
        val hasSphericalTag = G_SPHERICAL_TRUE_REGEX.containsMatchIn(lower) ||
            lower.contains("spherical=true") ||
            lower.contains("projectiontype=equirectangular") ||
            lower.contains("projection=equirectangular") ||
            lower.contains("vr180")
        if (!hasSphericalTag) return null

        val stereo = when {
            lower.contains("left-right") || lower.contains("left_right") || lower.contains("side-by-side") ->
                StereoLayout.SIDE_BY_SIDE
            lower.contains("top-bottom") || lower.contains("top_bottom") ->
                StereoLayout.TOP_BOTTOM
            else -> StereoLayout.MONO
        }
        val projection = if (
            lower.contains("vr180") ||
            lower.contains("croppedareaimagewidthpixels") && stereo == StereoLayout.SIDE_BY_SIDE
        ) {
            VideoProjection.VR180
        } else {
            VideoProjection.VR360
        }
        return VideoFormatSpec(projection, stereo)
    }

    private fun effectiveWidth(width: Int, height: Int, rotationDegrees: Int): Int =
        if (rotationDegrees % 180 != 0) height else width

    private fun effectiveHeight(width: Int, height: Int, rotationDegrees: Int): Int =
        if (rotationDegrees % 180 != 0) width else height

    private fun computeRawAspectRatio(
        width: Int,
        height: Int,
        pixelWidthHeightRatio: Float,
        rotationDegrees: Int
    ): Float? {
        val w = effectiveWidth(width, height, rotationDegrees)
        val h = effectiveHeight(width, height, rotationDegrees)
        if (w <= 0 || h <= 0) return null
        val sar = if (pixelWidthHeightRatio.isFinite() && pixelWidthHeightRatio > 0f) pixelWidthHeightRatio else 1f
        val ar = (w.toFloat() / h.toFloat()) * sar
        return ar.takeIf { it.isFinite() && it > 0f }
    }

    private fun readInt32Be(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 24) or
            ((data[offset + 1].toInt() and 0xFF) shl 16) or
            ((data[offset + 2].toInt() and 0xFF) shl 8) or
            (data[offset + 3].toInt() and 0xFF)

    private fun readUInt32Be(data: ByteArray, offset: Int): Long =
        readInt32Be(data, offset).toLong() and 0xFFFFFFFFL

    private fun readInt64Be(data: ByteArray, offset: Int): Long =
        (readUInt32Be(data, offset) shl 32) or readUInt32Be(data, offset + 4)
}
