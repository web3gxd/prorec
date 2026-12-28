# Метки в DaVinci Resolve

[English](README.md)

1. Открой запись в prorec. Нажми **Для Resolve** и выбери частоту кадров проекта.
2. Распакуй ZIP. Оставь аудио и XML рядом с исходными именами.
3. Для **меток клипа** импортируй FCP 7 XML в Media Pool. Если Resolve спросит, укажи аудиофайл.
4. Для **меток таймлайна** поставь клип на время из поля **Старт EDL** и выбери **Timeline Markers from EDL**.

## Звук уже в проекте?

Если Resolve поддерживает Python и работу с выделенными клипами, скопируй [prorec_markers.py](prorec_markers.py) в папку ниже и перезапусти Resolve.

| Система | Папка |
| --- | --- |
| Windows | `%APPDATA%\Blackmagic Design\DaVinci Resolve\Support\Fusion\Scripts\Utility` |
| macOS | `~/Library/Application Support/Blackmagic Design/DaVinci Resolve/Fusion/Scripts/Utility` |
| Linux | `~/.local/share/DaVinciResolve/Fusion/Scripts/Utility` |

Выдели аудио в Media Pool и запусти **Workspace → Scripts → prorec_markers**. Существующие метки сохранятся.
