package dev.sona.recorder

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

enum class Effect { HIGH, LEVEL, EQ, TRIM, COMP, LIMIT }

data class Band(val hz: Float, val gain: Float = 0f, val q: Float = 1f)

internal val defaultBands = listOf(Band(120f), Band(1200f), Band(6500f))

// Exact entry is independent of the device locale. A pasted value must fit
// the same grid as the slider rather than silently rounding to another value.
internal fun parseParameter(text: String, low: Float, high: Float, step: Float): Float? {
    val cleaned = text.trim().replace('−', '-').replace(',', '.')
    if (cleaned.length > 32 || !cleaned.matches(Regex("[+-]?[0-9]*[.]?[0-9]+"))) return null
    val value = cleaned.toBigDecimalOrNull() ?: return null
    val min = low.toString().toBigDecimal()
    if (value < min || value > high.toString().toBigDecimal() || step <= 0f) return null
    return if ((value - min).remainder(step.toString().toBigDecimal()).signum() == 0) value.toFloat() else null
}

internal fun effectiveHz(hz: Float, rate: Int) = min(hz.toDouble(), rate * .48)

private fun JSONObject.number(key: String, default: Float, low: Float, high: Float): Float =
    optDouble(key, default.toDouble()).toFloat().takeIf { it.isFinite() }?.coerceIn(low, high) ?: default

/** A recording stores this snapshot, independently of edits to the preset library. */
data class Recipe(
    val name: String = "Баланс",
    val bypass: Boolean = false,
    val trim: Float = 0f,
    val chain: List<Effect> = listOf(Effect.LIMIT),
    val disabled: Set<Effect> = emptySet(),
    val bands: List<Band> = defaultBands,
    val cutoff: Float = 80f,
    val target: Float = -22f,
    val range: Float = 6f,
    val gate: Float = -48f,
    val threshold: Float = -18f,
    val ratio: Float = 2f,
    val attack: Float = 10f,
    val release: Float = 120f,
    val knee: Float = 6f,
    val makeup: Float = 2f,
    val ceiling: Float = -1f,
    val hold: Float = 5f,
    val recovery: Float = 100f
) {
    fun json(): JSONObject = JSONObject()
        .put("name", name).put("bypass", bypass).put("trim", trim.toDouble())
        .put("chain", JSONArray(chain.map { it.name }))
        .put("disabled", JSONArray(disabled.map { it.name }))
        .put("bands", JSONArray(bands.map {
            JSONObject().put("hz", it.hz.toDouble()).put("gain", it.gain.toDouble()).put("q", it.q.toDouble())
        })).put("cutoff", cutoff.toDouble())
        .put("target", target.toDouble())
        .put("range", range.toDouble()).put("gate", gate.toDouble())
        .put("threshold", threshold.toDouble())
        .put("ratio", ratio.toDouble()).put("attack", attack.toDouble())
        .put("release", release.toDouble()).put("knee", knee.toDouble())
        .put("makeup", makeup.toDouble())
        .put("ceiling", ceiling.toDouble()).put("hold", hold.toDouble())
        .put("recovery", recovery.toDouble())

    companion object {
        fun parse(j: JSONObject): Recipe {
            fun number(key: String, default: Int, low: Int, high: Int): Float =
                j.optDouble(key, default.toDouble()).takeIf { it.isFinite() }
                    ?.coerceIn(low.toDouble(), high.toDouble())?.toFloat() ?: default.toFloat()
            fun effects(key: String): List<Effect>? = j.optJSONArray(key)?.let { array ->
                (0 until array.length()).mapNotNull { i ->
                    Effect.entries.firstOrNull { it.name == array.optString(i) }
                }.distinct()
            }
            val chain = effects("chain") ?: buildList {
                // Older saved drafts describe a fixed order using individual flags.
                if (j.optBoolean("highPass", false)) add(Effect.HIGH)
                if (j.optBoolean("leveler", false)) add(Effect.LEVEL)
                if (j.optDouble("trim", 0.0) != 0.0) add(Effect.TRIM)
                if (j.optBoolean("compressor", false)) add(Effect.COMP)
                if (j.optBoolean("limiter", true)) add(Effect.LIMIT)
            }
            val array = j.optJSONArray("bands")
            val bands = defaultBands.mapIndexed { i, default ->
                val band = array?.optJSONObject(i)
                if (band == null) default else Band(
                    band.number("hz", default.hz, 20f, 20000f),
                    band.number("gain", 0f, -18f, 18f),
                    band.number("q", 1f, 0.2f, 12f)
                )
            }
            return Recipe(
                name = j.optString("name", "Баланс").trim().take(48).ifBlank { "Баланс" },
                bypass = j.optBoolean("bypass", false),
                trim = number("trim", 0, -24, 18),
                chain = chain, disabled = effects("disabled").orEmpty().intersect(chain.toSet()), bands = bands,
                cutoff = number("cutoff", 80, 20, 300),
                target = number("target", -22, -36, -12),
                range = number("range", 6, 1, 12),
                gate = number("gate", -48, -72, -30),
                threshold = number("threshold", -18, -48, 0),
                ratio = number("ratio", 2, 1, 12),
                attack = number("attack", 10, 1, 100),
                release = number("release", 120, 20, 800),
                knee = number("knee", 6, 0, 18),
                makeup = number("makeup", 2, -12, 12),
                ceiling = number("ceiling", -1, -12, 0),
                hold = number("hold", 5, 0, 30),
                recovery = number("recovery", 100, 20, 800)
            )
        }
    }
}

