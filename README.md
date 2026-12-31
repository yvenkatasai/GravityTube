# GravityTube

GravityTube is an Android app for saving media from a link and managing downloaded files. It uses Kotlin and Jetpack Compose, with separate modules for resolving links, transferring data, processing media, and checking files.

## Save your first file

1. Share a link to GravityTube from another app or paste it into the **Download** tab.
2. Wait for the available formats. Open **More formats** to compare options, then choose a format to download.
3. Follow progress in the app. Once the file is saved, use **Play in History** to open it or search your downloads later.

Use links you have permission to download. Available formats depend on the source. A link that plays in a browser may require authentication or use a format the app cannot resolve.

## Build from source

Use JDK 17 and the Android SDK with Platform 34. The minimum device version is Android 8.0 (API 26). The repository includes the Gradle wrapper.

```sh
git clone https://github.com/yvenkatasai/GravityTube.git
cd GravityTube
./gradlew :app:assembleDebug
```

On Windows, use `gradlew.bat` in place of `./gradlew`. If Gradle cannot locate the SDK, open the project in Android Studio and configure the SDK location, or set `ANDROID_HOME`.

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. With a device connected and USB debugging authorized, run `./gradlew :app:installDebug`.

**Signing** — The release build currently reuses the debug signing configuration. Configure a dedicated release key before distributing a production build. Keep signing material outside Git.

## Project map

| Directory | Responsibility |
| --- | --- |
| [app](app/) | Compose screens, Android entry points, foreground service |
| [domain](domain/) | Media models, interfaces, format selection |
| [engine](engine/) | Link resolution, adaptive downloads, processing, integrity checks |
| [core](core/) | Database, networking, security, Android media storage |
| [feature](feature/) | Acquisition, library, settings, and media analysis |

## Testing

Run `./gradlew :domain:test` for domain tests or `./gradlew testDebugUnitTest` for Android debug unit tests. For a device check, download a small permitted file, open it from history, and confirm it plays after restarting the app.
