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
        "add-square" -> R.drawable.sl_add_square
        "alt-arrow-down" -> R.drawable.sl_alt_arrow_down
        "alt-arrow-left" -> R.drawable.sl_alt_arrow_left
        "alt-arrow-right" -> R.drawable.sl_alt_arrow_right
        "alt-arrow-up" -> R.drawable.sl_alt_arrow_up
        "arrow-down" -> R.drawable.sl_arrow_down
        "arrow-left" -> R.drawable.sl_arrow_left
        "arrow-right" -> R.drawable.sl_arrow_right
        "arrow-up" -> R.drawable.sl_arrow_up
        "bluetooth" -> R.drawable.sl_bluetooth
        "bookmark" -> R.drawable.sl_bookmark
        "bookmark-bold" -> R.drawable.sl_bookmark_bold
        "bookmark-plus" -> R.drawable.sl_bookmark_plus
        "check-circle" -> R.drawable.sl_check_circle
        "check-circle-bold" -> R.drawable.sl_check_circle_bold
        "check-read" -> R.drawable.sl_check_read
        "check-square" -> R.drawable.sl_check_square
        "clock-circle" -> R.drawable.sl_clock_circle
        "close-circle" -> R.drawable.sl_close_circle
        "danger-triangle" -> R.drawable.sl_danger_triangle
        "dialog" -> R.drawable.sl_dialog
        "dialog-bold-duotone" -> R.drawable.sl_dialog_bold_duotone
        "diskette" -> R.drawable.sl_diskette
        "diskette-bold" -> R.drawable.sl_diskette_bold
        "document" -> R.drawable.sl_document
        "download-minimalistic" -> R.drawable.sl_download_minimalistic
        "export" -> R.drawable.sl_export
        "file-text" -> R.drawable.sl_file_text
        "folder" -> R.drawable.sl_folder
        "folder-bold" -> R.drawable.sl_folder_bold
        "folder-open" -> R.drawable.sl_folder_open
        "folder-with-files" -> R.drawable.sl_folder_with_files
        "graph-up" -> R.drawable.sl_graph_up
        "headphones-round" -> R.drawable.sl_headphones_round
        "headphones-round-bold-duotone" -> R.drawable.sl_headphones_round_bold_duotone
        "high-quality" -> R.drawable.sl_high_quality
        "history" -> R.drawable.sl_history
        "info-circle" -> R.drawable.sl_info_circle
        "library" -> R.drawable.sl_library
        "list" -> R.drawable.sl_list
        "lock" -> R.drawable.sl_lock
        "menu-dots" -> R.drawable.sl_menu_dots
        "menu-dots-circle" -> R.drawable.sl_menu_dots_circle
        "microphone" -> R.drawable.sl_microphone
        "microphone-2" -> R.drawable.sl_microphone_2
        "microphone-3" -> R.drawable.sl_microphone_3
        "microphone-3-bold" -> R.drawable.sl_microphone_3_bold
        "minus-circle" -> R.drawable.sl_minus_circle
        "moon" -> R.drawable.sl_moon
        "music-library-2" -> R.drawable.sl_music_library_2
        "music-library-2-bold" -> R.drawable.sl_music_library_2_bold
        "music-note" -> R.drawable.sl_music_note
        "pause" -> R.drawable.sl_pause
        "pause-bold" -> R.drawable.sl_pause_bold
        "pen" -> R.drawable.sl_pen
        "play" -> R.drawable.sl_play
        "play-bold" -> R.drawable.sl_play_bold
        "record-circle" -> R.drawable.sl_record_circle
        "record-circle-bold" -> R.drawable.sl_record_circle_bold
        "record-minimalistic" -> R.drawable.sl_record_minimalistic
        "restart" -> R.drawable.sl_restart
        "rewind-10-seconds-back" -> R.drawable.sl_rewind_10_seconds_back
        "rewind-10-seconds-forward" -> R.drawable.sl_rewind_10_seconds_forward
        "settings" -> R.drawable.sl_settings
        "settings-minimalistic" -> R.drawable.sl_settings_minimalistic
        "share" -> R.drawable.sl_share
        "shield-check" -> R.drawable.sl_shield_check
        "shield-check-bold-duotone" -> R.drawable.sl_shield_check_bold_duotone
        "slider-horizontal" -> R.drawable.sl_slider_horizontal
        "smartphone" -> R.drawable.sl_smartphone
        "soundwave" -> R.drawable.sl_soundwave
        "soundwave-bold" -> R.drawable.sl_soundwave_bold
        "soundwave-square" -> R.drawable.sl_soundwave_square
        "soundwave-square-bold-duotone" -> R.drawable.sl_soundwave_square_bold_duotone
        "speaker" -> R.drawable.sl_speaker
        "stop" -> R.drawable.sl_stop
        "stop-bold" -> R.drawable.sl_stop_bold
        "sun" -> R.drawable.sl_sun
        "trash-bin-trash" -> R.drawable.sl_trash_bin_trash
        "tuning-2" -> R.drawable.sl_tuning_2
        "tuning-2-bold-duotone" -> R.drawable.sl_tuning_2_bold_duotone
        "upload-minimalistic" -> R.drawable.sl_upload_minimalistic
        "usb" -> R.drawable.sl_usb
        "usb-circle" -> R.drawable.sl_usb_circle
        "volume-loud" -> R.drawable.sl_volume_loud
        else->R.drawable.ic_mic
    }
    Icon(painterResource(res),null,Modifier.size(size.dp),tint=tint)
}
