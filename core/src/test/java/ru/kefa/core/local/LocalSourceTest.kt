package ru.kefa.core.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.kefa.core.ApiError
import ru.kefa.core.Config
import ru.kefa.core.Rates
import ru.kefa.core.model.ObservationStatus
import ru.kefa.core.net.Backoff
import java.io.IOException

class LocalSourceTest {
    private var clock = 1_000_000L
    private var calls = 0
    private val points = mutableListOf<String>()
    private var fail: Exception? = null
    private var failAt: Int? = null

    private fun rate(perKm: Double, perMin: Double, min: Double = 85.0) =
        Rates(perKm, perMin, min, 300, null, null, 4.2, 9.0)

    private val first = rate(13.0, 6.0)
    private val second = rate(14.95, 6.9)

    private fun source(backoff: Backoff = Backoff(jitterMs = { it })) = LocalSource(
        provider = { _, _, lat, lon ->
            calls++
            points += Config.pointId(lat, lon)
            if (failAt == calls) throw ApiError("429", 429)
            fail?.let { throw it }
            mapOf("econom" to first, "comfort" to second)
        },
        now = { clock },
        backoff = backoff,
    )

    private val lat = 56.9999
    private val lon = 40.9739

    @Test
    fun `круг это точка и четыре луча`() {
        val m = source().measure("c", "u", lat, lon)
        assertEquals(5, calls)
        assertEquals(2, m.here.size)
        assertEquals(8, m.ring.size)
        assertFalse(m.cached)
        assertNull(m.error)
        assertEquals(5, points.toSet().size)
        assertTrue(points[0] == Config.pointId(lat, lon))
    }

    @Test
    fun `в пределах 90 секунд отдаётся кэш без сети`() {
        val s = source()
        s.measure("c", "u", lat, lon)
        clock += 89_999
        val m = s.measure("c", "u", lat, lon)
        assertEquals(5, calls)
        assertTrue(m.cached)
        assertEquals(2, m.here.size)
    }

    @Test
    fun `после TTL круг повторяется`() {
        val s = source()
        s.measure("c", "u", lat, lon)
        clock += 90_000
        val m = s.measure("c", "u", lat, lon)
        assertEquals(10, calls)
        assertFalse(m.cached)
    }

    @Test
    fun `чужая точка меряется заново и старый кэш не подставляется`() {
        val s = source()
        s.measure("c", "u", lat, lon)
        clock += 1_000
        val m = s.measure("c", "u", lat + 0.01, lon)
        assertEquals(10, calls)
        assertFalse(m.cached)
        assertTrue(m.here.all { it.cellId.startsWith(Config.pointId(lat + 0.01, lon)) })
    }

    @Test
    fun `ошибка включает паузу и не ходит в сеть`() {
        val s = source()
        fail = ApiError("429", 429)
        val bad = s.measure("c", "u", lat, lon)
        assertNotNull(bad.error)
        assertEquals(1, calls)
        clock += 1_000
        val paused = s.measure("c", "u", lat, lon)
        assertEquals("пауза после лимита", paused.error)
        assertEquals(1, calls)
        assertFalse(paused.cached)
    }

    @Test
    fun `после паузы успех понижает ступень`() {
        val s = source()
        fail = ApiError("429", 429)
        s.measure("c", "u", lat, lon)
        clock += 5 * 60_000
        fail = null
        val ok = s.measure("c", "u", lat, lon)
        assertNull(ok.error)
        assertFalse(ok.cached)
        assertEquals(6, calls)
    }

    @Test
    fun `заниженная база помечается как выброс`() {
        val cheap = rate(10.0, 4.0)
        val s = LocalSource(provider = { _, _, _, _ ->
            mapOf("econom" to cheap, "comfort" to second)
        }, now = { clock })
        val m = s.measure("c", "u", lat, lon)
        val eco = m.here.first { it.cellId.endsWith(":econom") }
        assertEquals(ObservationStatus.OUTLIER, eco.status)
        assertNull(eco.k)
        assertNull(eco.extraRub)
        val comfort = m.here.first { it.cellId.endsWith(":comfort") }
        assertEquals(ObservationStatus.OK, comfort.status)
        assertEquals(1.0, comfort.k!!, 0.001)
    }

    @Test
    fun `пропавший тариф помечается NO_TARIFF`() {
        val s = LocalSource(provider = { _, _, _, _ ->
            mapOf("econom" to first)
        }, now = { clock })
        val m = s.measure("c", "u", lat, lon)
        val comfort = m.here.first { it.cellId.endsWith(":comfort") }
        assertEquals(ObservationStatus.NO_TARIFF, comfort.status)
        assertNull(comfort.k)
    }

    @Test
    fun `вне района не делает ни одного запроса`() {
        val m = source().measure("c", "u", 55.0, 37.0)
        assertEquals(0, calls)
        assertNotNull(m.error)
        assertTrue(m.here.isEmpty())
        assertTrue(m.ring.isEmpty())
    }

    @Test
    fun `сбой луча сохраняет точку и не добивает оставшиеся лучи`() {
        val s = source()
        failAt = 3
        val m = s.measure("c", "u", lat, lon)
        assertEquals(3, calls)
        assertEquals(2, m.here.size)
        assertEquals(2, m.ring.size)
        assertNotNull(m.error)
        clock += 1_000
        val again = s.measure("c", "u", lat, lon)
        assertEquals(3, calls)
        assertTrue(again.cached)
        assertEquals(2, again.here.size)
    }

