package com.spatialmedia.player

import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrackDisplayFormatterTest {

    @Test
    fun `localizedLanguageName maps common ISO codes to natural Simplified Chinese`() {
        assertEquals("简体中文", TrackDisplayFormatter.localizedLanguageName("zh-CN"))
        assertEquals("简体中文", TrackDisplayFormatter.localizedLanguageName("chs"))
        assertEquals("繁体中文", TrackDisplayFormatter.localizedLanguageName("zh-Hant"))
        assertEquals("粤语", TrackDisplayFormatter.localizedLanguageName("yue"))
        assertEquals("中文", TrackDisplayFormatter.localizedLanguageName("chi"))
        assertEquals("英语", TrackDisplayFormatter.localizedLanguageName("eng"))
        assertEquals("日语", TrackDisplayFormatter.localizedLanguageName("jpn"))
        assertEquals("韩语", TrackDisplayFormatter.localizedLanguageName("kor"))
        assertNull(TrackDisplayFormatter.localizedLanguageName("und"))
        assertNull(TrackDisplayFormatter.localizedLanguageName(""))
    }

    @Test
    fun `audio codec and channel tags format cleanly`() {
        assertEquals("TrueHD", TrackDisplayFormatter.formatAudioCodecTag(MimeTypes.AUDIO_TRUEHD))
        assertEquals("Atmos", TrackDisplayFormatter.formatAudioCodecTag(MimeTypes.AUDIO_E_AC3_JOC))
        assertEquals("DTS-HD", TrackDisplayFormatter.formatAudioCodecTag(MimeTypes.AUDIO_DTS_HD))
        assertEquals("FLAC", TrackDisplayFormatter.formatAudioCodecTag(MimeTypes.AUDIO_FLAC))
        assertEquals("7.1", TrackDisplayFormatter.formatChannelTag(8))
        assertEquals("5.1", TrackDisplayFormatter.formatChannelTag(6))
        assertEquals("2.0", TrackDisplayFormatter.formatChannelTag(2))
    }

    @Test
    fun `formatTrackForUi eliminates duplicate language suffix and splits codec badges`() {
        val audioTrack = PlayerTrackItem(
            id = "a_0_0",
            label = "国语配音 (ZH)",
            language = "zh",
            groupIndex = 0,
            trackIndex = 0,
            isSelected = true,
            codecTag = "TrueHD",
            channelTag = "7.1"
        )
        val formattedAudio = TrackDisplayFormatter.formatTrackForUi(
            track = audioTrack,
            isSubtitle = false,
            fallbackIndex = 1
        )
        assertEquals("国语配音", formattedAudio.primaryTitle)
        assertNull(formattedAudio.secondaryTag)
        assertEquals(listOf("TrueHD · 7.1"), formattedAudio.badges)

        val commentaryTrack = PlayerTrackItem(
            id = "a_0_1",
            label = "Director's Commentary",
            language = "eng",
            groupIndex = 0,
            trackIndex = 1,
            isSelected = false,
            codecTag = "AC3",
            channelTag = "2.0"
        )
        val formattedCommentary = TrackDisplayFormatter.formatTrackForUi(
            track = commentaryTrack,
            isSubtitle = false,
            fallbackIndex = 2
        )
        assertEquals("Director's Commentary", formattedCommentary.primaryTitle)
        assertEquals("英语", formattedCommentary.secondaryTag)
        assertEquals(listOf("AC3 · 2.0"), formattedCommentary.badges)
    }

    @Test
    fun `formatTrackForUi formats external ASS and embedded PGS subtitles cleanly`() {
        val extAss = PlayerTrackItem(
            id = "t_1_0",
            label = "简英双语特效 [外挂]",
            language = "zh-CN",
            groupIndex = 1,
            trackIndex = 0,
            isSelected = true,
            codecTag = "ASS",
            isExternal = true
        )
        val formattedAss = TrackDisplayFormatter.formatTrackForUi(
            track = extAss,
            isSubtitle = true,
            fallbackIndex = 1
        )
        assertEquals("简英双语特效", formattedAss.primaryTitle)
        assertNull(formattedAss.secondaryTag)
        assertEquals(listOf("外挂", "ASS"), formattedAss.badges)

        val rawPgs = PlayerTrackItem(
            id = "t_1_2",
            label = "jpn",
            language = "jpn",
            groupIndex = 1,
            trackIndex = 2,
            isSelected = false,
            codecTag = "PGS 位图"
        )
        val formattedPgs = TrackDisplayFormatter.formatTrackForUi(
            track = rawPgs,
            isSubtitle = true,
            fallbackIndex = 3
        )
        assertEquals("日语", formattedPgs.primaryTitle)
        assertNull(formattedPgs.secondaryTag)
        assertEquals(listOf("PGS 位图"), formattedPgs.badges)
    }

    @Test
    fun `formatTrackForUi falls back gracefully when label and language are missing`() {
        val unknownSub = PlayerTrackItem(
            id = "t_2_4",
            label = "",
            language = "und",
            groupIndex = 2,
            trackIndex = 4,
            isSelected = false,
            codecTag = "SRT"
        )
        val formatted = TrackDisplayFormatter.formatTrackForUi(
            track = unknownSub,
            isSubtitle = true,
            fallbackIndex = 5
        )
        assertEquals("字幕 #5", formatted.primaryTitle)
        assertNull(formatted.secondaryTag)
        assertEquals(listOf("SRT"), formatted.badges)
    }
}
