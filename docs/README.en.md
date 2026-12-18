# Vplay Android

[简体中文](../README.md)

Vplay is a native Android client for Emby, built with Kotlin, Jetpack Compose, Material 3, and AndroidX Media3. Connect to your Emby server to browse your library, play video and audio, and sync viewing progress.

<p>
  <img src="usage/images/home.png" width="30%" alt="Home with a featured episode and continue-watching cards" />
  <img src="usage/images/library.png" width="30%" alt="Series posters in the media library" />
  <img src="usage/images/dark.png" width="30%" alt="Series details, playback progress and episode list in dark mode" />
</p>

The screenshots show the home screen, the series library and the series details page in dark mode, all with sample data.

## Install and update

Download the APK from [GitHub Releases](https://github.com/yuzi-ska/VplayAndroid/releases). You need Android 8.0 or later and access to an Emby server. Vplay does not provide media.

1. Enter your Emby server URL and sign in.
2. Open the library and choose a title. For scrolling comments, enter the service URL and optional user token in separate fields under Settings → Danmaku → Dandan API.
3. Check for updates in Settings → About. Tap “立即更新” (Update now) to download and verify the APK in Vplay, then confirm installation in Android. If Android asks for permission, allow installs from Vplay and return to the app.

The interface is in Chinese. See the [setup and privacy guide (Chinese)](usage/setup.md).

## Features

- **Library** — Browse movies, series, and cast and crew. Search, manage favorites, resume playback, and filter home sections by library.
- **Playback** — Switch audio and subtitle tracks, queue playlists, use picture-in-picture and Android media controls, and play external HLS streams and unencrypted Blu-ray ISO files. Vplay supports common text subtitle formats and FFmpeg audio decoding on arm64-v8a.
- **Foldable preview** — Side navigation and tabletop playback have been tested on an emulator. Physical foldable devices still need verification. See the [playback guide (Chinese)](usage/playback.md).
- **Accounts and danmaku** — Switch between saved accounts, adjust cache limits, and customize scrolling comments from a Dandanplay-compatible service.

See the [Blu-ray playback notes (Chinese)](spec/frontend/bluray-playback-guidelines.md) and the [danmaku API reference (Chinese)](danmaku-api.md).

## Build from source

1. Install JDK 17 and Android SDK Platform 36. You can open the repository in Android Studio.
2. Build or install the debug variant from the repository root.
3. Open Vplay, enter your Emby server address and credentials, and select a library to start playing.

```sh
./gradlew :app:assembleDebug
./gradlew :app:installDebug
```

`installDebug` requires a connected device or a running emulator. In Windows PowerShell, use `./gradlew.bat`.

## Development and checks

| Environment | Baseline |
| --- | --- |
| Java / Kotlin | JDK 17 / Kotlin 2.3.0 |
| Build | Gradle Wrapper 8.13 / AGP 8.13.2 |
| Android | compileSdk 36 / targetSdk 36 / minSdk 26 |
| UI / playback | Compose BOM 2026.06.00 / Media3 1.10.1 |

Dependency versions are managed in the [version catalog](../gradle/libs.versions.toml). For code structure, see the [architecture guide (Chinese)](architecture/vplay.architecture-understanding.md).

```sh
./gradlew :app:testDebugUnitTest
./gradlew :app:lintRelease
```

Pull requests must pass the privacy check, Wrapper validation, JVM unit tests, and Release Lint. Pushes to `main` also run an unsigned Release build. For device acceptance and distribution, use a locally signed `:app:assembleRelease` build. Keep APKs only in the repository’s `release/` directory and record the version, SHA-256 and Git commit for each delivery. Remove APKs elsewhere in the project after builds and tests. See [CI and commit requirements (Chinese)](spec/ci.md).

## Contributing

- Start with the [project guide](../AGENTS.md) and [handoff notes](../HANDOFF.md). The [project skills](../.agents/skills/) are included with the source and can also be read as Markdown.
- See the [documentation index](README.md) and [contribution and privacy checks](spec/ci.md) in Chinese.
- Include your app and Android versions and steps to reproduce when reporting a problem. Remove accounts, server addresses and credentials.
- See the [third-party notices](../app/src/main/assets/licenses/) and build instructions for [FFmpeg](../scripts/ffmpeg/README.md) and [Blu-ray support](../scripts/bluray/README.md).

## License

Vplay Android is licensed under the [GNU General Public License, version 3 only](../LICENSE) (`GPL-3.0-only`). When distributing the original or a modified APK, provide the corresponding source under the license, retain notices, and identify your changes. Third-party components retain their own licenses.
