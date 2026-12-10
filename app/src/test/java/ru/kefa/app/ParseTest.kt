package ru.kefa.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.kefa.core.model.Source

class ParseTest {
    private val raw = """
        {"updatedAt":"2026-12-07T20:00:00.000Z","stale":false,"degraded":false,"freshCount":2,
         "totalCells":2,"offeredCells":2,"notOfferedCount":0,
         "zones":[
           {"id":"center","name":"Центр","tariff":"econom","tariffName":"Эконом","cellId":"center:econom",
            "status":"ok","kef":1.23,"kefMin":1.1,"kRaw":1.23,"extraRub":45,"baseDrift":false,"perKm":16.0,"perMin":7.4,
            "ageSec":12,"baseVersion":"v0-manual"},
           {"id":"south","name":"Юг","tariff":"comfort","tariffName":"Комфорт","cellId":"south:comfort",
            "status":"stale","kef":null,"baseDrift":true,"perKm":13.0,"perMin":6.0,"ageSec":95,
            "baseVersion":"v1","lastError":"low rate"}
         ]}
    """.trimIndent()

    @Test fun parsesCellsAndStatuses() {
        val s = Parse.snapshot(raw)
        assertEquals(2, s.cells.size)
        assertEquals("center:econom", s.cells[0].cellId)
        assertEquals(1.23, s.cells[0].kef!!, 0.0001)
        assertEquals(45, s.cells[0].extraRub)
        assertEquals("stale", s.cells[1].status)
        assertNull(s.cells[1].kef)
        assertNull(s.cells[1].extraRub)
        assertTrue(s.cells[1].baseDrift)
        assertEquals(95L, s.cells[1].ageSec)
    }

    @Test fun filtersByTariff() {
        val s = Parse.snapshot(raw)
        assertEquals(1, s.forTariff("econom").size)
        assertEquals(2, s.forTariff("").size)
        assertEquals(0, s.forTariff("vip").size)
    }

    @Test fun toleratesMissingTariffFields() {
        val s = Parse.snapshot("""{"zones":[{"id":"a","name":"A"}]}""")
        assertEquals("a:econom", s.cells[0].cellId)
        assertEquals("econom", s.cells[0].tariff)
        assertEquals("no_data", s.cells[0].status)
    }

    @Test fun emptyBodyIsSafe() {
        val s = Parse.snapshot("""{"zones":[]}""")
        assertEquals(0, s.cells.size)
    }

    @Test fun parsesSourceWithBackwardCompatibility() {
        val s = Parse.snapshot(
            """{"zones":[
                {"id":"a","source":"local","observedAtMs":1765000000000},
                {"id":"b"},
                {"id":"c","measuredAt":1765000000001},
                {"id":"d","measuredAt":0}
            ]}"""
        )
        assertEquals(Source.LOCAL, s.cells[0].source)
        assertEquals(1765000000000L, s.cells[0].observedAtMs)
        assertEquals(Source.DISPATCH, s.cells[1].source)
        assertNull(s.cells[1].observedAtMs)
        assertEquals(1765000000001L, s.cells[2].observedAtMs)
        assertNull(s.cells[3].observedAtMs)
    }

    @Test fun sourceIsCaseInsensitive() {
        val s = Parse.snapshot("""{"zones":[{"id":"a","source":"LOCAL"},{"id":"b","source":"Local"}]}""")
        assertEquals(Source.LOCAL, s.cells[0].source)
        assertEquals(Source.LOCAL, s.cells[1].source)
    }

    @Test fun unknownSourceFallsBackToDispatch() {
        val s = Parse.snapshot("""{"zones":[{"id":"a","source":"server"},{"id":"b","source":null},{"id":"c","source":""}]}""")
        assertEquals(Source.DISPATCH, s.cells[0].source)
        assertEquals(Source.DISPATCH, s.cells[1].source)
        assertEquals(Source.DISPATCH, s.cells[2].source)
    }

    @Test fun githubReleaseParsed() {
        val digest = "a".repeat(64)
        val m = Parse.githubRelease(
            """{"tag_name":"v48","body":"заметки","assets":[
               {"name":"notes.txt","browser_download_url":"https://x/notes.txt"},
               {"name":"radarkefa-48.apk","browser_download_url":"https://x/app.apk","size":10,"digest":"sha256:$digest"}]}"""
        )
        assertEquals(48, m?.versionCode)
        assertEquals("1.0.48", m?.versionName)
        assertEquals(digest, m?.sha256)
        assertEquals(10L, m?.size)
        assertEquals("заметки", m?.notes)
        val noDigest = Parse.githubRelease(
            """{"tag_name":"v49","assets":[{"name":"x.apk","browser_download_url":"https://x/app.apk","size":7}]}"""
        )
        assertEquals("", noDigest?.sha256)
        assertNull(Parse.githubRelease("""{"tag_name":"nightly","assets":[]}"""))
        assertNull(Parse.githubRelease("""{"tag_name":"v50","assets":[{"name":"notes.txt","browser_download_url":"https://x/n.txt"}]}"""))
    }

    @Test fun nullsStayNull() {
        val s = Parse.snapshot("""{"stoppedReason":null,"updatedAt":null,"zones":[{"id":"a","name":"A","lastError":null,"baseVersion":null,"kef":null}]}""")
        assertNull(s.stoppedReason)
        assertNull(s.updatedAt)
        assertNull(s.cells[0].lastError)
        assertNull(s.cells[0].baseVersion)
    }

    @Test fun commandsParsedWithNonce() {        val (nonce, list) = Parse.commands("""{"nonce":42,"commands":[{"id":"c1","type":"collect_logs"}]}""")
        assertEquals(42L, nonce)
        assertEquals(1, list.size)
        assertEquals("collect_logs", list[0].type)
    }

    @Test fun parsesNearbyWithSectors() {
        val raw = """
            {"probe":"p1","radiusKm":1,"pending":2,"degraded":false,
             "here":[{"id":"p56.990_40.970","name":"Точка","tariff":"econom","tariffName":"Эконом",
                      "cellId":"p56.990_40.970:econom","status":"ok","kef":1.15,"extraRub":13,"baseDrift":false,
                      "perKm":15.0,"perMin":7.0,"ageSec":3,"source":"local","observedAtMs":1765000000000}],
             "ring":[{"dir":"С","bearing":0,"distanceKm":1,"cells":[
                       {"id":"p57.000_40.970","tariff":"econom","status":"pending","extraRub":null}]},
                     {"dir":"В","bearing":90,"distanceKm":1,"cells":[]}]}
        """.trimIndent()
        val n = Parse.nearby(raw)
        assertEquals(1, n!!.here.size)
        assertEquals(Source.LOCAL, n.here[0].source)
        assertEquals(1765000000000L, n.here[0].observedAtMs)
        assertEquals(13, n.here[0].extraRub)
        assertEquals(15.0, n.here[0].perKm!!, 0.0001)
        assertEquals(2, n.ring.size)
        assertEquals("С", n.ring[0].dir)
        assertEquals("pending", n.ring[0].cells[0].status)
        assertEquals(2, n.pending)
        assertEquals(1.0, n.radiusKm, 0.0001)
        assertNull(Parse.nearby("""{"bad":1}"""))
    }
}
