package com.fenyx.jtv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.text.SimpleDateFormat
import java.util.Locale
import org.junit.Test

/**
 * Tests the XMLTV timestamp parser used by the EPG pipeline. The format carries an explicit timezone
 * offset, so parsing must yield an absolute instant independent of the device's default timezone.
 */
class EpgRepositoryTest {

    // A fresh formatter per test mirrors production's "one instance per parse" thread-safety rule.
    private fun fmt() = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.ENGLISH)

    @Test
    fun parses_validTimestampToPositiveEpoch() {
        assertTrue(EpgRepository.parseXmltvMillis("20260711183000 +0530", fmt()) > 0)
    }

    @Test
    fun parses_timezoneOffsetAsAbsoluteInstant() {
        // 18:30:00 at +0530 is the same instant as 13:00:00 at +0000.
        val ist = EpgRepository.parseXmltvMillis("20260711183000 +0530", fmt())
        val utc = EpgRepository.parseXmltvMillis("20260711130000 +0000", fmt())
        assertEquals(utc, ist)
    }

    @Test
    fun returnsZero_forMalformedValue() {
        assertEquals(0L, EpgRepository.parseXmltvMillis("not-a-timestamp", fmt()))
    }

    @Test
    fun returnsZero_forNullOrBlank() {
        assertEquals(0L, EpgRepository.parseXmltvMillis(null, fmt()))
        assertEquals(0L, EpgRepository.parseXmltvMillis("   ", fmt()))
    }

    private fun at(xmltv: String) = EpgRepository.parseXmltvMillis(xmltv, fmt())
    private fun show(start: String, stop: String) = EpgProgram("t", "", at(start), at(stop))

    @Test
    fun istDay_rollsOverAtIndianMidnight() {
        val day = EpgRepository.istDay(at("20261104000000 +0530"))
        assertEquals(day - 1, EpgRepository.istDay(at("20261103235959 +0530")))
        // 20:00 UTC is already the next day in India.
        assertEquals(day, EpgRepository.istDay(at("20261103200000 +0000")))
    }

    @Test
    fun guideDay_isTheDayOfTheMiddleShow_evenWhenTheFirstStartsTheEveningBefore() {
        val guide = listOf(
            show("20261103233000 +0530", "20261104010000 +0530"),
            show("20261104010000 +0530", "20261104120000 +0530"),
            show("20261104120000 +0530", "20261104233000 +0530"),
        )
        assertEquals(EpgRepository.istDay(at("20261104120000 +0530")), EpgRepository.guideDay(guide))
        assertEquals(null, EpgRepository.guideDay(emptyList()))
    }

    @Test
    fun normalizeChannelName_collapsesPunctuationAndCase() {
        assertEquals("star sports 1 hd", EpgRepository.normalizeChannelName("  Star-Sports  1 (HD) "))
    }

    @Test
    fun parseXmltvMillisFast_matchesSimpleDateFormatAcrossOffsetsAndLeapDays() {
        val samples = listOf(
            "20261226180400 +0000",
            "20260711183000 +0530",
            "20260101000000 -0500",
            "20240229235959 +0000",
            "20240301000000 +0000",
        )
        val f = fmt()
        for (s in samples) {
            assertEquals("Mismatch for $s", EpgRepository.parseXmltvMillis(s, f), EpgRepository.parseXmltvMillisFast(s, f))
        }
        assertEquals(0L, EpgRepository.parseXmltvMillisFast("bad-value", f))
        assertEquals(0L, EpgRepository.parseXmltvMillisFast(null, f))
    }

    @Test
    fun posterUrl_preservesFullUrlAndPrefixesJioRelativePath() {
        val full = EpgProgram("A", "", 0, 1, poster = "https://cdn.example/show.jpg")
        assertEquals("https://cdn.example/show.jpg", full.posterUrl)
        val rel = EpgProgram("B", "", 0, 1, poster = "epgdata/123.jpg")
        assertEquals("https://jiotvimages.cdn.jio.com/dare_images/shows/epgdata/123.jpg", rel.posterUrl)
        val blank = EpgProgram("C", "", 0, 1, poster = "   ")
        assertEquals(null, blank.posterUrl)
    }

    @Test
    fun parsePlaylistXmltv_matchesEpgIdCaseInsensitiveAndDisplayName() {
        val now = at("20261104120000 +0530")
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tv>
              <channel id="disp.ch"><display-name>Local News HD</display-name></channel>
              <programme start="20261104113000 +0530" stop="20261104123000 +0530" channel="ZEE.TV">
                <title>Tom &amp; Jerry</title>
                <desc>Classic cartoon</desc>
              </programme>
              <programme start="20261104120000 +0530" stop="20261104130000 +0530" channel="disp.ch">
                <title>Midday Bulletin</title>
              </programme>
              <programme start="20261104120000 +0530" stop="20261104130000 +0530" channel="unmatched.ch">
                <title>Should Skip</title>
              </programme>
              <programme start="20261101120000 +0530" stop="20261101130000 +0530" channel="zee.tv">
                <title>Too Old</title>
              </programme>
            </tv>
        """.trimIndent()
        val channels = listOf(
            Channel(id = "1000001", name = "Zee TV", logoUrl = "", group = "pl:p1:Ent", streamUrl = "", source = "p1", epgId = "zee.tv"),
            Channel(id = "1000002", name = "Zee TV Backup", logoUrl = "", group = "pl:p1:Ent", streamUrl = "", source = "p1", epgId = "zee.tv"),
            Channel(id = "1000003", name = "Local News HD", logoUrl = "", group = "pl:p1:News", streamUrl = "", source = "p1", epgId = ""),
        )
        // Use a real pull parser when available on the JVM classpath; Android unit test stub returns null.
        val factory = org.xmlpull.v1.XmlPullParserFactory.newInstance()
        org.junit.Assume.assumeNotNull("XmlPullParserFactory is stubbed in JVM unit tests", factory)
        org.junit.Assume.assumeNotNull("XmlPullParser is stubbed in JVM unit tests", factory.newPullParser())

        val parsed = EpgRepository.parsePlaylistXmltv(xml.byteInputStream(), channels, nowMs = now, dateFormat = fmt())
        assertEquals(listOf("Tom & Jerry"), parsed["1000001"]?.map { it.title })
        assertEquals(listOf("Classic cartoon"), parsed["1000001"]?.map { it.description })
        assertEquals(listOf("Tom & Jerry"), parsed["1000002"]?.map { it.title })
        assertEquals(listOf("Midday Bulletin"), parsed["1000003"]?.map { it.title })
        assertEquals(3, parsed.size)
    }
}
