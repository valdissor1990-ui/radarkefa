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
) {
    init {
        when (status) {
            MergeStatus.OK, MergeStatus.LOCAL_ONLY, MergeStatus.DISPATCH_ONLY ->
                require(source != null && lowK != null && highK != null) { "single result needs source and k" }
            MergeStatus.DIVERGENT ->
                require(source == null && lowK != null && highK != null && (lowRub == null) == (highRub == null)) {
                    "divergent result needs k range and paired rub"
                }
            MergeStatus.NO_DATA ->
                require(source == null && lowK == null && highK == null) { "no-data result must be empty" }
        }
    }
}

/**
 * Сводит два наблюдения одной ячейки. Не усредняет: при расхождении отдаёт диапазон,
 * иначе выбирает источник по свежести с приоритетом локального.
 */
object Merger {
    const val DIVERGENCE_THRESHOLD = 0.15
    const val FRESHNESS_GAP_MS = 45_000L
    const val CLOCK_SKEW_MS = 60_000L

    fun merge(
        local: Observation?,
        dispatch: Observation?,
        nowMs: Long,
        ttlLocalMs: Long = 90_000L,
        ttlDispatchMs: Long = 180_000L,
    ): MergeResult {
        require(local == null || local.source == Source.LOCAL) { "local observation must be LOCAL" }
        require(dispatch == null || dispatch.source == Source.DISPATCH) { "dispatch observation must be DISPATCH" }
        require(local == null || dispatch == null || local.cellId == dispatch.cellId) { "cellId mismatch" }

        val l = local?.takeIf { it.valid(nowMs, ttlLocalMs) }
        val d = dispatch?.takeIf { it.valid(nowMs, ttlDispatchMs) }

        if (l == null && d == null) return empty(local, dispatch)
        if (l == null) return single(d!!, MergeStatus.DISPATCH_ONLY, nowMs, ttlDispatchMs, local, dispatch)
        if (d == null) return single(l, MergeStatus.LOCAL_ONLY, nowMs, ttlLocalMs, local, dispatch)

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
        return single(chosen, MergeStatus.OK, nowMs, ttl, local, dispatch)
    }

    private fun Observation.valid(nowMs: Long, ttlMs: Long): Boolean {
        if (status != ObservationStatus.OK) return false
        val k = k ?: return false
        if (!k.isFinite() || k <= 0.0) return false
        if (observedAtMs <= 0L || observedAtMs > nowMs + CLOCK_SKEW_MS) return false
        return confidence(nowMs, ttlMs) > 0f
    }

    private fun divergence(a: Double, b: Double): Double = abs(a - b) / min(a, b)

    private fun single(
        o: Observation,
        status: MergeStatus,
        nowMs: Long,
        ttlMs: Long,
        local: Observation?,
        dispatch: Observation?,
    ) = MergeResult(
        status = status,
        source = o.source,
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
