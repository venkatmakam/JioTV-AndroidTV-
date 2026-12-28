package com.fenyx.jtv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomPlaylistTest {
    private val m3u = """
        #EXTM3U
        #EXTINF:-1 tvg-id="144" tvg-name="Zee TV HD" group-title="Sports",Zee TV HD
        http://iptv.example:8080/user/pass/101
        #EXTINF:-1 tvg-name="Local News" group-title="News",Local News
        http://iptv.example:8080/user/pass/102.m3u8
        #EXTINF:-1 tvg-name="No Group",No Group
        http://iptv.example:8080/user/pass/103.ts
        #EXTINF:-1 tvg-name="A Film" group-title="Movies",A Film
        http://iptv.example:8080/movie/user/pass/9.mp4
        #EXTINF:-1 tvg-name="An Episode" group-title="Series",An Episode
        http://iptv.example:8080/series/user/pass/7.mkv
    """.trimIndent()

    private val a = Playlist(id = "aaaa", name = "Home IPTV", block = 0)
    private val b = Playlist(id = "bbbb", name = "Other", block = 3)
    private fun parse() = ZeeRepository.parseM3u(m3u, raw = true)

    @Test fun playlistChannelsNeverTakeAJioNumberOrCategory() {
        val list = CustomPlaylist.numbered(a, parse())
        assertEquals(listOf("Zee TV HD", "Local News", "No Group"), list.map { it.name }) // films/series dropped
        assertEquals(listOf("pl:aaaa:Sports", "pl:aaaa:News", "pl:aaaa:Home IPTV"), list.map { it.group })
        assertEquals("Sports", CustomPlaylist.displayGroup(list[0].group))
        assertEquals("aaaa", CustomPlaylist.playlistOfGroup(list[0].group))
        list.forEach {
            assertTrue(it.channelNumber in CustomPlaylist.FIRST until CustomPlaylist.FIRST + CustomPlaylist.BLOCK)
            assertEquals("Other", it.language)
        }
        assertFalse(CustomPlaylist.isCustom(144))
        assertFalse(CustomPlaylist.isCustom(3632))
        assertFalse(CustomPlaylist.isCustom(9001)) // bundled third-party fallback ids
        assertFalse(CustomPlaylist.isPlaylistGroup("Sports"))
    }

    @Test fun eachPlaylistKeepsItsOwnBlock() {
        val nb = CustomPlaylist.numbered(b, parse())
        val base = CustomPlaylist.FIRST + 3 * CustomPlaylist.BLOCK
        assertTrue(nb.all { it.channelNumber in base until base + CustomPlaylist.BLOCK })
        // Same channels in another playlist never share a number with the first one.
        val na = CustomPlaylist.numbered(a, parse()).map { it.channelNumber }.toSet()
        assertTrue(nb.none { it.channelNumber in na })
    }

    @Test fun shownNumbersArePositionsUnlessEveryChannelHasItsOwn() {
        assertEquals(listOf(1, 2, 3), CustomPlaylist.numbered(a, parse()).map { it.stbNumber })
        val withChno = ZeeRepository.parseM3u(
            "#EXTM3U\n#EXTINF:-1 tvg-chno=\"7\",Seven\nhttp://x.example/7\n#EXTINF:-1 tvg-chno=\"12\",Twelve\nhttp://x.example/12\n", raw = true,
        )
        assertEquals(listOf(7, 12), CustomPlaylist.numbered(a, withChno).map { it.stbNumber })
    }

    @Test fun numbersAreStableAcrossReorderAndXtreamPasswordChange() {
        val before = CustomPlaylist.numbered(a, parse()).associate { it.name to it.channelNumber }
        assertEquals(before, CustomPlaylist.numbered(a, parse().reversed()).associate { it.name to it.channelNumber })
        val x = a.copy(kind = Playlist.XTREAM)
        val old = CustomPlaylist.numbered(x, parse()).map { it.channelNumber }
        val newPass = ZeeRepository.parseM3u(m3u.replace("/user/pass/", "/user/newpass/"), raw = true)
        assertEquals(old, CustomPlaylist.numbered(x, newPass).map { it.channelNumber })
    }

    @Test fun clashesGetDistinctNumbersInsideTheBlock() {
        val one = parse().first()
        val list = CustomPlaylist.numbered(a, List(50) { one })
        assertEquals(50, list.map { it.channelNumber }.toSet().size)
        assertTrue(list.all { it.channelNumber in CustomPlaylist.FIRST until CustomPlaylist.FIRST + CustomPlaylist.BLOCK })
    }

    @Test fun downloadKeepsOnlyLiveEntriesWithTheirTags() {
        val text = CustomPlaylist.keepLive(
            (m3u + "\n#EXTINF:-1,Keyed\n#KODIPROP:inputstream.adaptive.license_key=aa:bb\nhttps://cdn.example/k.mpd\nhttp://orphan.example/no-extinf").lineSequence()
        )!!
        val names = ZeeRepository.parseM3u(text, raw = true).map { it.name }
        assertEquals(listOf("Zee TV HD", "Local News", "No Group", "Keyed"), names)
        assertTrue("license_key=aa:bb" in text)
        assertFalse("/movie/" in text || "/series/" in text || "orphan" in text)
        assertNull(CustomPlaylist.keepLive("#EXTM3U\nnot a playlist".lineSequence()))
    }

    @Test fun xtreamApiEntryKeepsTheStreamIdKeyOfAGetPhpLink() {
        val x = Playlist(id = "xxxx", name = "X", kind = Playlist.XTREAM, server = "http://iptv.example:8080", user = "user", pass = "pass", block = 1)
        val api = "#EXTM3U\n" + CustomPlaylist.xtreamEntry("http://iptv.example:8080", "user", "pass", "ts", "101",
            "Zee \"TV\" HD", "http://l/1.png", "zee.in", "Hindi", 4)
        val zc = ZeeRepository.parseM3u(api, raw = true).single()
        assertEquals("Zee TV HD", zc.name)
        assertEquals("Hindi", zc.group)
        assertEquals("http://iptv.example:8080/live/user/pass/101.ts", zc.streamUrl)
        // Same channel number as the get.php link for stream 101, so favourites survive the switch.
        val getPhp = CustomPlaylist.numbered(x, parse()).first { it.name == "Zee TV HD" }.channelNumber
        assertEquals(getPhp, CustomPlaylist.numbered(x, listOf(zc)).single().channelNumber)
    }

    @Test fun playlistDrmTakesAWidevineLinkOrAJsonKeySet() {
        fun lic(key: String) = CustomPlaylist.license(ZeeRepository.parseM3u(
            "#EXTM3U\n#EXTINF:-1,A\n#KODIPROP:inputstream.adaptive.license_key=$key\nhttps://cdn.example/a.mpd\n", raw = true).single())
        assertEquals("https://lic.example/wv?id=1", lic("https://lic.example/wv?id=1|User-Agent=x|R{SSM}|"))
        val json = """{"keys":[{"kty":"oct","kid":"a","k":"b"}]}"""
        assertEquals("jwk:$json", lic(json))
        assertEquals("", lic(""))
    }

    @Test fun xtreamLoginWithOddCharactersStaysOneLinkSegment() {
        val e = CustomPlaylist.xtreamEntry("http://h", "me", "p?s/w rd", "ts", "55", "N", "", "", "G", 0)
        assertTrue(e.trim().endsWith("http://h/live/me/p%3Fs%2Fw%20rd/55.ts"))
    }

    @Test fun numberedPreservesTvgIdAsEpgId() {
        val list = CustomPlaylist.numbered(a, parse())
        assertEquals("144", list[0].epgId)
        assertEquals("", list[1].epgId)
        assertTrue(list[0].id != "144")
    }

    @Test fun resolvedEpgUrlUsesProvidedUrlOrAppendsEpgXmlGzToDomain() {
        val withExplicit = Playlist(id = "p1", name = "A", url = "https://m3u.example/list/live.m3u?k=1", epgUrl = " https://guide.example/my.xml ")
        assertEquals("https://guide.example/my.xml", withExplicit.resolvedEpgUrl())
        assertNull(Playlist.problem(withExplicit))

        val blankM3u = Playlist(id = "p2", name = "B", url = "http://iptv.example:8080/playlists/all.m3u8?token=abc", epgUrl = "   ")
        assertEquals("http://iptv.example:8080/epg.xml.gz", blankM3u.resolvedEpgUrl())
        assertNull(Playlist.problem(blankM3u))

        val blankXtream = Playlist(id = "p3", name = "C", kind = Playlist.XTREAM, server = "panel.example:9090/", user = "u", pass = "p")
        assertEquals("http://panel.example:9090/epg.xml.gz", blankXtream.resolvedEpgUrl())
        assertNull(Playlist.problem(blankXtream))

        val badEpg = Playlist(id = "p4", name = "D", url = "https://m3u.example/list.m3u", epgUrl = "not-a-url")
        assertEquals(Playlist.Problem.EPG_LINK, Playlist.problem(badEpg))
    }

    @Test fun parseM3uKeepsCatchupSourceAndDaysInRawMode() {
        val sample = """
            #EXTM3U
            #EXTINF:-1 catchup="default" catchup-days="7" catchup-source="http://10.10.0.15:5001/catchup/iptv/598.mpd?utc={utc}" tvg-id="598" tvg-name="SVBC" group-title="Telugu", SVBC
            http://10.10.0.15:5001/live/mpd/598
            #EXTINF:-1 tvg-id="776" tvg-name="No Catchup" group-title="Telugu", No Catchup
            http://10.10.0.15:5001/live/mpd/776
        """.trimIndent()
        val parsed = CustomPlaylist.numbered(a, ZeeRepository.parseM3u(sample, raw = true))
        assertEquals("http://10.10.0.15:5001/catchup/iptv/598.mpd?utc={utc}", parsed[0].catchupSource)
        assertEquals(7, parsed[0].catchupDays)
        assertEquals("", parsed[1].catchupSource)
        assertEquals(0, parsed[1].catchupDays)
    }
}