    @Test
    fun `сетевой сбой не включает паузу и не роняет вызов`() {
        val b = Backoff(jitterMs = { it })
        val s = LocalSource(
            provider = { _, _, _, _ -> calls++; throw IOException("timeout") },
            now = { clock },
            backoff = b,
        )
        val m = s.measure("c", "u", lat, lon)
        assertEquals("нет связи", m.error)
        assertFalse(m.cached)
        assertEquals(0, b.level)
        assertTrue(b.canRequest(clock))
        s.measure("c", "u", lat, lon)
        assertEquals(2, calls)
    }

    @Test
    fun `401 говорит про сессию и не включает паузу`() {
        val b = Backoff(jitterMs = { it })
        val s = LocalSource(
            provider = { _, _, _, _ -> calls++; throw ApiError("auth 401", 401) },
            now = { clock },
            backoff = b,
        )
        val m = s.measure("c", "u", lat, lon)
        assertEquals("сессия истекла", m.error)
        assertEquals(0, b.level)
        assertTrue(b.canRequest(clock))
    }

    @Test
    fun `429 на луче включает паузу и сохраняет точку`() {
        val b = Backoff(jitterMs = { it })
        val s = source(b)
        failAt = 3 // here, первый луч, второй луч
        val m = s.measure("c", "u", lat, lon)
        assertEquals(3, calls)
        assertEquals(2, m.here.size)
        assertEquals(2, m.ring.size)
        assertEquals("429", m.error)
        assertEquals(1, b.level)
        clock += 1_000
        val cached = s.measure("c", "u", lat, lon)
        assertEquals(3, calls)
        assertTrue(cached.cached)
        assertEquals(2, cached.here.size)
    }

    @Test
    fun `кэш старше 10 минут не отдаётся`() {
        val s = source()
        s.measure("c", "u", lat, lon)
        fail = ApiError("429", 429)
        clock += 11 * 60_000
        val gone = s.measure("c", "u", lat, lon)
        assertFalse(gone.cached)
        assertTrue(gone.here.isEmpty())
        assertEquals(6, calls)
    }

    @Test
    fun `перевод часов назад не делает кэш свежим`() {
        val s = source()
        s.measure("c", "u", lat, lon)
        clock -= 5_000
        val m = s.measure("c", "u", lat, lon)
        assertEquals(10, calls)
        assertFalse(m.cached)
    }

    @Test
    fun `смена аккаунта сбрасывает кэш`() {
        val s = source()
        s.measure("cookie-a", "u", lat, lon)
        clock += 1_000
        val m = s.measure("cookie-b", "u", lat, lon)
        assertEquals(10, calls)
        assertFalse(m.cached)
    }

    @Test
    fun `луч вне района пропускается без ошибки`() {
        val s = source()
        // 56.8205 внутри бокса южного якоря, но луч на юг (56.8115) уже за границей.
        val m = s.measure("c", "u", 56.8205, 40.97)
        assertEquals(4, calls)
        assertEquals(2, m.here.size)
        assertEquals(6, m.ring.size)
        assertNull(m.error)
    }

    @Test
    fun `404 на луче не обрывает круг и не считается ошибкой`() {
        var n = 0
        val s = LocalSource(
            provider = { _, _, _, _ ->
                n++
                if (n == 2) throw ApiError("routestats 404", 404)
                mapOf("econom" to first, "comfort" to second)
            },
            now = { clock },
            backoff = Backoff(jitterMs = { it }),
        )
        val m = s.measure("c", "u", lat, lon)
        assertEquals(5, n)
        assertEquals(6, m.ring.size)
        assertNull(m.error)
    }

    @Test
    fun `все лучи без данных дают пометку`() {
        var n = 0
        val s = LocalSource(
            provider = { _, _, _, _ ->
                n++
                if (n == 1) mapOf("econom" to first, "comfort" to second)
                else throw ApiError("routestats 404", 404)
            },
            now = { clock },
            backoff = Backoff(jitterMs = { it }),
        )
        val m = s.measure("c", "u", lat, lon)
        assertEquals(5, n)
        assertTrue(m.ring.isEmpty())
        assertEquals("нет данных по лучам", m.error)
    }

    @Test
    fun `при сбое отдаётся свежий кэш с пометкой ошибки`() {
        val s = source()
        s.measure("c", "u", lat, lon)
        fail = ApiError("429", 429)
        clock += 90_000
        val m = s.measure("c", "u", lat, lon)
        assertTrue(m.cached)
        assertEquals("429", m.error)
        assertEquals(2, m.here.size)
    }

    @Test(expected = IllegalStateException::class)
    fun `неожиданное исключение провайдера пробрасывается`() {
        LocalSource(
            provider = { _, _, _, _ -> throw IllegalStateException("boom") },
            now = { clock },
        ).measure("c", "u", lat, lon)
    }

    @Test
    fun `кэф больше единицы даёт надбавку в рублях`() {
        val high = rate(19.5, 9.0, 127.5) // k=1.5, kMin=1.5
        val s = LocalSource(provider = { _, _, _, _ ->
            mapOf("econom" to high, "comfort" to second)
        }, now = { clock })
        val m = s.measure("c", "u", lat, lon)
        val eco = m.here.first { it.cellId.endsWith(":econom") }
        assertEquals(1.5, eco.k!!, 0.001)
        assertTrue(eco.extraRub!! > 0)
    }
}
