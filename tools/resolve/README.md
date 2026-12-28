# Markers in DaVinci Resolve

[Русский](README.ru.md)

1. Open a recording in prorec. Tap **Для Resolve** and match the project frame rate.
2. Extract the ZIP. Keep the audio and XML together with their original names.
3. For **clip markers**, import the FCP 7 XML into the Media Pool. Locate the audio if prompted.
4. For **timeline markers**, place the audio at the start time chosen in prorec and use **Timeline Markers from EDL**.

## Already imported the audio?

If your version of Resolve supports Python scripting and selected clips, copy [prorec_markers.py](prorec_markers.py) to the folder below and restart Resolve.

| System | Folder |
| --- | --- |
| Windows | `%APPDATA%\Blackmagic Design\DaVinci Resolve\Support\Fusion\Scripts\Utility` |
| macOS | `~/Library/Application Support/Blackmagic Design/DaVinci Resolve/Fusion/Scripts/Utility` |
| Linux | `~/.local/share/DaVinciResolve/Fusion/Scripts/Utility` |

Select the audio in the Media Pool. Run **Workspace → Scripts → prorec_markers**. Existing markers stay in place.
