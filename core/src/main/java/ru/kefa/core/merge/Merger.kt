package ru.kefa.core.merge

import ru.kefa.core.model.Observation
import ru.kefa.core.model.ObservationStatus
import ru.kefa.core.model.Source
import ru.kefa.core.model.confidence
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class MergeStatus { OK, DIVERGENT, LOCAL_ONLY, DISPATCH_ONLY, NO_DATA }

data class MergeResult(
    val status: MergeStatus,
    val source: Source?,
    val confidence: Float,
    val lowRub: Int?,
    val highRub: Int?,
    val lowK: Double?,
    val highK: Double?,
    val local: Observation?,
    val dispatch: Observation?,
)

/**
 * Сводит два наблюдения одной ячейки. Не усредняет: при расхождении отдаёт диапазон,
 * иначе выбирает источник по свежести с приоритетом локального.
 */
object Merger {
    const val DIVERGENCE_THRESHOLD = 0.15
    const val FRESHNESS_GAP_MS = 45_000L

    fun merge(
        local: Observation?,
        dispatch: Observation?,
        nowMs: Long,
        ttlLocalMs: Long = 90_000L,
        ttlDispatchMs: Long = 180_000L,
    ): MergeResult {
        val l = local?.takeIf { it.valid(nowMs, ttlLocalMs) }
        val d = dispatch?.takeIf { it.valid(nowMs, ttlDispatchMs) }

        if (l == null && d == null) return empty(local, dispatch)
        if (l == null) return single(d!!, Source.DISPATCH, MergeStatus.DISPATCH_ONLY, nowMs, ttlDispatchMs, local, dispatch)
        if (d == null) return single(l, Source.LOCAL, MergeStatus.LOCAL_ONLY, nowMs, ttlLocalMs, local, dispatch)

        val kL = l.k!!
        val kD = d.k!!
        if (divergence(kL, kD) > DIVERGENCE_THRESHOLD) {
            val bothRub = l.extraRub != null && d.extraRub != null
            return MergeResult(
                status = MergeStatus.DIVERGENT,
                source = null,
                confidence = min(l.confidence(nowMs, ttlLocalMs), d.confidence(nowMs, ttlDispatchMs)),
                lowRub = if (bothRub) min(l.extraRub!!, d.extraRub!!) else null,
                highRub = if (bothRub) max(l.extraRub!!, d.extraRub!!) else null,
                lowK = min(kL, kD),
                highK = max(kL, kD),
                local = local,
                dispatch = dispatch,
            )
        }

        val preferDispatch = d.observedAtMs - l.observedAtMs > FRESHNESS_GAP_MS
        val chosen = if (preferDispatch) d else l
        val ttl = if (preferDispatch) ttlDispatchMs else ttlLocalMs
        return single(chosen, if (preferDispatch) Source.DISPATCH else Source.LOCAL, MergeStatus.OK, nowMs, ttl, local, dispatch)
    }

    private fun Observation.valid(nowMs: Long, ttlMs: Long): Boolean =
        status == ObservationStatus.OK && k != null && k > 0.0 && confidence(nowMs, ttlMs) > 0f

    private fun divergence(a: Double, b: Double): Double {
        val denom = min(a, b)
        return if (denom <= 0.0) 1.0 else abs(a - b) / denom
    }

    private fun single(
        o: Observation,
        source: Source,
        status: MergeStatus,
        nowMs: Long,
        ttlMs: Long,
        local: Observation?,
        dispatch: Observation?,
    ) = MergeResult(
        status = status,
        source = source,
        confidence = o.confidence(nowMs, ttlMs),
        lowRub = o.extraRub,
        highRub = o.extraRub,
        lowK = o.k,
        highK = o.k,
        local = local,
        dispatch = dispatch,
    )

    private fun empty(local: Observation?, dispatch: Observation?) = MergeResult(
        status = MergeStatus.NO_DATA,
        source = null,
        confidence = 0f,
        lowRub = null,
        highRub = null,
        lowK = null,
        highK = null,
        local = local,
        dispatch = dispatch,
    )
}
