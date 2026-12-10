package com.spatialmedia.data.webdav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class NfoParserTest {

    @Test
    fun `parses full Kodi and Emby movie NFO with nested ratings and uniqueid`() {
        val xml = """
            <?xml version="1.0" encoding="utf-8" standalone="yes"?>
            <movie>
              <title>流浪地球2</title>
              <originaltitle>The Wandering Earth II</originaltitle>
              <plot>太阳即将毁灭，人类在地球表面建造出巨大的推进器，寻找新的家园。</plot>
              <year>2023</year>
              <runtime>173 min</runtime>
              <ratings>
                <rating name="imdb" max="10">
                  <value>7.9</value>
                </rating>
                <rating name="tmdb" max="10" default="true">
                  <value>8.4</value>
                </rating>
              </ratings>
              <genre>科幻</genre>
              <genre>灾难 / 冒险</genre>
              <uniqueid type="imdb">tt13539646</uniqueid>
              <uniqueid type="tmdb" default="true">842675</uniqueid>
            </movie>
        """.trimIndent()

        val meta = NfoParser.parse(xml)
        assertNotNull(meta)
        meta!!
        assertEquals(NfoType.MOVIE, meta.type)
        assertEquals("流浪地球2", meta.title)
        assertEquals("The Wandering Earth II", meta.originalTitle)
        assertEquals("太阳即将毁灭，人类在地球表面建造出巨大的推进器，寻找新的家园。", meta.plot)
        assertEquals(2023, meta.year)
        assertEquals(8.4f, meta.rating!!, 0.01f)
        assertEquals(listOf("科幻", "灾难", "冒险"), meta.genres)
        assertEquals("842675", meta.tmdbId)
        assertEquals("tt13539646", meta.imdbId)
        assertEquals(173, meta.runtimeMinutes)
    }

    @Test
    fun `parses tvshow and episodedetails NFO files accurately`() {
        val tvShowXml = """
            <tvshow>
              <title>三体</title>
              <originaltitle>Three-Body</originaltitle>
              <outline>纳米科学家汪淼进入神秘的《三体》游戏。</outline>
              <premiered>2023-01-15</premiered>
              <rating>8.7</rating>
              <genre>科幻</genre>
              <genre>悬疑</genre>
              <tmdbid>108545</tmdbid>
            </tvshow>
        """.trimIndent()

        val tvMeta = NfoParser.parse(tvShowXml)!!
        assertEquals(NfoType.TVSHOW, tvMeta.type)
        assertEquals("三体", tvMeta.title)
        assertEquals("Three-Body", tvMeta.originalTitle)
        assertEquals("纳米科学家汪淼进入神秘的《三体》游戏。", tvMeta.plot)
        assertEquals(2023, tvMeta.year)
        assertEquals(8.7f, tvMeta.rating!!, 0.01f)
        assertEquals(listOf("科幻", "悬疑"), tvMeta.genres)
        assertEquals("108545", tvMeta.tmdbId)

        val episodeXml = """
            <episodedetails>
              <title>第一集：科学边界</title>
              <showtitle>三体</showtitle>
              <season>1</season>
              <episode>1</episode>
              <plot>多名顶尖物理学家接连离奇身亡，史强找到汪淼协助调查。</plot>
              <aired>2023-01-15</aired>
              <rating>8.5</rating>
              <runtime>45</runtime>
            </episodedetails>
        """.trimIndent()

        val epMeta = NfoParser.parse(episodeXml)!!
        assertEquals(NfoType.EPISODE, epMeta.type)
        assertEquals("第一集：科学边界", epMeta.title)
        assertEquals("三体", epMeta.showTitle)
        assertEquals(1, epMeta.season)
        assertEquals(1, epMeta.episode)
        assertEquals(2023, epMeta.year)
        assertEquals(8.5f, epMeta.rating!!, 0.01f)
        assertEquals(45, epMeta.runtimeMinutes)
    }

    @Test
    fun `tolerates BOM, illegal XML control characters, bare ampersands, trailing URLs, and broken tags`() {
        val messyXml = "\uFEFF" +
            "<movie>\n" +
            "  <title>Fast & Furious\u0007\u000B</title>\n" +
            "  <originaltitle>Fast & Furious</originaltitle>\n" +
            "  <plot>Street racing & heists with broken tag <unclosed> text</plot>\n" +
            "  <year>2009</year>\n" +
            "  <rating>7.2</rating>\n" +
            "  <genre>动作</genre>\n" +
            "  <genre>犯罪</genre>\n" +
            "  <tmdbid>13804</tmdbid>\n" +
            "</movie>\n" +
            "https://www.imdb.com/title/tt1013752/\n"

        val meta = NfoParser.parse(messyXml)
        assertNotNull(meta)
        meta!!
        assertEquals(NfoType.MOVIE, meta.type)
        assertEquals("Fast & Furious", meta.title)
        assertEquals(2009, meta.year)
        assertEquals(7.2f, meta.rating!!, 0.01f)
        assertEquals(listOf("动作", "犯罪"), meta.genres)
        assertEquals("13804", meta.tmdbId)
    }

    @Test
    fun `returns null for blank or completely non-NFO content`() {
        assertNull(NfoParser.parse(""))
        assertNull(NfoParser.parse("   \n\t  "))
        assertNull(NfoParser.parse("plain text without any nfo tags"))
    }

    @Test
    fun `preserves bare ampersands inside CDATA and decodes supplementary Unicode entities`() {
        val cdataDomXml = """
            <movie>
              <title><![CDATA[Tom & Jerry]]></title>
              <originaltitle>Fast & Furious</originaltitle>
              <plot><![CDATA[Classic Rivalry: Cat & Mouse <original>]]></plot>
              <year>2021</year>
            </movie>
        """.trimIndent()

        val domMeta = NfoParser.parse(cdataDomXml)
        assertNotNull(domMeta)
        domMeta!!
        assertEquals("Tom & Jerry", domMeta.title)
        assertEquals("Fast & Furious", domMeta.originalTitle)
        assertEquals("Classic Rivalry: Cat & Mouse <original>", domMeta.plot)

        // Force fallback regex parser via malformed unclosed tag while verifying CDATA + >0xFFFF entities
        val fallbackXml = """
            <movie>
              <title><![CDATA[Tom & Jerry]]></title>
              <plot>Space &#128640; &amp; Cinema &#x1F3AC; invalid &#999999999; <broken></plot>
              <year>2021</year>
            </movie>
        """.trimIndent()

        val fallbackMeta = NfoParser.parse(fallbackXml)
        assertNotNull(fallbackMeta)
        fallbackMeta!!
        assertEquals("Tom & Jerry", fallbackMeta.title)
        assertEquals("Space 🚀 & Cinema 🎬 invalid &#999999999; <broken>", fallbackMeta.plot)
    }
}
