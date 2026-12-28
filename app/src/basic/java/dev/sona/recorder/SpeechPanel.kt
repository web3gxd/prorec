package dev.sona.recorder

import androidx.compose.runtime.Composable

internal const val speechEnabled = false

@Composable
internal fun SpeechPanel(t: Take, close: () -> Unit, jump: (Long) -> Unit) = Unit

@Composable internal fun SpeechSettings() = Unit
@Composable internal fun LiveText(live: Live, modifier: androidx.compose.ui.Modifier, compact: Boolean) = Unit
internal class LiveSpeech {
    fun submit(samples: FloatArray, n: Int) = Unit
    fun stop() = Unit
    fun saveWhenReady() = Unit
}
internal fun startSpeech(ctx: android.content.Context, take: Take): LiveSpeech? = null
