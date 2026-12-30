<p align="center"><img src="design-kit/cover.svg" alt="prorec" width="100%"></p>

[Русский](README.ru.md) · [Build the app](docs/build.md) · [Design kit](design-kit)

# prorec

**Record in WAV, FLAC or Opus. Adjust the sound later.** prorec keeps the original audio and saves your edits separately.

For long recordings, choose **Лекция · Opus** in format settings. About 24 MB per hour · mono · 48 kbps · lossy.

Android 10+ · Russian interface · Works offline

<p align="center">
  <img src="docs/screens/recorder.png" width="31%" alt="Live waveform and level meters">
  <img src="docs/screens/voice.png" width="31%" alt="Voice preset and effects">
  <img src="docs/screens/take.png" width="31%" alt="Recording with markers">
</p>

## Record your first take

1. Tap **Микрофон** to choose a mic. Tap the coral button to record.
2. Drag **Усиление** to adjust gain. Tap **Метка** to mark a moment.
3. Stop recording. Open the take and tap **Аудио** to export the original or the mix.

Choose a folder in **Настройки → Место сохранения**. Android deletes app-only recordings when you uninstall prorec.

## Quick recording

Open Android Quick Settings, tap the pencil and add **prorec**. Tap the tile to start recording. Tap again to return to the current take. Allow microphone access the first time.

## Live captions

The [offline speech build](app/src/speech) shows words and speakers in Russian, English or Ukrainian. Tap **dB** for gain. During playback, tap a word to jump half a second before it. For older transcripts, tap **Уточнить** to get word timing.

## Edit and share

- **Редактировать** — select a range, then keep it (**Оставить**) or remove it (**Вырезать**). Repeat as needed and save a new take with **Сохранить копию**.
- **Видео** — export an MP4 with a waveform and optional burned-in captions.
- **DaVinci Resolve** — enable **Добавить субтитры SRT** for a separate subtitle file. Place it at the start of the audio clip.

## Match your phone

On Android 12+, open **Настройки → Палитра**. Choose **Фиолетовая** for purple or **Системная** for Material You. Light and dark mode work with either palette.

<p align="center">
  <img src="docs/screens/material-light.png" width="31%" alt="Light mode with system colors">
  <img src="docs/screens/palette.png" width="31%" alt="Palette picker">
  <img src="docs/screens/material-dark.png" width="31%" alt="Dark mode with system colors">
</p>

## DaVinci Resolve

Tap **Для Resolve** and choose your project frame rate. Use XML for clip markers or EDL for timeline markers. [Import guide](tools/resolve)

[MIT license](LICENSE) · [Credits](NOTICE.md)
