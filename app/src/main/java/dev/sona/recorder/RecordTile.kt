package dev.sona.recorder

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class RecordTile : TileService() {
    private var listening: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listening?.cancel()
        listening = CoroutineScope(Dispatchers.Main.immediate).launch {
            combine(Session.live.map { it?.paused }.distinctUntilChanged(),Session.starting,Session.busy) { paused,starting,busy ->
                when {
                    busy -> Tile.STATE_UNAVAILABLE to "Занято"
                    paused == true -> Tile.STATE_ACTIVE to "На паузе"
                    paused == false -> Tile.STATE_ACTIVE to "Идёт запись"
                    starting -> Tile.STATE_ACTIVE to "Запуск…"
                    else -> Tile.STATE_INACTIVE to "Начать запись"
                }
            }.distinctUntilChanged().collect { (mode,label) ->
                qsTile?.apply {
                    state = mode
                    subtitle = label
                    contentDescription = "prorec · $label"
                    updateTile()
                }
            }
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
        super.onStopListening()
    }

    override fun onDestroy() {
        listening?.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun { openRecorder() } else openRecorder()
    }

    @Suppress("DEPRECATION")
    private fun openRecorder() {
        if (Session.busy.value) return
        val intent = Intent(this,MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (!Session.starting.value && Session.live.value == null) {
            request = UUID.randomUUID().toString()
            intent.putExtra(EXTRA,request)
        }
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this,41,intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_ONE_SHOT))
        } else {
            // The PendingIntent overload does not exist before API 34.
            //noinspection StartActivityAndCollapseDeprecated
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        // MainActivity is exported. Only accept a single tap issued by this process.
        private const val EXTRA = "dev.sona.recorder.tile"
        private var request: String? = null

        internal fun consume(intent: Intent): Boolean {
            val expected = request ?: return false
            if (intent.getStringExtra(EXTRA) != expected) return false
            request = null
            return true
        }
    }
}
