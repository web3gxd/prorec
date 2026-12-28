# Build prorec

For live captions and speaker labels, use the [arm64 speech build](../app/src/speech). The steps below build the standard recorder.

Install JDK 17 or 21, Android SDK 37, NDK 25.2.9519653 and CMake 4.1.2. Set ANDROID_HOME to the SDK directory.

From the project folder on Windows, run

```powershell
.\gradlew.bat :app:assembleRelease
```

On macOS or Linux, run `sh gradlew :app:assembleRelease`.

Copy `app/build/outputs/apk/release/app-release.apk` to your Android phone and open it to install.

The build uses your local Android debug key. Keep the same key for updates.
