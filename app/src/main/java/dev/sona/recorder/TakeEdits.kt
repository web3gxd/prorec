package dev.sona.recorder

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.*

/** A slow document provider must not block taps, local commits, or the next edit. */
internal object TakeEdits {
    private val local = Mutex()
    private val external = Mutex()
    private val changes = MutableStateFlow<Map<String, Take>>(emptyMap())
    val pending = changes.asStateFlow()

    fun visible(t: Take, pending: Map<String, Take> = changes.value): Take = pending[t.id] ?: t

    // Called after the corresponding on-disk list has reached Compose.
    fun acknowledge(takes: List<Take>) {
        if (changes.value.isEmpty()) return
        val disk = takes.associateBy { it.id }
        changes.update { map ->
            map.filterValues { edit ->
                val t = disk[edit.id]
                t == null || t != edit.copy(sidecar = t.sidecar)
            }
        }
    }

    fun remove(app: Context, t: Take) = Session.tasks.launch(Dispatchers.Main.immediate) {
        local.withLock {
            withContext(Dispatchers.IO) {
                try {
                    Store.remove(app, t.id)
                    forget(t)
                } catch (_: Exception) {
                    Session.status.value = "Не удалось удалить запись полностью"
                } finally {
                    Session.revision.update { it + 1 }
                }
            }
        }
    }

    private fun forget(t: Take) {
        changes.update { if (it[t.id] == t) it - t.id else it }
    }

    fun save(app: Context, updated: Take): Job {
        changes.update { it + (updated.id to updated) }
        // Enter the local queue in UI order. Cross a real dispatcher boundary before any I/O.
        return Session.tasks.launch(Dispatchers.Main.immediate) {
            try {
                local.withLock {
                    withContext(Dispatchers.IO) { Store.commitEdit(app, updated) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                forget(updated)
                Session.status.value = "Не удалось сохранить правки. Проверь свободное место."
                return@launch
            }
            if (updated.sidecar.isNotBlank()) external.withLock {
                withContext(Dispatchers.IO) { Store.syncEdit(app, updated) }
            }
        }
    }
}