val factoryPresets: List<Recipe> = listOf(
    Recipe(),
    Recipe("Голос", chain = listOf(Effect.HIGH, Effect.COMP, Effect.LIMIT)),
    Recipe("Диалог", chain = listOf(Effect.LEVEL, Effect.LIMIT)),
    Recipe("Сцена", trim = -6f, chain = listOf(Effect.TRIM, Effect.LIMIT)),
    Recipe("Оригинал", bypass = true, chain = emptyList())
)

internal fun amplitude(db: Double): Double = exp(db * 0.11512925464970229)
private fun db(amplitude: Double) = 20.0 * log10(max(amplitude, 1e-12))

// A damaged float file can overflow on gain. Keep float headroom, but never
// feed infinity to the next filter or multiply infinity by a zero limiter gain.
private fun Double.sample(): Float {
    val value = toFloat()
    return when {
        value.isFinite() -> value
        value > 0 -> Float.MAX_VALUE
        value < 0 -> -Float.MAX_VALUE
        else -> 0f
    }
}

/** Same static transfer curve as in the editor. Negative values reduce the level. */
internal fun Recipe.compressionDb(inputDb: Double): Double {
    val above = inputDb - threshold
    val excess = when {
        above <= -knee / 2 -> 0.0
        above >= knee / 2 -> above
        else -> (above + knee / 2).let { it * it / (2 * knee) }
    }
    return (1.0 / ratio - 1.0) * excess
}

/** Normalized biquad. The editor plots the very same transfer function used on export. */
internal class Biquad(rate: Int, channels: Int, hz: Float, q: Float, gain: Float? = null) {
    private val w = 2 * PI * (effectiveHz(hz, rate) / rate)
    private val alpha = sin(w) / (2 * q)
    private val a = amplitude((gain ?: 0f) / 2.0)
    private val scale = 1.0 / (1 + alpha / a)
    private val a1 = -2 * cos(w) * scale
    private val a2 = (1 - alpha / a) * scale
    private val b0 = if (gain == null) (1 + cos(w)) / 2 * scale else (1 + alpha * a) * scale
    private val b1 = if (gain == null) -2 * b0 else a1
    private val b2 = if (gain == null) b0 else (1 - alpha * a) * scale
    private val s1 = DoubleArray(channels)
    private val s2 = DoubleArray(channels)

