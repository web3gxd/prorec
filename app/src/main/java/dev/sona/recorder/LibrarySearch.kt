package dev.sona.recorder

internal val Take.manualCount get() = marks.count { it.kind != "auto" }

internal enum class MarkerGroup(val label: String) {
    ALL("Все"), MINE("Мои"), AUTO("Авто");

    fun includes(mark: Mark) = when (this) {
        ALL -> true
        MINE -> mark.kind != "auto"
        AUTO -> mark.kind == "auto"
    }
}

/** Equal markers can share a frame, kind and label. Edit their original position in the take. */
internal class MarkerRows(marks: List<Mark>, requested: MarkerGroup) {
    val mixed = marks.any { it.kind == "auto" } && marks.any { it.kind != "auto" }
    private val indices = if (!mixed || requested == MarkerGroup.ALL) null
        else marks.indices.filter { requested.includes(marks[it]) }
    val points = indices?.map { marks[it] } ?: marks
    fun sourceIndex(row: Int) = indices?.get(row) ?: row
}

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
