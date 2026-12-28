<p align="center"><img src="design-kit/cover.svg" alt="prorec" width="100%"></p>

[Русский](README.ru.md) · [Build the app](docs/build.md) · [Design kit](design-kit)

# prorec

**Record in WAV or FLAC. Adjust the sound later.** prorec keeps the original audio and saves your edits separately.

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

## Live captions

The [offline speech build](app/src/speech) shows words and speaker labels while you record in Russian, English or Ukrainian. Tap the **dB** button for gain. Open **Расшифровка** on a saved take to search the text or tap a line to jump to the audio.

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