    fun process(samples: FloatArray, count: Int) {
        var c = 0
        for (i in 0 until count) {
            val x = samples[i].toDouble()
            val y = b0 * x + s1[c]
            s1[c] = b1 * x - a1 * y + s2[c]
            s2[c] = b2 * x - a2 * y
            samples[i] = y.sample()
            if (++c == s1.size) c = 0
        }
    }

    fun responseDb(normalizedFreq: Double): Double {
        val angle = 2 * PI * normalizedFreq
        fun magnitude(x: Double, y: Double, z: Double) =
            hypot(x + y * cos(angle) + z * cos(2 * angle), y * sin(angle) + z * sin(2 * angle))
        return db(magnitude(b0, b1, b2) / magnitude(1.0, a1, a2))
    }
}

class Processor(private val rate: Int, private val channels: Int, private val recipe: Recipe) {
    init { require(rate > 0 && channels > 0) }

    private fun smooth(ms: Double) = -expm1(-1000.0 / (ms * rate))

    private val active = recipe.chain.filterNot { it in recipe.disabled }.toTypedArray()
    private val highPass = Biquad(rate, channels, recipe.cutoff, .70710678f)
    private val eq = recipe.bands.filter { it.gain != 0f }.map {
        Biquad(rate, channels, it.hz, it.q, it.gain)
    }.toTypedArray()
    private val fixed = amplitude(recipe.trim.toDouble()).toFloat()
    private val leveler = PhraseLeveler(rate, recipe)
    private val attack = smooth(recipe.attack.toDouble())
    private val release = smooth(recipe.release.toDouble())
    private val makeup = amplitude(recipe.makeup.toDouble())
    private val minCompression = amplitude(recipe.threshold - recipe.knee / 2.0)
    private var compression = 1.0
    private val ceiling = amplitude(recipe.ceiling.toDouble())
    private val holdFrames = (rate * recipe.hold / 1000).roundToInt()
    private val recovery = smooth(recipe.recovery.toDouble())
    private var hold = 0
    private var limit = 1.0

    private val trimSpeed = smooth(5.0)
    private var trim = Double.NaN
    private var frame = 0L
    private var nextHit = 0L
    private var previousHit = -rate.toLong()
    private var olderHit = -rate.toLong()
    private val steps = DoubleArray(7) { amplitude(-3.0 * it) }
    private val unsafe = LongArray(steps.size - 1) { -rate * 10L }
    private var attenuation = 0
    private var correction = 1.0
    private val easeDown = smooth(20.0)
    private val easeUp = smooth(900.0)

    val autoDb: Float get() = db(correction).coerceAtMost(0.0).toFloat()

    // Each 3 dB step has its own recovery clock. A quieter passage can still need
    // one step without justifying another ten seconds at the full 18 dB cut.
    private fun protectPeak(peak: Double) {
        if (peak >= .999) {
            for (step in 0 until attenuation) {
                if (peak * steps[step] < .999) break
                unsafe[step] = frame
            }
            if (peak * correction >= .999 && frame >= nextHit) {
                nextHit = frame + rate / 10
                if (frame - olderHit < rate) {
                    if (attenuation < unsafe.size) {
                        unsafe[attenuation] = frame
                        attenuation++
                    }
                    previousHit = -rate.toLong()
                    olderHit = previousHit
                } else {
                    olderHit = previousHit
                    previousHit = frame
                }
            }
        }
        while (attenuation > 0 && frame - unsafe[attenuation - 1] >= rate * 10L) attenuation--
        val target = steps[attenuation]
        correction += (target - correction) * if (target < correction) easeDown else easeUp
    }

