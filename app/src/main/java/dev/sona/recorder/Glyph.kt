package dev.sona.recorder
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp

// Solar by 480 Design, CC BY 4.0. See NOTICE.md.
@Composable fun Glyph(name:String, size:Int=24, tint:Color=LocalContentColor.current){
    val res=when(name){
        "add-circle" -> R.drawable.sl_add_circle
        "alt-arrow-down" -> R.drawable.sl_alt_arrow_down
        "alt-arrow-right" -> R.drawable.sl_alt_arrow_right
        "alt-arrow-up" -> R.drawable.sl_alt_arrow_up
        "arrow-down" -> R.drawable.sl_arrow_down
        "arrow-left" -> R.drawable.sl_arrow_left
        "arrow-up" -> R.drawable.sl_arrow_up
        "bookmark" -> R.drawable.sl_bookmark
        "bookmark-bold" -> R.drawable.sl_bookmark_bold
        "bookmark-plus" -> R.drawable.sl_bookmark_plus
        "check-circle" -> R.drawable.sl_check_circle
        "check-circle-bold" -> R.drawable.sl_check_circle_bold
        "close-circle" -> R.drawable.sl_close_circle
        "dialog" -> R.drawable.sl_dialog
        "download-minimalistic" -> R.drawable.sl_download_minimalistic
        "export" -> R.drawable.sl_export
        "folder" -> R.drawable.sl_folder
        "folder-open" -> R.drawable.sl_folder_open
        "folder-with-files" -> R.drawable.sl_folder_with_files
        "high-quality" -> R.drawable.sl_high_quality
        "history" -> R.drawable.sl_history
        "info-circle" -> R.drawable.sl_info_circle
        "library" -> R.drawable.sl_library
        "lock" -> R.drawable.sl_lock
        "microphone-3" -> R.drawable.sl_microphone_3
        "microphone-3-bold" -> R.drawable.sl_microphone_3_bold
        "music-library-2" -> R.drawable.sl_music_library_2
        "music-note" -> R.drawable.sl_music_note
        "pause" -> R.drawable.sl_pause
        "pause-bold" -> R.drawable.sl_pause_bold
        "pen" -> R.drawable.sl_pen
        "play-bold" -> R.drawable.sl_play_bold
        "restart" -> R.drawable.sl_restart
        "settings" -> R.drawable.sl_settings
        "share" -> R.drawable.sl_share
        "shield-check" -> R.drawable.sl_shield_check
        "soundwave" -> R.drawable.sl_soundwave
        "soundwave-bold" -> R.drawable.sl_soundwave_bold
        "stop" -> R.drawable.sl_stop
        "trash-bin-trash" -> R.drawable.sl_trash_bin_trash
        "tuning-2" -> R.drawable.sl_tuning_2
        else->R.drawable.ic_mic
    }
    Icon(painterResource(res),null,Modifier.size(size.dp),tint=tint)
}
