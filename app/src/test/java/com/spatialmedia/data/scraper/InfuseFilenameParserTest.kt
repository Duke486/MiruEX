package com.spatialmedia.data.scraper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InfuseFilenameParserTest {

    private data class ParserCase(
        val path: String,
        val expectedTitle: String,
        val expectedSecondaryTitle: String? = null,
        val expectedYear: Int? = null,
        val expectedSeason: Int? = null,
        val expectedEpisode: Int? = null,
        val expectedIsTv: Boolean = false,
        val requiredBadges: Set<String> = emptySet(),
        val forbiddenBadges: Set<String> = emptySet(),
        val minConfidence: Float = 0.5f,
        val maxConfidence: Float = 1.0f
    )

    @Test
    fun `parses 55+ real-world movie, TV, anime, VR, 3D and parent-dir cases accurately`() {
        val cases = listOf(
            // ========== 1. 英文电影（14 例） ==========
            ParserCase(
                path = "Dune.Part.Two.2024.2160p.WEB-DL.DDP5.1.Atmos.DV.HDR.H.265-FLUX.mkv",
                expectedTitle = "Dune Part Two",
                expectedYear = 2024,
                requiredBadges = setOf("4K", "WEB-DL", "DDP", "ATMOS", "DV", "HDR", "HEVC"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "Inception (2010) [BluRay 1080p].mp4",
                expectedTitle = "Inception",
                expectedYear = 2010,
                requiredBadges = setOf("BLURAY", "1080P"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "2001.A.Space.Odyssey.1968.2160p.UHD.BluRay.REMUX.HEVC.DTS-HD.MA.5.1-FGT.mkv",
                expectedTitle = "2001 A Space Odyssey",
                expectedYear = 1968,
                requiredBadges = setOf("4K", "BLURAY", "REMUX", "HEVC", "DTS-HD"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "Blade.Runner.2049.2017.2160p.UHD.BluRay.x265.10bit.HDR.TrueHD.7.1.Atmos.mkv",
                expectedTitle = "Blade Runner 2049",
                expectedYear = 2017,
                requiredBadges = setOf("4K", "BLURAY", "HEVC", "10BIT", "HDR", "TRUEHD", "ATMOS"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "1917.2019.2160p.UHD.BluRay.HDR10+.HEVC.mkv",
                expectedTitle = "1917",
                expectedYear = 2019,
                requiredBadges = setOf("4K", "BLURAY", "HDR10+", "HEVC"),
                forbiddenBadges = setOf("HDR"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "2012.2009.1080p.BluRay.x264-GROUP.mkv",
                expectedTitle = "2012",
                expectedYear = 2009,
                requiredBadges = setOf("1080P", "BLURAY", "H264"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "Movies/Action Collection/300.2006.1080p.BluRay.mkv",
                expectedTitle = "300",
                expectedYear = 2006,
                requiredBadges = setOf("1080P", "BLURAY"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "Se7en.1995.REMASTERED.2160p.WEB-DL.H.265.mkv",
                expectedTitle = "Se7en",
                expectedYear = 1995,
                requiredBadges = setOf("4K", "WEB-DL", "HEVC"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "Spider-Man.No.Way.Home.2021.IMAX.2160p.WEB-DL.DV.mkv",
                expectedTitle = "Spider-Man No Way Home",
                expectedYear = 2021,
                requiredBadges = setOf("IMAX", "4K", "WEB-DL", "DV"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "Mad.Max.Fury.Road.2015.2160p.UHD.BluRay.HDR.Atmos.mkv",
                expectedTitle = "Mad Max Fury Road",
                expectedYear = 2015,
                requiredBadges = setOf("4K", "BLURAY", "HDR", "ATMOS"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "WALL-E.2008.1080p.BluRay.x264.mkv",
                expectedTitle = "WALL-E",
                expectedYear = 2008,
                requiredBadges = setOf("1080P", "BLURAY", "H264"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "Mission.Impossible.-.Dead.Reckoning.Part.One.2023.2160p.WEB-DL.mkv",
                expectedTitle = "Mission Impossible - Dead Reckoning Part One",
                expectedYear = 2023,
                requiredBadges = setOf("4K", "WEB-DL"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "The.Adventure.About.Time.2013.1080p.BluRay.mkv",
                expectedTitle = "The Adventure About Time",
                expectedYear = 2013,
                requiredBadges = setOf("1080P", "BLURAY"),
                forbiddenBadges = setOf("DV", "OU"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "Inception (2010) (1).mp4",
                expectedTitle = "Inception",
                expectedYear = 2010,
                expectedIsTv = false,
                minConfidence = 0.75f
            ),

            // ========== 2. 中文与双语电影（10 例） ==========
            ParserCase(
                path = "流浪地球2.The.Wandering.Earth.II.2023.4K.HDR.mkv",
                expectedTitle = "流浪地球2",
                expectedSecondaryTitle = "The Wandering Earth II",
                expectedYear = 2023,
                requiredBadges = setOf("4K", "HDR"),
                minConfidence = 0.90f
            ),
            ParserCase(
                path = "封神第一部：朝歌风云 (2023) 2160p.mkv",
                expectedTitle = "封神第一部：朝歌风云",
                expectedYear = 2023,
                requiredBadges = setOf("4K"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "霸王别姬.Farewell.My.Concubine.1993.1080p.BluRay.x264-WiKi.mkv",
                expectedTitle = "霸王别姬",
                expectedSecondaryTitle = "Farewell My Concubine",
                expectedYear = 1993,
                requiredBadges = setOf("1080P", "BLURAY", "H264"),
                minConfidence = 0.90f
            ),
            ParserCase(
                path = "让子弹飞.2010.国粤双语.1080p.BluRay.mkv",
                expectedTitle = "让子弹飞",
                expectedYear = 2010,
                requiredBadges = setOf("1080P", "BLURAY"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "哪吒之魔童闹海.Ne.Zha.2.2025.2160p.WEB-DL.DDP5.1.Atmos.H265.mkv",
                expectedTitle = "哪吒之魔童闹海",
                expectedSecondaryTitle = "Ne Zha 2",
                expectedYear = 2025,
                requiredBadges = setOf("4K", "WEB-DL", "DDP", "ATMOS", "HEVC"),
                minConfidence = 0.90f
            ),
            ParserCase(
                path = "千与千寻.Spirited.Away.2001.1080p.国日双语.中字.mkv",
                expectedTitle = "千与千寻",
                expectedSecondaryTitle = "Spirited Away",
                expectedYear = 2001,
                requiredBadges = setOf("1080P"),
                minConfidence = 0.90f
            ),
            ParserCase(
                path = "[电影天堂www.dytt89.com]流浪地球2.2023.BD.1080P.国语中字.mp4",
                expectedTitle = "流浪地球2",
                expectedYear = 2023,
                requiredBadges = setOf("BLURAY", "1080P"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "【高分电影】肖申克的救赎.1994.蓝光原盘.杜比视界.mkv",
                expectedTitle = "肖申克的救赎",
                expectedYear = 1994,
                requiredBadges = setOf("REMUX", "BLURAY", "DV"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "无间道（2002）4K.60帧.国粤双语.mp4",
                expectedTitle = "无间道",
                expectedYear = 2002,
                requiredBadges = setOf("4K", "60FPS"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "卧虎藏龙 / Crouching Tiger Hidden Dragon (2000) 2160p.mkv",
                expectedTitle = "卧虎藏龙",
                expectedSecondaryTitle = "Crouching Tiger Hidden Dragon",
                expectedYear = 2000,
                requiredBadges = setOf("4K"),
                minConfidence = 0.90f
            ),

            // ========== 3. 美剧 / 英剧（10 例） ==========
            ParserCase(
                path = "The.Last.of.Us.S01E03.2160p.HDR.mkv",
                expectedTitle = "The Last of Us",
                expectedSeason = 1,
                expectedEpisode = 3,
                expectedIsTv = true,
                requiredBadges = setOf("4K", "HDR"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "Breaking Bad/Season 02/Breaking.Bad.2x05.mkv",
                expectedTitle = "Breaking Bad",
                expectedSeason = 2,
                expectedEpisode = 5,
                expectedIsTv = true,
                minConfidence = 0.80f
            ),
            ParserCase(
                path = "Game.of.Thrones.S08E06.The.Iron.Throne.1080p.AMZN.WEB-DL.DDP5.1.H.264-GoT.mkv",
                expectedTitle = "Game of Thrones",
                expectedSeason = 8,
                expectedEpisode = 6,
                expectedIsTv = true,
                requiredBadges = setOf("1080P", "WEB-DL", "DDP", "H264"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "Friends.S01E01E02.1080p.BluRay.mkv",
                expectedTitle = "Friends",
                expectedSeason = 1,
                expectedEpisode = 1,
                expectedIsTv = true,
                requiredBadges = setOf("1080P", "BLURAY"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "House.of.the.Dragon.2022.S02E04.2160p.MAX.WEB-DL.DV.HDR.H.265.mkv",
                expectedTitle = "House of the Dragon",
                expectedYear = 2022,
                expectedSeason = 2,
                expectedEpisode = 4,
                expectedIsTv = true,
                requiredBadges = setOf("4K", "WEB-DL", "DV", "HDR", "HEVC"),
                minConfidence = 0.90f
            ),
            ParserCase(
                path = "Sherlock/Season 1/01.A.Study.in.Pink.1080p.mkv",
                expectedTitle = "Sherlock",
                expectedSeason = 1,
                expectedEpisode = 1,
                expectedIsTv = true,
                requiredBadges = setOf("1080P"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "The Office (2005)/S03/E12.mkv",
                expectedTitle = "The Office",
                expectedYear = 2005,
                expectedSeason = 3,
                expectedEpisode = 12,
                expectedIsTv = true,
                minConfidence = 0.90f
            ),
            ParserCase(
                path = "TV\\Stranger Things\\Season 04\\Stranger.Things.Season.04.Episode.07.2160p.mkv",
                expectedTitle = "Stranger Things",
                expectedSeason = 4,
                expectedEpisode = 7,
                expectedIsTv = true,
                requiredBadges = setOf("4K"),
                minConfidence = 0.90f
            ),
            ParserCase(
                path = "Shogun.2024.S01E01.Anjin.1080p.DSNP.WEB-DL.DDP5.1.H.264.mkv",
                expectedTitle = "Shogun",
                expectedYear = 2024,
                expectedSeason = 1,
                expectedEpisode = 1,
                expectedIsTv = true,
                requiredBadges = setOf("1080P", "WEB-DL", "DDP", "H264"),
                minConfidence = 0.90f
            ),
            ParserCase(
                path = "Doctor Who (2005)/Specials/01.mkv",
                expectedTitle = "Doctor Who",
                expectedYear = 2005,
                expectedSeason = 0,
                expectedEpisode = 1,
                expectedIsTv = true,
                minConfidence = 0.85f
            ),

            // ========== 4. 国剧 / 日韩剧 / 番剧（13 例） ==========
            ParserCase(
                path = "[ANi] 葬送的芙莉莲 / Sousou no Frieren - 12 [1080P][Baha][CHT].mp4",
                expectedTitle = "葬送的芙莉莲",
                expectedSecondaryTitle = "Sousou no Frieren",
                expectedSeason = 1,
                expectedEpisode = 12,
                expectedIsTv = true,
                requiredBadges = setOf("1080P"),
                minConfidence = 0.90f
            ),
            ParserCase(
                path = "三体.第05集.4K.mkv",
                expectedTitle = "三体",
                expectedSeason = 1,
                expectedEpisode = 5,
                expectedIsTv = true,
                requiredBadges = setOf("4K"),
                minConfidence = 0.80f
            ),
            ParserCase(
                path = "进击的巨人/S04/EP16.mkv",
                expectedTitle = "进击的巨人",
                expectedSeason = 4,
                expectedEpisode = 16,
                expectedIsTv = true,
                minConfidence = 0.80f
            ),
            ParserCase(
                path = "进击的巨人 S04/16.mkv",
                expectedTitle = "进击的巨人",
                expectedSeason = 4,
                expectedEpisode = 16,
                expectedIsTv = true,
                minConfidence = 0.80f
            ),
            ParserCase(
                path = "庆余年.第二季.第12集.2160p.60fps.HDR.mp4",
                expectedTitle = "庆余年",
                expectedSeason = 2,
                expectedEpisode = 12,
                expectedIsTv = true,
                requiredBadges = setOf("4K", "60FPS", "HDR"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "庆余年 第二季/08.mkv",
                expectedTitle = "庆余年",
                expectedSeason = 2,
                expectedEpisode = 8,
                expectedIsTv = true,
                minConfidence = 0.80f
            ),
            ParserCase(
                path = "[LoliHouse] 鬼灭之刃 柱训练篇 / Kimetsu no Yaiba - Hashira Geiko-hen - 04 [WebRip 1080p HEVC-10bit AAC].mkv",
                expectedTitle = "鬼灭之刃 柱训练篇",
                expectedSecondaryTitle = "Kimetsu no Yaiba - Hashira Geiko-hen",
                expectedSeason = 1,
                expectedEpisode = 4,
                expectedIsTv = true,
                requiredBadges = setOf("WEBRIP", "1080P", "HEVC", "10BIT"),
                minConfidence = 0.90f
            ),
            ParserCase(
                path = "[SweetSub&LoliHouse] 间谍过家家 / SPY x FAMILY [07][WebRip][1080p][HEVC-10bit][简日双语].mkv",
                expectedTitle = "间谍过家家",
                expectedSecondaryTitle = "SPY x FAMILY",
                expectedSeason = 1,
                expectedEpisode = 7,
                expectedIsTv = true,
                requiredBadges = setOf("WEBRIP", "1080P", "HEVC", "10BIT"),
                minConfidence = 0.90f
            ),
            ParserCase(
                path = "[VCB-Studio] Frieren - Beyond Journey's End [12][Ma10p_1080p][x265_flac].mkv",
                expectedTitle = "Frieren - Beyond Journey's End",
                expectedSeason = 1,
                expectedEpisode = 12,
                expectedIsTv = true,
                requiredBadges = setOf("1080P", "HEVC"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "繁花.Blossoms.Shanghai.2023.E15.2160p.WEB-DL.H265.mkv",
                expectedTitle = "繁花",
                expectedSecondaryTitle = "Blossoms Shanghai",
                expectedYear = 2023,
                expectedSeason = 1,
                expectedEpisode = 15,
                expectedIsTv = true,
                requiredBadges = setOf("4K", "WEB-DL", "HEVC"),
                minConfidence = 0.90f
            ),
            ParserCase(
                path = "狂飙.EP08.4K.HDR.mkv",
                expectedTitle = "狂飙",
                expectedSeason = 1,
                expectedEpisode = 8,
                expectedIsTv = true,
                requiredBadges = setOf("4K", "HDR"),
                minConfidence = 0.80f
            ),
            ParserCase(
                path = "漫长的季节 (2023)/第01集.mkv",
                expectedTitle = "漫长的季节",
                expectedYear = 2023,
                expectedSeason = 1,
                expectedEpisode = 1,
                expectedIsTv = true,
                minConfidence = 0.90f
            ),
            ParserCase(
                path = "请回答1988.Reply.1988.E03.1080p.mkv",
                expectedTitle = "请回答1988",
                expectedSecondaryTitle = "Reply 1988",
                expectedYear = null,
                expectedSeason = 1,
                expectedEpisode = 3,
                expectedIsTv = true,
                requiredBadges = setOf("1080P"),
                minConfidence = 0.85f
            ),

            // ========== 5. VR / 3D 空间片源（6 例） ==========
            ParserCase(
                path = "Tokyo.Night.Walk.VR180.8K.SBS.mp4",
                expectedTitle = "Tokyo Night Walk",
                expectedIsTv = false,
                requiredBadges = setOf("VR180", "8K", "SBS"),
                minConfidence = 0.50f
            ),
            ParserCase(
                path = "Avatar.2009.3D.HSBS.1080p.mkv",
                expectedTitle = "Avatar",
                expectedYear = 2009,
                expectedIsTv = false,
                requiredBadges = setOf("3D", "HSBS", "1080P"),
                forbiddenBadges = setOf("SBS"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "Kyoto.Cherry.Blossom.VR360.4K.OU.60fps.mp4",
                expectedTitle = "Kyoto Cherry Blossom",
                expectedIsTv = false,
                requiredBadges = setOf("VR360", "4K", "OU", "60FPS"),
                minConfidence = 0.50f
            ),
            ParserCase(
                path = "Gravity.2013.3D.HOU.1080p.BluRay.x264.mkv",
                expectedTitle = "Gravity",
                expectedYear = 2013,
                requiredBadges = setOf("3D", "HOU", "1080P", "BLURAY", "H264"),
                forbiddenBadges = setOf("OU"),
                minConfidence = 0.85f
            ),
            ParserCase(
                path = "Swiss.Alps.Flight.180x180.3DH.8K.HEVC.mp4",
                expectedTitle = "Swiss Alps Flight",
                requiredBadges = setOf("VR180", "SBS", "8K", "HEVC"),
                minConfidence = 0.50f
            ),
            ParserCase(
                path = "Alita.Battle.Angel.2019.3D.Full-SBS.1080p.BluRay.AV1.mkv",
                expectedTitle = "Alita Battle Angel",
                expectedYear = 2019,
                requiredBadges = setOf("3D", "SBS", "1080P", "BLURAY", "AV1"),
                minConfidence = 0.85f
            ),

            // ========== 6. 父目录推理与疑难兜底（5 例） ==========
            ParserCase(
                path = "Movies/Dune Part Two (2024)/BDMV/STREAM/00001.m2ts",
                expectedTitle = "Dune Part Two",
                expectedYear = 2024,
                minConfidence = 0.80f
            ),
            ParserCase(
                path = "电影/盗梦空间 (2010)/movie.mkv",
                expectedTitle = "盗梦空间",
                expectedYear = 2010,
                minConfidence = 0.80f
            ),
            ParserCase(
                path = "鱿鱼游戏.Squid.Game.S01E06.1080p.NF.WEB-DL.mkv",
                expectedTitle = "鱿鱼游戏",
                expectedSecondaryTitle = "Squid Game",
                expectedSeason = 1,
                expectedEpisode = 6,
                expectedIsTv = true,
                requiredBadges = setOf("1080P", "WEB-DL"),
                minConfidence = 0.90f
            ),
            ParserCase(
                path = "怪奇物语.Stranger.Things.S04E09.2160p.NF.WEB-DL.DV.HDR.DDP5.1.Atmos.H.265.mkv",
                expectedTitle = "怪奇物语",
                expectedSecondaryTitle = "Stranger Things",
                expectedSeason = 4,
                expectedEpisode = 9,
                expectedIsTv = true,
                requiredBadges = setOf("4K", "WEB-DL", "DV", "HDR", "DDP", "ATMOS", "HEVC"),
                minConfidence = 0.90f
            ),
            ParserCase(
                path = "VID_20240501_193022.mp4",
                expectedTitle = "VID 20240501 193022",
                minConfidence = 0.0f,
                maxConfidence = 0.40f
            )
        )

        assertTrue("测试用例总数应不少于 50 条", cases.size >= 50)

        for (case in cases) {
            val parsed = InfuseFilenameParser.parse(case.path)
            assertEquals("片名不匹配: ${case.path}", case.expectedTitle, parsed.cleanTitle)
            if (case.expectedSecondaryTitle != null) {
                assertEquals("双语副片名不匹配: ${case.path}", case.expectedSecondaryTitle, parsed.secondaryTitle)
            }
            assertEquals("年份不匹配: ${case.path}", case.expectedYear, parsed.year)
            assertEquals("季数不匹配: ${case.path}", case.expectedSeason, parsed.season)
            assertEquals("集数不匹配: ${case.path}", case.expectedEpisode, parsed.episode)
            assertEquals("剧集标记不匹配: ${case.path}", case.expectedIsTv, parsed.isTvShowHint)

            for (badge in case.requiredBadges) {
                assertTrue(
                    "缺少徽章 $badge（实际=${parsed.mediaBadges}）: ${case.path}",
                    badge in parsed.mediaBadges
                )
            }
            for (forbidden in case.forbiddenBadges) {
                assertFalse(
                    "不应包含误识别徽章 $forbidden（实际=${parsed.mediaBadges}）: ${case.path}",
                    forbidden in parsed.mediaBadges
                )
            }
            assertTrue(
                "置信度过低 (${parsed.confidence} < ${case.minConfidence}): ${case.path}",
                parsed.confidence >= case.minConfidence
            )
            assertTrue(
                "置信度过高 (${parsed.confidence} > ${case.maxConfidence}): ${case.path}",
                parsed.confidence <= case.maxConfidence
            )
        }
    }

    @Test
    fun `parses Chinese numerals for seasons and episodes`() {
        assertEquals(1, InfuseFilenameParser.parseChineseOrArabicInt("一"))
        assertEquals(2, InfuseFilenameParser.parseChineseOrArabicInt("两"))
        assertEquals(10, InfuseFilenameParser.parseChineseOrArabicInt("十"))
        assertEquals(12, InfuseFilenameParser.parseChineseOrArabicInt("十二"))
        assertEquals(25, InfuseFilenameParser.parseChineseOrArabicInt("二十五"))
        assertEquals(108, InfuseFilenameParser.parseChineseOrArabicInt("一百零八"))
        assertEquals(42, InfuseFilenameParser.parseChineseOrArabicInt("042"))
        assertNull(InfuseFilenameParser.parseChineseOrArabicInt(""))
    }

    @Test
    fun `handles empty path gracefully`() {
        val parsed = InfuseFilenameParser.parse("   ")
        assertEquals("", parsed.cleanTitle)
        assertEquals(0f, parsed.confidence, 0.001f)
    }

    @Test
    fun `preserves hyphenated titles like Spider-Man and strips release group only when tail is untouched`() {
        val spiderTech = InfuseFilenameParser.parse("Spider-Man.2002.1080p.BluRay-WiKi.mkv")
        assertEquals("Spider-Man", spiderTech.cleanTitle)
        assertEquals(2002, spiderTech.year)
        assertTrue("1080P" in spiderTech.mediaBadges)
        assertTrue("BLURAY" in spiderTech.mediaBadges)

        val spiderParen = InfuseFilenameParser.parse("Spider-Man (2002).mkv")
        assertEquals("Spider-Man", spiderParen.cleanTitle)
        assertEquals(2002, spiderParen.year)

        val spiderBare = InfuseFilenameParser.parse("Spider-Man.mkv")
        assertEquals("Spider-Man", spiderBare.cleanTitle)

        val bareWithGroup = InfuseFilenameParser.parse("Dune.Part.Two-FLUX.mkv")
        assertEquals("Dune Part Two", bareWithGroup.cleanTitle)
    }

    @Test
    fun `handles long digit cryptic filenames linearly without ReDoS backtracking`() {
        val startNs = System.nanoTime()
        val parsed = InfuseFilenameParser.parse("VID_1234567890123456789012345678901234567890X.mp4")
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        assertEquals("VID 1234567890123456789012345678901234567890X", parsed.cleanTitle)
        assertTrue("解析长数字文件名不应发生正则回溯卡顿，实际耗时=${elapsedMs}ms", elapsedMs < 500L)
    }
}
