package com.spatialmedia.data.voice

import com.spatialmedia.data.security.RedactingDiagnosticLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DoubaoStreamingAsrProtocolTest {

    @Test
    fun `buildFullClientRequestFrame produces valid Volcengine v3 gzip JSON frame`() {
        val frame = DoubaoStreamingAsrProtocol.buildFullClientRequestFrame(
            uid = "test-quest3",
            sequence = null,
            useGzip = true,
            endWindowSizeMs = 800
        )

        assertTrue("Frame must include 4-byte header + 4-byte payload size", frame.size > 8)
        assertEquals(0x11.toByte(), frame[0])
        assertEquals(0x10.toByte(), frame[1]) // FULL_CLIENT_REQUEST(1) | NO_SEQUENCE(0)
        assertEquals(0x11.toByte(), frame[2]) // JSON(1) | GZIP(1)
        assertEquals(0x00.toByte(), frame[3])

        val payloadSize = ByteBuffer.wrap(frame, 4, 4).order(ByteOrder.BIG_ENDIAN).int
        assertEquals(frame.size - 8, payloadSize)

        val jsonText = String(
            DoubaoStreamingAsrProtocol.gzipDecompress(frame.copyOfRange(8, frame.size)),
            Charsets.UTF_8
        )
        assertTrue(jsonText.contains(""""uid":"test-quest3""""))
        assertTrue(jsonText.contains(""""format":"pcm""""))
        assertTrue(jsonText.contains(""""rate":16000"""))
        assertTrue(jsonText.contains(""""enable_punc":false"""))
        assertTrue(jsonText.contains(""""show_utterances":true"""))
    }

    @Test
    fun `buildAudioChunkFrame encodes normal, final, and sequenced flags accurately`() {
        val pcm = ByteArray(320) { (it and 0xFF).toByte() }

        val normal = DoubaoStreamingAsrProtocol.buildAudioChunkFrame(
            pcmBytes = pcm,
            isLast = false,
            sequence = null,
            useGzip = false
        )
        assertEquals(0x11.toByte(), normal[0])
        assertEquals(0x20.toByte(), normal[1]) // AUDIO_ONLY(2) | NO_SEQUENCE(0)
        assertEquals(0x00.toByte(), normal[2]) // NONE(0) | NONE(0)
        val normalPayloadSize = ByteBuffer.wrap(normal, 4, 4).order(ByteOrder.BIG_ENDIAN).int
        assertEquals(pcm.size, normalPayloadSize)

        val finalNoSeq = DoubaoStreamingAsrProtocol.buildAudioChunkFrame(
            pcmBytes = ByteArray(0),
            isLast = true,
            sequence = null,
            useGzip = true
        )
        assertEquals(0x22.toByte(), finalNoSeq[1]) // AUDIO_ONLY(2) | LAST_NO_SEQUENCE(2)
        assertEquals(0x00.toByte(), finalNoSeq[2]) // Empty payload disables gzip
        assertEquals(0, ByteBuffer.wrap(finalNoSeq, 4, 4).order(ByteOrder.BIG_ENDIAN).int)

        val finalWithSeq = DoubaoStreamingAsrProtocol.buildAudioChunkFrame(
            pcmBytes = pcm,
            isLast = true,
            sequence = 7,
            useGzip = true
        )
        assertEquals(0x23.toByte(), finalWithSeq[1]) // AUDIO_ONLY(2) | LAST_WITH_SEQUENCE(3)
        assertEquals(0x01.toByte(), finalWithSeq[2]) // NONE(0) | GZIP(1)
        val seq = ByteBuffer.wrap(finalWithSeq, 4, 4).order(ByteOrder.BIG_ENDIAN).int
        assertEquals(-7, seq)
    }

    @Test
    fun `parseServerFrame decodes sequenced gzip FULL_SERVER_RESPONSE for partial and final frames`() {
        val partialJson = """{"result":{"text":"星际穿","utterances":[{"text":"星际穿","definite":false}]}}"""
        val partialFrame = buildMockServerResponseFrame(
            flags = DoubaoStreamingAsrProtocol.FLAG_POS_SEQUENCE,
            sequence = 2,
            jsonBody = partialJson,
            gzip = true
        )
        val parsedPartial = DoubaoStreamingAsrProtocol.parseServerFrame(partialFrame)
        assertTrue(parsedPartial is DoubaoStreamingAsrProtocol.ServerMessage.Transcript)
        parsedPartial as DoubaoStreamingAsrProtocol.ServerMessage.Transcript
        assertEquals("星际穿", parsedPartial.text)
        assertEquals(2, parsedPartial.sequence)
        assertFalse(parsedPartial.isDefinite)
        assertFalse(parsedPartial.isFinal)

        val finalJson = """{"result":{"text":"星际穿越。","utterances":[{"text":"星际穿越。","definite":true}]}}"""
        val finalFrame = buildMockServerResponseFrame(
            flags = DoubaoStreamingAsrProtocol.FLAG_LAST_WITH_SEQUENCE,
            sequence = -3,
            jsonBody = finalJson,
            gzip = false
        )
        val parsedFinal = DoubaoStreamingAsrProtocol.parseServerFrame(finalFrame)
        assertTrue(parsedFinal is DoubaoStreamingAsrProtocol.ServerMessage.Transcript)
        parsedFinal as DoubaoStreamingAsrProtocol.ServerMessage.Transcript
        assertEquals("星际穿越。", parsedFinal.text)
        assertEquals(-3, parsedFinal.sequence)
        assertTrue(parsedFinal.isDefinite)
        assertTrue(parsedFinal.isFinal)
    }

    @Test
    fun `parseServerFrame decodes SERVER_ERROR_RESPONSE frame`() {
        val msgBytes = "resource not granted".toByteArray(Charsets.UTF_8)
        val buf = ByteBuffer.allocate(4 + 4 + 4 + msgBytes.size).order(ByteOrder.BIG_ENDIAN)
        buf.put(0x11.toByte())
        buf.put(0xF0.toByte()) // SERVER_ERROR_RESPONSE(15) | 0
        buf.put(0x00.toByte())
        buf.put(0x00.toByte())
        buf.putInt(45000030)
        buf.putInt(msgBytes.size)
        buf.put(msgBytes)

        val parsed = DoubaoStreamingAsrProtocol.parseServerFrame(buf.array())
        assertTrue(parsed is DoubaoStreamingAsrProtocol.ServerMessage.Error)
        parsed as DoubaoStreamingAsrProtocol.ServerMessage.Error
        assertEquals(45000030, parsed.code)
        assertEquals("resource not granted", parsed.message)
    }

    @Test
    fun `sanitizeSearchTranscript removes trailing punctuation while keeping internal title punctuation`() {
        assertEquals("星际穿越", DoubaoStreamingAsrProtocol.sanitizeSearchTranscript("  星际穿越。  "))
        assertEquals("流浪地球2", DoubaoStreamingAsrProtocol.sanitizeSearchTranscript("流浪地球2！"))
        assertEquals("蜘蛛侠：英雄无归", DoubaoStreamingAsrProtocol.sanitizeSearchTranscript("蜘蛛侠：英雄无归。"))
        assertEquals("Dune: Part Two", DoubaoStreamingAsrProtocol.sanitizeSearchTranscript("  Dune:   Part Two? "))
        assertEquals("", DoubaoStreamingAsrProtocol.sanitizeSearchTranscript("  。！？ "))
    }

    @Test
    fun `computeRmsLevel distinguishes silence from loud PCM speech`() {
        val silence = ByteArray(640)
        assertEquals(0f, DoubaoStreamingAsrProtocol.computeRmsLevel(silence), 0.0001f)

        val loudPcm = ByteArray(640)
        val bb = ByteBuffer.wrap(loudPcm).order(ByteOrder.LITTLE_ENDIAN)
        repeat(320) { idx ->
            bb.putShort(if (idx % 2 == 0) 12_000 else -12_000)
        }
        val level = DoubaoStreamingAsrProtocol.computeRmsLevel(loudPcm)
        assertTrue("Expected high speech level > 0.7, got $level", level > 0.7f && level <= 1.0f)
    }

    @Test
    fun `LogRedactor scrubs Volcengine ASR headers`() {
        val sample = "Headers: X-Api-App-Key: 9999999999\nX-Api-Access-Key: fake_token_value_12345\nx-api-key: 00000000-1111-2222-3333-444444444444"
        val redacted = RedactingDiagnosticLogger.redact(sample)
        assertFalse(redacted.contains("9999999999"))
        assertFalse(redacted.contains("fake_token_value_12345"))
        assertFalse(redacted.contains("00000000-1111-2222-3333-444444444444"))
        assertTrue(redacted.contains("[REDACTED]"))
    }

    @Test
    fun `DoubaoAsrConfig selects x-api-key for UUID API Key and legacy dual headers for classic token`() {
        val v2KeyConfig = DoubaoAsrConfig(
            appId = "1000000000",
            accessToken = "11111111-2222-3333-4444-555555555555",
            resourceId = "volc.seedasr.sauc.duration"
        )
        assertTrue(v2KeyConfig.isConfigured)
        assertEquals(DoubaoAuthMode.API_KEY, v2KeyConfig.preferredAuthMode())
        assertEquals(DoubaoAuthMode.APP_AND_ACCESS_TOKEN, v2KeyConfig.alternateAuthMode())
        assertEquals("volc.bigasr.sauc.duration", v2KeyConfig.alternateResourceId())

        val v2KeyOnly = DoubaoAsrConfig(
            appId = "",
            accessToken = "11111111-2222-3333-4444-555555555555"
        )
        assertTrue(v2KeyOnly.isConfigured)
        assertEquals(DoubaoAuthMode.API_KEY, v2KeyOnly.preferredAuthMode())

        val legacyConfig = DoubaoAsrConfig(
            appId = "1000000000",
            accessToken = "LegacyNonUuidAccessToken_Example123",
            resourceId = "volc.bigasr.sauc.duration"
        )
        assertTrue(legacyConfig.isConfigured)
        assertEquals(DoubaoAuthMode.APP_AND_ACCESS_TOKEN, legacyConfig.preferredAuthMode())
        assertEquals(DoubaoAuthMode.API_KEY, legacyConfig.alternateAuthMode())
        assertEquals("volc.seedasr.sauc.duration", legacyConfig.alternateResourceId())
    }

    @Test
    fun `gzipDecompress enforces maximum decompressed size cap and parseServerFrame rejects oversized gzip frames`() {
        val smallBomb = ByteArray(64 * 1024) { 'A'.code.toByte() }
        val smallCompressed = DoubaoStreamingAsrProtocol.gzipCompress(smallBomb)
        var threwLimitException = false
        try {
            DoubaoStreamingAsrProtocol.gzipDecompress(smallCompressed, maxBytes = 1024)
        } catch (_: IllegalArgumentException) {
            threwLimitException = true
        }
        assertTrue("gzipDecompress must throw IllegalArgumentException when cap is exceeded", threwLimitException)

        // 构造超过 4MB 默认解压上限的高压缩比 GZIP 帧（零字节 4MB+4KB 压缩后仅约 4KB）
        val hugePayload = ByteArray(DoubaoStreamingAsrProtocol.MAX_DECOMPRESSED_BYTES + 4096)
        val hugeCompressed = DoubaoStreamingAsrProtocol.gzipCompress(hugePayload)
        val buf = ByteBuffer.allocate(4 + 4 + hugeCompressed.size).order(ByteOrder.BIG_ENDIAN)
        buf.put(0x11.toByte())
        buf.put((DoubaoStreamingAsrProtocol.MSG_FULL_SERVER_RESPONSE shl 4).toByte())
        buf.put(((DoubaoStreamingAsrProtocol.SERIALIZATION_JSON shl 4) or DoubaoStreamingAsrProtocol.COMPRESSION_GZIP).toByte())
        buf.put(0x00.toByte())
        buf.putInt(hugeCompressed.size)
        buf.put(hugeCompressed)

        val parsed = DoubaoStreamingAsrProtocol.parseServerFrame(buf.array())
        assertTrue("Oversized GZIP response frame must yield Error instead of OOM", parsed is DoubaoStreamingAsrProtocol.ServerMessage.Error)
    }

    private fun buildMockServerResponseFrame(
        flags: Int,
        sequence: Int?,
        jsonBody: String,
        gzip: Boolean
    ): ByteArray {
        val raw = jsonBody.toByteArray(Charsets.UTF_8)
        val payload = if (gzip) DoubaoStreamingAsrProtocol.gzipCompress(raw) else raw
        val totalSize = 4 + (if (sequence != null) 4 else 0) + 4 + payload.size
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.BIG_ENDIAN)
        buf.put(0x11.toByte())
        buf.put(((DoubaoStreamingAsrProtocol.MSG_FULL_SERVER_RESPONSE shl 4) or (flags and 0x0F)).toByte())
        buf.put(((DoubaoStreamingAsrProtocol.SERIALIZATION_JSON shl 4) or (if (gzip) 1 else 0)).toByte())
        buf.put(0x00.toByte())
        if (sequence != null) {
            buf.putInt(sequence)
        }
        buf.putInt(payload.size)
        buf.put(payload)
        return buf.array()
    }
}
