# Veloce
![](branding/feature-graphic-1024x500.png)

An independent Android car-projection client for Android 14+, without Google Play
services or root. USB and wireless connections share a launcher, AndroidX car-app
host, media browser, and playback-audio forwarding.

Veloce is experimental, not an official Android Auto client or a fully conformant
Car App Library host. Compatibility depends on the phone, head unit, and apps.

## Recommended optional adb setup

To allow the app to work with the least friction possible, you can execute these two ADB commands:
```sh
adb shell appops set ch.broillet.veloce PROJECT_MEDIA allow
adb shell pm grant ch.broillet.veloce android.permission.WRITE_SECURE_SETTINGS
```

The first preauthorizes the screen sharing necessary for non-bluetooth audio. The second
lets Veloce temporarily disable global screen-share notification protection during
capture and restore its previous value afterward.

## Build

Open the project in Android Studio with Android SDK Platform 37 installed.
Gradle uses JDK 25; application and protocol bytecode target Java 17.

```sh
./gradlew :app:assembleDebug
./gradlew :protocol:test :app:testDebugUnitTest :app:lintDebug
```

The APK is at `app/build/outputs/apk/debug/app-debug.apk`.
`:app:assembleRelease` builds an optimized APK, unsigned unless release signing
is configured.

### Signing your build

Run these :
```sh
keytool -genkeypair -keystore "<path-to-store-key>/veloce.jks" -storetype JKS -alias veloce -keyalg RSA -keysize 4096 -validity 10000
chmod 600 "<path-to-store-key>/veloce.jks"
```

Put these properties in **`~/.gradle/gradle.properties`** :

```properties
veloce.storeFile=<absolute-path-to-store-key>/veloce.jks
veloce.storePassword=YOUR_STORE_PASSWORD
veloce.keyAlias=veloce
veloce.keyPassword=YOUR_KEY_PASSWORD
```

## Limitations

The car-app host supports common list, grid, pane, message, search, tab, and navigation
templates up to Car App API 7, with fixed night mode. Microphone/assistant input,
car telemetry, cluster forwarding, notification replies, and read-aloud are absent.
Hardware requests receive explicit unsupported results.
Navigation speech and calls are separate from playback capture.

## Network use

Veloce downloads the default projection certificate from a pinned aasdk revision on
GitHub when requested. Artwork may load from URLs supplied by your media app. When
lyrics are open, track metadata is sent to BetterLyrics, LRCLIB, or KuGou to find a
match. Connection logs stay on the phone unless you share them.

## Project

- `app/`: Android UI, transports, projection, app hosting, media, and notifications.
- `protocol/`: Android-independent framing, TLS, and projection session engine.
- [Architecture and references](docs/ARCHITECTURE.md).
