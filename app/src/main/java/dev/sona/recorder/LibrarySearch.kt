package dev.sona.recorder

internal val Take.manualCount get() = marks.count { it.kind != "auto" }

internal data class LibraryHit(val take: Take, val marker: Mark? = null) {
    val startFrame get() = (marker?.frame ?: 0L).coerceIn(0L, (take.frames - 1).coerceAtLeast(0L))
}

internal fun findTakes(takes: List<Take>, query: String): List<LibraryHit> {
    fun String.normalized() = lowercase().replace('ё', 'е')
    val text = query.trim().normalized()
    return takes.mapNotNull { take ->
        if (text.isEmpty() || text in take.title.normalized()) LibraryHit(take)
        else take.marks.asSequence().filter { text in it.label.normalized() }.minByOrNull { it.frame }
            ?.let { LibraryHit(take, it) }
    }
}
