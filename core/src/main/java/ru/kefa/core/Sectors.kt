package ru.kefa.core

import java.util.Locale

/**
 * Прямоугольный сектор города. Границы — включительные, но поиск точки
 * канонический: [Sectors.of] относит общую границу к сектору справа/сверху.
 */
data class Sector(
    val id: String,
    val name: String,
    val row: Int,
    val col: Int,
    val latMin: Double,
    val latMax: Double,
    val lonMin: Double,
    val lonMax: Double,
) {
    val centerLat: Double get() = (latMin + latMax) / 2.0
    val centerLon: Double get() = (lonMin + lonMax) / 2.0

    fun contains(lat: Double, lon: Double): Boolean =
        lat in latMin..latMax && lon in lonMin..lonMax
}

/** Сетка Иваново 4 колонки × 5 рядов = 20 секторов. */
object Sectors {
    const val ROWS = 5
    const val COLS = 4
    const val LAT_MIN = 56.94
    const val LAT_MAX = 57.06
    const val LON_MIN = 40.90
    const val LON_MAX = 41.04

    private const val LAT_STEP = (LAT_MAX - LAT_MIN) / ROWS
    private const val LON_STEP = (LON_MAX - LON_MIN) / COLS

    val all: List<Sector> = buildList {
        for (row in 0 until ROWS) {
            for (col in 0 until COLS) {
                val n = row * COLS + col + 1
                val latMin = LAT_MIN + row * LAT_STEP
                val lonMin = LON_MIN + col * LON_STEP
                add(
                    Sector(
                        id = String.format(Locale.US, "s%02d", n),
                        name = "Сектор $n",
                        row = row,
                        col = col,
                        latMin = latMin,
                        latMax = if (row == ROWS - 1) LAT_MAX else latMin + LAT_STEP,
                        lonMin = lonMin,
                        lonMax = if (col == COLS - 1) LON_MAX else lonMin + LON_STEP,
                    )
                )
            }
        }
    }

    private val byId = all.associateBy { it.id }

    fun byId(id: String): Sector? = byId[id]

    fun isValidId(id: String): Boolean = byId.containsKey(id)

    /** null — точка вне города или координаты битые. */
    fun of(lat: Double, lon: Double): Sector? {
        if (!lat.isFinite() || !lon.isFinite()) return null
        if (lat < LAT_MIN || lat > LAT_MAX || lon < LON_MIN || lon > LON_MAX) return null
        val row = ((lat - LAT_MIN) / LAT_STEP).toInt().coerceIn(0, ROWS - 1)
        val col = ((lon - LON_MIN) / LON_STEP).toInt().coerceIn(0, COLS - 1)
        return all[row * COLS + col]
    }

    fun contains(lat: Double, lon: Double): Boolean = of(lat, lon) != null
}