    // A linked envelope keeps the stereo image stable. A null effect is the automatic
    // protection step inserted immediately before the final limiter or at the output.
    private fun dynamics(samples: FloatArray, count: Int, effect: Effect?) {
        var i = 0
        while (i < count) {
            val end = min(i + channels, count)
            var peak = 0.0
            var power = 0.0
            for (p in i until end) {
                val x = samples[p].toDouble()
                peak = max(peak, abs(x))
                power += x * x
            }
            val gain = when (effect) {
                Effect.LEVEL -> leveler.next(power / channels)
                Effect.COMP -> {
                    val wanted = if (peak > minCompression) amplitude(recipe.compressionDb(db(peak))) else 1.0
                    compression += (wanted - compression) * if (wanted < compression) attack else release
                    compression * makeup
                }
                Effect.LIMIT -> {
                    val maxGain = if (peak > ceiling) ceiling / peak else 1.0
                    if (maxGain <= limit && maxGain < 1.0) {
                        limit = maxGain
                        hold = holdFrames
                    } else if (hold > 0) {
                        hold--
                    } else {
                        limit = min(maxGain, limit + (1 - limit) * recovery)
                    }
                    limit
                }
                else -> {
                    protectPeak(peak)
                    frame++
                    correction
                }
            }
            for (p in i until end) samples[p] = (samples[p] * gain).sample()
            i = end
        }
    }

    /** In-place, no latency. Count is the number of interleaved samples, not frames. */
    fun process(samples: FloatArray, count: Int, gainDb: Float, protect: Boolean) {
        require(count in 0..samples.size)
        if (recipe.bypass || count == 0) return
        val desired = amplitude(if (gainDb.isFinite()) gainDb.coerceIn(-100f, 60f).toDouble() else 0.0)
        if (!trim.isFinite()) trim = desired
        if (!protect) {
            attenuation = 0
            previousHit = -rate.toLong()
            olderHit = previousHit
            nextHit = 0
            correction = 1.0
        }
        for (i in 0 until count) {
            if (!samples[i].isFinite()) samples[i] = 0f
        }
        val finalLimiter = active.lastOrNull() == Effect.LIMIT
        val beforeOutput = active.size - if (finalLimiter) 1 else 0
        for (n in 0 until beforeOutput) {
            when (val effect = active[n]) {
                Effect.HIGH -> highPass.process(samples, count)
                Effect.EQ -> for (filter in eq) filter.process(samples, count)
                Effect.TRIM -> for (i in 0 until count) samples[i] = (samples[i].toDouble() * fixed).sample()
                else -> dynamics(samples, count, effect)
            }
        }
        // Manual gain follows the leveler, so it remains audible even in «Диалог».
        var i = 0
        while (i < count) {
            trim += (desired - trim) * trimSpeed
            val end = min(i + channels, count)
            while (i < end) {
                samples[i] = (samples[i] * trim).sample()
                i++
            }
        }
        if (protect) dynamics(samples, count, null)
        if (finalLimiter) dynamics(samples, count, Effect.LIMIT)
    }
}

/** Rolling second of active 10 ms RMS blocks. The threshold is energy-based, not speaker recognition. */
private class PhraseLeveler(rate: Int, private val recipe: Recipe) {
    private val frames = max(1, rate / 100)
    private val floor = amplitude(2.0 * recipe.gate)
    private val window = DoubleArray(100)
    private var cursor = 0
    private var active = 0
    private var sum = 0.0
    private var bucket = 0.0
    private var ticks = 0
    private var desired = 1.0
    private var current = 1.0
    private val speed = -expm1(-1.0 / (rate * .18))

    fun next(power: Double): Double {
        bucket += power
        if (++ticks == frames) {
            val mean = bucket / frames
            val old = window[cursor]
            if (old > 0) {
                sum -= old
                active--
            }
            window[cursor] = if (mean > floor) mean else 0.0
            cursor = (cursor + 1) % window.size
            if (mean > floor) {
                sum += mean
                active++
                val change = recipe.target - db(sqrt(max(0.0, sum) / active))
                desired = amplitude(change.coerceIn(-recipe.range.toDouble(), recipe.range.toDouble()))
            } else {
                if (active == 0) sum = 0.0
                desired = 1.0
            }
            ticks = 0
            bucket = 0.0
        }
        current += (desired - current) * speed
        return current
    }
}
