package dev.sona.recorder

import kotlin.math.log10
import kotlin.math.roundToInt

internal data class GainAdvice(val target: Float, val gain: Float, val expected: Float, val clamped: Boolean)

/** Measured after the recipe, at unity manual gain, before protection and the final limiter. */
internal fun Recipe.gainAdvice(input: Float, processed: Float): GainAdvice? {
    if (bypass || !input.isFinite() || input < .002f || input >= INPUT_PEAK ||
        !processed.isFinite() || processed <= 0f) return null
    val hasLimiter = chain.lastOrNull { it !in disabled } == Effect.LIMIT
    val target = if (hasLimiter) minOf(-9f, ceiling - 3f) else -9f
    val peak = 20f * log10(processed)
    val wanted = ((target - peak) * 2).roundToInt()
    val gain = wanted.coerceIn(-48, 48) / 2f
    return GainAdvice(target, gain, peak + gain, wanted !in -48..48)
}

internal fun askNotifications(action: String, api: Int, granted: Boolean, asked: Boolean) =
    action == "start" && api >= 33 && !granted && !asked
