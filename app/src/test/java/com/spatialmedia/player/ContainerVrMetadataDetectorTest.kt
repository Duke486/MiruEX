package com.spatialmedia.player

import com.spatialmedia.domain.StereoLayout
import com.spatialmedia.domain.VideoFormatSpec
import com.spatialmedia.domain.VideoProjection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ContainerVrMetadataDetectorTest {

    private val vr180Sbs = VideoFormatSpec(VideoProjection.VR180, StereoLayout.SIDE_BY_SIDE)
    private val vr180Tb = VideoFormatSpec(VideoProjection.VR180, StereoLayout.TOP_BOTTOM)
    private val vr360Mono = VideoFormatSpec(VideoProjection.VR360, StereoLayout.MONO)
    private val vr360Tb = VideoFormatSpec(VideoProjection.VR360, StereoLayout.TOP_BOTTOM)
    private val flat3DSbs = VideoFormatSpec(VideoProjection.FLAT_2D, StereoLayout.SIDE_BY_SIDE)

    @Test
    fun `parses MP4 sv3d proj equi VR180 bounds with st3d left-right`() {
        val projData = buildProjBoxWithEqui(boundsLeftFrac = 0.25, boundsRightFrac = 0.25)
        val result = ContainerVrMetadataDetector.detect(
            stereoMode = ContainerVrMetadataDetector.STEREO_MODE_LEFT_RIGHT,
            projectionData = projData,
            width = 5760,
            height = 2880
        )
        assertNotNull(result)
        assertEquals(vr180Sbs, result!!.format)
        assertTrue(result.isAuthoritativeContainer)
    }

    @Test
    fun `parses MP4 sv3d proj equi VR360 full bounds`() {
        val projData = buildProjBoxWithEqui(boundsLeftFrac = 0.0, boundsRightFrac = 0.0)
        val result = ContainerVrMetadataDetector.detect(
            stereoMode = ContainerVrMetadataDetector.STEREO_MODE_MONO,
            projectionData = projData,
            width = 3840,
            height = 1920
        )
        assertNotNull(result)
        assertEquals(vr360Mono, result!!.format)
        assertTrue(result.isAuthoritativeContainer)
    }

    @Test
    fun `parses MP4 sv3d proj mshp with st3d left-right as VR180 SBS`() {
        val projData = buildProjBoxWithFourcc("mshp")
        val result = ContainerVrMetadataDetector.detect(
            stereoMode = ContainerVrMetadataDetector.STEREO_MODE_LEFT_RIGHT,
            projectionData = projData,
            width = 7680,
            height = 3840
        )
        assertNotNull(result)
        assertEquals(vr180Sbs, result!!.format)
        assertTrue(result.isAuthoritativeContainer)
    }

    @Test
    fun `parses Matroska raw 20-byte Equirectangular ProjectionPrivate for VR180`() {
        val mkvPrivate = buildRawEquiPayload(boundsLeftFrac = 0.25, boundsRightFrac = 0.25)
        val result = ContainerVrMetadataDetector.detect(
            stereoMode = ContainerVrMetadataDetector.STEREO_MODE_LEFT_RIGHT,
            projectionData = mkvPrivate,
            width = 4096,
            height = 2048
        )
        assertNotNull(result)
        assertEquals(vr180Sbs, result!!.format)
        assertTrue(result.isAuthoritativeContainer)
    }

    @Test
    fun `st3d left-right with 2-to-1 high-res square eyes detects VR180 SBS while 16-to-9 detects Flat 3D SBS`() {
        val vrResult = ContainerVrMetadataDetector.detect(
            stereoMode = ContainerVrMetadataDetector.STEREO_MODE_LEFT_RIGHT,
            projectionData = null,
            width = 3840,
            height = 1920
        )
        assertNotNull(vrResult)
        assertEquals(vr180Sbs, vrResult!!.format)

        val bluray3D = ContainerVrMetadataDetector.detect(
            stereoMode = ContainerVrMetadataDetector.STEREO_MODE_LEFT_RIGHT,
            projectionData = null,
            width = 1920,
            height = 1080
        )
        assertNotNull(bluray3D)
        assertEquals(flat3DSbs, bluray3D!!.format)
    }

    @Test
    fun `safe L2B heuristics detect 6K-8K 2-to-1 VR180 and soft-hint 2-to-1 without false-positiving 4K 2D movies`() {
        // 8K 2:1 (7680x3840) with zero filename tags -> VR180 SBS
        val vr8k = ContainerVrMetadataDetector.detect(
            stereoMode = ContainerVrMetadataDetector.STEREO_MODE_NO_VALUE,
            projectionData = null,
            width = 7680,
            height = 3840
        )
        assertNotNull(vr8k)
        assertEquals(vr180Sbs, vr8k!!.format)

        // Soft /VR/ folder + 3840x1920 2:1 -> VR180 SBS
        val softVr = ContainerVrMetadataDetector.detect(
            stereoMode = ContainerVrMetadataDetector.STEREO_MODE_NO_VALUE,
            projectionData = null,
            width = 3840,
            height = 1920,
            l1Hint = VideoProjectionDetector.detectDetailed("/VR/Clip_001.mp4")
        )
        assertNotNull(softVr)
        assertEquals(vr180Sbs, softVr!!.format)

        // Normal 4K 2:1 Netflix movie (no VR hint, no st3d/sv3d) -> must stay null (default 2D)
        val netflix2to1 = ContainerVrMetadataDetector.detect(
            stereoMode = ContainerVrMetadataDetector.STEREO_MODE_NO_VALUE,
            projectionData = null,
            width = 3840,
            height = 1920,
            l1Hint = VideoProjectionDetector.detectDetailed("/Movies/House.of.Cards.2160p.mkv")
        )
        assertNull(netflix2to1)

        // Normal 16:9 4K movie inside /VR/ folder -> must stay null (not 2:1!)
        val trailer16by9 = ContainerVrMetadataDetector.detect(
            stereoMode = ContainerVrMetadataDetector.STEREO_MODE_NO_VALUE,
            projectionData = null,
            width = 3840,
            height = 2160,
            l1Hint = VideoProjectionDetector.detectDetailed("/VR/Trailer_16x9.mp4")
        )
        assertNull(trailer16by9)
    }

    @Test
    fun `parses XMP spherical VR360 TB hint`() {
        val result = ContainerVrMetadataDetector.detect(
            stereoMode = ContainerVrMetadataDetector.STEREO_MODE_NO_VALUE,
            projectionData = null,
            metadataHints = listOf("GSpherical:Spherical=true", "GSpherical:StereoMode=top-bottom"),
            width = 4096,
            height = 4096
        )
        assertNotNull(result)
        assertEquals(vr360Tb, result!!.format)
    }

    @Test
    fun `soft VR hint with 1-to-1 square high-res detects VR180 TB`() {
        val result = ContainerVrMetadataDetector.detect(
            stereoMode = ContainerVrMetadataDetector.STEREO_MODE_NO_VALUE,
            projectionData = null,
            width = 2880,
            height = 2880,
            l1Hint = VideoProjectionDetector.detectDetailed("/VR/Clip_Square.mp4")
        )
        assertNotNull(result)
        assertEquals(vr180Tb, result!!.format)
    }

    @Test
    fun `XMP GSpherical Spherical=false does not false-positive when unrelated tag is true`() {
        val result = ContainerVrMetadataDetector.detect(
            stereoMode = ContainerVrMetadataDetector.STEREO_MODE_NO_VALUE,
            projectionData = null,
            metadataHints = listOf(
                "<GSpherical:Spherical>false</GSpherical:Spherical>",
                "<GSpherical:Stitched>true</GSpherical:Stitched>"
            ),
            width = 3840,
            height = 2160
        )
        assertNull(result)
    }

    @Test
    fun `XMP GSpherical element and attribute true forms detect spherical video`() {
        val xmlElementResult = ContainerVrMetadataDetector.detect(
            stereoMode = ContainerVrMetadataDetector.STEREO_MODE_NO_VALUE,
            projectionData = null,
            metadataHints = listOf("<GSpherical:Spherical> true </GSpherical:Spherical>"),
            width = 3840,
            height = 1920
        )
        assertNotNull(xmlElementResult)
        assertEquals(vr360Mono, xmlElementResult!!.format)

        val xmlAttrResult = ContainerVrMetadataDetector.detect(
            stereoMode = ContainerVrMetadataDetector.STEREO_MODE_NO_VALUE,
            projectionData = null,
            metadataHints = listOf("GSpherical:Spherical=\"true\" GSpherical:StereoMode=\"top-bottom\""),
            width = 4096,
            height = 4096
        )
        assertNotNull(xmlAttrResult)
        assertEquals(vr360Tb, xmlAttrResult!!.format)
    }

    @Test
    fun `parses 64-bit largesize ISO boxes for proj and equi and safely rejects malformed largesize`() {
        val payload = buildRawEquiPayload(boundsLeftFrac = 0.25, boundsRightFrac = 0.25)
        val largeEquiSize = 16L + payload.size
        val largeEquiBox = ByteBuffer.allocate(largeEquiSize.toInt())
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(1) // largesize marker
            .put("equi".toByteArray(Charsets.US_ASCII))
            .putLong(largeEquiSize)
            .put(payload)
            .array()
        val largeProjSize = 16L + largeEquiBox.size
        val largeProjBox = ByteBuffer.allocate(largeProjSize.toInt())
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(1) // largesize marker
            .put("proj".toByteArray(Charsets.US_ASCII))
            .putLong(largeProjSize)
            .put(largeEquiBox)
            .array()

        val result = ContainerVrMetadataDetector.detect(
            stereoMode = ContainerVrMetadataDetector.STEREO_MODE_LEFT_RIGHT,
            projectionData = largeProjBox,
            width = 5760,
            height = 2880
        )
        assertNotNull(result)
        assertEquals(vr180Sbs, result!!.format)
        assertTrue(result.isAuthoritativeContainer)

        // Truncated largesize header (< 16 bytes) must fail cleanly without throwing
        val truncatedLargeBox = ByteBuffer.allocate(12)
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(1)
            .put("proj".toByteArray(Charsets.US_ASCII))
            .putInt(0)
            .array()
        assertNull(
            ContainerVrMetadataDetector.detect(
                stereoMode = ContainerVrMetadataDetector.STEREO_MODE_NO_VALUE,
                projectionData = truncatedLargeBox,
                width = 1920,
                height = 1080
            )
        )
    }

    private fun buildRawEquiPayload(boundsLeftFrac: Double, boundsRightFrac: Double): ByteArray {
        val scale = 4_294_967_296.0
        val left = (boundsLeftFrac * scale).toLong().toInt()
        val right = (boundsRightFrac * scale).toLong().toInt()
        return ByteBuffer.allocate(20)
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(0) // version + flags
            .putInt(0) // top
            .putInt(0) // bottom
            .putInt(left)
            .putInt(right)
            .array()
    }

    private fun buildProjBoxWithEqui(boundsLeftFrac: Double, boundsRightFrac: Double): ByteArray {
        val payload = buildRawEquiPayload(boundsLeftFrac, boundsRightFrac)
        val equiBox = ByteBuffer.allocate(8 + payload.size)
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(8 + payload.size)
            .put("equi".toByteArray(Charsets.US_ASCII))
            .put(payload)
            .array()
        return ByteBuffer.allocate(8 + equiBox.size)
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(8 + equiBox.size)
            .put("proj".toByteArray(Charsets.US_ASCII))
            .put(equiBox)
            .array()
    }

    private fun buildProjBoxWithFourcc(childFourcc: String): ByteArray {
        val childSize = 12
        val child = ByteBuffer.allocate(childSize)
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(childSize)
            .put(childFourcc.toByteArray(Charsets.US_ASCII))
            .putInt(0)
            .array()
        return ByteBuffer.allocate(8 + child.size)
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(8 + child.size)
            .put("proj".toByteArray(Charsets.US_ASCII))
            .put(child)
            .array()
    }
}
