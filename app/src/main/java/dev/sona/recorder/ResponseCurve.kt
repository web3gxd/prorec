package dev.sona.recorder

import kotlin.math.*

/** Steady-state response of one stage. Dynamics are measured before any downstream stages. */
internal class ResponseCurve(private val r: Recipe, private val effect: Effect, private val rate: Int) {
    val frequency = effect == Effect.HIGH || effect == Effect.EQ
    val upperHz = effectiveHz(20000f, rate)
    private val range = when (effect) {
        Effect.EQ -> max(24.0, r.bands.sumOf { abs(it.gain.toDouble()) })
        Effect.HIGH -> 36.0
        else -> 72.0
    }
    val low = -range
    val high = when (effect) {
        Effect.EQ -> range
        Effect.HIGH -> 6.0
        else -> 12.0
    }
    private val filters = when (effect) {
        Effect.HIGH -> listOf(Biquad(rate, 1, r.cutoff, .70710678f))
        Effect.EQ -> r.bands.map { Biquad(rate, 1, it.hz, it.q, it.gain) }
        else -> emptyList()
    }
    val anchors = when (effect) {
        Effect.EQ -> r.bands.map { effectiveHz(it.hz, rate) }
        Effect.HIGH -> listOf(r.cutoff.toDouble())
        Effect.COMP -> listOf(r.threshold.toDouble())
        Effect.LEVEL -> listOf(r.target.toDouble())
        Effect.LIMIT -> listOf(r.ceiling.toDouble())
        Effect.TRIM -> emptyList()
    }
    val initial = anchors.getOrNull(anchors.size / 2) ?: -12.0

    fun input(position: Double): Double {
        val x = position.coerceIn(0.0, 1.0)
        return if (frequency) 20 * (upperHz / 20).pow(x) else low + x * (high - low)
    }

    fun position(input: Double) = if (frequency) ln(input / 20) / ln(upperHz / 20) else (input - low) / (high - low)

    fun output(input: Double) = when (effect) {
        Effect.HIGH, Effect.EQ -> filters.sumOf { it.responseDb(input / rate) }
        Effect.COMP -> input + r.compressionDb(input) + r.makeup
        Effect.LEVEL -> input + if (input <= r.gate) 0.0 else
            (r.target - input).coerceIn(-r.range.toDouble(), r.range.toDouble())
        Effect.TRIM -> input + r.trim
        Effect.LIMIT -> min(input, r.ceiling.toDouble())
    }
}
