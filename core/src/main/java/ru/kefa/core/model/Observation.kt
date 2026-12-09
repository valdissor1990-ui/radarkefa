package ru.kefa.core.model

enum class Source {
    LOCAL,
    DISPATCH
}

enum class ObservationStatus {
    OK,
    NO_TARIFF,
    OUTLIER,
    ERROR
}

/** Факт замера. TTL — политика, поэтому передаётся в [confidence] отдельно. */
data class Observation(
    val cellId: String,
    val source: Source,
    val perKm: Double?,
    val perMin: Double?,
    val min: Double?,
    val k: Double?,
    val kMin: Double?,
    val extraRub: Int?,
    val observedAtMs: Long,
    val status: ObservationStatus
)

fun Observation.confidence(nowMs: Long, ttlMs: Long): Float {
    if (status != ObservationStatus.OK || ttlMs <= 0L) return 0f
    val ageMs = (nowMs - observedAtMs).coerceAtLeast(0L)
    return ((ttlMs - ageMs).toFloat() / ttlMs).coerceIn(0f, 1f)
}
