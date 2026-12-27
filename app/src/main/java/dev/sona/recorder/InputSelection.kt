package dev.sona.recorder

/** Android port IDs can change on reconnect. Addresses here are only in memory. */
internal data class InputPort(val id: Int, val type: Int, val label: String, val address: String)

/** Enabled effects reported by Android need not include processing inside a microphone. */
internal fun pathDescription(client: String, active: String?, effects: List<String>?): String {
    val source = when (active) {
        null -> "$client (запрошен)"
        client -> active
        else -> "$active (запрошен $client)"
    }
    val processing = when {
        effects == null -> "нет данных"
        effects.isEmpty() -> "не заявлены"
        else -> effects.map { it.trim().replace(Regex("\\s+"), " ").take(64).ifBlank { "неизвестный эффект" } }
            .distinct().joinToString(", ", limit = 6)
    }
    return "Источник · $source\nЭффекты Android · $processing"
}

internal class InputSelection(
    private val id: Int, name: String, private val duplicateAtSelection: Boolean = false
) {
    var label = name
        private set
    var ambiguous = false
        private set
    private var selected: InputPort? = null
    private val others = mutableSetOf<Int>()

    /** Null leaves automatic routing to Android, or requests built-in fallback for an explicit input. */
    fun select(ports: List<InputPort>): Int? {
        if (id == 0) return null
        val previous = selected
        val matches = ports.filter { port ->
            (previous == null || port.type == previous.type) &&
                (if (label.isBlank()) port.id == id else port.label == label)
        }
        // Never borrow a second receiver that was already present when the first one was selected.
        // Across Activity/service restarts there is no session address to distinguish two twins.
        val eligible = matches.filter { it.id !in others &&
            (previous != null || !duplicateAtSelection || it.id == id) }
        val port = eligible.find { it.id == (previous?.id ?: id) }
            ?: eligible.singleOrNull { it.address.isNotBlank() && it.address == previous?.address }
            ?: eligible.singleOrNull()
        ambiguous = port == null && matches.isNotEmpty()
        if (port != null) {
            selected = port
            label = port.label
            matches.forEach { if (it.id != port.id) others.add(it.id) }
        }
        return port?.id
    }
}

/** Intersection of Android's port description with the choices supported by the recorder. */
internal fun inputCapabilities(channels: IntArray, rates: IntArray): String {
    val layout = when {
        1 in channels && 2 in channels -> "Моно / стерео"
        2 in channels -> "Стерео"
        1 in channels -> "Моно"
        else -> ""
    }
    val hz = listOf(44100, 48000, 96000).filter { it in rates }
        .joinToString(" / ") { if (it == 44100) "44,1" else (it / 1000).toString() }
    return listOf(layout, if (hz.isBlank()) "" else "$hz кГц").filter { it.isNotBlank() }.joinToString(" · ")
}
