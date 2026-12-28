# Offline speech for prorec

The speech build runs on arm64 Android devices. The standard build skips the native speech libraries and models.

1. Install the [Android build tools](../../../docs/build.md), Python 3.11+, Git and Rust. Run `rustup target add aarch64-linux-android`.
2. From the project root, run `python app/src/speech/prepare.py ../prorec-assets`. This downloads the pinned source and weights, checks the model hashes and builds the offline engine.
3. Build with `.\gradlew.bat -Pspeech=true :app:assembleRelease` on Windows, or `sh gradlew -Pspeech=true :app:assembleRelease` on Linux or macOS.

The app reads the original audio, converts a separate copy to 16 kHz mono and stores transcripts in its private take folder. Removing a recording from the library also removes its transcript. Text and speaker labels are estimates. For a second pass, open **Расшифровка → Уточнить**.

## Dependencies

- [TinyASR source and models](https://github.com/dkaraush/tinyasr/tree/39021c5372df3d311c9968583c60331e03ab097b) · GPL-3.0-or-later. Includes [Silero VAD](https://github.com/snakers4/silero-vad) · MIT.
- [sherpa-onnx 1.12.29](https://github.com/k2-fsa/sherpa-onnx/releases/tag/v1.12.29) · Apache-2.0. [ONNX Runtime](https://github.com/microsoft/onnxruntime) · MIT.
- [pyannote segmentation 3.0](https://huggingface.co/pyannote/segmentation-3.0) · MIT, © 2022 CNRS. [WeSpeaker ResNet34 LM](https://github.com/k2-fsa/sherpa-onnx/releases/tag/speaker-recongition-models) for voice embeddings.

The project’s MIT license covers original prorec code. The optional linked speech build includes GPL software and weights. Keep the corresponding source and license notices with any distributed speech build.
